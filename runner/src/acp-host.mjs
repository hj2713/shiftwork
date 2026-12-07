import { spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import { setTimeout as sleep } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'
import { createRunSandbox, extractSafeBaseEnv } from './sandbox.mjs'
import {
  evaluatePermissionRequest,
  resolveAcpCommand,
  selectPermissionOptionId,
} from './acp-engines.mjs'

const PROVIDER_ENV_KEYS = {
  OPENAI: 'OPENAI_API_KEY',
  ANTHROPIC: 'ANTHROPIC_API_KEY',
  GEMINI: 'GEMINI_API_KEY',
}
const DEFAULT_INLINE_SPILL_BYTES = 4096
const MCP_SERVER_PATH = join(dirname(fileURLToPath(import.meta.url)), 'shiftwork-mcp.mjs')

function extractText(contentNode) {
  if (!contentNode) return ''
  if (typeof contentNode === 'string') return contentNode
  if (typeof contentNode.text === 'string') return contentNode.text
  if (Array.isArray(contentNode)) {
    return contentNode.map(item => extractText(item)).join('')
  }
  if (contentNode.content) return extractText(contentNode.content)
  if (contentNode.diff?.newText) return String(contentNode.diff.newText)
  return ''
}

function mapStepStatus(raw) {
  switch (String(raw || '').trim().toLowerCase()) {
    case 'pending': return 'PENDING'
    case 'completed':
    case 'done':
    case 'succeeded': return 'COMPLETED'
    case 'failed':
    case 'error': return 'FAILED'
    case 'awaiting_approval': return 'AWAITING_APPROVAL'
    default: return 'IN_PROGRESS'
  }
}

export function killProcessGroup(child, graceMs = 1500) {
  if (!child || !child.pid || child.killed) return
  const signalTarget = process.platform !== 'win32' ? -child.pid : child.pid
  try {
    process.kill(signalTarget, 'SIGTERM')
  } catch {
    try { child.kill('SIGTERM') } catch {}
  }
  const timer = setTimeout(() => {
    try {
      process.kill(signalTarget, 'SIGKILL')
    } catch {
      try { child.kill('SIGKILL') } catch {}
    }
  }, Math.max(100, graceMs))
  timer.unref?.()
  child.once('exit', () => clearTimeout(timer))
}

function createAcpTransport(child) {
  let nextId = 1
  const pending = new Map()
  let onNotification = () => {}
  let onServerRequest = async () => ({})
  const rl = createInterface({ input: child.stdout, crlfDelay: Infinity })

  const writeLine = obj => {
    if (!child.stdin.destroyed && child.stdin.writable) {
      child.stdin.write(JSON.stringify(obj) + '\n')
    }
  }

  rl.on('line', line => {
    const trimmed = line.trim()
    if (!trimmed) return
    let msg
    try {
      msg = JSON.parse(trimmed)
    } catch {
      return
    }
    if (msg.id !== undefined && msg.id !== null && !msg.method) {
      const entry = pending.get(msg.id)
      if (!entry) return
      pending.delete(msg.id)
      clearTimeout(entry.timer)
      if (msg.error) {
        entry.reject(new Error(msg.error.message || 'ACP RPC error'))
      } else {
        entry.resolve(msg.result ?? {})
      }
      return
    }
    if (msg.id !== undefined && msg.id !== null && msg.method) {
      Promise.resolve(onServerRequest(msg))
        .then(result => writeLine({ jsonrpc: '2.0', id: msg.id, result: result ?? {} }))
        .catch(err => writeLine({ jsonrpc: '2.0', id: msg.id, error: { code: -32000, message: err?.message || 'Permission error' } }))
      return
    }
    if (msg.method) {
      onNotification(msg)
    }
  })

  const failPending = err => {
    for (const [id, entry] of pending.entries()) {
      pending.delete(id)
      clearTimeout(entry.timer)
      entry.reject(err)
    }
  }

  child.on('exit', () => failPending(new Error('ACP agent process exited.')))
  child.on('error', err => failPending(err))

  return {
    setHandlers({ notification, serverRequest }) {
      if (notification) onNotification = notification
      if (serverRequest) onServerRequest = serverRequest
    },
    request(method, params, timeoutMs = 30000) {
      const id = nextId++
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          pending.delete(id)
          reject(new Error(`ACP RPC timeout waiting for ${method}`))
        }, Math.max(200, timeoutMs))
        pending.set(id, { resolve, reject, timer })
        writeLine({ jsonrpc: '2.0', id, method, params: params ?? {} })
      })
    },
    notify(method, params) {
      writeLine({ jsonrpc: '2.0', method, params: params ?? {} })
    },
    close() {
      rl.close()
      failPending(new Error('ACP client closed'))
    },
  }
}

