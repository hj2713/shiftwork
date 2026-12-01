import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import {
  ActionBarPrimitive, AssistantRuntimeProvider, ComposerPrimitive, MessageNotSentError, MessagePrimitive, ThreadPrimitive,
  useAui, useAuiState, useExternalStoreRuntime, type ThreadMessageLike,
} from '@assistant-ui/react'
import {
  ApiError, cancelChatRuns, cancelRun, createChatThread, fetchAgents, fetchChatMessageReplies, fetchChatThread, fetchChatThreads, sendChatMessage, turnMessageIntoTask,
} from './api'
import { useChatThread, type LiveChatRun } from './chatData'
import { ChatAgentAvatar, ChatToolSummary, ChatTraces } from './ChatTraces'
import { ChatMarkdown } from './ChatMarkdown'
import { renderAgentMentions } from './ChatAgentMention'
import { ChatVisualContent, ChatVisualDataUI, isSupportedChatPart } from './ChatVisualContent'
import { chatPath, navigateTo, taskPath } from './router'
import type { Agent, AgentTraceSpan, ChatContentPart, ChatMessage, ChatParticipantAgent, ChatThreadDetail, ChatThreadSummary } from './types'
import { ActionError, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { errorMessage, useResource } from './workspaceData'

type ChatScope = { token: string; companyId: string }

export function ChatWorkspace({ token, companyId, threadId, messageId }: ChatScope & { threadId?: string; messageId?: string }) {
  const list = useResource(useCallback((signal) => fetchChatThreads(token, companyId, {}, signal), [token, companyId]))
  const [created, setCreated] = useState<ChatThreadDetail[]>([])
  const [latest, setLatest] = useState<Record<string, ChatMessage>>({})
  const [creating, setCreating] = useState(false)
  const [shownThreadsFor, setShownThreadsFor] = useState<string>()
  const onLatest = useCallback((message: ChatMessage) => setLatest((current) => current[message.threadId]?.seq >= message.seq
    ? current : { ...current, [message.threadId]: message }), [])
  const threadsPanelId = useId()
  const showThreads = !threadId || shownThreadsFor === threadId
  const stored = list.state.status === 'ready' ? list.state.data : []
  const threads = [...created, ...stored.filter((thread) => !created.some((item) => item.id === thread.id))]
  threads.sort((a, b) => (latest[b.id]?.createdAt ?? b.updatedAt).localeCompare(latest[a.id]?.createdAt ?? a.updatedAt))

  return <section className="work-page company-chat">
    <h1>Chat</h1>
    {threadId && <div className="chat-mobile-switch" role="group" aria-label="Chat view">
      <button className="action-button" type="button" aria-pressed={showThreads} aria-controls={threadsPanelId}
        onClick={() => setShownThreadsFor(threadId)}>Threads</button>
      <button className="action-button" type="button" aria-pressed={!showThreads}
        onClick={() => setShownThreadsFor(undefined)}>Conversation</button>
    </div>}
    <div className="chat-shell" data-show-threads={showThreads}>
      <nav className="chat-thread-list" aria-label="Chat threads" id={threadsPanelId}>
        <div className="chat-list-header">
          <h2>Threads</h2>
          <button className="action-button" type="button" onClick={() => setCreating(true)}>New channel</button>
        </div>
        {list.state.status === 'loading' && <p className="work-meta" role="status">Loading threads…</p>}
        {list.state.status === 'error' && <LoadError error={list.state.error} onRetry={list.reload} />}
        {(list.state.status === 'ready' || threads.length > 0) && <>
          <ThreadGroup title="Multi-agent channels" threads={threads.filter((item) => item.threadKind === 'COMPANY_CHANNEL')}
            companyId={companyId} activeId={threadId} latest={latest} onSelect={() => setShownThreadsFor(undefined)} />
          <ThreadGroup title="Agent DMs" threads={threads.filter((item) => item.threadKind === 'AGENT_DM')}
            companyId={companyId} activeId={threadId} latest={latest} onSelect={() => setShownThreadsFor(undefined)} />
          {threads.some((item) => item.threadKind === 'TASK_THREAD') && <ThreadGroup title="Task conversations"
            threads={threads.filter((item) => item.threadKind === 'TASK_THREAD')}
            companyId={companyId} activeId={threadId} latest={latest} onSelect={() => setShownThreadsFor(undefined)} />}
        </>}
      </nav>
      <div className="chat-selected">
        {threadId ? <CompanyConversation key={threadId} token={token} companyId={companyId} threadId={threadId} messageId={messageId}
          onLatest={onLatest} />
          : <div className="chat-empty"><h2>Open a conversation</h2>
            <p>Choose a thread, create a channel, or open an agent’s Chat to start a DM.</p>
          </div>}
      </div>
    </div>
    {creating && <NewChannelDialog token={token} companyId={companyId} onClose={() => setCreating(false)}
      onCreated={(thread) => {
        setCreated((current) => [thread, ...current.filter((item) => item.id !== thread.id)])
        setCreating(false)
        setShownThreadsFor(undefined)
        navigateTo(chatPath(companyId, thread.id))
      }} />}
  </section>
}

function ThreadGroup({ title, threads, companyId, activeId, latest, onSelect }: {
  title: string; threads: ChatThreadSummary[]; companyId: string; activeId?: string
  latest: Record<string, ChatMessage>; onSelect: () => void
}) {
  return <section className="chat-thread-group">
    <h3>{title}</h3>
    {threads.length === 0 ? <p className="work-meta">No conversations yet</p> : <ul className="work-list">
      {threads.map((thread) => <li key={thread.id}><WorkspaceLink className="chat-thread-link"
        href={chatPath(companyId, thread.id)} aria-current={activeId === thread.id ? 'page' : undefined} onClick={onSelect}>
        <strong>{thread.title}</strong>
        {(latest[thread.id]?.bodyText || thread.lastMessagePreview) &&
          <span>{(latest[thread.id]?.bodyText || thread.lastMessagePreview || '').split('\n').find((line) => line.trim())
            ?.replace(/^#{1,6}\s+/, '').replace(/[`*_~]/g, '')}</span>}
      </WorkspaceLink></li>)}
    </ul>}
  </section>
}

function NewChannelDialog({ token, companyId, onClose, onCreated }: ChatScope & {
  onClose: () => void; onCreated: (thread: ChatThreadDetail) => void
}) {
  const resource = useResource(useCallback((signal) => fetchAgents(token, companyId, signal), [token, companyId]))
  const action = useAction()
  const activeAgents = resource.state.status === 'ready' ? resource.state.data.filter((agent) => agent.status === 'ACTIVE') : []

  return <Dialog title="New channel" onClose={() => { if (!action.busy) onClose() }}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const form = new FormData(event.currentTarget)
      const title = String(form.get('title')).trim()
      const participantAgentIds = form.getAll('agents').map(String)
      if (!title || !participantAgentIds.length) {
        action.setMessage(!title ? 'Enter a channel name.' : 'Choose at least one agent for this channel.')
        return
      }
      void action.run(() => createChatThread(token, companyId, { threadKind: 'COMPANY_CHANNEL', title, participantAgentIds }), onCreated)
    }}>
      <label>Channel name<input name="title" required maxLength={160} autoFocus /></label>
      <fieldset className="work-document-options chat-agent-options">
        <legend>Participating agents</legend>
        {resource.state.status === 'loading' && <p role="status">Loading agents…</p>}
        {resource.state.status === 'error' && <LoadError error={resource.state.error} onRetry={resource.reload} />}
        {resource.state.status === 'ready' && !activeAgents.length && <p>Add or resume an agent to start a channel.</p>}
        {activeAgents.map((agent) => <label key={agent.id} className="work-check">
          <input type="checkbox" name="agents" value={agent.id} /><span>{agent.name} <span className="work-meta">· {agent.jobTitle}</span></span>
        </label>)}
      </fieldset>
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy || !activeAgents.length}>Create channel</button></div>
    </form>
  </Dialog>
}

function CompanyConversation({ token, companyId, threadId, messageId, onLatest }: ChatScope & {
  threadId: string; messageId?: string; onLatest: (message: ChatMessage) => void
}) {
  const resource = useResource(useCallback((signal) => fetchChatThread(token, companyId, threadId, signal), [token, companyId, threadId]))
  if (resource.state.status === 'loading') return <p className="chat-empty" role="status">Opening conversation…</p>
  if (resource.state.status === 'error') return <LoadError error={resource.state.error} onRetry={resource.reload} />
  return <ChatConversation token={token} companyId={companyId} thread={resource.state.data} messageId={messageId} onLatest={onLatest} />
}

export function AgentDirectChat({ token, companyId, agent }: ChatScope & { agent: Agent }) {
  const agentId = agent.id
  const resource = useResource(useCallback(() =>
    createChatThread(token, companyId, { threadKind: 'AGENT_DM', primaryAgentId: agentId, reuseExisting: true }),
  [token, companyId, agentId]))
  if (resource.state.status === 'loading') return <p role="status">Opening conversation…</p>
  if (resource.state.status === 'error') return <LoadError error={resource.state.error} onRetry={resource.reload} />
  return <div className="chat-shell chat-shell--direct">
    <ChatConversation key={resource.state.data.id} token={token} companyId={companyId} thread={resource.state.data} />
  </div>
}

type ChatRow = { message: ChatMessage } | { live: LiveChatRun }

function supportedParts(message: ChatMessage): ChatContentPart[] {
  const parts = message.contentParts
  return Array.isArray(parts) && parts.length > 0 && parts.every((part) => isSupportedChatPart(part)) ? parts : []
}

function renderMessageContent(message: ChatMessage, agents: ChatParticipantAgent[]) {
  const parts = supportedParts(message)
  return parts.length ? parts.map((part) => part.type === 'text'
    ? <p key={part.id} className="chat-plain-text">{renderAgentMentions(String(part.data.text), agents)}</p>
    : <ChatVisualContent key={part.id} part={part} />)
    : <p className="chat-plain-text">{renderAgentMentions(message.bodyText, agents)}</p>
}

function threadReplies(messages: ChatMessage[], rootId: string): { message: ChatMessage; depth: number }[] {
  const children = new Map<string, ChatMessage[]>()
  for (const message of messages) {
    if (!message.replyToMessageId) continue
    const siblings = children.get(message.replyToMessageId) ?? []
    siblings.push(message)
    children.set(message.replyToMessageId, siblings)
  }
  const result: { message: ChatMessage; depth: number }[] = []
  const seen = new Set([rootId])
  function visit(parentId: string, depth: number) {
    for (const message of (children.get(parentId) ?? []).sort((a, b) => a.seq - b.seq)) {
      if (seen.has(message.id)) continue
      seen.add(message.id)
      result.push({ message, depth })
      visit(message.id, depth + 1)
    }
  }
  visit(rootId, 0)
  return result
}

function convertMessage(row: ChatRow): ThreadMessageLike {
  if ('live' in row) {
    const content = row.live.timeline.flatMap((entry) => {
      if (entry.type === 'text') {
        const text = [...entry.sequences].sort((a, b) => a - b).map((sequence) => row.live.chunks[sequence] ?? '').join('')
        return text ? [{ type: 'text' as const, text }] : []
      }
      const streamed = row.live.parts[entry.partId]
      if (!streamed || streamed.state === 'FAILED' || !isSupportedChatPart(streamed.part)) return []
      const { part } = streamed
      return [part.type === 'text' ? { type: 'text' as const, text: String(part.data.text) }
        : { type: 'data-shiftwork-content' as const, id: part.id, data: part }]
    })
    return { id: `live-${row.live.runId}`, role: 'assistant', status: { type: 'running' }, content: [
      ...(content.length ? content : [{ type: 'text' as const, text: '' }]),
    ] }
  }
  const { message } = row
  const parts = supportedParts(message)
  return {
    id: message.id, role: message.senderKind === 'AGENT' ? 'assistant' : message.senderKind === 'HUMAN' ? 'user' : 'system',
    createdAt: new Date(message.createdAt), content: parts.length
      ? parts.map((part) => part.type === 'text' ? { type: 'text' as const, text: String(part.data.text) }
        : { type: 'data-shiftwork-content' as const, id: part.id, data: part }) : message.bodyText,
  }
}

function ChatConversation({ token, companyId, thread, messageId, onLatest }: ChatScope & {
  thread: ChatThreadDetail; messageId?: string; onLatest?: (message: ChatMessage) => void
}) {
  const data = useChatThread(token, companyId, thread.id)
  const [traceView, setTraceView] = useState<'auto' | 'traces' | 'conversation'>('auto')
  const traceId = useId()
  const [sendError, setSendError] = useState('')
  const [sending, setSending] = useState(false)
  const [stopping, setStopping] = useState(false)
  const stopInProgress = useRef(false)
  const [stopError, setStopError] = useState('')
  const sendingRef = useRef(false)
  const [taskMessage, setTaskMessage] = useState<ChatMessage>()
  const [replyTo, setReplyTo] = useState<ChatMessage>()
  const [threadRoot, setThreadRoot] = useState<ChatMessage>()
  const [replyLoading, setReplyLoading] = useState(false)
  const [replyLoadError, setReplyLoadError] = useState('')
  const handledMessageId = useRef<string | null>(null)
  const [traceTarget, setTraceTarget] = useState<{ runId: string; visit: number }>()
  const taskAction = useAction()
  const agents = thread.participantAgents
  const activeAgents = agents.filter((agent) => agent.status === 'ACTIVE')
  const choices = thread.threadKind === 'COMPANY_CHANNEL' ? activeAgents : []
  const paused = thread.threadKind === 'AGENT_DM' && !activeAgents.some((agent) => agent.id === thread.primaryAgentId)
  const latest = data.messages.at(-1)
  const activeRuns = data.liveRuns.filter((run) => ['QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL'].includes(run.status))
  const running = activeRuns.some((run) => run.status === 'RUNNING')
  const queued = activeRuns.filter((run) => run.status !== 'RUNNING' && !run.cancelRequested)
  const canStopRunning = activeRuns.some((run) => run.status === 'RUNNING' && !run.cancelRequested)

  async function stopRuns(run?: LiveChatRun) {
    if (stopInProgress.current || (!run && !canStopRunning && !queued.length)) return
    stopInProgress.current = true
    setStopping(true)
    setStopError('')
    try {
      if (run) {
        const result = await cancelRun(token, companyId, run.runId)
        data.reconcileCancellation([{ ...run, status: result.status, cancelRequested: result.cancelRequested }])
      } else {
        const result = await cancelChatRuns(token, companyId, thread.id, canStopRunning
          ? { cancelQueued: false } : { cancelQueued: true, runIds: queued.map((item) => item.runId) })
        data.reconcileCancellation([...result.stoppingRuns, ...result.cancelledRuns, ...result.remainingQueuedRuns])
        if (result.systemMessage) data.addMessage(result.systemMessage)
      }
    } catch (error) {
      setStopError(errorMessage(error))
    } finally {
      stopInProgress.current = false
      setStopping(false)
    }
  }
  const latestTrace = data.traces?.reduce((current, span) =>
    !current || (span.startedAt ?? '') > (current.startedAt ?? '') ? span : current, undefined as AgentTraceSpan | undefined)
  const failedTrace = latestTrace && ['FAILED', 'TIMED_OUT', 'CANCELLED'].includes(latestTrace.status) ? latestTrace : undefined
  const failure = data.runFailure ?? (failedTrace && {
    runId: failedTrace.runId, agentName: failedTrace.agentName,
    status: failedTrace.status, failureMessage: failedTrace.failureMessage,
  })

  useEffect(() => {
    if (latest) onLatest?.(latest)
  }, [latest, onLatest])
  useEffect(() => {
    if (!messageId || handledMessageId.current === messageId || !data.historyReady) return
    const target = data.messages.find((message) => message.id === messageId)
    if (!target) return
    handledMessageId.current = messageId
    if (!target.replyToMessageId) return
    const byId = new Map(data.messages.map((message) => [message.id, message]))
    const seen = new Set([target.id])
    let root = target
    while (root.replyToMessageId && byId.has(root.replyToMessageId) && !seen.has(root.replyToMessageId)) {
      root = byId.get(root.replyToMessageId)!
      seen.add(root.id)
    }
    if (root.id !== target.id) setThreadRoot(root)
  }, [data.historyReady, data.messages, messageId])
  useEffect(() => {
    if (!threadRoot) return
    const root = data.messages.find((message) => message.id === threadRoot.id) ?? threadRoot
    if ((root.replyCount ?? 0) <= data.messages.filter((message) => message.replyToMessageId === root.id).length) return
    const controller = new AbortController()
    setReplyLoading(true)
    setReplyLoadError('')
    void (async () => {
      let afterSeq: number | undefined
      do {
        const page = await fetchChatMessageReplies(token, companyId, thread.id, root.id, afterSeq, controller.signal)
        if (controller.signal.aborted) return
        data.addMessage(page.parent)
        page.replies.forEach(data.addMessage)
        afterSeq = page.hasMore && page.nextAfterSeq != null ? page.nextAfterSeq : undefined
      } while (afterSeq !== undefined && !controller.signal.aborted)
    })().catch((error) => { if (!controller.signal.aborted) setReplyLoadError(errorMessage(error)) })
      .finally(() => { if (!controller.signal.aborted) setReplyLoading(false) })
    return () => controller.abort()
  }, [threadRoot?.id, token, companyId, thread.id])
  const rows: ChatRow[] = [...data.messages.map((message) => ({ message })), ...data.liveRuns.map((live) => ({ live }))]
  const rowsById = new Map(rows.map((row) => [convertMessage(row).id, row]))
  const loadedMessageIds = new Set(data.messages.map((message) => message.id))
  async function postMessage(body: string, replyToMessageId?: string) {
    if (!body.trim() || sendingRef.current) throw new MessageNotSentError()
    sendingRef.current = true
    setSending(true)
    setSendError('')
    const mentions = new Set(Array.from(body.matchAll(/(?:^|[\s([{])@([\p{L}\p{N}_-]+)/gu), (match) => match[1].toLowerCase()))
    const targetAgentIds = choices.filter((agent) => mentions.has(agent.slug.toLowerCase())).map((agent) => agent.id)
    try {
      const result = await sendChatMessage(token, companyId, thread.id, {
        body, ...(targetAgentIds.length ? { targetAgentIds } : {}),
        ...(replyToMessageId ? { replyToMessageId } : {}),
      })
      data.addMessage(result.userMessage)
      data.addTriggeredRuns(result.triggeredRuns)
      data.refreshTraces()
    } catch (error) {
      setSendError(errorMessage(error))
      throw error
    } finally {
      sendingRef.current = false
      setSending(false)
    }
  }
  const runtime = useExternalStoreRuntime<ChatRow>({
    messages: rows, convertMessage, isRunning: running, isSendDisabled: !data.historyReady || sending || paused,
    onCancel: () => stopRuns(),
    onNew: async (message) => {
      const body = message.content.filter((part) => part.type === 'text').map((part) => part.text).join('\n').trim()
      try {
        await postMessage(body, replyTo?.id)
        setReplyTo(undefined)
      } catch (error) {
        const message = errorMessage(error)
        setSendError(message)
        throw new MessageNotSentError(message)
      }
    },
  })

  return <section className="chat-detail" data-trace-view={traceView} data-reply-view={threadRoot ? 'open' : 'closed'}>
    <header className="chat-conversation-header">
      <div>
        <h2>{thread.title}</h2>
        {agents.length > 0 && <p className="work-meta">{thread.threadKind === 'AGENT_DM'
          ? 'Direct message' : agents.map((agent) => agent.name).join(' · ')}</p>}
      </div>
      <button className="action-button chat-desktop-trace" type="button" aria-controls={traceId} aria-expanded={traceView !== 'conversation' && !threadRoot}
        onClick={() => { setThreadRoot(undefined); setTraceView(traceView === 'conversation' ? 'traces' : 'conversation') }}>
        {traceView === 'conversation' ? 'Show traces' : 'Hide traces'}
      </button>
      <button className="action-button chat-mobile-trace" type="button" aria-controls={traceId} aria-expanded={traceView === 'traces' && !threadRoot}
        onClick={() => { setThreadRoot(undefined); setTraceView(traceView === 'traces' ? 'conversation' : 'traces') }}>
        {traceView === 'traces' ? 'Back to messages' : 'Agent traces'}
      </button>
    </header>
    <div className="chat-conversation">
      <AssistantRuntimeProvider runtime={runtime}>
        <ChatVisualDataUI />
        <ThreadPrimitive.Root className="chat-runtime">
          <ThreadPrimitive.Viewport className="chat-messages" role="region" aria-label="Conversation messages" tabIndex={0}
            autoScroll={!messageId} scrollToBottomOnInitialize={!messageId} scrollToBottomOnThreadSwitch={!messageId}>
            {!data.historyReady && !data.historyError && <p role="status" className="work-meta">Loading messages…</p>}
            {data.historyError != null && <LoadError error={data.historyError} onRetry={data.retry} />}
            {data.historyReady && rows.length === 0 && <div className="chat-empty chat-empty--conversation">
              <h3>{thread.threadKind === 'COMPANY_CHANNEL' ? 'Start a conversation with your agents' : `Start a conversation with ${agents[0]?.name ?? 'your agent'}`}</h3>
              <p>{thread.threadKind === 'COMPANY_CHANNEL'
                ? 'Mention one or more agents in your message to ask them to respond. Their work and handoffs will appear here.'
                : 'Ask a question, share context, or request work. Replies and execution activity will appear here.'}</p>
            </div>}
            <ThreadPrimitive.Messages>{({ message }) => {
              const row = rowsById.get(message.id)
              if (row && 'message' in row && row.message.replyToMessageId && loadedMessageIds.has(row.message.replyToMessageId)) return null
              return row && <ChatBubble row={row} agents={agents} messages={data.messages} traces={data.traces ?? []}
                companyId={companyId} threadId={thread.id} highlighted={message.id === messageId}
                threadOpen={!!threadRoot && 'message' in row && row.message.id === threadRoot.id}
                stopping={stopping} onStop={(run) => void stopRuns(run)}
                onReply={setReplyTo} onOpenThread={(item) => { setThreadRoot(item); setTraceView('conversation') }} onTrace={(runId) => {
                  setTraceView('traces')
                  setTraceTarget((current) => ({ runId, visit: (current?.visit ?? 0) + 1 }))
                }} onCreateTask={(item) => {
                taskAction.setMessage('')
                setTaskMessage(item)
              }} />
            }}</ThreadPrimitive.Messages>
            <ThreadPrimitive.ScrollToBottom className="chat-scroll-latest action-button" type="button">Jump to latest ↓</ThreadPrimitive.ScrollToBottom>
          </ThreadPrimitive.Viewport>
          {data.liveState === 'reconnecting' && <p className="chat-connection work-meta" role="status">Reconnecting to live updates…</p>}
          {data.liveState === 'offline' && <div className="chat-connection work-actions">
            <span className="work-meta">Live updates are unavailable.</span>
            <button className="action-button" type="button" onClick={data.retry}>Reconnect</button>
          </div>}
          {paused && <p className="chat-connection work-warning" role="status">This agent is unavailable for new messages.</p>}
          {stopError && <div className="chat-connection work-warning" role="alert">{stopError}</div>}
          {failure && <div className="chat-connection chat-run-failure work-warning" role="status">
            <span>{failure.agentName} · {labelFor(failure.status)}{failure.failureMessage ? ` · ${failure.failureMessage}` : ''}</span>
            <button className="action-button" type="button" onClick={() => {
              setTraceView('traces')
              setTraceTarget((current) => ({ runId: failure.runId, visit: (current?.visit ?? 0) + 1 }))
            }}>View trace</button>
          </div>}
          <ChatComposer agents={choices} companyId={companyId} threadId={thread.id} replyTo={replyTo}
            queuedCount={queued.length} canStopRunning={canStopRunning} stopping={stopping} onStopQueued={() => void stopRuns()}
            onCancelReply={() => setReplyTo(undefined)} sending={sending} error={sendError} />
        </ThreadPrimitive.Root>
      </AssistantRuntimeProvider>
    </div>
    {threadRoot && <ChatReplyPane key={threadRoot.id} root={threadRoot} messages={data.messages} agents={agents} mentionableAgents={choices}
      highlightedMessageId={messageId} loading={replyLoading} loadError={replyLoadError}
      sending={sending} onSend={postMessage} onClose={() => setThreadRoot(undefined)} />}
    <aside className="trace-drawer" id={traceId} aria-label="Agent traces">
      <h2>Agent traces</h2>
      {data.traceError != null && <LoadError error={data.traceError} onRetry={data.refreshTraces} />}
      {!data.traces && data.traceError == null && <p className="work-meta" role="status">Loading agent traces…</p>}
      {data.traces && <ChatTraces token={token} companyId={companyId} spans={data.traces} agents={agents} traceTarget={traceTarget} />}
    </aside>
    {taskMessage && <Dialog title="Turn into task" onClose={() => { if (!taskAction.busy) setTaskMessage(undefined) }}>
      <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        const fields = new FormData(event.currentTarget)
        const title = String(fields.get('title')).trim()
        void taskAction.run(async () => {
          try {
            const task = await turnMessageIntoTask(token, companyId, taskMessage.id, title ? { title } : {})
            return task.id
          } catch (error) {
            if (error instanceof ApiError && error.status === 409) data.retry()
            throw error
          }
        }, (taskId) => {
          data.linkTask(taskMessage.id, taskId)
          setTaskMessage(undefined)
        })
      }}>
        <p className="chat-task-source">{taskMessage.bodyText}</p>
        <label>Task title<input name="title" maxLength={240} placeholder="Use a title from the message" /></label>
        <ActionError message={taskAction.message} />
        <div><button className="primary-button" disabled={taskAction.busy}>Create task</button></div>
      </form>
    </Dialog>}
  </section>
}

function ChatBubble({ row, agents, messages, traces, companyId, threadId, highlighted, threadOpen, stopping, onStop, onCreateTask, onReply, onOpenThread, onTrace }: {
  row: ChatRow; agents: ChatParticipantAgent[]; messages: ChatMessage[]; traces: AgentTraceSpan[]
  companyId: string; threadId: string; highlighted: boolean; threadOpen: boolean
  stopping: boolean; onStop: (run: LiveChatRun) => void
  onCreateTask: (message: ChatMessage) => void; onReply: (message: ChatMessage) => void
  onOpenThread: (message: ChatMessage) => void; onTrace: (runId: string) => void
}) {
  const messageRef = useRef<HTMLDivElement>(null)
  const [linkCopied, setLinkCopied] = useState(false)
  useEffect(() => {
    if (!highlighted) return
    messageRef.current?.focus({ preventScroll: true })
    messageRef.current?.scrollIntoView?.({ block: 'center', inline: 'nearest' })
  }, [highlighted])

  const live = 'live' in row ? row.live : undefined
  const message = 'message' in row ? row.message : undefined
  const agentId = live?.agentId ?? message?.senderAgentId ?? undefined
  const agent = agents.find((item) => item.id === agentId)
  const target = agents.find((item) => item.id === message?.handoffTargetAgentId)
  const replySource = messages.find((item) => item.id === message?.replyToMessageId)
  const replies = message ? threadReplies(messages, message.id) : []
  const replyTotal = message ? Math.max(replies.length, message.replyCount ?? 0) : 0
  const handoffRun = message?.runId && target
    ? traces.find((span) => span.parentRunId === message.runId && span.agentId === target.id)
    : undefined
  const handoffTraceRunId = handoffRun?.runId ?? message?.runId
  const isSystem = message?.senderKind === 'SYSTEM'
  const name = message?.senderDisplayName || live?.agentName || agent?.name || 'Agent'
  return <MessagePrimitive.Root className="chat-bubble" data-sender={message?.senderKind ?? 'AGENT'}
    id={message && `message-${message.id}`} ref={messageRef} tabIndex={highlighted ? -1 : undefined}
    data-highlighted={highlighted || undefined}>
    {!isSystem && <div className="chat-person">
      <ChatAgentAvatar agent={agent} id={agentId} name={name} />
      <strong>{name}</strong>
      {message && <time className="work-meta" dateTime={message.createdAt}>
        {new Date(message.createdAt).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })}
      </time>}
      {live && <span className="work-meta">{labelFor(live.status)}</span>}
    </div>}
    {replySource && <a className="chat-reply-reference" href={`#message-${replySource.id}`}
      onClick={(event) => {
        event.preventDefault()
        document.getElementById(`message-${replySource.id}`)?.scrollIntoView({ block: 'center' })
      }}>Reply to {replySource.senderDisplayName} · {replySource.bodyText}</a>}
    {isSystem ? <p className="work-warning work-prose" role="status">{message.bodyText}</p>
      : <div className="work-prose" data-aui-quote-selectable=""><MessagePrimitive.Parts components={
        message?.senderKind === 'HUMAN'
          ? { Text: ({ text }) => <span className="chat-plain-text">{renderAgentMentions(text, agents)}</span> }
          : { Text: ChatMarkdown }
      } /></div>}
    {live?.tools.map((tool, index) => <ChatToolSummary key={index} tool={tool} />)}
    {live && Object.values(live.parts).some((part) => part.state === 'FAILED') &&
      <p className="work-warning" role="status">A structured update could not be shown.</p>}
    {live && <p className="chat-run-state" role="status">
      <span className="chat-live-dot" aria-hidden="true" />
      {live.cancelRequested ? `Stopping ${name}…` : live.status === 'RUNNING' ? `${name} is working` : `${name} is queued`}
    </p>}
    {live && !live.cancelRequested && <button className="action-button" type="button" disabled={stopping}
      onClick={() => onStop(live)}>{live.status === 'RUNNING' ? `Stop ${name} run` : `Cancel ${name} queued run`}</button>}
    {target && <div className="chat-handoff">
      <div><span className="work-meta">Agent handoff</span><strong>{name} → {target.name}</strong></div>
      <span className="work-meta">{handoffRun ? labelFor(handoffRun.status) : 'Requested'}</span>
      {handoffTraceRunId && <button className="action-button" type="button" onClick={() => onTrace(handoffTraceRunId)}>
        View trace
      </button>}
    </div>}
    {message && replyTotal > 0 && <div className="chat-inline-thread">
      {threadOpen ? <span className="chat-reply-count">{replyTotal} {replyTotal === 1 ? 'reply' : 'replies'} · Thread open</span>
        : <button className="chat-reply-count" type="button" onClick={() => onOpenThread(message)}>
          {replyTotal} {replyTotal === 1 ? 'reply' : 'replies'} · Open thread
        </button>}
      {!threadOpen && <ol>{replies.slice(0, 3).map(({ message: reply, depth }) => <li key={reply.id}>
        <button className="chat-inline-reply" type="button" style={{ marginInlineStart: `${Math.min(depth, 2) * 12}px` }}
          onClick={() => onOpenThread(message)} aria-label={`Open reply from ${reply.senderDisplayName} in thread`}>
          <ChatAgentAvatar agent={agents.find((agent) => agent.id === reply.senderAgentId)}
            id={reply.senderAgentId ?? undefined} name={reply.senderDisplayName} />
          <span><strong>{reply.senderDisplayName}</strong><span className="chat-inline-reply-body">{renderAgentMentions(reply.bodyText, agents)}</span></span>
        </button>
      </li>)}</ol>}
      {!threadOpen && replyTotal > 3 && <button className="chat-reply-count" type="button" onClick={() => onOpenThread(message)}>
        View all {replyTotal} replies
      </button>}
    </div>}
    {message && <div className="work-actions chat-message-actions">
      <button className="chat-message-action action-button" type="button" onClick={() => onReply(message)}>Reply</button>
      <ActionBarPrimitive.Root autohide="never"><ActionBarPrimitive.Copy className="chat-message-action action-button">Copy</ActionBarPrimitive.Copy></ActionBarPrimitive.Root>
      <button className="chat-message-action action-button" type="button" onClick={() => {
        void navigator.clipboard.writeText(new URL(chatPath(companyId, threadId, message.id), window.location.origin).toString())
          .then(() => { setLinkCopied(true); window.setTimeout(() => setLinkCopied(false), 2000) })
      }}>{linkCopied ? 'Link copied' : 'Copy link'}</button>
      {message.linkedTaskId
        ? <WorkspaceLink className="chat-message-action action-button" href={taskPath(companyId, message.linkedTaskId)}>Open linked task</WorkspaceLink>
        : <button className="chat-message-action action-button" type="button" onClick={() => onCreateTask(message)}>Turn into task</button>}
    </div>}
  </MessagePrimitive.Root>
}

