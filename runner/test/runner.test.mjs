import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { delimiter, join } from 'node:path'
import { apiOrigin, pair, readConfig, saveConfig, protocol } from '../src/protocol.mjs'
import { detectProviders, executeRun } from '../src/providers.mjs'
import { createRunSandbox } from '../src/sandbox.mjs'
import { prepareRunWorkspace } from '../src/workspace.mjs'
import { work } from '../src/worker.mjs'

test('pairing uses only the pairing code and saves a protected local runner token', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'shiftwork-test-'))
  try {
    const code = 'swp_' + 'p'.repeat(43)
    const runnerToken = 'swr_' + 'r'.repeat(43)
    const expiresAt = new Date(Date.now() + 10000).toISOString()
    const device = { name: 'Test device' }
    const result = await pair('http://127.0.0.1:8080', code, device, async (url, options) => {
      assert.equal(url, 'http://127.0.0.1:8080/api/runner/pair')
      assert.deepEqual(JSON.parse(options.body), { pairingCode: code, ...device })
      assert.equal(options.headers.Authorization, undefined)
      assert.equal(options.redirect, 'error')
      return Response.json({ runnerId: 'runner', runnerToken, expiresAt })
    })
    const path = join(directory, 'config', 'runner.json')
    await saveConfig(path, result)
    if (process.platform !== 'win32') assert.equal((await stat(path)).mode & 0o777, 0o600)
    assert.deepEqual(await readConfig(path), result)
    await protocol(result.origin, result.runnerToken, async (url, options) => {
      assert.equal(url, result.origin + '/api/runner/heartbeat')
      assert.equal(options.headers.Authorization, 'Bearer ' + runnerToken)
      return Response.json({ status: 'ONLINE' })
    }).post('/heartbeat', {})
    assert.throws(() => apiOrigin('http://production.example'), /HTTPS/)
    assert.throws(() => apiOrigin('https://user:password@example.com'), /HTTPS/)
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
})

test('local API keys are sent only to fixed providers and redacted from results', async () => {
  const cases = [
    ['OPENAI', 'OPENAI_API_KEY', 'https://api.openai.com/v1/responses', 'Authorization',
      value => ({ status: 'completed', output: [{ type: 'message', content: [{ type: 'output_text', text: value }] }] })],
    ['ANTHROPIC', 'ANTHROPIC_API_KEY', 'https://api.anthropic.com/v1/messages', 'x-api-key',
      value => ({ content: [{ type: 'text', text: value }] })],
    ['GEMINI', 'GEMINI_API_KEY', 'https://generativelanguage.googleapis.com/v1beta/models/test-model:generateContent',
      'x-goog-api-key', value => ({ candidates: [{ content: { parts: [{ text: value }] } }] })],
  ]
  for (const [provider, variable, endpoint, header, reply] of cases) {
    const key = 'fixture-secret'
    const result = await executeRun({ provider, authKind: 'LOCAL_API_KEY', title: 'Write notes',
      promptBody: 'Test', compiledInstructions: 'Keep it short', model: 'test-model' }, new AbortController().signal, {
      env: { [variable]: key },
      call: async (url, options) => {
        assert.equal(url, endpoint)
        assert.equal(options.headers[header], provider === 'OPENAI' ? 'Bearer ' + key : key)
        assert.equal(options.redirect, 'error')
        const body = JSON.parse(options.body)
        assert.equal(JSON.stringify(body).includes(key), false)
        if (provider === 'OPENAI') assert.equal(body.store, false)
        return Response.json(reply('Text ' + key))
      },
    })
    assert.equal(result.terminalStatus, 'SUCCEEDED')
    assert.equal(result.outputText, 'Text [REDACTED_SECRET]')
  }
})

test('provider errors produce normalized failure codes without replaying raw bodies', async () => {
  const result = await executeRun({ provider: 'OPENAI', authKind: 'LOCAL_API_KEY', model: 'model' },
    new AbortController().signal, {
      env: { OPENAI_API_KEY: 'test' },
      call: async () => new Response('raw provider error', { status: 429, headers: { 'Retry-After': '17' } }),
    })
  assert.deepEqual(result, { terminalStatus: 'FAILED', failureKind: 'RATE_LIMITED_WINDOW',
    failureMessage: 'Provider rate limit reached.', retryAfterSec: 17 })
})

test('subscription mode uses only an authenticated local Codex CLI', async () => {
  const env = { OPENAI_API_KEY: 'test', HOME: '/test' }
  const detect = () => detectProviders(env, (_bin, _args, options) => {
    assert.equal(options.env.OPENAI_API_KEY, undefined)
    return { status: 0, stdout: 'Logged in using ChatGPT', stderr: '' }
  })
  const result = await executeRun({ provider: 'OPENAI', authKind: 'LOCAL_CHATGPT_SUBSCRIPTION' },
    new AbortController().signal, {
      env, detect, call: () => { throw new Error('API must not be called') },
      codex: async () => ({ outputText: 'Ready' }),
    })
  assert.equal(result.outputText, 'Ready')
})

