import { useCallback } from 'react'
import { fetchReferenceGraph, fetchThreadSubscriptions } from './api'
import { PHASE4_LIVE_INTERVAL_MS, usePhase4Snapshot } from './phase4Data'
import { companyPath, taskPath } from './router'
import type { ReferenceEntityType, RouterDecision, TaskWorkProduct } from './types'
import { Badge, WorkspaceLink } from './WorkspaceControls'

export function RelatedContext({ token, companyId, rootType, rootId, live, revision, products = [], tasks = [] }: {
  token: string; companyId: string; rootType: 'TASK' | 'THREAD'; rootId: string; live?: boolean; revision?: unknown
  products?: TaskWorkProduct[]; tasks?: { id: string; issueKey: string }[]
}) {
  const load = useCallback((signal: AbortSignal) => fetchReferenceGraph(token, companyId, rootType, rootId, signal),
    [token, companyId, rootType, rootId])
  const graph = usePhase4Snapshot(load, live ? PHASE4_LIVE_INTERVAL_MS : undefined, revision)
  if (graph?.rootId !== rootId || graph.rootType !== rootType || !Array.isArray(graph.links)) return null

  const entities = new Map<string, { type: ReferenceEntityType; id: string }>()
  function add(type: ReferenceEntityType, id: string) {
    if ((type === rootType && id === rootId) || !['TASK', 'DOCUMENT', 'COMMIT', 'ARTIFACT'].includes(type)) return
    if (type === 'COMMIT' ? !/^[a-f\d]{7,64}$/i.test(id) : !/^[a-z\d_-]{1,200}$/i.test(id)) return
    entities.set(`${type}:${id}`, { type, id })
  }
  for (const link of graph.links) {
    if (link.companyId !== companyId) continue
    add(link.sourceType, link.sourceId)
    add(link.targetType, link.targetId)
  }
  if (!entities.size) return null

  return <ul className="phase4-context" aria-label="Related context">
    {Array.from(entities, ([key, { type, id }]) => {
      if (type === 'TASK') return <li key={key}><WorkspaceLink className="work-badge" href={taskPath(companyId, id)}>
        {tasks.find((task) => task.id === id)?.issueKey ?? 'Related task'}
      </WorkspaceLink></li>
      if (type === 'DOCUMENT') return <li key={key}><WorkspaceLink className="work-badge"
        href={`${companyPath(companyId, 'docs')}/${encodeURIComponent(id)}`}>Related document</WorkspaceLink></li>
      if (type === 'COMMIT') return <li key={key}><Badge value={`Commit ${id.slice(0, 8)}`} /></li>
      const product = products.find((item) => item.id === id)
      return <li key={key}><Badge value={product?.title ?? 'Related artifact'} /></li>
    })}
  </ul>
}

export function ThreadSubscriptionPill({ token, companyId, scope, id, agents, live, revision }: {
  token: string; companyId: string; scope: 'threads' | 'tasks'; id: string
  agents: { id: string; name: string }[]; live: boolean; revision?: unknown
}) {
  const load = useCallback((signal: AbortSignal) => fetchThreadSubscriptions(token, companyId, scope, id, signal),
    [token, companyId, scope, id])
  const subscriptions = usePhase4Snapshot(load, live ? PHASE4_LIVE_INTERVAL_MS : 30_000, revision)
  if (!Array.isArray(subscriptions)) return null
  const active = new Set(subscriptions.filter((subscription) => subscription.companyId === companyId &&
    subscription.mode === 'ACTIVE' &&
    (subscription.ttlExpiresAt == null || Date.parse(subscription.ttlExpiresAt) > Date.now()))
    .map((subscription) => subscription.agentId))
  if (!active.size) return null
  const names = agents.filter((agent) => active.has(agent.id)).map((agent) => agent.name)
  const label = names.length === active.size ? names.join(', ') : active.size === 1 ? 'Agent' : `${active.size} agents`
  return <div className="phase4-subscription"><Badge value={`${label} subscribed to thread`} /></div>
}

export function RouterAcknowledgment({ companyId, decisions, agents, task }: {
  companyId: string; decisions: RouterDecision[]; agents: { id: string; name: string }[]
  task?: { id: string; issueKey: string }
}) {
  const acknowledged = decisions.filter(({ action, triggeredRunId }) =>
    action === 'ANSWER_DIRECTLY' || action === 'ROUTE_TO_SUBSCRIBER' || (action === 'DISPATCH_WORKER_RUN' && triggeredRunId))
  if (!acknowledged.length) return null

  return <div className="phase4-routing" role="status">
    {acknowledged.map((decision) => {
      if (decision.action === 'ANSWER_DIRECTLY') return <p key={decision.id}>Handled directly</p>
      const agent = agents.find((item) => item.id === decision.targetAgentId)
      return <p key={decision.id}>
        {decision.action === 'ROUTE_TO_SUBSCRIBER' ? 'Routed to ' : 'Delegated to '}{agent?.name ?? 'an agent'}
        {decision.taskId && <> on <WorkspaceLink href={taskPath(companyId, decision.taskId)}>
          {task?.id === decision.taskId ? task.issueKey : 'linked task'}
        </WorkspaceLink></>}
      </p>
    })}
  </div>
}
