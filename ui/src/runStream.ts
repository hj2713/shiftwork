import { readEventStream } from './eventStream'
import type { RunStreamEvent } from './types'

const eventTypes = new Set(['run.started', 'run.delta', 'run.tool_call', 'run.status', 'run.completed', 'run.heartbeat'])
const terminal = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT'])
const delays = [500, 1500, 3000]

export function streamRunEvents(
  accessToken: string,
  companyId: string,
  runId: string,
  handlers: {
    onOpen?: () => void
    onRetry?: () => void
    onEvent: (event: RunStreamEvent) => void
    onError?: (error: Error) => void
    onClose?: () => void
  },
  options?: { signal?: AbortSignal; maxReconnects?: number },
): () => void {
  const controller = new AbortController()
  const path = `/api/companies/${encodeURIComponent(companyId)}/runs/${encodeURIComponent(runId)}/stream`
  let lastEventId = ''
  let attempts = 0
  let retry: ReturnType<typeof setTimeout> | undefined

  function stop() {
    clearTimeout(retry)
    controller.abort()
    options?.signal?.removeEventListener('abort', stop)
  }

  function close(error?: Error) {
    if (controller.signal.aborted) return
    stop()
    if (error) handlers.onError?.(error)
    handlers.onClose?.()
  }

  async function connect() {
    try {
      const headers: Record<string, string> = { Authorization: `Bearer ${accessToken}`, Accept: 'text/event-stream' }
      if (lastEventId) headers['Last-Event-ID'] = lastEventId
      const response = await fetch(path, { headers, cache: 'no-store', signal: controller.signal })
      if ([401, 403, 404].includes(response.status)) {
        await response.body?.cancel()
        close(new Error(`Run stream unavailable (HTTP ${response.status}).`))
        return
      }
      if (!response.ok || !response.body || !response.headers.get('content-type')?.includes('text/event-stream')) {
        await response.body?.cancel()
        throw new Error(`Could not connect to the run stream (HTTP ${response.status}).`)
      }

      if (controller.signal.aborted) {
        await response.body.cancel()
        return
      }
      handlers.onOpen?.()
      await readEventStream(response.body, controller.signal, ({ name, data, id }) => {
        if (!data || !eventTypes.has(name)) return
        let event: RunStreamEvent
        try { event = { ...JSON.parse(data), type: name } as RunStreamEvent }
        catch { return }
        // Spring rotates healthy streams. A heartbeat or new replay cursor confirms recovery.
        // The initial run.started frame arrives even on connections that immediately fail.
        if (event.type === 'run.heartbeat' || (id && id !== lastEventId)) attempts = 0
        if (id !== undefined) lastEventId = id
        handlers.onEvent(event)
        if (event.type === 'run.completed' || (event.type === 'run.status' && terminal.has(event.status))) close()
      })
      throw new Error('Connection to the run stream closed.')
    } catch (error) {
      if (controller.signal.aborted) return
      if (attempts >= (options?.maxReconnects ?? delays.length)) {
        close(error instanceof Error ? error : new Error('The run stream was interrupted.'))
        return
      }
      handlers.onRetry?.()
      retry = setTimeout(() => void connect(), delays[Math.min(attempts, delays.length - 1)])
      attempts += 1
    }
  }

  if (options?.signal?.aborted) stop()
  else {
    options?.signal?.addEventListener('abort', stop, { once: true })
    void connect()
  }
  return stop
}
