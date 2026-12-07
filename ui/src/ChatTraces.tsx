import { useCallback, useEffect, useState } from 'react'
import { AgentAvatar } from './AgentAvatar'
import { fetchRunExecutionLog } from './api'
import { providerLabels } from './ConnectionSettings'
import type { AgentTraceSpan, BillingModel, ChatParticipantAgent, ToolCallTraceSummary } from './types'
import { Badge, codeDate, Dialog, labelFor, LoadError } from './WorkspaceControls'
import { useResource } from './workspaceData'

const billingLabels: Record<BillingModel, string> = {
  LOCAL_BYO: 'Local BYO', SUBSCRIPTION_ALLOWANCE: 'Subscription allowance',
  API_METERED: 'Metered API', MANUAL_UNKNOWN: 'Manual handoff',
}

export function ChatAgentAvatar({ agent, id, name }: { agent?: ChatParticipantAgent; id?: string; name: string }) {
  const avatarId = agent?.id ?? id
  return avatarId
    ? <AgentAvatar size={32} agent={{
      id: avatarId, characterVersion: agent?.avatarCharacterVersion ?? 'v1', paletteId: agent?.avatarPaletteId ?? '',
    }} />
    : <span className="chat-initial" aria-hidden="true">{name.slice(0, 1).toUpperCase()}</span>
}

export function ChatToolSummary({ tool }: { tool: ToolCallTraceSummary }) {
  const kindLabel = tool.toolKind === 'GMAIL_READONLY' ? 'Gmail' : labelFor(tool.toolKind)
  return <details className={'chat-tool-card' + (tool.allowed ? '' : ' chat-tool-card--denied')}>
    <summary className={'chat-tool' + (tool.allowed ? '' : ' work-badge--warning')}>
      <span className="chat-tool-dot" aria-hidden="true" />
      <span>{[kindLabel, tool.accountLabel, tool.allowed ? tool.summary : 'Access denied'].filter(Boolean).join(' · ')}</span>
    </summary>
    <div className="chat-tool-detail">
      <span>Action: {labelFor(tool.action)}</span>
      {tool.accountLabel && <span>Account: {tool.accountLabel}</span>}
      <span>Status: {tool.allowed ? 'Allowed' : 'Denied'}</span>
    </div>
  </details>
}

export function ChatTraces({ token, companyId, spans, agents, traceTarget, onOpenLog }: {
  token: string; companyId: string; spans: AgentTraceSpan[]; agents: ChatParticipantAgent[]
  traceTarget?: { runId: string; visit: number }
  onOpenLog?: (span: AgentTraceSpan) => void
}) {
  const [openLog, setOpenLog] = useState<AgentTraceSpan>()
  useEffect(() => {
    if (!traceTarget) return
    const target = document.getElementById(`trace-${traceTarget.runId}`)
    target?.focus({ preventScroll: true })
    target?.scrollIntoView?.({ block: 'center', inline: 'nearest' })
  }, [traceTarget])
  const byId = new Set(spans.map((span) => span.runId))
  const children = new Map<string | null, AgentTraceSpan[]>()
  for (const span of spans) {
    const parent = span.parentRunId && byId.has(span.parentRunId) ? span.parentRunId : null
    const siblings = children.get(parent) ?? []
    siblings.push(span)
    children.set(parent, siblings)
  }

  function renderBranch(parentId: string | null) {
    const branch = children.get(parentId)
    if (!branch?.length) return null
    return <ul className="trace-tree">{branch.map((span) => <li key={span.runId}>
      <article className="trace-span" id={`trace-${span.runId}`} tabIndex={-1}
        data-selected={traceTarget?.runId === span.runId || undefined}>
        <header className="chat-person">
          <ChatAgentAvatar agent={agents.find((agent) => agent.id === span.agentId)} id={span.agentId} name={span.agentName} />
          <strong>{span.agentName}</strong>
        </header>
        <div className="work-actions">
          <Badge value={labelFor(span.status)}
            tone={span.status === 'SUCCEEDED' ? 'success' : ['FAILED', 'TIMED_OUT'].includes(span.status) ? 'warning' : undefined} />
          <Badge value={span.hopDepth === 0 ? 'First run' : `Hop ${span.hopDepth}/3`} />
        </div>
        <p className="work-meta">{[providerLabels[span.provider], billingLabels[span.billingModel]].filter(Boolean).join(' · ')}</p>
        {(span.durationMs !== null || span.inputTokens !== null || span.outputTokens !== null) && <p className="work-meta">
          {[
            span.durationMs !== null && `${(span.durationMs / 1000).toLocaleString(undefined, { maximumFractionDigits: 2 })} s`,
            span.inputTokens !== null && `${span.inputTokens.toLocaleString()} in`,
            span.outputTokens !== null && `${span.outputTokens.toLocaleString()} out`,
          ].filter((item) => item !== false).join(' · ')}
          {(span.inputTokens !== null || span.outputTokens !== null) && ' tokens'}
        </p>}
        {span.toolCallsSummary.map((tool, index) => <ChatToolSummary key={index} tool={tool} />)}
        {span.failureMessage && <p className="work-warning">{span.failureMessage}</p>}
        {span.logAvailable && <button type="button" className="action-button" onClick={() => {
          if (onOpenLog) onOpenLog(span)
          else setOpenLog(span)
        }}>
          View execution log
        </button>}
      </article>
      {renderBranch(span.runId)}
    </li>)}</ul>
  }

  return <>
    {spans.length > 0 ? renderBranch(null) : <p className="work-meta">Agent runs will appear here.</p>}
    {!onOpenLog && openLog && <ExecutionLogDialog token={token} companyId={companyId} span={openLog} onClose={() => setOpenLog(undefined)} />}
  </>
}

export function ExecutionLogContent({ token, companyId, span }: {
  token: string; companyId: string; span: AgentTraceSpan
}) {
  const resource = useResource(useCallback((signal) => fetchRunExecutionLog(token, companyId, span.runId, signal), [token, companyId, span.runId]))
  return <>
    {resource.state.status === 'loading' && <p className="work-meta" role="status">Loading execution log…</p>}
    {resource.state.status === 'error' && <LoadError error={resource.state.error} onRetry={resource.reload} />}
    {resource.state.status === 'ready' && (
      !resource.state.data.storageAvailable ? <p className="work-meta">This execution log is unavailable.</p>
        : resource.state.data.entries.length === 0 ? <p className="work-meta">This run has no log entries.</p>
          : <ol className="work-list trace-log">{resource.state.data.entries.map((entry, index) =>
            <li key={index} className="work-row work-row--stack">
              <time className="work-meta" dateTime={entry.timestamp}>{codeDate(entry.timestamp)}</time>
              <p className="work-prose mono">{entry.message}</p>
            </li>)}</ol>
    )}
  </>
}

function ExecutionLogDialog({ token, companyId, span, onClose }: {
  token: string; companyId: string; span: AgentTraceSpan; onClose: () => void
}) {
  return <Dialog title={`Execution log · ${span.agentName}`} className="trace-log-drawer" onClose={onClose}>
    <ExecutionLogContent token={token} companyId={companyId} span={span} />
  </Dialog>
}
