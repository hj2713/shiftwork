import { spawn, spawnSync } from 'node:child_process'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const keys = { OPENAI: 'OPENAI_API_KEY', ANTHROPIC: 'ANTHROPIC_API_KEY', GEMINI: 'GEMINI_API_KEY' }
const maximumBody = 2 * 1024 * 1024
const maximumOutput = 240000

class ProviderFailure extends Error {
  constructor(failureKind, message, retryAfterSec) {
    super(message)
    this.failureKind = failureKind
    this.retryAfterSec = retryAfterSec
  }
}

export function codexEnvironment(env) {
  const allowed = ['PATH', 'HOME', 'USERPROFILE', 'CODEX_HOME', 'TMPDIR', 'TEMP', 'TMP',
    'LANG', 'LC_ALL', 'SYSTEMROOT', 'SystemRoot', 'PATHEXT', 'APPDATA', 'LOCALAPPDATA']
  return Object.fromEntries(allowed.filter(key => env[key] !== undefined).map(key => [key, env[key]]))
}

export function codexCredentialArgs(env) {
  return env.SHIFTWORK_CODEX_KEYRING === '1'
    ? ['-c', 'cli_auth_credentials_store="keyring"', '-c', 'forced_login_method="chatgpt"']
    : []
}

export function detectProviders(env = process.env, inspectCodex = spawnSync) {
  const detectedProviders = Object.keys(keys).filter(provider => !!env[keys[provider]]?.trim())
  const supportedAuthKinds = detectedProviders.length ? ['LOCAL_API_KEY'] : []
  const status = inspectCodex('codex', ['login', ...codexCredentialArgs(env), 'status'], {
    encoding: 'utf8', timeout: 4000, env: codexEnvironment(env), windowsHide: true,
  })
  if (status.status === 0 && /logged in using chatgpt/i.test(status.stdout + '\n' + status.stderr)) {
    if (!detectedProviders.includes('OPENAI')) detectedProviders.push('OPENAI')
    supportedAuthKinds.push('LOCAL_CHATGPT_SUBSCRIPTION')
  }
  return { detectedProviders, supportedAuthKinds }
}

