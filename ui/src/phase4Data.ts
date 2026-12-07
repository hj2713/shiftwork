import { useEffect, useState } from 'react'
import { ApiError } from './api'

export const PHASE4_LIVE_INTERVAL_MS = 5000

export function usePhase4Snapshot<T>(load: (signal: AbortSignal) => Promise<T>, pollIntervalMs?: number, revision?: unknown) {
  const [snapshot, setSnapshot] = useState<{ load: typeof load; data: T }>()

  useEffect(() => {
    const controller = new AbortController()
    let timer: number | undefined
    async function refresh() {
      try {
        const data = await load(controller.signal)
        if (!controller.signal.aborted) setSnapshot({ load, data })
      } catch (error) {
        if (!controller.signal.aborted && error instanceof ApiError && [401, 403, 404].includes(error.status)) {
          setSnapshot(undefined)
        }
      } finally {
        if (pollIntervalMs && !controller.signal.aborted) timer = window.setTimeout(refresh, pollIntervalMs)
      }
    }
    void refresh()
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [load, pollIntervalMs, revision])

  return snapshot?.load === load ? snapshot.data : undefined
}