test('worker heartbeats, publishes a complete line and finishes once', async () => {
  const stop = new AbortController()
  const calls = []
  let claimed = false
  await work({ async post(path, body) {
    calls.push(path)
    switch (path) {
      case '/heartbeat': return { cancelRunIds: [] }
      case '/runs/claim':
        if (claimed) return []
        claimed = true
        return [{ runId: 'job', timeoutSec: 5 }]
      case '/runs/job/events':
        assert.equal(JSON.parse(body.events[0].payloadJson).text, 'Finished\n')
        return { cancelRequested: false }
      case '/runs/job/complete':
        assert.equal(body.terminalStatus, 'SUCCEEDED')
        stop.abort()
        return {}
      default: throw new Error(path)
    }
  } }, { detectedProviders: ['OPENAI'] }, stop.signal, {
    heartbeatMs: 10, pollMs: 5, execute: async () => ({ terminalStatus: 'SUCCEEDED', outputText: 'Finished' }),
  })
  assert.equal(calls[0], '/heartbeat')
  assert.equal(calls.filter(path => path === '/runs/job/complete').length, 1)
})

test('heartbeat cancellation aborts the active provider request before reporting completion', async () => {
  const stop = new AbortController()
  let claimed = false
  let providerAborted = false
  await work({ async post(path, body) {
    switch (path) {
      case '/heartbeat': return { cancelRunIds: body.activeRunIds.length ? ['job'] : [] }
      case '/runs/claim':
        if (claimed) return []
        claimed = true
        return [{ runId: 'job', timeoutSec: 5 }]
      case '/runs/job/complete':
        assert.equal(body.terminalStatus, 'CANCELLED')
        assert.equal(providerAborted, true)
        stop.abort()
        return {}
      default: throw new Error(path)
    }
  } }, {}, stop.signal, { heartbeatMs: 10, pollMs: 5, execute: (_run, signal) =>
    new Promise(resolve => signal.addEventListener('abort', () => {
      providerAborted = true
      resolve({ terminalStatus: 'CANCELLED', failureKind: 'CANCELLED' })
    }, { once: true })),
  })
})

