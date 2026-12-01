import { expect, it, vi } from 'vitest'
import { streamRunEvents } from './api'

const encoder = new TextEncoder()
function response(...chunks: string[]) {
  return new Response(new ReadableStream({
    start(controller) { chunks.forEach((chunk) => controller.enqueue(encoder.encode(chunk))); controller.close() },
  }), { headers: { 'Content-Type': 'text/event-stream' } })
}

it('decodes split CRLF frames and resumes after the last event ID', async () => {
  vi.useFakeTimers()
  const request = vi.mocked(fetch)
    .mockResolvedValueOnce(response('id: 9\r\nevent: run.delta\r\ndata: {"text": "fir', 'st"}\r', '\n\r\n'))
    .mockResolvedValueOnce(response('event: run.completed\ndata: {"status":"SUCCEEDED"}\n\n'))
  const onEvent = vi.fn()
  const onClose = vi.fn()
  streamRunEvents('token', 'company', 'run', { onEvent, onClose })
  await vi.advanceTimersByTimeAsync(500)
  expect(onEvent.mock.calls.map(([event]) => event)).toEqual([
    { text: 'first', type: 'run.delta' }, { status: 'SUCCEEDED', type: 'run.completed' },
  ])
  expect(request.mock.calls[1][1]?.headers).toMatchObject({ Authorization: 'Bearer token', 'Last-Event-ID': '9' })
  await vi.runAllTimersAsync()
  expect(request).toHaveBeenCalledTimes(2)
  expect(onClose).toHaveBeenCalledOnce()
})

it('cancels a pending read on unsubscribe', async () => {
  let cancelled!: () => void
  const finished = new Promise<void>((resolve) => { cancelled = resolve })
  vi.mocked(fetch).mockResolvedValue(new Response(new ReadableStream({ cancel: cancelled }), { headers: { 'Content-Type': 'text/event-stream' } }))
  const unsubscribe = streamRunEvents('token', 'company', 'run', { onEvent: vi.fn() })
  await Promise.resolve()
  unsubscribe()
  await finished
  expect(vi.mocked(fetch).mock.calls[0][1]?.signal?.aborted).toBe(true)
})

it('bounds retries and stops on denied access', async () => {
  vi.useFakeTimers()
  const request = vi.mocked(fetch).mockRejectedValue(new Error('Temporary failure'))
  const onError = vi.fn()
  streamRunEvents('token', 'company', 'run', { onEvent: vi.fn(), onError }, { maxReconnects: 2 })
  await vi.runAllTimersAsync()
  expect(request).toHaveBeenCalledTimes(3)
  expect(onError).toHaveBeenCalledOnce()
  request.mockClear().mockResolvedValue(new Response(null, { status: 403 }))
  streamRunEvents('token', 'company', 'run', { onEvent: vi.fn(), onError })
  await vi.runAllTimersAsync()
  expect(request).toHaveBeenCalledOnce()
})

it('keeps reconnecting timed-out healthy streams and bounds connections that only send a start frame', async () => {
  vi.useFakeTimers()
  const start = 'event: run.started\ndata: {"status":"RUNNING"}\n\n'
  const heartbeat = 'event: run.heartbeat\ndata: {"timestamp":"2026-11-29T18:00:00Z"}\n\n'
  const request = vi.mocked(fetch)
    .mockResolvedValueOnce(response(start, 'id: 42\nevent: run.delta\ndata: {"text":"progress"}\n\n', heartbeat))
    .mockResolvedValueOnce(response(start, heartbeat))
    .mockResolvedValueOnce(response(start, heartbeat))
    .mockResolvedValueOnce(response(start, heartbeat))
    .mockImplementation(async () => response(start))
  const onError = vi.fn()
  streamRunEvents('token', 'company', 'run', { onEvent: vi.fn(), onError }, { maxReconnects: 1 })
  await vi.runAllTimersAsync()
  expect(request).toHaveBeenCalledTimes(5)
  for (const [, options] of request.mock.calls.slice(1)) {
    expect(options?.headers).toMatchObject({ 'Last-Event-ID': '42' })
  }
  expect(onError).toHaveBeenCalledOnce()
})

it('drains the tail and completion after a terminal status frame', async () => {
  const request = vi.mocked(fetch).mockResolvedValue(response(
    'id: 12\nevent: run.status\ndata: {"status":"SUCCEEDED","runtimePhase":"COMPLETED"}\n\n',
    'id: 13\nevent: run.delta\ndata: {"sequence":13,"text":"final buffered tail"}\n\n',
    'event: run.completed\ndata: {"status":"SUCCEEDED","outputText":"full text","usage":{"outputTokens":9}}\n\n',
  ))
  const onEvent = vi.fn()
  const closed = new Promise<void>((resolve) => streamRunEvents('token', 'company', 'run', { onEvent, onClose: resolve }))
  await closed
  expect(onEvent.mock.calls.map(([event]) => event.type)).toEqual(['run.status', 'run.delta', 'run.completed'])
  expect(onEvent.mock.calls[2][0]).toMatchObject({ outputText: 'full text', usage: { outputTokens: 9 } })
  expect(request).toHaveBeenCalledTimes(1)
})
