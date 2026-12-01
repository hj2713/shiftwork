import { useEffect, useMemo, useRef, useState } from 'react'
import { ApiError, chatMessagePageSize, fetchChatMessages, fetchThreadTraces, streamChatThread } from './api'
import type { AgentTraceSpan, ChatContentPart, ChatMessage, ChatStreamEvent, ChatTriggeredRun, RunStatus, ToolCallTraceSummary } from './types'

export type LiveChatRun = {
  runId: string
  agentId: string
  agentName: string
  status: RunStatus
  cancelRequested: boolean
  chunks: Record<number, string>
  parts: Record<string, { order: number; state: 'STREAMING' | 'COMPLETE' | 'FAILED'; part: ChatContentPart }>
  timeline: ({ type: 'text'; sequences: number[] } | { type: 'part'; partId: string })[]
  tools: ToolCallTraceSummary[]
}

export type ChatRunFailure = { runId: string; agentName: string; status: RunStatus; failureMessage: string | null }

function mergeChatMessages(current: ChatMessage[], incoming: ChatMessage[]) {
  if (!incoming.length) return current
  const byId = new Map(current.map((message) => [message.id, message]))
  for (const message of incoming) {
    const linkedTaskId = message.linkedTaskId ?? byId.get(message.id)?.linkedTaskId ?? null
    byId.set(message.id, { ...message, linkedTaskId })
  }
  return [...byId.values()].sort((first, second) => first.seq - second.seq)
}

