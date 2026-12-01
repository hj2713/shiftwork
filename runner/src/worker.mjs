import { setTimeout as sleep } from 'node:timers/promises'
import { executeRun } from './providers.mjs'
import { ProtocolError } from './protocol.mjs'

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
  execute = executeRun, heartbeatMs = 10000, pollMs = 1500, warn = () => {},
} = {}) {
  const stop = new AbortController()
  const signal = AbortSignal.any([shutdown, stop.signal])
  let active
  let fatal
  let online = false

  async function heartbeat() {
    while (!signal.aborted) {
      try {
        const reply = await client.post('/heartbeat', { ...device, activeRunIds: active ? [active.id] : [] })
        online = true
        if (active && reply.cancelRunIds?.includes(active.id)) active.cancel.abort()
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
          const [run] = await client.post('/runs/claim', { maxRuns: 1 })
          if (run) {
            const cancel = new AbortController()
            active = { id: run.runId, cancel }
            try {
              const timeout = Number.isInteger(run.timeoutSec) && run.timeoutSec > 0 ? Math.min(3600, run.timeoutSec) : 300
              const runSignal = AbortSignal.any([signal, cancel.signal, AbortSignal.timeout(timeout * 1000)])
              let result = await execute(run, runSignal)
              const payloadJson = preview(result.outputText)
              if (payloadJson && !signal.aborted) {
                try {
                  const ack = await client.post('/runs/' + run.runId + '/events', { events: [{
                    sequence: 1, eventType: 'token', occurredAt: new Date().toISOString(), payloadJson,
                  }] })
                  if (ack.cancelRequested) cancel.abort()
                } catch (error) {
                  if (tokenDenied(error)) throw error
                  warn('Live preview did not reach Shiftwork.')
                }
              }
              if (cancel.signal.aborted || signal.aborted) result = { terminalStatus: 'CANCELLED', failureKind: 'CANCELLED' }
              await report(client, run.runId, result)
            } finally {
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
