import { Children, memo, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react'
import Markdown from 'react-markdown'
import { createChatThread, postTaskComment, sendChatMessage } from './api'
import { AgentAvatar } from './AgentAvatar'
import { renderActorMentions } from './ChatAgentMention'
import { ChatMarkdownLink, chatMarkdownPlugins } from './ChatMarkdown'
import { ChatVisualContent, isSupportedChatPart } from './ChatVisualContent'
import { chatPath } from './router'
import { ThreadSubscriptionPill } from './Phase4Context'
import { TaskClarificationCard } from './TaskClarificationCard'
import {
  activityFieldLabel, actorTypeLabel, agentMentionSlug, formatCooldownRemaining,
  isEndpointUnavailable, memberMentionSlug,
} from './TaskHelpers'
import { ActorGlyph } from './TaskParticipantsPanel'
import { useTaskBlackboardStream } from './useTaskBlackboardStream'
import type {
  Agent, ChatContentPart, ChatMessage, ChatParticipantAgent, CompanyMember,
  TaskBlackboardFilter, TaskBlackboardItem, TaskClarification, TaskDetail,
  TaskMentionWakeupOutcome, TaskWakeupStatus,
} from './types'
import { ActionError, Badge, codeDate, labelFor, LoadError, WorkspaceLink } from './WorkspaceControls'
import { errorMessage } from './workspaceData'

const filters: Array<{ id: TaskBlackboardFilter; label: string }> = [
  { id: 'ALL', label: 'All' },
  { id: 'DISCUSSION', label: 'Discussion' },
  { id: 'CLARIFICATIONS', label: 'Clarifications' },
  { id: 'HISTORY', label: 'History' },
]

type MentionCandidate =
  | { kind: 'AGENT'; id: string; slug: string; label: string; meta: string; status: Agent['status']; agent: Agent }
  | { kind: 'USER'; id: string; slug: string; label: string; meta: string; member: CompanyMember }

function makeRequestId(): string {
  return typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `bb-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

function toParticipantAgent(agent: Agent): ChatParticipantAgent {
  return {
    id: agent.id,
    name: agent.name,
    slug: agentMentionSlug(agent),
    jobTitle: agent.jobTitle,
    status: agent.status,
    avatarCharacterVersion: agent.characterVersion,
    avatarPaletteId: agent.paletteId,
  }
}

const TaskDiscussionText = memo(function TaskDiscussionText({ text, agents, members }: { text: string; agents: ChatParticipantAgent[]; members: CompanyMember[] }) {
  const components = useMemo(() => {
    const mentions = (children: ReactNode) => Children.map(children, (child) =>
      typeof child === 'string' && child.includes('@') ? renderActorMentions(child, agents, members) : child)
    return {
      a: ChatMarkdownLink,
      img: () => null,
      p: ({ children }: { children?: ReactNode }) => <p>{mentions(children)}</p>,
      li: ({ children }: { children?: ReactNode }) => <li>{mentions(children)}</li>,
      td: ({ children }: { children?: ReactNode }) => <td>{mentions(children)}</td>,
    }
  }, [agents, members])
  return <div className="chat-markdown">
    <Markdown remarkPlugins={chatMarkdownPlugins} skipHtml components={components}>{text}</Markdown>
  </div>
})

function wakeupOutcomeText(outcome: TaskMentionWakeupOutcome): string | null {
  switch (outcome.suppressionReason) {
    case 'AGENT_NOT_ACTIVE':
    case 'AGENT_PAUSED': return `${outcome.agentName} is paused or unavailable and will not auto-reply.`
    case 'DELEGATION_HOP_LIMIT_REACHED': return `Auto-wake for ${outcome.agentName} was skipped because the handoff limit was reached.`
    case 'DELEGATION_CYCLE_GUARD': return `Auto-wake for ${outcome.agentName} was skipped to prevent a delegation loop.`
    case 'TERMINAL_TASK': return `Task is closed, so ${outcome.agentName} was not automatically woken.`
    case 'SELF_COMMENT_SUPPRESSED':
    case 'SAME_ACTIVE_RUN_SUPPRESSED': return null
  }
  switch (outcome.status) {
    case 'PAUSED':
      return `${outcome.agentName} is paused and will not auto-reply.`
    case 'THROTTLED':
      return outcome.eligibleAt
        ? `${outcome.agentName} is waiting on cooldown (next retry in ${formatCooldownRemaining(outcome.eligibleAt)}).`
        : `Automatic wakeups for ${outcome.agentName} are paused during cooldown.`
    case 'CYCLE_BLOCKED':
      return `Auto-wake for ${outcome.agentName} was skipped to prevent a delegation loop.`
    case 'COALESCED':
      return `${outcome.agentName} already has a queued wakeup — your message was combined into it.`
    case 'TERMINAL_TASK':
      return `Task is closed, so ${outcome.agentName} was not automatically woken.`
    case 'CANCELLED': return `Automatic wakeup for ${outcome.agentName} was skipped.`
    case 'SELF_SUPPRESSED':
    case 'TRIGGERED':
    case 'DISPATCHED':
    case 'PENDING':
      return null
  }
}

export function TaskBlackboard({
  token,
  companyId,
  task,
  agents,
  members,
  clarifications: externalClarifications,
  refreshTrigger = 0,
  onWakeupStatus,
  onClarificationChanged,
  onClarificationResolved,
  onTaskChanged,
}: {
  token: string
  companyId: string
  task: TaskDetail
  agents: Agent[]
  members: CompanyMember[]
  clarifications: TaskClarification[]
  refreshTrigger?: number
  onWakeupStatus: (status: TaskWakeupStatus | null) => void
  onClarificationChanged: (clarification: TaskClarification) => void
  onClarificationResolved: (updated: TaskClarification) => void
  onTaskChanged: () => void
}) {
  const [filter, setFilter] = useState<TaskBlackboardFilter>('ALL')
  const {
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
    reconnect,
    reload,
    loadOlder,
  } = useTaskBlackboardStream({
    token,
    companyId,
    task,
    filter,
    refreshTrigger,
    onWakeupStatus,
    onClarificationChanged,
    onTaskChanged,
  })

  const [draft, setDraft] = useState('')
  const [replyTo, setReplyTo] = useState<ChatMessage | null>(null)
  const [sending, setSending] = useState(false)
  const [sendError, setSendError] = useState('')
  const [wakeupNotices, setWakeupNotices] = useState<string[]>([])
  const [pickerOpen, setPickerOpen] = useState(false)
  const [activeOption, setActiveOption] = useState(0)
  const [caret, setCaret] = useState(0)

  const inputRef = useRef<HTMLTextAreaElement>(null)
  const pickerId = useId()
  const requestRef = useRef<{ id: string; key: string }>(null)
  const sendingRef = useRef(false)

  const mentionAgents = useMemo(() => agents.map(toParticipantAgent), [agents])
  const mentionCandidates = useMemo<MentionCandidate[]>(() => {
    const agentList: MentionCandidate[] = agents
      .filter((a) => a.status !== 'ARCHIVED')
      .map((agent) => ({
        kind: 'AGENT',
        id: agent.id,
        slug: agentMentionSlug(agent),
        label: agent.name,
        meta: `${agent.jobTitle} · ${agent.status === 'ACTIVE' ? 'Active' : 'Paused'}`,
        status: agent.status,
        agent,
      }))
    const userList: MentionCandidate[] = members.map((member) => ({
      kind: 'USER',
      id: member.userId,
      slug: memberMentionSlug(member),
      label: member.displayName,
      meta: member.email,
      member,
    }))
    return [...agentList, ...userList]
  }, [agents, members])

  const match = /(?:^|[\s([{])@([\p{L}\p{N}_-]*)$/u.exec(draft.slice(0, caret))
  const query = match?.[1]?.toLowerCase()
  const filteredCandidates = useMemo(() => {
    if (!query) return mentionCandidates
    return mentionCandidates.filter((c) =>
      c.slug.includes(query) || c.label.toLowerCase().includes(query) || c.meta.toLowerCase().includes(query),
    )
  }, [mentionCandidates, query])

  const showPicker = (pickerOpen || query !== undefined) && mentionCandidates.length > 0

  useEffect(() => setActiveOption(0), [query, pickerOpen])

  function insertMention(candidate: MentionCandidate) {
    const start = inputRef.current?.selectionStart ?? draft.length
    const end = inputRef.current?.selectionEnd ?? start
    const prefix = draft.slice(0, start)
    const fragment = /@[\p{L}\p{N}_-]*$/u.exec(prefix)
    const before = match && fragment ? prefix.slice(0, fragment.index) : prefix
    const separator = before && !/\s$/.test(before) ? ' ' : ''
    const insertion = `${before}${separator}@${candidate.slug} `
    const trailing = match ? /^[\p{L}\p{N}_-]*/u.exec(draft.slice(start))?.[0].length ?? 0 : 0
    const next = insertion + draft.slice(Math.max(end, start + trailing))
    setDraft(next)
    setPickerOpen(false)
    setCaret(insertion.length)
    requestAnimationFrame(() => {
      inputRef.current?.focus()
      inputRef.current?.setSelectionRange(insertion.length, insertion.length)
    })
  }

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault()
    const body = draft.trim()
    if (!body || sendingRef.current) return
    sendingRef.current = true
    setSending(true)
    setSendError('')
    setWakeupNotices([])

    const mentionedTokens = new Set(
      Array.from(body.matchAll(/(?:^|[\s([{])@([\p{L}\p{N}_-]+)/gu), (m) => m[1].toLowerCase()),
    )
    const targetAgentIds = mentionCandidates
      .filter((c): c is Extract<MentionCandidate, { kind: 'AGENT' }> => c.kind === 'AGENT' && mentionedTokens.has(c.slug))
      .map((c) => c.id)
    const targetUserIds = mentionCandidates
      .filter((c): c is Extract<MentionCandidate, { kind: 'USER' }> => c.kind === 'USER' && mentionedTokens.has(c.slug))
      .map((c) => c.id)
    const requestKey = JSON.stringify([body, replyTo?.id, targetAgentIds, targetUserIds])
    if (requestRef.current?.key !== requestKey) requestRef.current = { id: makeRequestId(), key: requestKey }
    const clientRequestId = requestRef.current.id

    try {
      let userMessage: ChatMessage
      let outcomes: TaskMentionWakeupOutcome[] = []

      try {
        const commentRes = await postTaskComment(token, companyId, task.id, {
          body,
          ...(targetAgentIds.length ? { mentionAgentIds: targetAgentIds } : {}),
          ...(targetUserIds.length ? { mentionUserIds: targetUserIds } : {}),
          ...(replyTo ? { replyToMessageId: replyTo.id } : {}),
          clientRequestId,
        })
        if (commentRes.threadId) setThreadId(commentRes.threadId)
        userMessage = commentRes.message
        outcomes = commentRes.wakeups ?? []
      } catch (commentErr) {
        if (!isEndpointUnavailable(commentErr)) throw commentErr

        let activeThread = threadId
        if (!activeThread) {
          const created = await createChatThread(token, companyId, {
            threadKind: 'TASK_THREAD',
            title: `${task.issueKey}: ${task.title}`,
            taskId: task.id,
            reuseExisting: true,
          })
          activeThread = created.id
          setThreadId(created.id)
        }

        const result = await sendChatMessage(token, companyId, activeThread, {
          body,
          ...(targetAgentIds.length ? { targetAgentIds } : {}),
          ...(targetUserIds.length ? { targetUserIds } : {}),
          ...(replyTo ? { replyToMessageId: replyTo.id } : {}),
          clientRequestId,
        })
        userMessage = result.userMessage
        outcomes = result.wakeupOutcomes ?? []
      }

      requestRef.current = null
      setDraft('')
      setReplyTo(null)
      setPickerOpen(false)
      setSseMessages((prev) => prev.some((m) => m.id === userMessage.id) ? prev : [...prev, userMessage])

      const notices = outcomes
        .map(wakeupOutcomeText)
        .filter((text): text is string => Boolean(text))
      // Also surface clear notice if a paused agent was explicitly mentioned and backend didn't emit wakeupOutcomes yet
      if (notices.length === 0 && targetAgentIds.length > 0 && task.status !== 'DONE' && task.status !== 'CANCELLED') {
        for (const id of targetAgentIds) {
          const agent = agents.find((a) => a.id === id)
          if (agent && agent.status === 'PAUSED') {
            notices.push(`${agent.name} is paused and will not auto-reply.`)
          }
        }
      }
      setWakeupNotices(notices)
      onTaskChanged()
    } catch (err) {
      setSendError(errorMessage(err))
    } finally {
      sendingRef.current = false
      setSending(false)
    }
  }

  const timelineItems = useMemo(() => {
    const byId = new Map<string, TaskBlackboardItem>()
    const seenMessageIds = new Set<string>()
    const seenClarificationIds = new Set<string>()
    const seenActivityIds = new Set<string>()
    const clarificationById = new Map(externalClarifications.map((c) => [c.id, c]))

    for (const item of items) {
      if (item.kind === 'MESSAGE') {
        seenMessageIds.add(item.message.id)
        byId.set(item.id, item)
      } else if (item.kind === 'CLARIFICATION') {
        seenClarificationIds.add(item.clarification.id)
        const latestClar = clarificationById.get(item.clarification.id) ?? item.clarification
        byId.set(item.id, { ...item, clarification: latestClar })
      } else {
        seenActivityIds.add(item.activity.id)
        byId.set(item.id, item)
      }
    }

    if (filter === 'ALL' || filter === 'HISTORY') {
      for (const activity of sseActivity) {
        if (!seenActivityIds.has(activity.id)) byId.set(activity.id, { id: activity.id, kind: 'ACTIVITY', createdAt: activity.createdAt, activity })
      }
    }

    if (filter === 'ALL' || filter === 'DISCUSSION') {
      for (const msg of sseMessages) {
        if (!seenMessageIds.has(msg.id)) {
          seenMessageIds.add(msg.id)
          byId.set(`msg-${msg.id}`, { id: `msg-${msg.id}`, kind: 'MESSAGE', createdAt: msg.createdAt, message: msg })
        }
      }
    }

    if (filter === 'ALL' || filter === 'DISCUSSION' || filter === 'CLARIFICATIONS') {
      for (const clar of externalClarifications) {
        if (!seenClarificationIds.has(clar.id)) {
          seenClarificationIds.add(clar.id)
          byId.set(`clar-${clar.id}`, { id: `clar-${clar.id}`, kind: 'CLARIFICATION', createdAt: clar.createdAt, clarification: clar })
        }
      }
    }

    const filtered = Array.from(byId.values()).filter((item) => {
      if (filter === 'HISTORY') return item.kind === 'ACTIVITY'
      if (filter === 'CLARIFICATIONS') return item.kind === 'CLARIFICATION'
      if (filter === 'DISCUSSION') return item.kind === 'MESSAGE' || item.kind === 'CLARIFICATION'
      return true
    })

    return filtered.sort((a, b) => {
      const timeCmp = a.createdAt.localeCompare(b.createdAt)
      if (timeCmp !== 0) return timeCmp
      const seqA = a.kind === 'MESSAGE' ? a.message.seq : a.kind === 'ACTIVITY' ? a.activity.seq : 0
      const seqB = b.kind === 'MESSAGE' ? b.message.seq : b.kind === 'ACTIVITY' ? b.activity.seq : 0
      return seqA - seqB
    })
  }, [externalClarifications, filter, items, sseActivity, sseMessages])

  const messagesById = useMemo(() => {
    const map = new Map<string, ChatMessage>()
    for (const item of timelineItems) {
      if (item.kind === 'MESSAGE') map.set(item.message.id, item.message)
    }
    return map
  }, [timelineItems])

  const terminalTask = task.status === 'DONE' || task.status === 'CANCELLED'
  const visibleRuns = filter === 'ALL' || filter === 'DISCUSSION' ? liveRuns : []

  return (
    <section className="work-panel work-stack task-blackboard" aria-labelledby="task-blackboard-heading">
      <div className="work-heading">
        <div className="work-actions">
          <h2 id="task-blackboard-heading">Task blackboard</h2>
          {liveState === 'live' && <span className="work-meta">Live</span>}
          {liveState === 'reconnecting' && <span className="work-meta" role="status">Reconnecting…</span>}
          {liveState === 'offline' && <span className="work-meta" role="status">Live updates unavailable</span>}
          {liveState === 'offline' && <button type="button" className="action-button" onClick={() => {
            onTaskChanged()
            reconnect()
          }}>Reconnect live updates</button>}
        </div>
        <div className="task-filter-pills" role="group" aria-label="Filter blackboard">
          {filters.map((f) => (
            <button
              key={f.id}
              type="button"
              className="task-pill-button"
              aria-pressed={filter === f.id}
              onClick={() => setFilter(f.id)}
            >
              {f.label}
            </button>
          ))}
        </div>
      </div>

      <ThreadSubscriptionPill token={token} companyId={companyId} scope="tasks" id={task.id}
        agents={agents} live={sending || Boolean(task.activeRunId) || liveRuns.length > 0} revision={refreshTrigger} />
      {loading && <p role="status" className="work-meta">Loading task stream…</p>}
      {Boolean(error) && <LoadError error={error} onRetry={reload} />}

      {!loading && !error && timelineItems.length === 0 && visibleRuns.length === 0 && (
        <p className="work-meta">
          {filter === 'ALL'
            ? 'No comments or activity yet. Post an update or @mention an agent or teammate below.'
            : `No ${filter.toLowerCase()} entries yet.`}
        </p>
      )}

      {!loading && !error && (timelineItems.length > 0 || visibleRuns.length > 0) && (
        <ol className="task-blackboard-stream">
          {timelineItems.map((item) => {
            if (item.kind === 'ACTIVITY') {
              const entry = item.activity
              return (
                <li key={item.id} className="task-timeline__item task-blackboard-activity">
                  <div className="task-timeline__avatar">
                    <ActorGlyph
                      type={entry.actorType}
                      name={entry.actorDisplayName}
                      agentId={entry.actorAgentId}
                      characterVersion={entry.actorAvatarCharacterVersion}
                      paletteId={entry.actorAvatarPaletteId}
                      size={24}
                    />
                  </div>
                  <div className="task-timeline__content">
                    <div className="task-timeline__meta">
                      <strong>{entry.actorDisplayName}</strong>
                      <span className="work-badge">{actorTypeLabel(entry.actorType)}</span>
                      <span>{entry.summary}</span>
                      <time className="work-meta task-timeline__time" dateTime={entry.createdAt}>
                        {codeDate(entry.createdAt)}
                      </time>
                    </div>
                    {entry.changes.length > 0 && (
                      <ul className="task-diff-list" aria-label="Changed fields">
                        {entry.changes.map((change, idx) => (
                          <li key={`${entry.id}-c-${idx}`} className="task-diff-chip">
                            <span className="task-diff-chip__field">{activityFieldLabel(change.field)}:</span>
                            <span className="task-diff-chip__from">{change.fromLabel ?? 'None'}</span>
                            <span aria-hidden="true">→</span>
                            <span className="task-diff-chip__to">{change.toLabel ?? 'None'}</span>
                          </li>
                        ))}
                      </ul>
                    )}
                  </div>
                </li>
              )
            }

            if (item.kind === 'CLARIFICATION') {
              return (
                <li key={item.id} className="task-blackboard-clarification">
                  <TaskClarificationCard
                    token={token}
                    companyId={companyId}
                    taskId={task.id}
                    clarification={item.clarification}
                    compact
                    onResolved={onClarificationResolved}
                  />
                </li>
              )
            }

            const msg = item.message
            const agentMatch = msg.senderAgentId ? agents.find((a) => a.id === msg.senderAgentId) : undefined
            const parentMsg = msg.replyToMessageId ? messagesById.get(msg.replyToMessageId) : undefined
            const parts = Array.isArray(msg.contentParts) && msg.contentParts.length > 0 && msg.contentParts.every((p) => isSupportedChatPart(p))
              ? msg.contentParts
              : []
            const isSystem = msg.senderKind === 'SYSTEM'
            const actorType = msg.senderKind === 'AGENT' ? 'AGENT' : msg.senderKind === 'SYSTEM' ? 'SYSTEM' : 'USER'

            return (
              <li
                key={item.id}
                id={`task-msg-${msg.id}`}
                className={`task-blackboard-message${isSystem ? ' is-system' : ''}`}
                data-sender={msg.senderKind}
              >
                {!isSystem && (
                  <header className="task-blackboard-message__header">
                    <div className="task-inline-actor">
                      <ActorGlyph
                        type={actorType}
                        name={msg.senderDisplayName}
                        agentId={msg.senderAgentId}
                        characterVersion={agentMatch?.characterVersion}
                        paletteId={agentMatch?.paletteId}
                        size={26}
                      />
                      <strong>{msg.senderDisplayName}</strong>
                      <span className="work-badge">{actorTypeLabel(actorType)}</span>
                    </div>
                    <time className="work-meta" dateTime={msg.createdAt}>{codeDate(msg.createdAt)}</time>
                  </header>
                )}

                {parentMsg && (
                  <a
                    className="chat-reply-reference"
                    href={`#task-msg-${parentMsg.id}`}
                    onClick={(event) => {
                      event.preventDefault()
                      document.getElementById(`task-msg-${parentMsg.id}`)?.scrollIntoView?.({ block: 'center' })
                    }}
                  >
                    In reply to {parentMsg.senderDisplayName}
                  </a>
                )}

                {isSystem ? (
                  <p className="work-warning work-prose" role="status">{msg.bodyText}</p>
                ) : parts.length > 0 ? (
                  <div className="work-stack">
                    {!parts.some((p) => p.type === 'text') && msg.bodyText.trim() && (
                      <TaskDiscussionText text={msg.bodyText} agents={mentionAgents} members={members} />
                    )}
                    {parts.map((part: ChatContentPart) => part.type === 'text'
                      ? <TaskDiscussionText key={part.id} text={String(part.data.text)} agents={mentionAgents} members={members} />
                      : <ChatVisualContent key={part.id} part={part} />)}
                  </div>
                ) : (
                  <TaskDiscussionText text={msg.bodyText} agents={mentionAgents} members={members} />
                )}

                {!isSystem && (
                  <div className="work-actions task-blackboard-message__actions">
                    <button
                      type="button"
                      className="text-button"
                      onClick={() => {
                        setReplyTo(msg)
                        inputRef.current?.focus()
                      }}
                    >
                      Reply
                    </button>
                    {threadId && (
                      <WorkspaceLink className="text-button" href={chatPath(companyId, threadId, msg.id)}>
                        Open in Chat
                      </WorkspaceLink>
                    )}
                  </div>
                )}
              </li>
            )
          })}

          {visibleRuns.map((run) => {
            const text = Object.keys(run.chunks).map(Number).sort((a, b) => a - b).map((seq) => run.chunks[seq]).join('')
            const streamedParts = Object.values(run.parts)
              .filter((p) => p.state !== 'FAILED' && isSupportedChatPart(p.part))
              .sort((a, b) => a.order - b.order)
            const agentMatch = agents.find((a) => a.id === run.agentId)
            return (
              <li key={`live-${run.runId}`} className="task-blackboard-message is-streaming">
                <header className="task-blackboard-message__header">
                  <div className="task-inline-actor">
                    <ActorGlyph
                      type="AGENT"
                      name={run.agentName}
                      agentId={run.agentId}
                      characterVersion={agentMatch?.characterVersion}
                      paletteId={agentMatch?.paletteId}
                      size={26}
                    />
                    <strong>{run.agentName}</strong>
                    <Badge value={run.status === 'RUNNING' ? 'Writing…' : labelFor(run.status)} />
                  </div>
                </header>
                {text && <p className="work-prose">{text}</p>}
                {streamedParts.map((entry) => <ChatVisualContent key={entry.part.id} part={entry.part} />)}
              </li>
            )
          })}
        </ol>
      )}

      {hasMore && (
        <div>
          <button type="button" className="action-button" disabled={loadingMore} onClick={() => void loadOlder()}>
            {loadingMore ? 'Loading older entries…' : 'Load older activity'}
          </button>
        </div>
      )}

      <form className="work-form task-blackboard-composer" onSubmit={(event) => void handleSubmit(event)}>
        {terminalTask && (
          <p className="work-meta">
            This task is {task.status === 'DONE' ? 'done' : 'cancelled'}. Comments are saved without waking agents unless you reopen the task.
          </p>
        )}

        {replyTo && (
          <div className="chat-composer-reply">
            <div>
              <span className="work-meta">Replying to {replyTo.senderDisplayName}</span>
              <p>{replyTo.bodyText}</p>
            </div>
            <button type="button" className="action-button" onClick={() => setReplyTo(null)}>
              Cancel reply
            </button>
          </div>
        )}

        <label>
          Add comment
          <textarea
            ref={inputRef}
            rows={3}
            maxLength={32000}
            value={draft}
            placeholder="Write an update or type @ to mention an agent or teammate…"
            role="combobox"
            aria-autocomplete="list"
            aria-controls={showPicker ? pickerId : undefined}
            aria-expanded={showPicker}
            aria-activedescendant={showPicker && filteredCandidates.length ? `${pickerId}-${activeOption}` : undefined}
            onSelect={(event) => setCaret(event.currentTarget.selectionStart)}
            onChange={(event) => {
              setDraft(event.target.value)
              setCaret(event.target.selectionStart)
            }}
            onKeyDown={(event) => {
              if (event.nativeEvent.isComposing) return
              if (showPicker && filteredCandidates.length && ['ArrowDown', 'ArrowUp'].includes(event.key)) {
                event.preventDefault()
                setActiveOption((c) => (c + (event.key === 'ArrowDown' ? 1 : -1) + filteredCandidates.length) % filteredCandidates.length)
              } else if (showPicker && filteredCandidates.length && event.key === 'Enter' && !event.shiftKey) {
                event.preventDefault()
                insertMention(filteredCandidates[activeOption] ?? filteredCandidates[0])
              } else if (event.key === 'Escape' && showPicker) {
                event.preventDefault()
                setPickerOpen(false)
              } else if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
                event.preventDefault()
                event.currentTarget.form?.requestSubmit()
              }
            }}
          />
        </label>

        {showPicker && (
          <div className="task-mention-popover" id={pickerId} role="listbox" aria-label="Mention an agent or person">
            {filteredCandidates.length === 0 ? (
              <p className="work-meta">No matching agents or teammates</p>
            ) : (
              filteredCandidates.map((candidate, idx) => (
                <button
                  key={`${candidate.kind}:${candidate.id}`}
                  id={`${pickerId}-${idx}`}
                  type="button"
                  role="option"
                  className="task-mention-option"
                  aria-selected={idx === activeOption}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={() => insertMention(candidate)}
                >
                  {candidate.kind === 'AGENT' ? (
                    <AgentAvatar
                      agent={{ id: candidate.agent.id, characterVersion: candidate.agent.characterVersion, paletteId: candidate.agent.paletteId }}
                      size={22}
                    />
                  ) : (
                    <ActorGlyph type="USER" name={candidate.label} size={22} />
                  )}
                  <span className="task-mention-option__name">
                    <strong>{candidate.label}</strong>
                    <small>@{candidate.slug}</small>
                  </span>
                  <span className="work-meta">{candidate.kind === 'AGENT' ? candidate.meta : 'Person'}</span>
                </button>
              ))
            )}
          </div>
        )}

        <ActionError message={sendError} />
        {wakeupNotices.length > 0 && (
          <div className="work-warning" role="status">
            {wakeupNotices.map((msg, idx) => <p key={idx}>{msg}</p>)}
          </div>
        )}

        <div className="work-actions task-blackboard-composer__actions">
          {mentionCandidates.length > 0 && (
            <button
              type="button"
              className="action-button"
              aria-expanded={showPicker}
              onClick={() => setPickerOpen((open) => !open)}
            >
              Mention
            </button>
          )}
          <span className="work-meta task-composer-hint">⌘/Ctrl + Enter to post</span>
          <button type="submit" className="primary-button" disabled={!draft.trim() || sending}>
            {sending ? 'Posting…' : 'Post comment'}
          </button>
        </div>
      </form>
    </section>
  )
}