export function useChatThread(token: string, companyId: string, threadId: string) {
  const [messages, setMessages] = useState<ChatMessage[]>([])
  const [liveRuns, setLiveRuns] = useState<LiveChatRun[]>([])
  const [runFailure, setRunFailure] = useState<ChatRunFailure>()
  const [traces, setTraces] = useState<AgentTraceSpan[]>()
  const [historyReady, setHistoryReady] = useState(false)
  const [historyError, setHistoryError] = useState<unknown>()
  const [traceError, setTraceError] = useState<unknown>()
  const [liveState, setLiveState] = useState<'connecting' | 'live' | 'reconnecting' | 'offline'>('connecting')
  const [revision, setRevision] = useState(0)
  const [traceRevision, setTraceRevision] = useState(0)
  const completedRuns = useRef(new Set<string>())
  const storedRuns = useMemo(() => new Set([
    ...messages.map((message) => message.runId),
    ...(traces ?? []).filter((trace) => trace.finishedAt !== null).map((trace) => trace.runId),
  ]), [messages, traces])

  useEffect(() => {
    const controller = new AbortController()
    setTraceError(undefined)
    fetchThreadTraces(token, companyId, threadId, controller.signal).then((next) => {
      if (!controller.signal.aborted) setTraces(next)
    }, (error: unknown) => {
      if (!controller.signal.aborted) setTraceError(error)
    })
    return () => controller.abort()
  }, [token, companyId, threadId, traceRevision])

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    let messageSeq = 0
    let historyLoaded = false
    let lastEventId: string | undefined
    let failures = 0
    let retryTimer: ReturnType<typeof setTimeout>
    let historyRequest: Promise<void> | undefined
    let historyDirty = false
    let traceTimer: ReturnType<typeof setTimeout> | undefined

    setLiveState('connecting')
    setHistoryError(undefined)
    setLiveRuns([])
    setRunFailure(undefined)

    async function readHistory() {
      let page: ChatMessage[]
      do {
        page = await fetchChatMessages(token, companyId, threadId, messageSeq, signal)
        if (signal.aborted) return
        const nextSeq = page.at(-1)?.seq ?? messageSeq
        if (nextSeq <= messageSeq) break
        messageSeq = nextSeq
        const received = page
        setMessages((current) => mergeChatMessages(current, received))
      } while (page.length === chatMessagePageSize)
      historyLoaded = true
      setHistoryReady(true)
      setHistoryError(undefined)
    }

    function refreshHistory() {
      historyDirty = true
      historyRequest ??= (async () => {
        while (historyDirty && !signal.aborted) {
          historyDirty = false
          await readHistory()
        }
      })().finally(() => { historyRequest = undefined })
      return historyRequest
    }

    function reportHistoryError(error: unknown) {
      historyDirty = true
      if (!signal.aborted) setHistoryError(error)
    }

    function refreshTraces() {
      if (traceTimer !== undefined) return
      traceTimer = setTimeout(() => {
        traceTimer = undefined
        setTraceRevision((version) => version + 1)
      }, 150)
    }

    function acceptMessage(message: ChatMessage) {
      if (message.threadId !== threadId) return
      setMessages((current) => mergeChatMessages(current, [message]))
      if (message.seq === messageSeq + 1) messageSeq = message.seq
      else if (message.seq > messageSeq) void refreshHistory().catch(reportHistoryError)
    }

    function onEvent(event: ChatStreamEvent) {
      failures = 0
      switch (event.type) {
        case 'chat.heartbeat':
          if (historyDirty) void refreshHistory().catch(reportHistoryError)
          return
        case 'task.activity':
        case 'task.clarification':
          return
        case 'chat.message':
          if (event.message.threadId !== threadId) return
          if (event.id && Number(event.id) === event.message.seq && Number(event.id) > Number(lastEventId ?? 0)) lastEventId = event.id
          acceptMessage(event.message)
          return
        case 'chat.run.completed':
          completedRuns.current.add(event.runId)
          if (event.message) acceptMessage(event.message)
          if (['FAILED', 'TIMED_OUT', 'CANCELLED'].includes(event.status)) {
            setRunFailure({ runId: event.runId, agentName: event.agentName, status: event.status, failureMessage: event.failureMessage })
          } else setRunFailure(undefined)
          setLiveRuns((runs) => runs.filter((run) => run.runId !== event.runId))
          refreshTraces()
          return
      }

      const { runId, agentId, agentName } = event
      if (completedRuns.current.has(runId)) return
      if (event.type === 'chat.run.started') setRunFailure(undefined)
      setLiveRuns((runs) => {
        const current = runs.find((run) => run.runId === runId)
        const next: LiveChatRun = {
          runId, agentId, agentName, status: current?.status ?? 'QUEUED', cancelRequested: current?.cancelRequested ?? false,
          chunks: current?.chunks ?? {}, parts: current?.parts ?? {}, timeline: current?.timeline ?? [], tools: current?.tools ?? [],
        }
        if (event.type === 'chat.run.token') {
          if (!(event.sequence in next.chunks)) {
            const timeline = [...next.timeline]
            const previous = timeline.at(-1)
            if (previous?.type === 'text') timeline[timeline.length - 1] = { type: 'text', sequences: [...previous.sequences, event.sequence] }
            else timeline.push({ type: 'text', sequences: [event.sequence] })
            next.timeline = timeline
          }
          next.chunks = { ...next.chunks, [event.sequence]: event.text }
          next.status = 'RUNNING'
        } else if (event.type === 'chat.run.part') {
          if (!(event.partId in next.parts)) next.timeline = [...next.timeline, { type: 'part', partId: event.partId }]
          next.parts = { ...next.parts, [event.partId]: { order: event.order, state: event.state, part: event.part } }
          next.status = 'RUNNING'
        } else if (event.type === 'chat.run.tool') {
          const { toolKind, accountLabel, action, allowed, summary } = event
          next.tools = [...next.tools, { toolKind, accountLabel, action, allowed, summary }]
        } else if (event.type === 'chat.run.started' || event.type === 'chat.run.status') {
          next.status = event.status
          next.cancelRequested ||= event.cancelRequested
        }
        return current ? runs.map((run) => run.runId === runId ? next : run) : [...runs, next]
      })
      if (event.type !== 'chat.run.token' && event.type !== 'chat.run.part') refreshTraces()
    }

    async function connect() {
      try {
        await refreshHistory()
        if (signal.aborted) return
        await streamChatThread(token, companyId, threadId, messageSeq, {
          lastEventId,
          onOpen: () => {
            setLiveState('live')
            // Close the gap between the initial history read and live subscription.
            void refreshHistory().catch(reportHistoryError)
            refreshTraces()
          },
          onEvent,
        }, signal)
      } catch (error) {
        if (signal.aborted) return
        if (error instanceof ApiError && [400, 401, 403, 404].includes(error.status)) {
          setLiveState('offline')
          if (!historyLoaded) reportHistoryError(error)
          return
        }
        if (!historyLoaded) reportHistoryError(error)
      }
      if (signal.aborted) return
      if (failures >= 5) {
        setLiveState('offline')
        return
      }
      setLiveState('reconnecting')
      const delay = Math.min(500 * 2 ** failures, 10_000)
      failures += 1
      retryTimer = setTimeout(() => void connect(), delay)
    }

    void connect()
    return () => {
      controller.abort()
      clearTimeout(retryTimer)
      clearTimeout(traceTimer)
    }
  }, [token, companyId, threadId, revision])

  return {
    messages, traces, traceError, historyReady, historyError, liveState, runFailure,
    liveRuns: liveRuns.filter((live) => !storedRuns.has(live.runId)),
    reconcileCancellation: (updates: Pick<LiveChatRun, 'runId' | 'agentId' | 'agentName' | 'status' | 'cancelRequested'>[]) => {
      for (const run of updates) {
        if (['CANCELLED', 'SUCCEEDED', 'FAILED', 'TIMED_OUT'].includes(run.status)) completedRuns.current.add(run.runId)
      }
      setLiveRuns((current) => {
        const byId = new Map(current.filter((run) => !completedRuns.current.has(run.runId)).map((run) => [run.runId, run]))
        for (const update of updates) {
          if (completedRuns.current.has(update.runId)) continue
          const existing = byId.get(update.runId)
          if (existing) {
            byId.set(update.runId, { ...existing,
              status: update.cancelRequested && update.status === 'RUNNING' ? update.status : existing.status,
              cancelRequested: existing.cancelRequested || update.cancelRequested,
            })
          } else {
            byId.set(update.runId, { ...update, chunks: {}, parts: {}, timeline: [], tools: [] })
          }
        }
        return [...byId.values()]
      })
      setTraceRevision((version) => version + 1)
    },
    addMessage: (message: ChatMessage) => setMessages((current) => mergeChatMessages(current, [message])),
    addTriggeredRuns: (triggered: ChatTriggeredRun[]) => {
      if (triggered.length) setLiveRuns((current) => [
        ...current,
        ...triggered.filter((run) => !completedRuns.current.has(run.runId) && !current.some((existing) => existing.runId === run.runId))
          .map(({ runId, agentId, agentName, status }) => ({ runId, agentId, agentName, status, cancelRequested: false, chunks: {}, parts: {}, timeline: [], tools: [] })),
      ])
    },
    linkTask: (messageId: string, linkedTaskId: string) => setMessages((current) =>
      current.map((message) => message.id === messageId ? { ...message, linkedTaskId } : message)),
    retry: () => setRevision((version) => version + 1),
    refreshTraces: () => setTraceRevision((version) => version + 1),
  }
}