export async function runAcpSession(run, signal, {
  env = process.env,
  cwd,
  client,
  commandOverride,
  mcpScriptPath = MCP_SERVER_PATH,
  onEvent = () => {},
  registerSteer,
  approvalPollMs = 1500,
} = {}) {
  const resolved = resolveAcpCommand(run, { env, commandOverride })
  if (!resolved) {
    throw new Error(`No ACP engine available for ${run.acp?.engineId || run.provider}`)
  }

  const providerOverrides = {}
  if (run.authKind === 'LOCAL_API_KEY') {
    if (run.provider === 'OPENAI') {
      const openAiKey = env.OPENAI_API_KEY?.trim() || env.CODEX_API_KEY?.trim()
      if (openAiKey) {
        providerOverrides.OPENAI_API_KEY = openAiKey
        providerOverrides.CODEX_API_KEY = openAiKey
      }
    } else {
      const keyName = PROVIDER_ENV_KEYS[run.provider]
      if (keyName && env[keyName]?.trim()) {
        providerOverrides[keyName] = env[keyName].trim()
      }
    }
  }

  const sandbox = await createRunSandbox({
    authKind: run.authKind,
    sourceEnv: env,
    authorizedOverrides: providerOverrides,
  })
  try {
    const cleanEnv = {
      ...extractSafeBaseEnv(env),
      ...sandbox.env,
      ...providerOverrides,
      TERM: 'dumb',
      NO_COLOR: '1',
    }
    const workDir = cwd || sandbox.workDir
    const child = spawn(resolved.command, resolved.args, {
      cwd: workDir,
      env: cleanEnv,
      detached: process.platform !== 'win32',
      stdio: ['pipe', 'pipe', 'pipe'],
      windowsHide: true,
    })

    let stderr = ''
    child.stderr.on('data', chunk => {
      if (stderr.length < 8192) stderr += chunk.toString('utf8')
    })

    const maxInlineBytes = Number.isInteger(run.acp?.maxSpillInlineBytes) && run.acp.maxSpillInlineBytes > 0
      ? run.acp.maxSpillInlineBytes : DEFAULT_INLINE_SPILL_BYTES
    const rpc = createAcpTransport(child)

    let activeSessionId = run.acp?.resumeSessionId || null
    let seq = 1
    let outputText = ''
    let lineBuffer = ''
    let usage = {}

    const emit = (eventType, payloadObj) => {
      Promise.resolve(onEvent({
        sequence: seq++,
        eventType,
        payloadJson: JSON.stringify(payloadObj),
        occurredAt: new Date().toISOString(),
      })).catch(() => {})
    }

    const flushLines = force => {
      let nl
      while ((nl = lineBuffer.indexOf('\n')) >= 0) {
        const line = lineBuffer.slice(0, nl + 1)
        lineBuffer = lineBuffer.slice(nl + 1)
        emit('token', { text: line })
      }
      if (force && lineBuffer.length > 0) {
        const tail = lineBuffer.endsWith('\n') ? lineBuffer : lineBuffer + '\n'
        lineBuffer = ''
        emit('token', { text: tail })
      }
    }

    const onAbort = () => {
      if (activeSessionId) {
        rpc.notify('session/cancel', { sessionId: activeSessionId })
      }
      killProcessGroup(child, (run.graceSec || 2) * 1000)
    }
    signal.addEventListener('abort', onAbort, { once: true })

    // Queue spill uploads cleanly so we never lose event order when >4KB outputs occur.
    let updateChain = Promise.resolve()

    const handleToolOutput = async (update, isUpdate) => {
      const stepId = update.toolCallId || undefined
      const title = update.title || update.toolName || 'Tool'
      const category = update.kind || 'tool'
      const stepStatus = mapStepStatus(update.status || (isUpdate ? 'completed' : 'in_progress'))
      const payload = {
        toolName: title,
        summary: title,
        ...(stepId ? { stepId } : {}),
        category,
        stepStatus,
      }
      const rawOutput = isUpdate ? extractText(update.content) : ''
      if (rawOutput) {
        const byteLen = Buffer.byteLength(rawOutput, 'utf8')
        if (byteLen > maxInlineBytes && client) {
          try {
            const spill = byteLen > 4 * 1024 * 1024 && typeof client.postText === 'function'
              ? await client.postText(`/runs/${run.runId}/spills/stream`, rawOutput, {
                headers: {
                  'X-Shiftwork-Spill-StreamKind': 'tool_output',
                  ...(stepId ? { 'X-Shiftwork-Spill-StepId': stepId } : {}),
                  ...(title ? { 'X-Shiftwork-Spill-ToolName': title } : {}),
                },
              })
              : await client.post(`/runs/${run.runId}/spills`, {
                streamKind: 'tool_output',
                content: rawOutput,
                stepId: stepId ?? null,
                toolName: title,
              }, { timeoutMs: 30000 })
            payload.spillId = spill.spillId
            payload.spillByteSize = spill.byteSize
            payload.spillLineCount = spill.lineCount
            payload.streamKind = spill.streamKind
            payload.preview = spill.previewText
          } catch {
            payload.stepStatus = 'FAILED'
            payload.summary = `${title} (spill upload failed; truncated)`
            payload.preview = rawOutput.length > 2048 ? rawOutput.slice(0, 2048) + '...' : rawOutput
          }
        } else {
          payload.preview = rawOutput.length > 2048 ? rawOutput.slice(0, 2048) + '...' : rawOutput
        }
      }
      emit(isUpdate ? 'tool_result' : 'tool_call', payload)
    }

    rpc.setHandlers({
      notification(msg) {
        if (msg.method !== 'session/update') return
        const update = msg.params?.update ?? msg.params ?? {}
        const kind = update.sessionUpdate
        if (kind === 'agent_message_chunk') {
          const text = extractText(update.content)
          if (text) {
            if (outputText.length < 2 * 1024 * 1024) {
              const rem = 2 * 1024 * 1024 - outputText.length
              outputText += text.length <= rem ? text : text.slice(0, rem)
            }
            lineBuffer += text
            flushLines(false)
          }
        } else if (kind === 'agent_thought_chunk') {
          const thought = extractText(update.content).trim()
          if (thought) {
            emit('status', { status: 'RUNNING', runtimePhase: 'THINKING', summary: thought.slice(0, 200) })
          }
        } else if (kind === 'plan') {
          emit('status', { status: 'RUNNING', runtimePhase: 'PLANNING', summary: 'Updated plan' })
        } else if (kind === 'tool_call' || kind === 'tool_call_update') {
          updateChain = updateChain.then(() => handleToolOutput(update, kind === 'tool_call_update')).catch(() => {})
        } else if (kind === 'usage_update') {
          const u = update.usage ?? update
          usage = {
            inputTokens: u.inputTokens ?? u.input_tokens ?? usage.inputTokens,
            cachedInputTokens: u.cachedInputTokens ?? u.cached_input_tokens ?? usage.cachedInputTokens,
            outputTokens: u.outputTokens ?? u.output_tokens ?? usage.outputTokens,
          }
          emit('usage_update', usage)
        }
      },
      async serverRequest(msg) {
        if (msg.method !== 'session/request_permission') return {}
        const params = msg.params ?? {}
        const allowWorkspaceWrite = run.acp?.allowWorkspaceWrite !== false
        const evaluation = evaluatePermissionRequest(workDir, params, { allowWorkspaceWrite })
        const allowId = selectPermissionOptionId(params.options, true)
        const rejectId = selectPermissionOptionId(params.options, false)

        if (evaluation.decision === 'AUTO_ALLOW') {
          return { outcome: { outcome: 'selected', optionId: allowId } }
        }
        if (evaluation.decision === 'DENY_OUT_OF_WORKTREE') {
          emit('tool_result', {
            toolName: evaluation.toolName,
            summary: evaluation.reason,
            category: evaluation.category,
            stepStatus: 'FAILED',
          })
          return { outcome: { outcome: 'selected', optionId: rejectId } }
        }
        if (!client) {
          return { outcome: { outcome: 'selected', optionId: rejectId } }
        }
        const created = await client.post(`/runs/${run.runId}/approvals`, {
          summary: `Approve ${evaluation.toolName}: ${evaluation.reason}`.slice(0, 500),
          payload: params,
          riskTier: 'MEDIUM',
          acpPermissionRequestId: String(msg.id ?? ''),
          inPlace: true,
        })
        while (!signal.aborted) {
          const current = await client.get(`/runs/${run.runId}/approvals/${created.id}`)
          if (current.status === 'APPROVED') {
            const optionId = current.acpSelectedOptionId || allowId
            emit('status', {
              status: 'RUNNING',
              runtimePhase: 'RESUMING',
              approvalId: created.id,
              summary: 'Approval granted; resuming',
            })
            return { outcome: { outcome: 'selected', optionId } }
          }
          if (current.status === 'REJECTED' || current.status === 'EXPIRED') {
            if (activeSessionId) rpc.notify('session/cancel', { sessionId: activeSessionId })
            return { outcome: { outcome: 'cancelled' } }
          }
          await sleep(approvalPollMs, undefined, { signal }).catch(() => {})
        }
        return { outcome: { outcome: 'cancelled' } }
      },
    })

    try {
      emit('status', { status: 'RUNNING', runtimePhase: 'CONNECTING', engineId: resolved.engineId, summary: 'Starting ' + resolved.engineId })
      await rpc.request('initialize', {
        protocolVersion: 1,
        clientCapabilities: { fs: { readTextFile: true, writeTextFile: true }, terminal: true },
        clientInfo: { name: 'shiftwork-runner', version: '2.0.0' },
      }, 30000)

      const mcpServers = run.acp?.mcpBridgeToken && client?.origin
        ? [{
          name: 'shiftwork-mcp',
          command: process.execPath,
          args: [mcpScriptPath],
          env: [
            { name: 'SHIFTWORK_API_URL', value: client.origin },
            { name: 'SHIFTWORK_MCP_TOKEN', value: run.acp.mcpBridgeToken },
            { name: 'SHIFTWORK_RUN_ID', value: run.runId },
            { name: 'SHIFTWORK_COMPANY_ID', value: run.companyId },
          ],
        }]
        : []

      if (activeSessionId) {
        try {
          const resumed = await rpc.request('session/resume', {
            sessionId: activeSessionId,
            cwd: workDir,
            mcpServers,
          }, 30000)
          activeSessionId = resumed.sessionId || activeSessionId
        } catch {
          activeSessionId = null
        }
      }
      if (!activeSessionId) {
        const created = await rpc.request('session/new', { cwd: workDir, mcpServers }, 30000)
        activeSessionId = created.sessionId
      }

      if (client && activeSessionId) {
        await client.post(`/runs/${run.runId}/session`, {
          engineId: resolved.engineId,
          acpSessionId: activeSessionId,
          runtimePhase: 'THINKING',
        }).catch(() => {})
      }

      if (typeof registerSteer === 'function') {
        registerSteer(async cmd => {
          if (!activeSessionId) return
          if (cmd?.kind === 'STOP') {
            rpc.notify('session/cancel', { sessionId: activeSessionId })
          } else if (cmd?.message) {
            rpc.notify('session/prompt', {
              sessionId: activeSessionId,
              prompt: [{ type: 'text', text: `[LIVE USER GUIDANCE]\n${cmd.message}` }],
            })
          }
        })
      }

      const promptBlocks = []
      if (run.compiledInstructions?.trim()) {
        promptBlocks.push({ type: 'text', text: run.compiledInstructions })
      }
      const dynamicBody = [run.title, run.promptBody].filter(Boolean).join('\n\n') || run.title || 'Execute task'
      promptBlocks.push({ type: 'text', text: dynamicBody })

      const runTimeoutMs = Number.isInteger(run.timeoutSec) && run.timeoutSec > 0 ? run.timeoutSec * 1000 : 300000
      const promptResult = await rpc.request('session/prompt', {
        sessionId: activeSessionId,
        prompt: promptBlocks,
        ...(run.model ? { model: run.model } : {}),
      }, runTimeoutMs)

      await updateChain
      flushLines(true)
      const finalUsage = promptResult.usage ?? promptResult
      if (finalUsage && typeof finalUsage === 'object') {
        usage = {
          inputTokens: finalUsage.inputTokens ?? finalUsage.input_tokens ?? usage.inputTokens,
          cachedInputTokens: finalUsage.cachedInputTokens ?? finalUsage.cached_input_tokens ?? usage.cachedInputTokens,
          outputTokens: finalUsage.outputTokens ?? finalUsage.output_tokens ?? usage.outputTokens,
        }
      }
      const finalText = (outputText || promptResult.text || promptResult.outputText || '').trim()
      if (signal.aborted || promptResult.stopReason === 'cancelled') {
        return { terminalStatus: 'CANCELLED', failureKind: 'CANCELLED', outputText: finalText, usage }
      }
      emit('status', { status: 'RUNNING', runtimePhase: 'COMPLETED', engineId: resolved.engineId, summary: 'Completed' })
      return { outputText: finalText, usage, streamed: true }
    } finally {
      registerSteer?.(null)
      signal.removeEventListener('abort', onAbort)
      await updateChain.catch(() => {})
      rpc.close()
      killProcessGroup(child, (run.graceSec || 2) * 1000)
    }
  } finally {
    await sandbox.cleanup()
  }
}
