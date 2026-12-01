import { useEffect, useState } from 'react'
import { ApiError } from './api'

export function errorMessage(error: unknown) {
  return error instanceof ApiError ? error.details ?? error.message
    : 'Shiftwork could not complete the request. Try again.'
}

type ResourceState<T> =
  | { status: 'loading' }
  | { status: 'ready'; data: T }
  | { status: 'error'; error: unknown }

export function useResource<T>(load: (signal: AbortSignal) => Promise<T>) {
  const [attempt, setAttempt] = useState(0)
  const [request, setRequest] = useState<{
    load: typeof load; attempt: number; result: ResourceState<T>
  }>()
  const state: ResourceState<T> = request?.load === load && request.attempt === attempt
    ? request.result : { status: 'loading' }

  useEffect(() => {
    const controller = new AbortController()
    load(controller.signal).then(
      (data) => {
        if (!controller.signal.aborted) setRequest({ load, attempt, result: { status: 'ready', data } })
      },
      (error: unknown) => {
        if (!controller.signal.aborted) setRequest({ load, attempt, result: { status: 'error', error } })
      },
    )
    return () => controller.abort()
  }, [load, attempt])

  return {
    state,
    reload: () => setAttempt((value) => value + 1),
    setData: (data: T) => setRequest({ load, attempt, result: { status: 'ready', data } }),
  }
}

export async function copyText(text: string, fallback: HTMLTextAreaElement | null) {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    fallback?.focus()
    fallback?.select()
    return false
  }
}