test('the subscription adapter starts the real CLI boundary without inheriting API keys', {
  skip: process.platform === 'win32',
}, async () => {
  const directory = await mkdtemp(join(tmpdir(), 'shiftwork-codex-test-'))
  try {
    const fixture = join(directory, 'codex')
    await writeFile(fixture, `#!${process.execPath}
const args = process.argv.slice(2)
if (process.env.OPENAI_API_KEY) process.exit(2)
if (args[0] === 'login') {
  process.stdout.write('Logged in using ChatGPT')
} else {
  const points = args.flatMap((arg, i) => arg === '--disable' ? [args[i + 1]] : [])
  if (!args.includes('--ephemeral') || !args.includes('--ignore-user-config')
      || !args.includes('workspace-write') || !points.includes('shell_tool') || !points.includes('unified_exec')) process.exit(3)
  let prompt = ''
  process.stdin.setEncoding('utf8')
  process.stdin.on('data', part => prompt += part)
  process.stdin.on('end', () => {
    if (!prompt.includes('Minimal smoke task')) process.exit(4)
    console.log(JSON.stringify({ type:'item.completed', item:{ type:'agent_message', text:'Connected' } }))
  })
}
`, { mode: 0o700 })
    const result = await executeRun({ provider: 'OPENAI', authKind: 'LOCAL_CHATGPT_SUBSCRIPTION',
      promptBody: 'Minimal smoke task' }, new AbortController().signal, {
      env: { ...process.env, PATH: directory + delimiter + process.env.PATH, OPENAI_API_KEY: 'test-private-key' },
    })
    assert.equal(result.terminalStatus, 'SUCCEEDED')
    assert.equal(result.outputText, 'Connected')
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
})

test('helper credential settings require the OS keyring and restrict Codex to ChatGPT sign-in', async () => {
  const { codexCredentialArgs } = await import('../src/providers.mjs')
  const expected = ['-c', 'cli_auth_credentials_store="keyring"', '-c', 'forced_login_method="chatgpt"']
  assert.deepEqual(codexCredentialArgs({ SHIFTWORK_CODEX_KEYRING: '1' }), expected)
  assert.deepEqual(codexCredentialArgs({}), [])
  detectProviders({ SHIFTWORK_CODEX_KEYRING: '1', CODEX_HOME: '/isolated/device' }, (_command, args, { env }) => {
    assert.deepEqual(args, ['login', ...expected, 'status'])
    assert.equal(env.CODEX_HOME, '/isolated/device')
    return { status: 0, stdout: 'Logged in using ChatGPT', stderr: '' }
  })
})

test('createRunSandbox enforces 0o700 isolation and scrubs all ambient provider keys and secrets', async () => {
  const sourceCodex = await mkdtemp(join(tmpdir(), 'shiftwork-src-codex-'))
  try {
    await writeFile(join(sourceCodex, 'auth.json'), '{"token":"authorized"}', { mode: 0o600 })
    const sandbox = await createRunSandbox({
      authKind: 'LOCAL_CHATGPT_SUBSCRIPTION',
      sourceEnv: {
        PATH: process.env.PATH,
        HOME: '/Users/should-not-leak',
        XDG_CONFIG_HOME: '/Users/should-not-leak/.config',
        XDG_DATA_HOME: '/Users/should-not-leak/.local/share',
        CODEX_HOME: sourceCodex,
        OPENAI_API_KEY: 'sk-ambient-openai',
        ANTHROPIC_API_KEY: 'sk-ambient-anthropic',
        GEMINI_API_KEY: 'AIzaAmbientGemini',
        CLAUDE_CODE_OAUTH_TOKEN: 'claude-ambient-oauth',
        SHIFTWORK_VAULT_KEY: 'vault-secret',
      },
    })
    try {
      if (process.platform !== 'win32') {
        assert.equal((await stat(sandbox.root)).mode & 0o777, 0o700)
        assert.equal((await stat(sandbox.homeDir)).mode & 0o777, 0o700)
        assert.equal((await stat(sandbox.xdgConfigHome)).mode & 0o777, 0o700)
        assert.equal((await stat(sandbox.xdgDataHome)).mode & 0o777, 0o700)
        assert.equal((await stat(sandbox.codexHome)).mode & 0o777, 0o700)
        assert.equal((await stat(join(sandbox.codexHome, 'auth.json'))).mode & 0o777, 0o600)
      }
      assert.equal(sandbox.env.HOME, sandbox.homeDir)
      assert.equal(sandbox.env.XDG_CONFIG_HOME, sandbox.xdgConfigHome)
      assert.equal(sandbox.env.XDG_DATA_HOME, sandbox.xdgDataHome)
      assert.equal(sandbox.env.CODEX_HOME, sandbox.codexHome)
      assert.equal(sandbox.env.OPENAI_API_KEY, undefined)
      assert.equal(sandbox.env.ANTHROPIC_API_KEY, undefined)
      assert.equal(sandbox.env.GEMINI_API_KEY, undefined)
      assert.equal(sandbox.env.CLAUDE_CODE_OAUTH_TOKEN, undefined)
      assert.equal(sandbox.env.SHIFTWORK_VAULT_KEY, undefined)
    } finally {
      await sandbox.cleanup()
    }
  } finally {
    await rm(sourceCodex, { recursive: true, force: true })
  }
})

test('prepareRunWorkspace isolates concurrent git worktrees on conflicting files and cleans up cleanly', async () => {
  const workspaceRoot = await mkdtemp(join(tmpdir(), 'shiftwork-runner-ws-'))
  try {
    const companyId = '11111111-1111-1111-1111-111111111111'
    const runA = {
      runId: 'aaaa1111-1111-1111-1111-111111111111',
      companyId,
      workspace: { mode: 'SHIFTWORK_MANAGED', baseBranch: 'main', runBranch: 'shiftwork/run/aaaa1111-1111-1111-1111-111111111111' },
    }
    const runB = {
      runId: 'bbbb2222-2222-2222-2222-222222222222',
      companyId,
      workspace: { mode: 'SHIFTWORK_MANAGED', baseBranch: 'main', runBranch: 'shiftwork/run/bbbb2222-2222-2222-2222-222222222222' },
    }
    const [wsA, wsB] = await Promise.all([
      prepareRunWorkspace(runA, { workspaceRoot }),
      prepareRunWorkspace(runB, { workspaceRoot }),
    ])
    assert.notEqual(wsA.workDir, wsB.workDir)
    assert.equal(wsA.runBranch, 'shiftwork/run/aaaa1111-1111-1111-1111-111111111111')
    assert.equal(wsB.runBranch, 'shiftwork/run/bbbb2222-2222-2222-2222-222222222222')

    await writeFile(join(wsA.workDir, 'index.html'), '<h1>Run A</h1>', 'utf8')
    await writeFile(join(wsB.workDir, 'index.html'), '<h1>Run B</h1>', 'utf8')
    assert.equal(await readFile(join(wsA.workDir, 'index.html'), 'utf8'), '<h1>Run A</h1>')
    assert.equal(await readFile(join(wsB.workDir, 'index.html'), 'utf8'), '<h1>Run B</h1>')

    const outcomeA = await wsA.inspectOutcome()
    assert.equal(outcomeA.hasChanges, true)
    assert.equal(outcomeA.runBranch, wsA.runBranch)

    await Promise.all([
      wsA.cleanup({ removeWorktree: true, preserveBranch: true }),
      wsB.cleanup({ removeWorktree: true, preserveBranch: true }),
    ])
    await assert.rejects(() => stat(wsA.workDir))
    await assert.rejects(() => stat(wsB.workDir))
  } finally {
    await rm(workspaceRoot, { recursive: true, force: true })
  }
})
