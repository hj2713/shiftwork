import { useCallback, useEffect, useRef, useState } from 'react'
import {
  fetchChatMessages, fetchTaskActivity, fetchTaskBlackboard,
  fetchTaskClarifications, streamTaskBlackboard,
} from './api'
import { buildFallbackActivity, isEndpointUnavailable } from './TaskHelpers'
import type {
  ChatContentPart, ChatMessage, ChatStreamEvent, RunStatus, TaskActivityItem,
  TaskBlackboardFilter, TaskBlackboardItem, TaskClarification, TaskDetail, TaskWakeupStatus,
} from './types'

export type LiveTaskRun = {
  runId: string
  agentId: string
  agentName: string
  status: RunStatus
  chunks: Record<number, string>
  parts: Record<string, { order: number; state: 'STREAMING' | 'COMPLETE' | 'FAILED'; part: ChatContentPart }>
}

function mergeHeadItems(prev: TaskBlackboardItem[], incomingHead: TaskBlackboardItem[]): TaskBlackboardItem[] {
  const byId = new Map<string, TaskBlackboardItem>()
  for (const item of incomingHead) byId.set(item.id, item)
  for (const old of prev) {
    if (!byId.has(old.id)) byId.set(old.id, old)
  }
  return Array.from(byId.values())
}

