import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import {
  ActionBarPrimitive, AssistantRuntimeProvider, ComposerPrimitive, MessageNotSentError, MessagePrimitive, ThreadPrimitive,
  useAui, useAuiState, useExternalStoreRuntime, type ThreadMessageLike,
} from '@assistant-ui/react'
import {
  ApiError, cancelChatRuns, cancelRun, createChatThread, fetchAgents, fetchChatThread, fetchChatThreads, sendChatMessage, turnMessageIntoTask,
} from './api'
import { useChatThread, type LiveChatRun } from './chatData'
import { ChatAgentAvatar, ChatToolSummary, ChatTraces } from './ChatTraces'
import { ChatMarkdown } from './ChatMarkdown'
import { chatPath, navigateTo, taskPath } from './router'
import type { Agent, AgentTraceSpan, ChatMessage, ChatParticipantAgent, ChatThreadDetail, ChatThreadSummary } from './types'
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

function convertMessage(row: ChatRow): ThreadMessageLike {
  if ('live' in row) return {
    id: `live-${row.live.runId}`, role: 'assistant', content: Object.values(row.live.chunks).join(''), status: { type: 'running' },
  }
  const { message } = row
  return {
    id: message.id, role: message.senderKind === 'AGENT' ? 'assistant' : message.senderKind === 'HUMAN' ? 'user' : 'system',
    createdAt: new Date(message.createdAt), content: message.bodyText,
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
  const rows: ChatRow[] = [...data.messages.map((message) => ({ message })), ...data.liveRuns.map((live) => ({ live }))]
  const rowsById = new Map(rows.map((row) => [convertMessage(row).id, row]))
  const runtime = useExternalStoreRuntime<ChatRow>({
    messages: rows, convertMessage, isRunning: running, isSendDisabled: !data.historyReady || sending || paused,
    onCancel: () => stopRuns(),
    onNew: async (message) => {
      const body = message.content.filter((part) => part.type === 'text').map((part) => part.text).join('\n').trim()
      if (!body || sendingRef.current) throw new MessageNotSentError()
      sendingRef.current = true
      setSending(true)
      setSendError('')
      const mentions = new Set(Array.from(body.matchAll(/(?:^|[\s([{])@([\p{L}\p{N}_-]+)/gu), (match) => match[1].toLowerCase()))
      const targetAgentIds = choices.filter((agent) => mentions.has(agent.slug.toLowerCase())).map((agent) => agent.id)
      try {
        const result = await sendChatMessage(token, companyId, thread.id, {
          body, ...(targetAgentIds.length ? { targetAgentIds } : {}),
          ...(replyTo ? { replyToMessageId: replyTo.id } : {}),
        })
        data.addMessage(result.userMessage)
        data.addTriggeredRuns(result.triggeredRuns)
        data.refreshTraces()
        setReplyTo(undefined)
      } catch (error) {
        const message = errorMessage(error)
        setSendError(message)
        throw new MessageNotSentError(message)
      } finally {
        sendingRef.current = false
        setSending(false)
      }
    },
  })

  return <section className="chat-detail" data-trace-view={traceView}>
    <header className="chat-conversation-header">
      <div>
        <h2>{thread.title}</h2>
        {agents.length > 0 && <p className="work-meta">{thread.threadKind === 'AGENT_DM'
          ? 'Direct message' : agents.map((agent) => agent.name).join(' · ')}</p>}
      </div>
      <button className="action-button chat-desktop-trace" type="button" aria-controls={traceId} aria-expanded={traceView !== 'conversation'}
        onClick={() => setTraceView(traceView === 'conversation' ? 'traces' : 'conversation')}>
        {traceView === 'conversation' ? 'Show traces' : 'Hide traces'}
      </button>
      <button className="action-button chat-mobile-trace" type="button" aria-controls={traceId} aria-expanded={traceView === 'traces'}
        onClick={() => setTraceView(traceView === 'traces' ? 'conversation' : 'traces')}>
        {traceView === 'traces' ? 'Back to messages' : 'Agent traces'}
      </button>
    </header>
    <div className="chat-conversation">
      <AssistantRuntimeProvider runtime={runtime}>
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
              return row && <ChatBubble row={row} agents={agents} messages={data.messages} traces={data.traces ?? []}
                companyId={companyId} threadId={thread.id} highlighted={message.id === messageId}
                stopping={stopping} onStop={(run) => void stopRuns(run)}
                onReply={setReplyTo} onTrace={(runId) => {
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

function ChatBubble({ row, agents, messages, traces, companyId, threadId, highlighted, stopping, onStop, onCreateTask, onReply, onTrace }: {
  row: ChatRow; agents: ChatParticipantAgent[]; messages: ChatMessage[]; traces: AgentTraceSpan[]
  companyId: string; threadId: string; highlighted: boolean
  stopping: boolean; onStop: (run: LiveChatRun) => void
  onCreateTask: (message: ChatMessage) => void; onReply: (message: ChatMessage) => void; onTrace: (runId: string) => void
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
        message?.senderKind === 'HUMAN' ? undefined : { Text: ChatMarkdown }
      } /></div>}
    {live?.tools.map((tool, index) => <ChatToolSummary key={index} tool={tool} />)}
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
  const [activeOption, setActiveOption] = useState(0)
  const [draftReady, setDraftReady] = useState(false)
  const draftKey = `shiftwork:chat-draft:${companyId}:${threadId}`
  const match = /(?:^|[\s([{])@([\p{L}\p{N}_-]*)$/u.exec(text.slice(0, caret))
  const query = match?.[1]?.toLowerCase()
  const candidates = query === undefined || picker ? agents : agents.filter((agent) =>
    agent.slug.toLowerCase().includes(query) || agent.name.toLowerCase().includes(query))
  const showPicker = (picker || query !== undefined) && candidates.length > 0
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

  useEffect(() => setActiveOption(0), [query, picker])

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
      aria-activedescendant={showPicker ? `${pickerId}-${activeOption}` : undefined}
      cancelOnEscape={false} addAttachmentOnPaste={false}
      onSelect={(event) => setCaret(event.currentTarget.selectionStart)}
      onChange={(event) => setCaret(event.currentTarget.selectionStart)}
      onKeyDown={(event) => {
        if (showPicker && ['ArrowDown', 'ArrowUp'].includes(event.key)) {
          event.preventDefault()
          setActiveOption((current) => (current + (event.key === 'ArrowDown' ? 1 : -1) + candidates.length) % candidates.length)
        } else if (showPicker && event.key === 'Enter' && !event.shiftKey) {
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
    {showPicker && <div className="chat-mention-list" id={pickerId} role="listbox" aria-label="Agents to mention">
      {candidates.map((agent, index) => <button key={agent.id} id={`${pickerId}-${index}`} type="button" className="action-button" role="option"
        aria-selected={index === activeOption} onMouseEnter={() => setActiveOption(index)}
        onMouseDown={(event) => event.preventDefault()} onClick={() => insertMention(agent)}>
        {agent.name} <span className="work-meta">@{agent.slug}</span>
      </button>)}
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
