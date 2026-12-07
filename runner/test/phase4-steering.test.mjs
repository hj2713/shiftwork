import assert from 'node:assert/strict'
import test from 'node:test'
import { work } from '../src/worker.mjs'

test('worker delivers steeringCommands returned from /events ack to onSteer and acknowledges /steer-ack', async () => {
  const controller = new AbortController()
  const steered = []
  const acked = []
  let claimed = false

  const client = {
    async post(path, body) {
      if (path === '/heartbeat') return { cancelRunIds: [] }
      if (path === '/runs/claim') {
        if (claimed) return []
        claimed = true
        return [{
          runId: 'run-steer-1',
          companyId: 'comp-1',
          agentId: 'agent-1',
          title: 'Steer Test',
          promptBody: 'Do work',
          timeoutSec: 30,
        }]
      }
      if (path === '/runs/run-steer-1/events') {
        return {
          cancelRequested: false,
          steeringCommands: [{
            id: 'cmd-1',
            kind: 'STEER',
            message: 'Pivot to step 2',
          }],
        }
      }
      if (path === '/runs/run-steer-1/steer-ack') {
        acked.push(...body.commandIds)
        return {}
      }
      if (path === '/runs/run-steer-1/complete') {
        controller.abort()
        return {}
      }
      return {}
    },
  }

  await work(client, { runnerId: 'r-1' }, controller.signal, {
    heartbeatMs: 50,
    pollMs: 20,
    onSteer: async (runId, cmd) => {
      steered.push({ runId, cmd })
    },
    execute: async (_run, _signal, { onEvent }) => {
      await onEvent({
        sequence: 1,
        eventType: 'status',
        occurredAt: new Date().toISOString(),
        payloadJson: JSON.stringify({ status: 'working' }),
      })
      return {
        terminalStatus: 'SUCCEEDED',
        summary: 'done',
        outputText: 'ok',
        streamed: true,
      }
    },
  })

  assert.equal(steered.length, 1)
  assert.equal(steered[0].runId, 'run-steer-1')
  assert.equal(steered[0].cmd.message, 'Pivot to step 2')
  assert.deepEqual(acked, ['cmd-1'])
})

test('worker delivers heartbeat steeringCommands via registerSteer and aborts on STOP', async () => {
  const controller = new AbortController()
  const delivered = []
  const acked = []
  let claimed = false
  let heartbeatCount = 0

  const client = {
    async post(path, body) {
      if (path === '/heartbeat') {
        heartbeatCount += 1
        if (heartbeatCount === 2) {
          return {
            cancelRunIds: [],
            steeringCommands: [
              { id: 'cmd-steer-hb', runId: 'run-steer-2', kind: 'STEER', message: 'Focus on tests' },
              { id: 'cmd-stop-hb', runId: 'run-steer-2', kind: 'STOP', message: 'Stop gracefully' },
            ],
          }
        }
        return { cancelRunIds: [], steeringCommands: [] }
      }
      if (path === '/runs/claim') {
        if (claimed) return []
        claimed = true
        return [{
          runId: 'run-steer-2',
          companyId: 'comp-1',
          agentId: 'agent-1',
          title: 'Heartbeat Steer Test',
          promptBody: 'Do work',
          timeoutSec: 30,
        }]
      }
      if (path === '/runs/run-steer-2/steer-ack') {
        acked.push(...body.commandIds)
        return {}
      }
      if (path === '/runs/run-steer-2/complete') {
        controller.abort()
        return {}
      }
      return {}
    },
  }

  await work(client, { runnerId: 'r-1' }, controller.signal, {
    heartbeatMs: 25,
    pollMs: 15,
    execute: async (_run, runSignal, { registerSteer }) => {
      registerSteer(async cmd => {
        delivered.push(cmd)
      })
      await new Promise(resolve => {
        if (runSignal.aborted) return resolve()
        runSignal.addEventListener('abort', resolve, { once: true })
      })
      return {
        terminalStatus: 'CANCELLED',
        failureKind: 'CANCELLED',
        outputText: 'stopped',
        streamed: true,
      }
    },
  })

  assert.equal(delivered.length, 2)
  assert.equal(delivered[0].kind, 'STEER')
  assert.equal(delivered[1].kind, 'STOP')
  assert.deepEqual(acked, ['cmd-steer-hb', 'cmd-stop-hb'])
})