function ChatReplyPane({ root, messages, agents, mentionableAgents, highlightedMessageId, loading, loadError, sending, onSend, onClose }: {
  root: ChatMessage; messages: ChatMessage[]; agents: ChatParticipantAgent[]; mentionableAgents: ChatParticipantAgent[]
  highlightedMessageId?: string; loading: boolean; loadError: string; sending: boolean
  onSend: (body: string, replyToMessageId: string) => Promise<void>; onClose: () => void
}) {
  const [replyTarget, setReplyTarget] = useState(root)
  const [draft, setDraft] = useState('')
  const [error, setError] = useState('')
  const [showMentions, setShowMentions] = useState(false)
  const input = useRef<HTMLTextAreaElement>(null)
  useEffect(() => {
    if (!highlightedMessageId) return
    const target = document.getElementById(`message-${highlightedMessageId}`)
    target?.scrollIntoView?.({ block: 'center', inline: 'nearest' })
  }, [highlightedMessageId, messages])
  const mentioned = new Set(Array.from(draft.matchAll(/(?:^|[\s([{])@([\p{L}\p{N}_-]+)/gu), (match) => match[1].toLowerCase()))
  const recipients = mentionableAgents.filter((agent) => mentioned.has(agent.slug.toLowerCase()))
  function chooseReply(message: ChatMessage) {
    setReplyTarget(message)
    input.current?.focus()
  }
  function insertMention(agent: ChatParticipantAgent) {
    const start = input.current?.selectionStart ?? draft.length
    const end = input.current?.selectionEnd ?? start
    const before = draft.slice(0, start)
    const separator = before && !/\s$/.test(before) ? ' ' : ''
    const next = `${before}${separator}@${agent.slug} ${draft.slice(end)}`
    setDraft(next)
    setShowMentions(false)
    requestAnimationFrame(() => { input.current?.focus(); input.current?.setSelectionRange(next.length, next.length) })
  }
  const currentRoot = messages.find((message) => message.id === root.id) ?? root
  const replies = threadReplies(messages, root.id)
  return <aside className="chat-reply-pane" aria-label={`Replies to ${currentRoot.senderDisplayName}`}>
    <div className="chat-reply-header"><div><h3>Thread</h3><span className="work-meta">{replies.length} {replies.length === 1 ? 'reply' : 'replies'}</span></div>
      <button className="action-button" type="button" onClick={onClose} aria-label="Close thread">Close</button></div>
    {loading && <p className="chat-reply-load work-meta" role="status">Loading replies…</p>}
    {loadError && <p className="chat-reply-load work-warning" role="alert">{loadError}</p>}
    <div className="chat-reply-scroll"><div className="chat-thread-parent">
      <div className="chat-thread-author"><ChatAgentAvatar agent={agents.find((agent) => agent.id === currentRoot.senderAgentId)}
        id={currentRoot.senderAgentId ?? undefined} name={currentRoot.senderDisplayName} />
        <span className="chat-thread-identity"><strong>{currentRoot.senderDisplayName}</strong>
          <time dateTime={currentRoot.createdAt}>{new Date(currentRoot.createdAt).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })}</time></span></div>
      {renderMessageContent(currentRoot, agents)}
      <button className="action-button" type="button" onClick={() => chooseReply(currentRoot)}>Reply</button>
    </div><ol className="chat-thread-replies">{replies.map(({ message, depth }) =>
      <li key={message.id} id={`message-${message.id}`} className="chat-thread-reply" data-highlighted={message.id === highlightedMessageId || undefined}
        style={{ marginInlineStart: `${Math.min(depth, 3) * 12}px` }}>
        <div className="chat-thread-author"><ChatAgentAvatar agent={agents.find((agent) => agent.id === message.senderAgentId)}
          id={message.senderAgentId ?? undefined} name={message.senderDisplayName} />
          <span className="chat-thread-identity"><strong>{message.senderDisplayName}</strong>
            <time dateTime={message.createdAt}>{new Date(message.createdAt).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })}</time></span></div>
        {renderMessageContent(message, agents)}
        <div className="work-actions">
          <button className="action-button" type="button" onClick={() => chooseReply(message)}>Reply</button>
        </div>
      </li>
    )}</ol></div>
    <form className="chat-thread-composer" onSubmit={(event) => {
      event.preventDefault()
      const body = draft.trim()
      if (!body || sending) return
      setError('')
      void onSend(body, replyTarget.id).then(() => { setDraft(''); setReplyTarget(currentRoot) })
        .catch((reason) => setError(errorMessage(reason)))
    }}>
      <div className="chat-thread-replying"><span>Replying to {replyTarget.senderDisplayName}</span>
        {replyTarget.id !== root.id && <button type="button" className="action-button" onClick={() => setReplyTarget(currentRoot)}>Reply to start</button>}</div>
      <textarea ref={input} aria-label="Thread reply" value={draft} onChange={(event) => setDraft(event.target.value)}
        placeholder="Write a reply" rows={2} maxLength={32000} onKeyDown={(event) => {
          if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
            event.preventDefault()
            event.currentTarget.form?.requestSubmit()
          }
        }} />
      {showMentions && <div className="chat-thread-mention-list" role="group" aria-label="Mention an agent in thread">
        {mentionableAgents.map((agent) => <button className="action-button" key={agent.id} type="button" onClick={() => insertMention(agent)}>
          <ChatAgentAvatar agent={agent} name={agent.name} /><span>{agent.name} <small>@{agent.slug}</small></span>
        </button>)}
      </div>}
      {recipients.length > 0 && <div className="chat-recipients" aria-label="Agents who will respond in thread">
        <span className="work-meta">To</span>{recipients.map((agent) => <span className="chat-recipient" key={agent.id}>{agent.name}</span>)}
      </div>}
      {error && <p role="alert" className="work-warning">{error}</p>}
      <div className="chat-thread-composer-actions">
        {mentionableAgents.length > 0 && <button type="button" className="action-button" aria-expanded={showMentions}
          onClick={() => setShowMentions((shown) => !shown)}>Mention agent</button>}
        <button type="submit" className="primary-button" disabled={!draft.trim() || sending}>{sending ? 'Sending…' : 'Send reply'}</button>
      </div>
    </form>
  </aside>
}