export function useTaskBlackboardStream({
  token,
  companyId,
  task,
  filter,
  refreshTrigger,
  onWakeupStatus,
  onClarificationChanged,
  onTaskChanged,
}: {
  token: string
  companyId: string
  task: TaskDetail
  filter: TaskBlackboardFilter
  refreshTrigger: number
  onWakeupStatus: (status: TaskWakeupStatus | null) => void
  onClarificationChanged: (clarification: TaskClarification) => void
  onTaskChanged: () => void
}) {
  const [items, setItems] = useState<TaskBlackboardItem[]>([])
  const [threadId, setThreadId] = useState<string | null>(task.threadId ?? null)
  const [hasMore, setHasMore] = useState(false)
  const [nextBeforeCursor, setNextBeforeCursor] = useState<string | null>(null)
  const [nextBeforeSeq, setNextBeforeSeq] = useState<number | null>(null)
  const [loading, setLoading] = useState(true)
  const [initialLoaded, setInitialLoaded] = useState(false)
  const [loadingMore, setLoadingMore] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [sseMessages, setSseMessages] = useState<ChatMessage[]>([])
  const [sseActivity, setSseActivity] = useState<TaskActivityItem[]>([])
  const [liveRuns, setLiveRuns] = useState<LiveTaskRun[]>([])
  const [liveState, setLiveState] = useState<'idle' | 'live' | 'reconnecting' | 'offline'>('idle')
  const [streamAttempt, setStreamAttempt] = useState(0)

  const loadedOnceRef = useRef(false)
  const threadIdRef = useRef<string | null>(task.threadId ?? null)
  threadIdRef.current = threadId ?? task.threadId ?? null
  const lastFilterKeyRef = useRef(`${task.id}:${filter}`)
  const hasPaginatedOlderRef = useRef(false)
  const completedRuns = useRef(new Set<string>())
  const maxSeqRef = useRef(0)

  const onTaskChangedRef = useRef(onTaskChanged)
  onTaskChangedRef.current = onTaskChanged
  const onClarificationChangedRef = useRef(onClarificationChanged)
  onClarificationChangedRef.current = onClarificationChanged
  const onWakeupStatusRef = useRef(onWakeupStatus)
  onWakeupStatusRef.current = onWakeupStatus

  useEffect(() => {
    const seq = items.reduce((max, item) => (item.kind === 'MESSAGE' && item.message.seq > max ? item.message.seq : max), 0)
    if (seq > maxSeqRef.current) maxSeqRef.current = seq
  }, [items])

  useEffect(() => {
    if (task.threadId && !threadId) setThreadId(task.threadId)
  }, [task.threadId, threadId])

  const loadInitial = useCallback(async (signal?: AbortSignal) => {
    const filterKey = `${task.id}:${filter}`
    const filterChanged = lastFilterKeyRef.current !== filterKey
    if (filterChanged) {
      lastFilterKeyRef.current = filterKey
      hasPaginatedOlderRef.current = false
    }
    if (!loadedOnceRef.current) setLoading(true)
    setError(null)
    try {
      const page = await fetchTaskBlackboard(token, companyId, task.id, { filter, limit: 50 }, signal)
      if (signal?.aborted) return
      if (page && Array.isArray(page.items)) {
        const pageMaxSeq = page.items.reduce(
          (max, item) => (item.kind === 'MESSAGE' && item.message.seq > max ? item.message.seq : max),
          0,
        )
        if (pageMaxSeq > maxSeqRef.current) maxSeqRef.current = pageMaxSeq

        setItems((prev) => (filterChanged || !hasPaginatedOlderRef.current ? page.items : mergeHeadItems(prev, page.items)))
        if (page.threadId) setThreadId(page.threadId)
        onWakeupStatusRef.current(page.wakeupStatus ?? null)
        if (filterChanged || !hasPaginatedOlderRef.current) {
          setHasMore(Boolean(page.hasMore))
          setNextBeforeCursor(page.nextBeforeCursor ?? null)
          setNextBeforeSeq(page.nextBeforeSeq ?? null)
        }
        loadedOnceRef.current = true
        setInitialLoaded(true)
        setLoading(false)
        return
      }
      throw new Error('Unexpected timeline payload')
    } catch (err) {
      if (signal?.aborted) return
      if (!isEndpointUnavailable(err)) {
        setError(err)
        loadedOnceRef.current = true
        setInitialLoaded(true)
        setLoading(false)
        return
      }
      // Fallback for pre-Phase 2 backends: merge task_activity, optional TASK_THREAD messages, and optional clarifications
      try {
        const merged: TaskBlackboardItem[] = []
        let activityMore = false
        let activityNext: number | null = null

        if (filter === 'ALL' || filter === 'HISTORY') {
          try {
            const actPage = await fetchTaskActivity(token, companyId, task.id, {
              category: 'ALL',
              limit: 30,
            }, signal)
            const actItems: TaskActivityItem[] = Array.isArray(actPage?.items)
              ? actPage.items
              : buildFallbackActivity(task)
            for (const act of actItems) {
              merged.push({ id: `act-${act.id}`, kind: 'ACTIVITY', createdAt: act.createdAt, activity: act })
            }
            activityMore = Boolean(actPage?.hasMore)
            activityNext = actPage?.nextBeforeSeq ?? null
          } catch (actErr) {
            if (isEndpointUnavailable(actErr)) {
              for (const act of buildFallbackActivity(task)) {
                merged.push({ id: `act-${act.id}`, kind: 'ACTIVITY', createdAt: act.createdAt, activity: act })
              }
            } else {
              throw actErr
            }
          }
        }

        const activeThread = threadIdRef.current ?? task.threadId
        if (activeThread && (filter === 'ALL' || filter === 'DISCUSSION')) {
          try {
            const msgs = await fetchChatMessages(token, companyId, activeThread, undefined, signal)
            if (Array.isArray(msgs)) {
              for (const msg of msgs) {
                merged.push({ id: `msg-${msg.id}`, kind: 'MESSAGE', createdAt: msg.createdAt, message: msg })
              }
            }
          } catch (msgErr) {
            if (!isEndpointUnavailable(msgErr)) throw msgErr
          }
        }

        if (filter === 'ALL' || filter === 'DISCUSSION' || filter === 'CLARIFICATIONS') {
          try {
            const clarList = await fetchTaskClarifications(token, companyId, task.id, signal)
            if (Array.isArray(clarList)) {
              for (const clar of clarList) {
                merged.push({ id: `clar-${clar.id}`, kind: 'CLARIFICATION', createdAt: clar.createdAt, clarification: clar })
              }
            }
          } catch (clarErr) {
            if (!isEndpointUnavailable(clarErr)) throw clarErr
          }
        }

        if (!signal?.aborted) {
          setItems((prev) => (filterChanged || !hasPaginatedOlderRef.current ? merged : mergeHeadItems(prev, merged)))
          if (filterChanged || !hasPaginatedOlderRef.current) {
            setHasMore(activityMore)
            setNextBeforeSeq(activityNext)
          }
          loadedOnceRef.current = true
          setInitialLoaded(true)
        }
      } catch (fallbackErr) {
        if (!signal?.aborted) setError(fallbackErr)
      } finally {
        if (!signal?.aborted) {
          loadedOnceRef.current = true
          setInitialLoaded(true)
          setLoading(false)
        }
      }
    }
  }, [companyId, filter, task.id, task.threadId, task.createdAt, task.createdByAgentId, task.createdByLabel, task.createdByRunId, task.createdByType, task.createdByUserId, task.issueKey, token])

  useEffect(() => {
    const controller = new AbortController()
    void loadInitial(controller.signal)
    return () => controller.abort()
  }, [loadInitial, refreshTrigger])

  useEffect(() => {
    if (!initialLoaded) return
    const controller = new AbortController()
    let lastEventId: string | undefined
    let failures = 0
    let retryTimer: ReturnType<typeof setTimeout> | undefined
    let openedBefore = false

    function onEvent(event: ChatStreamEvent) {
      failures = 0
      if (event.type === 'chat.heartbeat') return
      if (event.type === 'task.activity' || event.type === 'task.clarification') {
        if (event.type === 'task.clarification') {
          const clarification = event.payload.clarification as TaskClarification | undefined
          if (clarification?.taskId === task.id && clarification.id && clarification.questionPayload) {
            onClarificationChangedRef.current(clarification)
          }
        } else {
          const activity = event.payload.activity as TaskActivityItem | undefined
          if (activity?.id && activity.createdAt && Array.isArray(activity.changes)) {
            setSseActivity((previous) => previous.some((entry) => entry.id === activity.id) ? previous : [...previous, activity])
          }
        }
        onTaskChangedRef.current()
        return
      }
      if (event.type === 'chat.message') {
        setThreadId(event.message.threadId)
        maxSeqRef.current = Math.max(maxSeqRef.current, event.message.seq)
        if (event.id) lastEventId = event.id
        setSseMessages((prev) => prev.some((m) => m.id === event.message.id) ? prev : [...prev, event.message])
        return
      }
      if (event.type === 'chat.run.completed') {
        completedRuns.current.add(event.runId)
        if (event.message) {
          setSseMessages((prev) => prev.some((m) => m.id === event.message!.id) ? prev : [...prev, event.message!])
        }
        setLiveRuns((runs) => runs.filter((r) => r.runId !== event.runId))
        onTaskChangedRef.current()
        return
      }
      const { runId, agentId, agentName } = event
      if (completedRuns.current.has(runId)) return
      setLiveRuns((runs) => {
        const existing = runs.find((r) => r.runId === runId)
        const next: LiveTaskRun = existing
          ? { ...existing, chunks: { ...existing.chunks }, parts: { ...existing.parts } }
          : { runId, agentId, agentName, status: 'QUEUED', chunks: {}, parts: {} }
        if (event.type === 'chat.run.started' || event.type === 'chat.run.status') {
          next.status = event.status
        } else if (event.type === 'chat.run.token') {
          next.status = 'RUNNING'
          next.chunks[event.sequence] = event.text
        } else if (event.type === 'chat.run.part') {
          next.status = 'RUNNING'
          next.parts[event.partId] = { order: event.order, state: event.state, part: event.part }
        }
        return existing ? runs.map((r) => r.runId === runId ? next : r) : [...runs, next]
      })
    }

    async function connect() {
      try {
        await streamTaskBlackboard(token, companyId, task.id, maxSeqRef.current, {
          lastEventId,
          onOpen: () => {
            failures = 0
            setLiveState('live')
            if (openedBefore) onTaskChangedRef.current()
            openedBefore = true
          },
          onEvent,
        }, controller.signal)
        if (controller.signal.aborted) return
      } catch (err) {
        if (controller.signal.aborted) return
        if (isEndpointUnavailable(err)) {
          setLiveState('idle')
          return
        }
      }
      if (failures >= 4) {
        setLiveState('offline')
        return
      }
      setLiveState('reconnecting')
      failures += 1
      retryTimer = setTimeout(() => void connect(), Math.min(500 * 2 ** failures, 8000))
    }

    void connect()
    return () => {
      controller.abort()
      if (retryTimer) clearTimeout(retryTimer)
    }
  }, [companyId, initialLoaded, streamAttempt, task.id, token])

  async function loadOlder() {
    if (!hasMore || (nextBeforeCursor == null && nextBeforeSeq == null) || loadingMore) return
    setLoadingMore(true)
    try {
      try {
        const page = await fetchTaskBlackboard(token, companyId, task.id, {
          filter,
          ...(nextBeforeCursor != null ? { beforeCursor: nextBeforeCursor } : { beforeSeq: nextBeforeSeq ?? undefined }),
          limit: 50,
        })
        hasPaginatedOlderRef.current = true
        setItems((prev) => {
          const seen = new Set(prev.map((i) => i.id))
          return [...prev, ...page.items.filter((i) => !seen.has(i.id))]
        })
        setHasMore(Boolean(page.hasMore))
        setNextBeforeCursor(page.nextBeforeCursor ?? null)
        setNextBeforeSeq(page.nextBeforeSeq ?? null)
      } catch (err) {
        if (!isEndpointUnavailable(err) || nextBeforeSeq == null) throw err
        const page = await fetchTaskActivity(token, companyId, task.id, {
          category: 'ALL',
          beforeSeq: nextBeforeSeq,
          limit: 30,
        })
        hasPaginatedOlderRef.current = true
        setItems((prev) => {
          const seen = new Set(prev.map((i) => i.id))
          const older: TaskBlackboardItem[] = page.items.map((activity) => ({
            id: `act-${activity.id}`,
            kind: 'ACTIVITY',
            createdAt: activity.createdAt,
            activity,
          }))
          return [...prev, ...older.filter((i) => !seen.has(i.id))]
        })
        setHasMore(Boolean(page.hasMore))
        setNextBeforeCursor(null)
        setNextBeforeSeq(page.nextBeforeSeq ?? null)
      }
    } catch (err) {
      setError(err)
    } finally {
      setLoadingMore(false)
    }
  }

  return {
    items,
    setItems,
    threadId,
    setThreadId,
    hasMore,
    loading,
    loadingMore,
    error,
    sseMessages,
    setSseMessages,
    sseActivity,
    liveRuns,
    liveState,
    reconnect: () => {
      setLiveState('reconnecting')
      setStreamAttempt((n) => n + 1)
    },
    reload: () => void loadInitial(),
    loadOlder,
  }
}