function redact(text, env) {
  let safe = text
  for (const variable of Object.values(keys)) {
    const value = env[variable]?.trim()
    if (value) safe = safe.replaceAll(value, '[REDACTED_SECRET]')
  }
  return safe.replace(/\b(?:sk-[\w-]{16,}|AIza[\w-]{25,}|swr_[\w-]{16,}|swp_[\w-]{16,}|oaiapp_[\w-]{16,})\b/g,
    '[REDACTED_SECRET]').replace(/(?:\bbearer\s+|\bx-api-key\s*:\s*)[^\s"',;<>]+/gi, '[REDACTED_SECRET]')
}

function positive(value) {
  return Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

function usage(inputTokens, cachedInputTokens, outputTokens) {
  return { inputTokens: positive(inputTokens), cachedInputTokens: positive(cachedInputTokens), outputTokens: positive(outputTokens) }
}

function retryAfter(headers) {
  const value = headers.get('retry-after')
  if (!value) return undefined
  const delay = /^\d+$/.test(value) ? Number(value) : Math.ceil((Date.parse(value) - Date.now()) / 1000)
  return Number.isFinite(delay) && delay > 0 ? Math.min(delay, 604800) : undefined
}

function upstreamError(response) {
  if (response.status === 429) return new ProviderFailure('RATE_LIMITED_WINDOW', 'Provider rate limit reached.', retryAfter(response.headers) ?? 60)
  if (response.status === 401) return new ProviderFailure('AUTH_EXPIRED', 'Provider rejected the device credentials.')
  if (response.status === 403) return new ProviderFailure('POLICY_OR_TIER_BLOCKED', 'Provider denied this request.')
  if (response.status >= 500 || response.status === 408) return new ProviderFailure('RETRYABLE_TRANSIENT', 'Provider is temporarily unavailable.')
  return new ProviderFailure('CAPABILITY_UNSUPPORTED', 'Provider rejected the model or request configuration.')
}

async function readJson(response) {
  if (!response.body) throw new ProviderFailure('UNKNOWN', 'Provider did not return a response.')
  const reader = response.body.getReader()
  const chunks = []
  let bytes = 0
  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      bytes += value.length
      if (bytes > maximumBody) throw new ProviderFailure('UNKNOWN', 'Provider response exceeded the runner limit.')
      chunks.push(value)
    }
    return JSON.parse(Buffer.concat(chunks).toString('utf8'))
  } finally {
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}

function providerRequest(run, key, model) {
  const input = [run.title, run.promptBody].filter(Boolean).join('\n\n')
  const instructions = run.compiledInstructions || undefined
  switch (run.provider) {
    case 'OPENAI':
      return {
        origin: 'https://api.openai.com/v1/responses',
        headers: { Authorization: 'Bearer ' + key },
        body: { model, input, instructions, store: false, max_output_tokens: 4096 },
        result: reply => {
          if (reply.status && reply.status !== 'completed') {
            throw new ProviderFailure('UNKNOWN', 'OpenAI did not complete the response.')
          }
          const messages = (reply.output ?? []).flatMap(item => item.type === 'message' ? item.content ?? [] : [])
          return { outputText: messages.filter(item => item.type === 'output_text').map(item => item.text).join('\n'),
            usage: usage(reply.usage?.input_tokens, reply.usage?.input_tokens_details?.cached_tokens, reply.usage?.output_tokens) }
        },
      }
    case 'ANTHROPIC':
      return {
        origin: 'https://api.anthropic.com/v1/messages',
        headers: { 'x-api-key': key, 'anthropic-version': '2023-06-01' },
        body: { model, system: instructions, messages: [{ role: 'user', content: input }], max_tokens: 4096 },
        result: reply => ({ outputText: (reply.content ?? []).filter(item => item.type === 'text').map(item => item.text).join('\n'),
          usage: usage(reply.usage?.input_tokens, undefined, reply.usage?.output_tokens) }),
      }
    case 'GEMINI':
      return {
        origin: 'https://generativelanguage.googleapis.com/v1beta/models/' + encodeURIComponent(model) + ':generateContent',
        headers: { 'x-goog-api-key': key },
        body: { contents: [{ role: 'user', parts: [{ text: input }] }],
          ...(instructions ? { systemInstruction: { parts: [{ text: instructions }] } } : {}),
          generationConfig: { maxOutputTokens: 4096 } },
        result: reply => {
          if (reply.promptFeedback?.blockReason || reply.candidates?.[0]?.finishReason === 'SAFETY') {
            throw new ProviderFailure('CONTENT_FILTERED', 'The provider filtered the request.')
          }
          return { outputText: (reply.candidates?.[0]?.content?.parts ?? []).filter(item => !item.thought)
            .map(item => item.text).filter(Boolean).join('\n'), usage: usage(reply.usageMetadata?.promptTokenCount,
            reply.usageMetadata?.cachedContentTokenCount, reply.usageMetadata?.candidatesTokenCount) }
        },
      }
    default: throw new ProviderFailure('CAPABILITY_UNSUPPORTED', 'This provider is unavailable on the runner.')
  }
}

async function runApi(run, signal, env, call) {
  const key = env[keys[run.provider]]?.trim()
  if (!key) throw new ProviderFailure('AUTH_EXPIRED', 'The provider key is missing on this device.')
  const model = env['SHIFTWORK_' + run.provider + '_MODEL']?.trim() || run.model
  if (typeof model !== 'string' || !/^[A-Za-z0-9_.:-]{1,120}$/.test(model)) {
    throw new ProviderFailure('CAPABILITY_UNSUPPORTED', 'Choose a valid local model for this provider.')
  }
  const request = providerRequest(run, key, model)
  const response = await call(request.origin, {
    method: 'POST', redirect: 'error',
    headers: { 'Content-Type': 'application/json', ...request.headers }, body: JSON.stringify(request.body), signal,
  })
  if (!response.ok) {
    await response.body?.cancel()
    throw upstreamError(response)
  }
  return request.result(await readJson(response))
}

async function runCodex(run, signal, env) {
  const directory = await mkdtemp(join(tmpdir(), 'shiftwork-run-'))
  try {
    return await new Promise((resolve, reject) => {
      const args = ['exec', ...codexCredentialArgs(env), '--ignore-user-config', '--skip-git-repo-check', '--ephemeral', '--sandbox', 'read-only',
        '--disable', 'shell_tool', '--disable', 'unified_exec', '--disable', 'multi_agent',
        '-c', 'web_search="disabled"', '--json', '-']
      const child = spawn('codex', args, {
        cwd: directory, env: codexEnvironment(env), stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true,
      })
      const chunks = []
      let received = 0
      let stopTimer
      let overflow = false
      const stop = () => {
        child.kill()
        stopTimer ??= setTimeout(() => child.kill('SIGKILL'), 2000)
      }
      signal.addEventListener('abort', stop, { once: true })
      if (signal.aborted) stop()
      child.stdout.on('data', chunk => {
        received += chunk.length
        if (received > maximumBody) {
          overflow = true
          stop()
        } else chunks.push(chunk)
      })
      child.stdin.on('error', () => {})
      child.on('error', () => reject(new ProviderFailure('CAPABILITY_UNSUPPORTED', 'Could not start the local Codex CLI.')))
      child.on('close', code => {
        clearTimeout(stopTimer)
        signal.removeEventListener('abort', stop)
        if (code !== 0 || overflow || signal.aborted) return reject(new ProviderFailure('UNKNOWN', 'Local Codex did not finish.'))
        try {
          const events = Buffer.concat(chunks).toString('utf8').split('\n').filter(Boolean).map(line => JSON.parse(line))
          const messages = events.filter(event => event.type === 'item.completed' && event.item?.type === 'agent_message')
          resolve({ outputText: messages.map(event => event.item.text).at(-1) })
        } catch {
          reject(new ProviderFailure('UNKNOWN', 'Local Codex did not return a readable response.'))
        }
      })
      child.stdin.end([run.compiledInstructions, run.title, run.promptBody].filter(Boolean).join('\n\n'))
    })
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
}

export async function executeRun(run, signal, { env = process.env, call = fetch, codex = runCodex, detect = detectProviders } = {}) {
  try {
    let result
    if (run.authKind === 'LOCAL_CHATGPT_SUBSCRIPTION' && run.provider === 'OPENAI') {
      if (!detect(env).supportedAuthKinds.includes('LOCAL_CHATGPT_SUBSCRIPTION')) {
        throw new ProviderFailure('AUTH_EXPIRED', 'Sign into ChatGPT in the local Codex CLI before running this task.')
      }
      result = await codex(run, signal, env)
    } else if (run.authKind === 'LOCAL_API_KEY') {
      result = await runApi(run, signal, env, call)
    } else {
      throw new ProviderFailure('CAPABILITY_UNSUPPORTED', 'This run requires a different execution mode.')
    }
    if (signal.aborted) throw signal.reason
    if (!result.outputText?.trim()) throw new ProviderFailure('UNKNOWN', 'Provider finished without a text result.')
    return { terminalStatus: 'SUCCEEDED', outputText: redact(result.outputText, env).slice(0, maximumOutput), usage: result.usage }
  } catch (error) {
    if (signal.aborted) return signal.reason?.name === 'TimeoutError'
      ? { terminalStatus: 'TIMED_OUT', failureKind: 'RETRYABLE_TRANSIENT', failureMessage: 'The local run exceeded its time limit.' }
      : { terminalStatus: 'CANCELLED', failureKind: 'CANCELLED' }
    if (error instanceof ProviderFailure) return { terminalStatus: 'FAILED', failureKind: error.failureKind,
      failureMessage: error.message, retryAfterSec: error.retryAfterSec }
    return { terminalStatus: 'FAILED', failureKind: 'RETRYABLE_TRANSIENT', failureMessage: 'The provider request failed.' }
  }
}