function ChatComposer({ agents, companyId, threadId, replyTo, queuedCount, canStopRunning, stopping, onStopQueued, onCancelReply, sending, error }: {
  agents: ChatParticipantAgent[]; companyId: string; threadId: string; replyTo?: ChatMessage
  queuedCount: number; canStopRunning: boolean; stopping: boolean; onStopQueued: () => void
  onCancelReply: () => void; sending: boolean; error: string
}) {
  const aui = useAui()
  const text = useAuiState((state) => state.composer.text)
  const input = useRef<HTMLTextAreaElement>(null)
  const pickerId = useId()
  const mentionCaret = useRef<number | null>(null)
  const [caret, setCaret] = useState(0)
  const [picker, setPicker] = useState(false)
  const [pickerQuery, setPickerQuery] = useState('')
  const [activeOption, setActiveOption] = useState(0)
  const [draftReady, setDraftReady] = useState(false)
  const draftKey = `shiftwork:chat-draft:${companyId}:${threadId}`
  const match = /(?:^|[\s([{])@([\p{L}\p{N}_-]*)$/u.exec(text.slice(0, caret))
  const query = match?.[1]?.toLowerCase()
  const search = (query ?? (picker ? pickerQuery : '')).toLowerCase()
  const candidates = search ? agents.filter((agent) =>
    agent.slug.toLowerCase().includes(search) || agent.name.toLowerCase().includes(search) || agent.jobTitle.toLowerCase().includes(search)) : agents
  const showPicker = (picker || query !== undefined) && agents.length > 0
  const mentioned = new Set(Array.from(text.matchAll(/(?:^|[\s([{])@([\p{L}\p{N}_-]+)/gu), (item) => item[1].toLowerCase()))
  const recipients = agents.filter((agent) => mentioned.has(agent.slug.toLowerCase()))

  useEffect(() => {
    try {
      const draft = window.localStorage.getItem(draftKey)
      if (draft) aui.composer().setText(draft)
    } catch { /* Storage can be unavailable in a private browsing context. */ }
    setDraftReady(true)
  }, [aui, draftKey])

  useEffect(() => {
    if (!draftReady) return
    try {
      if (text) window.localStorage.setItem(draftKey, text)
      else window.localStorage.removeItem(draftKey)
    } catch { /* The composer remains usable when storage is unavailable. */ }
  }, [draftKey, draftReady, text])

  useEffect(() => setActiveOption(0), [search, picker])

  useLayoutEffect(() => {
    if (mentionCaret.current === null || !input.current) return
    input.current.focus()
    input.current.setSelectionRange(mentionCaret.current, mentionCaret.current)
    mentionCaret.current = null
  }, [text])

  function insertMention(agent: ChatParticipantAgent) {
    const start = input.current?.selectionStart ?? text.length
    const end = input.current?.selectionEnd ?? start
    const prefix = text.slice(0, start)
    const fragment = /@[\p{L}\p{N}_-]*$/u.exec(prefix)
    const before = match && fragment ? prefix.slice(0, fragment.index) : prefix
    const separator = before && !/\s$/.test(before) ? ' ' : ''
    const insertion = `${before}${separator}@${agent.slug} `
    const trailingMention = match ? /^[\p{L}\p{N}_-]*/u.exec(text.slice(start))?.[0].length ?? 0 : 0
    const rest = text.slice(Math.max(end, start + trailingMention))
    mentionCaret.current = insertion.length
    aui.composer().setText(insertion + rest)
    setPicker(false)
    setPickerQuery('')
    setCaret(insertion.length)
  }

  return <ComposerPrimitive.Root className="chat-composer work-form">
    <ActionError message={error} />
    {replyTo && <div className="chat-composer-reply">
      <div><span className="work-meta">Replying to {replyTo.senderDisplayName}</span><p>{replyTo.bodyText}</p></div>
      <button className="action-button" type="button" onClick={onCancelReply} aria-label="Cancel reply">Remove</button>
    </div>}
    <ComposerPrimitive.Input ref={input} aria-label="Message" placeholder="Write a message" rows={2} maxRows={5} maxLength={32000}
      aria-controls={showPicker ? pickerId : undefined} aria-expanded={showPicker}
      aria-activedescendant={showPicker && candidates.length ? `${pickerId}-${activeOption}` : undefined}
      cancelOnEscape={false} addAttachmentOnPaste={false}
      onSelect={(event) => setCaret(event.currentTarget.selectionStart)}
      onChange={(event) => setCaret(event.currentTarget.selectionStart)}
      onKeyDown={(event) => {
        if (showPicker && candidates.length && ['ArrowDown', 'ArrowUp'].includes(event.key)) {
          event.preventDefault()
          setActiveOption((current) => (current + (event.key === 'ArrowDown' ? 1 : -1) + candidates.length) % candidates.length)
        } else if (showPicker && candidates.length && event.key === 'Enter' && !event.shiftKey) {
          event.preventDefault()
          insertMention(candidates[activeOption] ?? candidates[0])
        } else if (event.key === 'Escape') {
          if (showPicker) { event.preventDefault(); setPicker(false); setCaret(0) }
          else if (replyTo) { event.preventDefault(); onCancelReply() }
        } else if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
          event.preventDefault()
          input.current?.form?.requestSubmit()
        } else if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'm' && agents.length) {
          event.preventDefault()
          setPicker(true)
        }
      }} />
    {showPicker && <div className="chat-mention-popover">
      <div className="chat-mention-heading">Mention an agent <span className="work-meta">{query === undefined ? 'Search by name or role' : 'Type to filter'}</span></div>
      {query === undefined && <input className="chat-mention-search" aria-label="Search agents to mention" placeholder="Search agents" value={pickerQuery}
        onChange={(event) => setPickerQuery(event.target.value)} onKeyDown={(event) => {
          if (candidates.length && ['ArrowDown', 'ArrowUp'].includes(event.key)) {
            event.preventDefault()
            setActiveOption((current) => (current + (event.key === 'ArrowDown' ? 1 : -1) + candidates.length) % candidates.length)
          } else if (candidates.length && event.key === 'Enter') {
            event.preventDefault()
            insertMention(candidates[activeOption] ?? candidates[0])
          } else if (event.key === 'Escape') {
            event.preventDefault()
            setPicker(false)
            input.current?.focus()
          }
        }} />}
      <div className="chat-mention-list" id={pickerId} role="listbox" aria-label="Agents to mention">
      {candidates.length === 0 && <p className="work-meta chat-mention-empty">No matching agents</p>}
      {candidates.map((agent, index) => <button key={agent.id} id={`${pickerId}-${index}`} type="button" className="action-button" role="option"
        aria-label={`${agent.name} @${agent.slug} · ${agent.jobTitle} · Available`}
        aria-selected={index === activeOption} onMouseEnter={() => setActiveOption(index)}
        onMouseDown={(event) => event.preventDefault()} onClick={() => insertMention(agent)}>
        <ChatAgentAvatar agent={agent} name={agent.name} />
        <span className="chat-mention-identity"><strong>{agent.name}</strong><small>@{agent.slug}</small></span>
        <span className="chat-mention-role">{agent.jobTitle}</span>
        <span className="chat-mention-status">Available</span>
      </button>)}
      </div>
    </div>}
    {recipients.length > 0 && <div className="chat-recipients" aria-label="Agents who will respond">
      <span className="work-meta">To</span>{recipients.map((agent) => <span className="chat-recipient" key={agent.id}>{agent.name}</span>)}
    </div>}
    <div className="chat-composer-actions">
      <span className="chat-composer-hint work-meta">⌘/Ctrl + Enter to send</span>
      {queuedCount > 0 && <span className="work-meta" role="status">{queuedCount} queued {queuedCount === 1 ? 'run' : 'runs'}</span>}
      {canStopRunning && <ComposerPrimitive.Cancel className="action-button chat-stop-runs" disabled={stopping}>
        {stopping ? 'Stopping…' : 'Stop running agents'}
      </ComposerPrimitive.Cancel>}
      {!canStopRunning && queuedCount > 0 && <button className="action-button chat-stop-runs" type="button" disabled={stopping}
        onClick={onStopQueued}>Cancel queued runs</button>}
      {agents.length > 0 && <button type="button" className="action-button" aria-expanded={showPicker}
        onClick={() => {
          if (showPicker) { setPicker(false); setCaret(0) }
          else setPicker(true)
        }}>Mention agent</button>}
      <ComposerPrimitive.Send className="primary-button">{sending ? 'Sending…' : 'Send'}</ComposerPrimitive.Send>
    </div>
  </ComposerPrimitive.Root>
}
