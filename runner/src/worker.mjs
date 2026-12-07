import { setTimeout as sleep } from 'node:timers/promises'
import { executeRun } from './providers.mjs'
import { ProtocolError } from './protocol.mjs'
import { prepareRunWorkspace } from './workspace.mjs'

const tokenDenied = error => error instanceof ProtocolError && error.status === 401

async function pause(ms, signal) {
  try {
    await sleep(ms, undefined, { signal })
  } catch (error) {
    if (!signal.aborted) throw error
  }
}

function preview(output) {
  if (!output) return null
  // Send only a complete, already redacted output segment. The authoritative result is sent separately.
  const text = output.length <= 10000 ? output.trimEnd() + '\n' : null
  return text ? JSON.stringify({ text }) : null
}

async function report(client, id, result) {
  for (const delay of [0, 500, 1500, 3000]) {
    await sleep(delay)
    try {
      await client.post('/runs/' + id + '/complete', result)
      return
    } catch (error) {
      if (error instanceof ProtocolError && error.status < 500 && error.status !== 429) throw error
    }
  }
  throw new Error('Run result could not be delivered.')
}

export async function work(client, device, shutdown, {
  execute = executeRun, heartbeatMs = 10000, pollMs = 1500, warn = () => {}, workspaceRoot, onSteer,
} = {}) {
  const stop = new AbortController()
  const signal = AbortSignal.any([shutdown, stop.signal])
  let active
  let fatal
  let online = false

  async function deliverSteeringCommands(targetActive, commands) {
    if (!targetActive || !Array.isArray(commands) || commands.length === 0) return
    const handledIds = []
    for (const cmd of commands) {
      if (!cmd || !cmd.id || targetActive.seenSteeringIds.has(cmd.id)) continue
      if (cmd.kind === 'STOP') {
        targetActive.cancel.abort()
        if (typeof targetActive.steerHandler === 'function') {
          await targetActive.steerHandler(cmd).catch(() => {})
        }
        targetActive.seenSteeringIds.add(cmd.id)
        handledIds.push(cmd.id)
      } else if (typeof onSteer === 'function') {
        await onSteer(targetActive.id, cmd)
        targetActive.seenSteeringIds.add(cmd.id)
        handledIds.push(cmd.id)
      } else if (typeof targetActive.steerHandler === 'function') {
        await targetActive.steerHandler(cmd)
        targetActive.seenSteeringIds.add(cmd.id)
        handledIds.push(cmd.id)
      }
    }
    if (handledIds.length > 0) {
      await client.post('/runs/' + targetActive.id + '/steer-ack', { commandIds: handledIds }).catch(() => {})
    }
  }

  async function heartbeat() {
    while (!signal.aborted) {
      try {
        const reply = await client.post('/heartbeat', { ...device, activeRunIds: active ? [active.id] : [] })
        online = true
        if (active && reply.cancelRunIds?.includes(active.id)) active.cancel.abort()
        if (active && Array.isArray(reply.steeringCommands) && reply.steeringCommands.length > 0) {
          const matching = reply.steeringCommands.filter(cmd => !cmd.runId || cmd.runId === active.id)
          await deliverSteeringCommands(active, matching)
        }
      } catch (error) {
        online = false
        if (tokenDenied(error)) {
          fatal = error
          active?.cancel.abort()
          stop.abort()
          break
        }
        warn('Heartbeat did not reach Shiftwork. Retrying.')
      }
      await pause(heartbeatMs, signal)
    }
  }

  const beating = heartbeat()
  try {
    while (!signal.aborted) {
      if (online) {
        try {
          const claimBody = {
            maxRuns: 1,
            ...(Array.isArray(device.detectedProviders) && device.detectedProviders.length
              ? { detectedProviders: device.detectedProviders } : {}),
          }
          const [run] = await client.post('/runs/claim', claimBody)
          if (run) {
            const cancel = new AbortController()
            active = { id: run.runId, cancel, seenSteeringIds: new Set(), steerHandler: null }
            let workspace
            try {
              workspace = await prepareRunWorkspace(run, { client, workspaceRoot })
              const timeout = Number.isInteger(run.timeoutSec) && run.timeoutSec > 0 ? Math.min(3600, run.timeoutSec) : 300
              const runSignal = AbortSignal.any([signal, cancel.signal, AbortSignal.timeout(timeout * 1000)])
              let eventQueue = Promise.resolve()
              let lastSequence = 0
              const registerSteer = fn => {
                if (active && active.id === run.runId) {
                  active.steerHandler = typeof fn === 'function' ? fn : null
                }
              }
              const onEvent = event => {
                if (Number.isInteger(event?.sequence) && event.sequence > lastSequence) {
                  lastSequence = event.sequence
                }
                eventQueue = eventQueue.then(async () => {
                  if (signal.aborted) return
                  try {
                    const ack = await client.post('/runs/' + run.runId + '/events', { events: [event] })
                    if (ack.cancelRequested) cancel.abort()
                    if (Array.isArray(ack.steeringCommands) && ack.steeringCommands.length > 0) {
                      await deliverSteeringCommands(active, ack.steeringCommands)
                    }
                  } catch (error) {
                    if (tokenDenied(error)) {
                      fatal = error
                      stop.abort()
                    } else {
                      warn('Live event did not reach Shiftwork.')
                    }
                  }
                })
                return eventQueue
              }
              let result = await execute(run, runSignal, { cwd: workspace.workDir, client, onEvent, registerSteer })
              await eventQueue
              const inlineCap = Number.isInteger(run.acp?.maxSpillInlineBytes) && run.acp.maxSpillInlineBytes > 0
                ? run.acp.maxSpillInlineBytes : 4096
              if (!result.streamed && result.outputText && Buffer.byteLength(result.outputText, 'utf8') > inlineCap && !signal.aborted) {
                try {
                  const byteLen = Buffer.byteLength(result.outputText, 'utf8')
                  const spill = byteLen > 4 * 1024 * 1024 && typeof client.postText === 'function'
                    ? await client.postText('/runs/' + run.runId + '/spills/stream', result.outputText, {
                      headers: { 'X-Shiftwork-Spill-StreamKind': 'combined', 'X-Shiftwork-Spill-ToolName': 'run_output' },
                    })
                    : await client.post('/runs/' + run.runId + '/spills', {
                      streamKind: 'combined',
                      content: result.outputText,
                      toolName: 'run_output',
                    }, { timeoutMs: 30000 })
                  lastSequence += 1
                  await client.post('/runs/' + run.runId + '/events', {
                    events: [{
                      sequence: lastSequence,
                      eventType: 'tool_result',
                      occurredAt: new Date().toISOString(),
                      payloadJson: JSON.stringify({
                        toolName: 'Run output',
                        summary: 'Combined output offloaded to Spill-Store',
                        stepStatus: 'COMPLETED',
                        spillId: spill.spillId,
                        spillByteSize: spill.byteSize,
                        spillLineCount: spill.lineCount,
                        streamKind: spill.streamKind,
                        preview: spill.previewText,
                      }),
                    }],
                  })
                } catch {}
              } else if (!result.streamed) {
                const payloadJson = preview(result.outputText)
                if (payloadJson && !signal.aborted) {
                  try {
                    lastSequence += 1
                    const ack = await client.post('/runs/' + run.runId + '/events', { events: [{
                      sequence: lastSequence, eventType: 'token', occurredAt: new Date().toISOString(), payloadJson,
                    }] })
                    if (ack.cancelRequested) cancel.abort()
                  } catch (error) {
                    if (tokenDenied(error)) throw error
                    warn('Live preview did not reach Shiftwork.')
                  }
                }
              }
              if (cancel.signal.aborted || signal.aborted) result = { terminalStatus: 'CANCELLED', failureKind: 'CANCELLED' }
              const workspaceOutcome = await workspace.inspectOutcome().catch(() => undefined)
              if (workspaceOutcome && !result.workspace) {
                result = { ...result, workspace: workspaceOutcome }
              }
              if (!cancel.signal.aborted && !signal.aborted
                && workspaceOutcome?.headCommitSha
                && workspaceOutcome.headCommitSha !== workspaceOutcome.baseCommitSha
                && typeof client.postBuffer === 'function'
                && typeof workspace.createRunBundle === 'function') {
                try {
                  const bundle = await workspace.createRunBundle()
                  if (bundle && bundle.length > 0) {
                    await client.postBuffer('/runs/' + run.runId + '/workspace/bundle', bundle)
                  }
                } catch {
                  warn('Could not push runner workspace bundle to Shiftwork.')
                }
              }
              await report(client, run.runId, result)
            } finally {
              if (workspace) {
                await workspace.cleanup({ removeWorktree: true, preserveBranch: true }).catch(() => {})
              }
              active = undefined
            }
          }
        } catch (error) {
          if (tokenDenied(error)) {
            fatal = error
            stop.abort()
            break
          }
          warn('Runner request did not finish. Polling again.')
        }
      }
      await pause(pollMs, signal)
    }
  } finally {
    stop.abort()
    await beating
  }
  if (fatal) throw new Error('Runner credentials expired or were revoked. Pair this device again.')
}
