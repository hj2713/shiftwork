import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import {
  ActionBarPrimitive, AssistantRuntimeProvider, ComposerPrimitive, MessageNotSentError, MessagePrimitive, ThreadPrimitive,
  useAui, useAuiState, useExternalStoreRuntime, type ThreadMessageLike,
} from '@assistant-ui/react'
import {
  ApiError, cancelChatRuns, cancelRun, createChatThread, fetchAgents, fetchChatMessageReplies, fetchChatThread, fetchChatThreads, fetchRouterDecisions, fetchTask, sendChatMessage, turnMessageIntoTask, updateChatThread,
} from './api'
import { useChatThread, type LiveChatRun } from './chatData'
import { ChatAgentAvatar, ChatToolSummary, ChatTraces, ExecutionLogContent } from './ChatTraces'
import { ChatMarkdown } from './ChatMarkdown'
import { renderAgentMentions } from './ChatAgentMention'
import { ChatVisualContent, ChatVisualDataUI, isSupportedChatPart } from './ChatVisualContent'
import { LivePreview } from './DeliverableReview'
import { RelatedContext, RouterAcknowledgment, ThreadSubscriptionPill } from './Phase4Context'
import { usePhase4Snapshot } from './phase4Data'
import { chatPath, companyPath, navigateTo, taskPath } from './router'
import type { Agent, AgentTraceSpan, ChatContentPart, ChatMessage, ChatParticipantAgent, ChatThreadDetail, ChatThreadSummary, RouterDecision } from './types'
import { ActionError, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { errorMessage, useResource } from './workspaceData'

type ChatScope = { token: string; companyId: string }
type ChatTheme = 'dark' | 'light'

const CHAT_THEME_KEY = 'shiftwork:chat-theme'

function readChatTheme(): ChatTheme {
  try {
    return window.localStorage.getItem(CHAT_THEME_KEY) === 'light' ? 'light' : 'dark'
  } catch {
    return 'dark'
  }
}

export function ChatWorkspace({ token, companyId, companyName, threadId, messageId, onExitChat }: ChatScope & {
  companyName?: string
  threadId?: string
  messageId?: string
  onExitChat?: () => void
}) {
  const list = useResource(useCallback((signal) => fetchChatThreads(token, companyId, {}, signal), [token, companyId]))
  const [created, setCreated] = useState<ChatThreadDetail[]>([])
  const [renamed, setRenamed] = useState<Record<string, string>>({})
  const [latest, setLatest] = useState<Record<string, ChatMessage>>({})
  const [creating, setCreating] = useState(false)
  const [shownThreadsFor, setShownThreadsFor] = useState<string>()
  const [sidebarOpen, setSidebarOpen] = useState(true)
  const [searchQuery, setSearchQuery] = useState('')
  const [theme, setTheme] = useState<ChatTheme>(readChatTheme)
  const onLatest = useCallback((message: ChatMessage) => setLatest((current) => current[message.threadId]?.seq >= message.seq
    ? current : { ...current, [message.threadId]: message }), [])
  const threadsPanelId = useId()
  const showThreads = !threadId || shownThreadsFor === threadId
  const stored = list.state.status === 'ready' ? list.state.data : []
  const threads = [...created, ...stored.filter((thread) => !created.some((item) => item.id === thread.id))]
    .map((thread) => renamed[thread.id] ? { ...thread, title: renamed[thread.id] } : thread)
  threads.sort((a, b) => (latest[b.id]?.createdAt ?? b.updatedAt).localeCompare(latest[a.id]?.createdAt ?? a.updatedAt))
  const normalizedQuery = searchQuery.trim().toLowerCase()
  const filteredThreads = normalizedQuery
    ? threads.filter((thread) => {
      const preview = (latest[thread.id]?.bodyText ?? thread.lastMessagePreview ?? '').toLowerCase()
      return thread.title.toLowerCase().includes(normalizedQuery) || preview.includes(normalizedQuery)
    })
    : threads

  function toggleTheme() {
    setTheme((current) => {
      const next: ChatTheme = current === 'dark' ? 'light' : 'dark'
      try { window.localStorage.setItem(CHAT_THEME_KEY, next) } catch { /* ignore */ }
      return next
    })
  }

  return <section className="chat-app" data-chat-theme={theme} data-sidebar-open={sidebarOpen} aria-label="Chat workspace">
    {threadId && <div className="chat-mobile-switch" role="group" aria-label="Chat view">
      <button className="chat-icon-btn" type="button" aria-pressed={showThreads} aria-controls={threadsPanelId}
        onClick={() => setShownThreadsFor(threadId)}>Threads</button>
      <button className="chat-icon-btn" type="button" aria-pressed={!showThreads}
        onClick={() => setShownThreadsFor(undefined)}>Conversation</button>
      <button className="chat-icon-btn chat-mobile-theme" type="button" onClick={toggleTheme}
        aria-label={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}>
        {theme === 'dark' ? 'Light' : 'Dark'}
      </button>
    </div>}
    <div className="chat-shell" data-show-threads={showThreads}>
      <nav className="chat-thread-list" aria-label="Chat threads" id={threadsPanelId}>
        <div className="chat-sidebar-top">
          {onExitChat ? (
            <button type="button" className="chat-back-btn" onClick={onExitChat}>
              <span aria-hidden="true">←</span>
              <span>{companyName ? companyName : 'Workspace'}</span>
            </button>
          ) : (
            <WorkspaceLink className="chat-back-btn" href={companyPath(companyId)}>
              <span aria-hidden="true">←</span>
              <span>{companyName ? companyName : 'Workspace'}</span>
            </WorkspaceLink>
          )}
          <button type="button" className="chat-icon-btn chat-sidebar-collapse" onClick={() => setSidebarOpen(false)}
            aria-label="Collapse threads sidebar" title="Hide threads">
            <svg viewBox="0 0 20 20" width="16" height="16" fill="none" aria-hidden="true">
              <rect x="2.5" y="3.5" width="15" height="13" rx="2" stroke="currentColor" strokeWidth="1.5" />
              <path d="M7.5 3.5v13" stroke="currentColor" strokeWidth="1.5" />
            </svg>
          </button>
        </div>

        <div className="chat-sidebar-controls">
          <button className="chat-new-thread-btn" type="button" onClick={() => setCreating(true)}>
            <span aria-hidden="true">+</span>
            <span>New channel</span>
          </button>
          <div className="chat-search-box">
            <svg viewBox="0 0 20 20" width="15" height="15" fill="none" aria-hidden="true">
              <circle cx="8.75" cy="8.75" r="5.25" stroke="currentColor" strokeWidth="1.5" />
              <path d="m12.75 12.75 4 4" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
            </svg>
            <input
              type="search"
              className="chat-search-input"
              aria-label="Search threads"
              placeholder="Search threads"
              value={searchQuery}
              onChange={(event) => setSearchQuery(event.target.value)}
            />
          </div>
        </div>

        <div className="chat-sidebar-scroll">
          {list.state.status === 'loading' && <p className="work-meta chat-sidebar-status" role="status">Loading threads…</p>}
          {list.state.status === 'error' && <LoadError error={list.state.error} onRetry={list.reload} />}
          {(list.state.status === 'ready' || threads.length > 0) && <>
            <ThreadGroup title="Multi-agent channels" threads={filteredThreads.filter((item) => item.threadKind === 'COMPANY_CHANNEL')}
              companyId={companyId} activeId={threadId} latest={latest} onSelect={() => setShownThreadsFor(undefined)} />
            <ThreadGroup title="Agent DMs" threads={filteredThreads.filter((item) => item.threadKind === 'AGENT_DM')}
              companyId={companyId} activeId={threadId} latest={latest} onSelect={() => setShownThreadsFor(undefined)} />
            {filteredThreads.some((item) => item.threadKind === 'TASK_THREAD') && <ThreadGroup title="Task conversations"
              threads={filteredThreads.filter((item) => item.threadKind === 'TASK_THREAD')}
              companyId={companyId} activeId={threadId} latest={latest} onSelect={() => setShownThreadsFor(undefined)} />}
          </>}
        </div>

        <div className="chat-sidebar-footer">
          <button type="button" className="chat-theme-toggle" onClick={toggleTheme}
            aria-label={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}>
            <span aria-hidden="true">{theme === 'dark' ? '☀' : '☾'}</span>
            <span>{theme === 'dark' ? 'Light mode' : 'Dark mode'}</span>
          </button>
        </div>
      </nav>
      <div className="chat-selected">
        {threadId ? <CompanyConversation key={threadId} token={token} companyId={companyId} threadId={threadId} messageId={messageId}
          sidebarOpen={sidebarOpen} onToggleSidebar={() => setSidebarOpen((open) => !open)}
          theme={theme} onToggleTheme={toggleTheme} onExitChat={onExitChat}
          onRenamed={(id, nextTitle) => setRenamed((current) => ({ ...current, [id]: nextTitle }))}
          onLatest={onLatest} />
          : <div className="chat-empty chat-empty--welcome">
            {!sidebarOpen && <button type="button" className="chat-icon-btn chat-reopen-sidebar" onClick={() => setSidebarOpen(true)}
              aria-label="Open threads sidebar">Show threads</button>}
            <div className="chat-welcome-inner">
              <h2>How can your agents help today?</h2>
              <p>Choose a thread from the sidebar, create a multi-agent channel, or open an agent’s Chat to start a DM.</p>
              <div className="chat-welcome-actions">
                <button className="chat-suggestion-chip" type="button" onClick={() => setCreating(true)}>+ Create a channel</button>
                {threads.slice(0, 3).map((item) => (
                  <WorkspaceLink key={item.id} className="chat-suggestion-chip" href={chatPath(companyId, item.id)}>
                    {item.title}
                  </WorkspaceLink>
                ))}
              </div>
            </div>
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

function CompanyConversation({ token, companyId, threadId, messageId, sidebarOpen, onToggleSidebar, theme, onToggleTheme, onExitChat, onRenamed, onLatest }: ChatScope & {
  threadId: string; messageId?: string; sidebarOpen?: boolean; onToggleSidebar?: () => void
  theme?: ChatTheme; onToggleTheme?: () => void; onExitChat?: () => void
  onRenamed?: (threadId: string, title: string) => void; onLatest: (message: ChatMessage) => void
}) {
  const resource = useResource(useCallback((signal) => fetchChatThread(token, companyId, threadId, signal), [token, companyId, threadId]))
  if (resource.state.status === 'loading') return <p className="chat-empty" role="status">Opening conversation…</p>
  if (resource.state.status === 'error') return <LoadError error={resource.state.error} onRetry={resource.reload} />
  return <ChatConversation token={token} companyId={companyId} thread={resource.state.data} messageId={messageId}
    sidebarOpen={sidebarOpen} onToggleSidebar={onToggleSidebar} theme={theme} onToggleTheme={onToggleTheme}
    onExitChat={onExitChat} onRenamed={onRenamed} onLatest={onLatest} />
}

export function AgentDirectChat({ token, companyId, agent }: ChatScope & { agent: Agent }) {
  const agentId = agent.id
  const resource = useResource(useCallback(() =>
    createChatThread(token, companyId, { threadKind: 'AGENT_DM', primaryAgentId: agentId, reuseExisting: true }),
  [token, companyId, agentId]))
  if (resource.state.status === 'loading') return <p role="status">Opening conversation…</p>
  if (resource.state.status === 'error') return <LoadError error={resource.state.error} onRetry={resource.reload} />
  return <div className="chat-shell chat-shell--direct" data-chat-theme="light">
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

type InspectorTab = 'traces' | 'thread' | 'logs'

function ChatConversation({ token, companyId, thread, messageId, sidebarOpen, onToggleSidebar, theme, onToggleTheme, onExitChat, onRenamed, onLatest }: ChatScope & {
  thread: ChatThreadDetail; messageId?: string; sidebarOpen?: boolean; onToggleSidebar?: () => void
  theme?: ChatTheme; onToggleTheme?: () => void; onExitChat?: () => void
  onRenamed?: (threadId: string, title: string) => void; onLatest?: (message: ChatMessage) => void
}) {
  const data = useChatThread(token, companyId, thread.id)
  const [inspectorTab, setInspectorTab] = useState<InspectorTab | null>('traces')
  const [mobileInspectorOpen, setMobileInspectorOpen] = useState(false)
  const [selectedLogSpan, setSelectedLogSpan] = useState<AgentTraceSpan>()
  const [menuOpen, setMenuOpen] = useState(false)
  const [renaming, setRenaming] = useState(false)
  const [threadTitle, setThreadTitle] = useState(thread.title)
  const [renameDraft, setRenameDraft] = useState(thread.title)
  const [renameBusy, setRenameBusy] = useState(false)
  const menuRef = useRef<HTMLDivElement>(null)
  const inspectorId = useId()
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
  const [routingRevision, setRoutingRevision] = useState(0)
  const loadDecisions = useCallback((signal: AbortSignal) => fetchRouterDecisions(token, companyId, signal), [token, companyId])
  const decisions = usePhase4Snapshot(loadDecisions, undefined, routingRevision)
  const decisionsByMessage = new Map<string, RouterDecision[]>()
  if (Array.isArray(decisions)) {
    for (const decision of decisions) {
      if (decision.threadId !== thread.id || !decision.messageId || decision.action === 'IGNORE') continue
      const items = decisionsByMessage.get(decision.messageId) ?? []
      items.push(decision)
      decisionsByMessage.set(decision.messageId, items)
    }
  }
  const loadTask = useCallback((signal: AbortSignal) => thread.taskId
    ? fetchTask(token, companyId, thread.taskId, signal) : Promise.resolve(null), [token, companyId, thread.taskId])
  const relatedTask = usePhase4Snapshot(loadTask)
  const activeRuns = data.liveRuns.filter((run) => ['QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL'].includes(run.status))
  const running = activeRuns.some((run) => run.status === 'RUNNING')
  const queued = activeRuns.filter((run) => run.status !== 'RUNNING' && !run.cancelRequested)
  const canStopRunning = activeRuns.some((run) => run.status === 'RUNNING' && !run.cancelRequested)

  useEffect(() => {
    setThreadTitle(thread.title)
    setRenameDraft(thread.title)
  }, [thread.id, thread.title])

  useEffect(() => {
    if (!menuOpen) return
    function onPointerDown(event: PointerEvent) {
      if (!menuRef.current?.contains(event.target as Node)) setMenuOpen(false)
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') setMenuOpen(false)
    }
    document.addEventListener('pointerdown', onPointerDown)
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('pointerdown', onPointerDown)
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [menuOpen])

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
    if (root.id !== target.id) {
      setThreadRoot(root)
      setInspectorTab('thread')
    }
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
      setRoutingRevision((value) => value + 1)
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

  async function handleRenameSubmit(event: React.FormEvent) {
    event.preventDefault()
    const nextTitle = renameDraft.trim()
    if (!nextTitle || renameBusy || nextTitle === threadTitle) {
      setRenaming(false)
      return
    }
    setRenameBusy(true)
    try {
      const updated = await updateChatThread(token, companyId, thread.id, { title: nextTitle })
      setThreadTitle(updated.title)
      onRenamed?.(thread.id, updated.title)
      setRenaming(false)
    } catch {
      setRenaming(false)
    } finally {
      setRenameBusy(false)
    }
  }

  const activeInspector = inspectorTab !== null
  const inspectorVisibleDesktop = activeInspector
  const inspectorVisibleMobile = mobileInspectorOpen && activeInspector

  return <section className="chat-detail"
    data-inspector-open={inspectorVisibleDesktop ? 'true' : 'false'}
    data-mobile-inspector={inspectorVisibleMobile ? 'true' : 'false'}>
    <header className="chat-conversation-header">
      <div className="chat-header-left">
        {sidebarOpen === false && onToggleSidebar && (
          <button type="button" className="chat-icon-btn" onClick={onToggleSidebar} aria-label="Show threads sidebar" title="Show threads">
            <svg viewBox="0 0 20 20" width="16" height="16" fill="none" aria-hidden="true">
              <rect x="2.5" y="3.5" width="15" height="13" rx="2" stroke="currentColor" strokeWidth="1.5" />
              <path d="M7.5 3.5v13" stroke="currentColor" strokeWidth="1.5" />
            </svg>
          </button>
        )}
        <div className="chat-header-title-group">
          {renaming ? (
            <form className="chat-rename-form" onSubmit={(event) => void handleRenameSubmit(event)}>
              <input
                className="chat-rename-input"
                aria-label="Thread title"
                value={renameDraft}
                maxLength={160}
                autoFocus
                onChange={(event) => setRenameDraft(event.target.value)}
                onKeyDown={(event) => { if (event.key === 'Escape') { setRenaming(false); setRenameDraft(threadTitle) } }}
              />
              <button type="submit" className="chat-icon-btn" disabled={renameBusy}>Save</button>
              <button type="button" className="chat-icon-btn" onClick={() => { setRenaming(false); setRenameDraft(threadTitle) }}>Cancel</button>
            </form>
          ) : (
            <>
              <h2>{threadTitle}</h2>
              {agents.length > 0 && <p className="work-meta">{thread.threadKind === 'AGENT_DM'
                ? 'Direct message' : agents.map((agent) => agent.name).join(' · ')}</p>}
            </>
          )}
        </div>
      </div>

      <div className="chat-header-actions">
        <button className="chat-icon-btn chat-desktop-trace" type="button" aria-controls={inspectorId} aria-expanded={inspectorVisibleDesktop}
          onClick={() => setInspectorTab((current) => current ? null : 'traces')}>
          {inspectorVisibleDesktop ? 'Hide inspector' : 'Show inspector'}
        </button>
        <button className="chat-icon-btn chat-mobile-trace" type="button" aria-controls={inspectorId} aria-expanded={inspectorVisibleMobile}
          onClick={() => {
            if (mobileInspectorOpen) setMobileInspectorOpen(false)
            else { setInspectorTab((current) => current ?? 'traces'); setMobileInspectorOpen(true) }
          }}>
          {inspectorVisibleMobile ? 'Back to messages' : 'Agent traces'}
        </button>

        <div className="chat-menu-anchor" ref={menuRef}>
          <button type="button" className="chat-icon-btn" aria-label="Thread options" aria-expanded={menuOpen}
            onClick={() => setMenuOpen((open) => !open)}>
            ···
          </button>
          {menuOpen && (
            <div className="chat-popover-menu" role="menu" aria-label="Thread options">
              <button type="button" role="menuitem" onClick={() => { setMenuOpen(false); setRenameDraft(threadTitle); setRenaming(true) }}>
                <span>Rename thread</span>
              </button>
              {onToggleSidebar && (
                <button type="button" role="menuitem" onClick={() => { setMenuOpen(false); onToggleSidebar() }}>
                  <span>{sidebarOpen ? 'Hide threads' : 'Show threads'}</span>
                </button>
              )}
              <button type="button" role="menuitem" onClick={() => { setMenuOpen(false); setInspectorTab('traces'); setMobileInspectorOpen(true) }}>
                <span>Agent traces</span>
              </button>
              {onToggleTheme && (
                <button type="button" role="menuitem" onClick={() => { setMenuOpen(false); onToggleTheme() }}>
                  <span>{theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}</span>
                </button>
              )}
              <div className="chat-menu-divider" />
              <div className="chat-menu-shortcuts">
                <span>Send message</span><kbd>⌘/Ctrl ↵</kbd>
                <span>Mention agent</span><kbd>⌘/Ctrl M</kbd>
              </div>
            </div>
          )}
        </div>

        {onExitChat && (
          <button type="button" className="chat-icon-btn chat-exit-btn" onClick={onExitChat} aria-label="Exit full screen chat" title="Back to workspace">
            <svg viewBox="0 0 20 20" width="15" height="15" fill="none" aria-hidden="true">
              <path d="M12.5 4.5H15.5V7.5M7.5 15.5H4.5V12.5M15.5 4.5L11 9M4.5 15.5L9 11" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" />
            </svg>
          </button>
        )}
      </div>
      <div className="phase4-chat-context">
        <RelatedContext token={token} companyId={companyId} rootType="THREAD" rootId={thread.id}
          live={activeRuns.length > 0} revision={routingRevision} tasks={relatedTask ? [relatedTask] : []} />
        {thread.threadKind === 'TASK_THREAD' && <ThreadSubscriptionPill token={token} companyId={companyId}
          scope="threads" id={thread.id} agents={agents} live={sending || activeRuns.length > 0} revision={routingRevision} />}
      </div>
    </header>
    <div className="chat-conversation">
      <AssistantRuntimeProvider runtime={runtime}>
        <ChatVisualDataUI />
        <ThreadPrimitive.Root className="chat-runtime">
          <ThreadPrimitive.Viewport className="chat-messages" role="region" aria-label="Conversation messages" tabIndex={0}
            autoScroll={!messageId} scrollToBottomOnInitialize={!messageId} scrollToBottomOnThreadSwitch={!messageId}>
            {!data.historyReady && !data.historyError && <p role="status" className="work-meta chat-status-note">Loading messages…</p>}
            {data.historyError != null && <LoadError error={data.historyError} onRetry={data.retry} />}
            {data.historyReady && rows.length === 0 && (
              <ChatEmptyPrompts thread={thread} agents={agents} choices={choices} />
            )}
            <ThreadPrimitive.Messages>{({ message }) => {
              const row = rowsById.get(message.id)
              if (row && 'message' in row && row.message.replyToMessageId && loadedMessageIds.has(row.message.replyToMessageId)) return null
              return row && <ChatBubble row={row} agents={agents} messages={data.messages} traces={data.traces ?? []}
                decisions={decisionsByMessage.get(message.id)} relatedTask={relatedTask ?? undefined}
                token={token} companyId={companyId} threadId={thread.id} highlighted={message.id === messageId}
                threadOpen={!!threadRoot && 'message' in row && row.message.id === threadRoot.id}
                stopping={stopping} onStop={(run) => void stopRuns(run)}
                onReply={setReplyTo} onOpenThread={(item) => {
                  setThreadRoot(item)
                  setInspectorTab('thread')
                  setMobileInspectorOpen(true)
                }} onTrace={(runId) => {
                  setInspectorTab('traces')
                  setMobileInspectorOpen(true)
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
              setInspectorTab('traces')
              setMobileInspectorOpen(true)
              setTraceTarget((current) => ({ runId: failure.runId, visit: (current?.visit ?? 0) + 1 }))
            }}>View trace</button>
          </div>}
          <ChatComposer agents={choices} companyId={companyId} threadId={thread.id} replyTo={replyTo} running={running}
            queuedCount={queued.length} canStopRunning={canStopRunning} stopping={stopping} onStopQueued={() => void stopRuns()}
            onCancelReply={() => setReplyTo(undefined)} sending={sending} error={sendError} />
        </ThreadPrimitive.Root>
      </AssistantRuntimeProvider>
    </div>
    {activeInspector && (
      <aside className="chat-inspector" id={inspectorId} aria-label="Chat inspector">
        <div className="chat-inspector-tabs" role="tablist" aria-label="Inspector views">
          <button type="button" role="tab" aria-selected={inspectorTab === 'traces'}
            className="chat-inspector-tab" onClick={() => setInspectorTab('traces')}>
            Traces {data.traces && data.traces.length > 0 ? <span className="chat-tab-badge">{data.traces.length}</span> : null}
          </button>
          <button type="button" role="tab" aria-selected={inspectorTab === 'thread'}
            className="chat-inspector-tab" onClick={() => setInspectorTab('thread')}>
            Thread {threadRoot ? <span className="chat-tab-dot" aria-hidden="true" /> : null}
          </button>
          <button type="button" role="tab" aria-selected={inspectorTab === 'logs'}
            className="chat-inspector-tab" onClick={() => setInspectorTab('logs')}>
            Logs {selectedLogSpan ? <span className="chat-tab-dot" aria-hidden="true" /> : null}
          </button>
          <button type="button" className="chat-icon-btn chat-inspector-close" aria-label="Close inspector"
            onClick={() => { setInspectorTab(null); setMobileInspectorOpen(false) }}>
            ×
          </button>
        </div>

        <div className="chat-inspector-body">
          {inspectorTab === 'traces' && (
            <div className="trace-drawer" role="complementary" aria-label="Agent traces">
              {data.traceError != null && <LoadError error={data.traceError} onRetry={data.refreshTraces} />}
              {!data.traces && data.traceError == null && <p className="work-meta" role="status">Loading agent traces…</p>}
              {data.traces && <ChatTraces token={token} companyId={companyId} spans={data.traces} agents={agents}
                traceTarget={traceTarget} onOpenLog={(span) => {
                  setSelectedLogSpan(span)
                  setInspectorTab('logs')
                  setMobileInspectorOpen(true)
                }} />}
            </div>
          )}
          {inspectorTab === 'thread' && (
            threadRoot ? (
              <ChatReplyPane key={threadRoot.id} root={threadRoot} messages={data.messages} agents={agents} mentionableAgents={choices}
                companyId={companyId} decisionsByMessage={decisionsByMessage} relatedTask={relatedTask ?? undefined}
                highlightedMessageId={messageId} loading={replyLoading} loadError={replyLoadError}
                sending={sending} onSend={postMessage} onClose={() => { setThreadRoot(undefined); setInspectorTab('traces') }} />
            ) : (
              <div className="chat-inspector-empty">
                <p>Select <strong>Reply</strong> or <strong>Open thread</strong> on any message to view nested replies here.</p>
              </div>
            )
          )}
          {inspectorTab === 'logs' && (
            selectedLogSpan ? (
              <div className="chat-log-panel" role="region" aria-label={`Execution log · ${selectedLogSpan.agentName}`}>
                <div className="chat-log-header">
                  <div>
                    <h3>{selectedLogSpan.agentName}</h3>
                    <span className="work-meta">{labelFor(selectedLogSpan.status)}</span>
                  </div>
                  <button type="button" className="chat-icon-btn" onClick={() => setInspectorTab('traces')}>
                    ← Traces
                  </button>
                </div>
                <ExecutionLogContent token={token} companyId={companyId} span={selectedLogSpan} />
              </div>
            ) : (
              <div className="chat-inspector-empty">
                <p>Click <strong>View execution log</strong> on any trace span to inspect its output here.</p>
              </div>
            )
          )}
        </div>
      </aside>
    )}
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

function ChatEmptyPrompts({ thread, agents, choices }: {
  thread: ChatThreadDetail; agents: ChatParticipantAgent[]; choices: ChatParticipantAgent[]
}) {
  const aui = useAui()
  const leadSlug = choices[0]?.slug
  const prefix = thread.threadKind === 'COMPANY_CHANNEL' && leadSlug ? `@${leadSlug} ` : ''
  const prompts = thread.threadKind === 'COMPANY_CHANNEL'
    ? [
      { label: 'Plan next steps', text: `${prefix}Outline the next 3 concrete steps for this channel.` },
      { label: 'Summarize status', text: `${prefix}Summarize current progress and any blockers.` },
      { label: 'Delegate & review', text: `${prefix}Review our open work and suggest who should own what.` },
    ]
    : [
      { label: 'What are you working on?', text: 'What are you currently working on and what needs my input?' },
      { label: 'Draft a quick plan', text: 'Draft a step-by-step plan for our next priority.' },
      { label: 'Summarize recent activity', text: 'Summarize your recent runs and key findings.' },
    ]

  return (
    <div className="chat-empty chat-empty--conversation">
      <h3>{thread.threadKind === 'COMPANY_CHANNEL' ? 'How can your team help?' : `Start a conversation with ${agents[0]?.name ?? 'your agent'}`}</h3>
      <p>{thread.threadKind === 'COMPANY_CHANNEL'
        ? 'Mention one or more agents with @ to route work. Their responses and handoffs will appear here.'
        : 'Ask a question, share context, or request work. Replies and execution traces will appear in real time.'}</p>
      <div className="chat-suggestion-grid">
        {prompts.map((item) => (
          <button key={item.label} type="button" className="chat-suggestion-chip"
            onClick={() => aui.composer().setText(item.text)}>
            {item.label}
          </button>
        ))}
      </div>
    </div>
  )
}

function ChatBubble({ row, agents, messages, traces, token, companyId, threadId, highlighted, threadOpen, decisions, relatedTask, stopping, onStop, onCreateTask, onReply, onOpenThread, onTrace }: {
  row: ChatRow; agents: ChatParticipantAgent[]; messages: ChatMessage[]; traces: AgentTraceSpan[]
  token: string; companyId: string; threadId: string; highlighted: boolean; threadOpen: boolean
  decisions?: RouterDecision[]; relatedTask?: { id: string; issueKey: string }
  stopping: boolean; onStop: (run: LiveChatRun) => void
  onCreateTask: (message: ChatMessage) => void; onReply: (message: ChatMessage) => void
  onOpenThread: (message: ChatMessage) => void; onTrace: (runId: string) => void
}) {
  const messageRef = useRef<HTMLDivElement>(null)
  const [linkCopied, setLinkCopied] = useState(false)
  const [previewOpen, setPreviewOpen] = useState(false)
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
    {decisions?.length ? <RouterAcknowledgment companyId={companyId} decisions={decisions} agents={agents} task={relatedTask} /> : null}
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
      {message.senderKind === 'AGENT' && message.runId && (
        <button className="chat-message-action action-button" type="button" aria-expanded={previewOpen}
          onClick={() => setPreviewOpen((open) => !open)}>
          {previewOpen ? 'Hide preview' : 'Preview'}
        </button>
      )}
    </div>}
    {previewOpen && message?.runId && (
      <div className="chat-message-preview">
        <LivePreview token={token} companyId={companyId} runId={message.runId} />
      </div>
    )}
  </MessagePrimitive.Root>
}

function ChatReplyPane({ root, messages, agents, mentionableAgents, companyId, decisionsByMessage, relatedTask, highlightedMessageId, loading, loadError, sending, onSend, onClose }: {
  root: ChatMessage; messages: ChatMessage[]; agents: ChatParticipantAgent[]; mentionableAgents: ChatParticipantAgent[]
  companyId: string; decisionsByMessage: Map<string, RouterDecision[]>
  relatedTask?: { id: string; issueKey: string }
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
        {decisionsByMessage.has(message.id) && <RouterAcknowledgment companyId={companyId}
          decisions={decisionsByMessage.get(message.id)!} agents={agents} task={relatedTask} />}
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

function ChatComposer({ agents, companyId, threadId, replyTo, running, queuedCount, canStopRunning, stopping, onStopQueued, onCancelReply, sending, error }: {
  agents: ChatParticipantAgent[]; companyId: string; threadId: string; replyTo?: ChatMessage
  queuedCount: number; canStopRunning: boolean; stopping: boolean; onStopQueued: () => void
  onCancelReply: () => void; sending: boolean; error: string; running: boolean
}) {
  const aui = useAui()
  const text = useAuiState((state) => state.composer.text)
  const canSend = useAuiState((state) => state.composer.canSend)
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

  return <div className="chat-composer-shell"><ComposerPrimitive.Root className="chat-composer work-form" onSubmit={(event) => {
    if (!running) return
    event.preventDefault()
    if (canSend) aui.composer.send()
  }}>
    <ActionError message={error} />
    {replyTo && <div className="chat-composer-reply">
      <div><span className="work-meta">Replying to {replyTo.senderDisplayName}</span><p>{replyTo.bodyText}</p></div>
      <button className="action-button" type="button" onClick={onCancelReply} aria-label="Cancel reply">Remove</button>
    </div>}
    <ComposerPrimitive.Input ref={input} aria-label="Message" placeholder="Write a message" rows={2} maxRows={6} maxLength={32000}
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
        } else if (event.key === 'Enter' && !event.nativeEvent.isComposing &&
          (event.metaKey || event.ctrlKey || (running && !event.shiftKey))) {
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
      <div className="chat-composer-left">
        {agents.length > 0 && <button type="button" className="chat-composer-mention-btn" aria-label="Mention agent" aria-expanded={showPicker}
          onClick={() => {
            if (showPicker) { setPicker(false); setCaret(0) }
            else setPicker(true)
          }}><span aria-hidden="true">+ </span>Mention agent</button>}
        <span className="chat-composer-hint work-meta">⌘/Ctrl + Enter to send</span>
      </div>
      <div className="chat-composer-right">
        {queuedCount > 0 && <span className="work-meta" role="status">{queuedCount} queued {queuedCount === 1 ? 'run' : 'runs'}</span>}
        {canStopRunning && <ComposerPrimitive.Cancel className="action-button chat-stop-runs" disabled={stopping}>
          {stopping ? 'Stopping…' : 'Stop running agents'}
        </ComposerPrimitive.Cancel>}
        {!canStopRunning && queuedCount > 0 && <button className="action-button chat-stop-runs" type="button" disabled={stopping}
          onClick={onStopQueued}>Cancel queued runs</button>}
        {running ? <button type="submit" className="chat-send-btn" disabled={!canSend || sending}>{sending ? 'Sending…' : 'Send'}</button>
          : <ComposerPrimitive.Send className="chat-send-btn">{sending ? 'Sending…' : 'Send'}</ComposerPrimitive.Send>}
      </div>
    </div>
  </ComposerPrimitive.Root></div>
}
