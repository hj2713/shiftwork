import { lazy, Suspense, useCallback, useEffect, useState } from 'react'
import {
  ApiError, createAgent, createAgentInstruction, deleteAgentInstruction, fetchAgent, fetchAgentActivity,
  fetchAgentInstructions, fetchAgentOverview, fetchAgentRuns, fetchAgents, fetchApprovals, fetchCompanyConnections,
  fetchMyConnections, resolveAgentConnection, setAgentPaused, updateAgent, updateAgentInstruction,
  fetchAgentActivityCsv, fetchInstructionRevisions, restoreInstructionRevision,
} from './api'
import { AgentAvatar } from './AgentAvatar'
import { AgentBudgetTab, AgentCostsTab, costLabel } from './AgentFinance'
import { AgentMemoryTab, AgentSecretsTab } from './AgentDataTabs'
import { AgentRuntimeTab } from './AgentRuntimeTab'
import { authLabels } from './ConnectionSettings'
import { AgentToolAccess } from './PersonalTools'
import { RunWorkspaceStatus } from './RunWorkspaceStatus'
import { runAuthModeLabel } from './connectionPresentation'
import { agentPath, companyPath, navigateTo, taskPath } from './router'
import { resolveCanAssignToAgents, resolveCanAssignToHumans, resolveTaskCreationMode, taskCreationModeLabel } from './TaskHelpers'
import { NewTaskDialog, RunDetailDialog, RunFailure, RunRemediation, runStatuses } from './TaskWorkspace'
import type { Agent, AgentInstructionFile, AgentPermissions, AgentRoleType, AgentTab, AgentTaskCreationMode, ApprovalRequest, AuditEvent, Company, InstructionRevision, RunStatus } from './types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { useResource } from './workspaceData'

const AgentDirectChat = lazy(() => import('./ChatWorkspace').then((module) => ({ default: module.AgentDirectChat })))

export const agentTabs = [
  { id: 'overview', label: 'Overview' },
  { id: 'identity', label: 'Identity' },
  { id: 'runtime', label: 'Runtime' },
  { id: 'permissions', label: 'Permissions' },
  { id: 'secrets', label: 'Secrets' },
  { id: 'memory', label: 'Working memory' },
  { id: 'costs', label: 'Costs' },
  { id: 'budgets', label: 'Budgets' },
  { id: 'chat', label: 'Chat' },
  { id: 'activity', label: 'Activity' },
  { id: 'runs', label: 'Runs' },
] as const
const roles: AgentRoleType[] = ['GENERAL', 'LEAD', 'RESEARCHER', 'ENGINEER', 'WRITER', 'OPS', 'CUSTOM']
const permissionOptions = {
  canPublishDocs: 'Can publish docs',
  canEditDocs: 'Can edit docs',
  canWebSearch: 'Can use web search',
} as const

export type AgentRecent = Pick<Agent, 'id' | 'name' | 'paletteId' | 'characterVersion'>
type AgentProps = { token: string; companyId: string; agent: Agent }
type EditableAgent = AgentProps & { onSaved: (agent: Agent) => void }

export function AgentWorkspace({ token, company, agentId, tab = 'overview', onVisit, onList, onMissing, onRadarChanged }: {
  token: string; company: Company; agentId?: string; tab?: AgentTab
  onVisit: (agent: AgentRecent) => void; onList: (agents: Agent[]) => void; onMissing: (id: string) => void; onRadarChanged?: () => void
}) {
  return agentId
    ? <AgentDetail key={agentId} token={token} company={company} agentId={agentId} tab={tab} onVisit={onVisit} onMissing={onMissing} onRadarChanged={onRadarChanged} />
    : <AgentsDirectory token={token} companyId={company.id} onList={onList} onRadarChanged={onRadarChanged} />
}

function AgentsDirectory({ token, companyId, onList, onRadarChanged }: { token: string; companyId: string; onList: (agents: Agent[]) => void; onRadarChanged?: () => void }) {
  const resource = useResource(useCallback((signal) => fetchAgents(token, companyId, signal), [token, companyId]))
  const [creating, setCreating] = useState(false)
  const [assignedAgent, setAssignedAgent] = useState<Agent>()
  const agents = resource.state.status === 'ready' ? resource.state.data : undefined

  useEffect(() => { if (agents) onList(agents) }, [agents, onList])

  return <section className="work-page">
    <header className="work-heading"><h1>Agents</h1><button type="button" className="primary-button" onClick={() => setCreating(true)}>Create agent</button></header>
    {resource.state.status === 'loading' && <p role="status">Loading agents…</p>}
    {resource.state.status === 'error' && <LoadError error={resource.state.error} onRetry={resource.reload} />}
    {agents && (agents.length ? <ul className="work-list">
      {agents.map((agent) => <li key={agent.id} className="work-row">
        <div className="agent-person"><AgentAvatar agent={agent} /><div>
          <WorkspaceLink className="work-row-link" href={agentPath(companyId, agent.id)}>{agent.name}</WorkspaceLink>
          <p className="work-meta">{agent.jobTitle}</p>
          <DirectoryConnection token={token} companyId={companyId} agent={agent} />
        </div></div>
        <div className="work-actions">
          <Badge value={labelFor(agent.status)} tone={agent.status === 'ACTIVE' ? 'success' : undefined} />
          <WorkspaceLink className="action-button" href={agentPath(companyId, agent.id)} aria-label={`Open ${agent.name}`}>Open</WorkspaceLink>
          <button className="action-button" type="button" disabled={agent.status === 'ARCHIVED'} onClick={() => setAssignedAgent(agent)}>Start task</button>
        </div>
      </li>)}
    </ul> : <div className="work-panel work-stack"><h2>No agents yet</h2><p>Create an agent to give it a role and assign work.</p></div>)}
    {creating && <CreateAgentDialog token={token} companyId={companyId} onClose={() => setCreating(false)} />}
    {assignedAgent && <NewTaskDialog token={token} companyId={companyId} agents={[]} assignedAgent={assignedAgent} onClose={() => setAssignedAgent(undefined)}
      onSaved={(task) => { onRadarChanged?.(); navigateTo(taskPath(companyId, task.id)) }} />}
  </section>
}

function DirectoryConnection({ token, companyId, agent }: AgentProps) {
  const { id } = agent
  const resolution = useResource(useCallback((signal) => resolveAgentConnection(token, companyId, id, signal), [token, companyId, id]))
  if (resolution.state.status === 'loading') return null
  if (resolution.state.status === 'error') return <p className="work-meta">Connection status unavailable</p>
  const connection = resolution.state.data.resolvedConnection
  return <Badge value={connection ? [connection.label, connection.runnerName].filter(Boolean).join(' · ')
    : agent.preferredAuthKind === 'MANUAL_HANDOFF' ? 'Manual handoff' : 'No connection'} />
}

function AgentFields({ agent }: { agent?: Agent }) {
  return <>
    <div className="work-fields">
      <label>Name<input name="name" required maxLength={80} defaultValue={agent?.name} /></label>
      <label>Job title<input name="jobTitle" required maxLength={120} defaultValue={agent?.jobTitle} /></label>
    </div>
    <label>Role type<select name="roleType" defaultValue={agent?.roleType ?? 'GENERAL'}>
      {roles.map((role) => <option key={role} value={role}>{labelFor(role)}</option>)}
    </select></label>
    <label>Description<textarea name="description" maxLength={1000} rows={4} defaultValue={agent?.description ?? ''} /></label>
  </>
}

function readIdentity(form: HTMLFormElement) {
  const data = new FormData(form)
  return {
    name: String(data.get('name')).trim(),
    jobTitle: String(data.get('jobTitle')).trim(),
    roleType: String(data.get('roleType')) as AgentRoleType,
    description: String(data.get('description')).trim() || null,
  }
}

function CreateAgentDialog({ token, companyId, onClose }: { token: string; companyId: string; onClose: () => void }) {
  const [mode, setMode] = useState<'default' | 'manual' | 'pin'>('default')
  const [selected, setSelected] = useState('')
  const action = useAction()
  const pinned = mode === 'pin'
  const connections = useResource(useCallback(async (signal) => pinned
    ? (await Promise.all([fetchMyConnections(token, signal), fetchCompanyConnections(token, companyId, signal)])).flat()
    : [], [token, companyId, pinned]))
  const available = connections.state.status === 'ready'
    ? connections.state.data.filter((item) => item.health !== 'DISABLED') : []
  const connection = available.find((item) => item.id === selected)

  return <Dialog title="Create agent" onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const identity = readIdentity(event.currentTarget)
      if (!identity.name || !identity.jobTitle) { action.setMessage('Enter a name and job title.'); return }
      if (pinned && !connection) { action.setMessage('Choose a connection.'); return }
      void action.run(() => createAgent(token, companyId, {
        ...identity,
        provider: mode === 'manual' ? 'MANUAL' : connection?.provider,
        preferredAuthKind: mode === 'manual' ? 'MANUAL_HANDOFF' : connection?.authKind,
        connectionOverrideId: connection?.id,
        useResponsibleUserDefault: mode === 'default',
      }), (created) => {
        onClose()
        navigateTo(agentPath(companyId, created.id))
      })
    }}>
      <AgentFields />
      <label>Connection mode<select value={mode} onChange={(event) => {
        setMode(event.target.value as typeof mode)
        setSelected('')
      }}><option value="default">Use my saved default connection</option><option value="pin">Choose a saved connection</option><option value="manual">Manual handoff</option></select></label>
      {pinned && (connections.state.status === 'loading' ? <p role="status">Loading connections…</p>
        : connections.state.status === 'error' ? <LoadError error={connections.state.error} onRetry={connections.reload} />
        : <label>Connection<select required value={selected} onChange={(event) => setSelected(event.target.value)}>
          <option value="">{available.length ? 'Choose a connection' : 'No available connections'}</option>
          {available.map((item) => <option key={item.id} value={item.id}>{item.label} · {authLabels[item.authKind]}</option>)}
        </select></label>)}
      <ActionError message={action.message} />
      <div className="work-actions"><button className="primary-button" disabled={action.busy || (pinned && !connection)}>Create agent</button></div>
    </form>
  </Dialog>
}

function AgentDetail({ token, company, agentId, tab, onVisit, onMissing, onRadarChanged }: {
  token: string; company: Company; agentId: string; tab: AgentTab
  onVisit: (agent: AgentRecent) => void; onMissing: (id: string) => void; onRadarChanged?: () => void
}) {
  const companyId = company.id
  const resource = useResource(useCallback((signal) => fetchAgent(token, companyId, agentId, signal), [token, companyId, agentId]))
  const [creating, setCreating] = useState(false)
  const [creatingTask, setCreatingTask] = useState(false)
  const [archive, setArchive] = useState(false)
  const [menu, setMenu] = useState(false)
  const action = useAction()
  const agent = resource.state.status === 'ready' ? resource.state.data : undefined
  const missing = resource.state.status === 'error' && resource.state.error instanceof ApiError &&
    [400, 403, 404].includes(resource.state.error.status)
  const tabLabel = agentTabs.find((item) => item.id === tab)?.label ?? labelFor(tab)

  useEffect(() => {
    if (agent) onVisit(agent)
    if (missing) onMissing(agentId)
  }, [agent, agentId, missing, onVisit, onMissing])

  useEffect(() => {
    document.title = agent ? `Shiftwork · ${company.name} · ${agent.name} · ${tabLabel}`
      : `Shiftwork · ${company.name} · ${missing ? 'Agent unavailable' : 'Agents'}`
  }, [company.name, agent, tabLabel, missing])

  if (resource.state.status === 'loading') return <p role="status">Loading agent…</p>
  if (missing) return <section className="work-page">
    <h1>Agent unavailable</h1><p>This agent could not be found in {company.name}.</p>
    <div className="work-actions"><WorkspaceLink className="action-button" href={companyPath(companyId, 'agents')}>Back to Agents</WorkspaceLink>
      <button className="primary-button" type="button" onClick={() => setCreating(true)}>Create an agent</button></div>
    {creating && <CreateAgentDialog token={token} companyId={companyId} onClose={() => setCreating(false)} />}
  </section>
  if (!agent && resource.state.status === 'error') return <LoadError error={resource.state.error} onRetry={resource.reload} />
  if (!agent) return null

  const props = { token, companyId, agent, onSaved: resource.setData }
  const mainTabs = agentTabs.filter((item) => item.id !== 'activity' && item.id !== 'runs')
  const auditTabs = agentTabs.filter((item) => item.id === 'activity' || item.id === 'runs')

  return <section className="work-page agent-workspace">
    <header className="agent-header work-stack">
      <nav aria-label="Breadcrumb" className="work-breadcrumb">
        <WorkspaceLink href={companyPath(companyId, 'agents')}>Agents</WorkspaceLink><span aria-hidden="true">/</span>
        <WorkspaceLink href={agentPath(companyId, agent.id)}>{agent.name}</WorkspaceLink><span aria-hidden="true">/</span>
        <span aria-current="page">{tabLabel}</span>
      </nav>
      <div className="work-heading">
        <div className="agent-person"><AgentAvatar agent={agent} size={66} /><div>
          <div className="work-actions"><h1>{agent.name}</h1>{agent.isLead && <Badge value="♛ Lead" />}</div>
          <p>{agent.jobTitle}</p>
        </div></div>
        <div className="work-actions">
          <Badge value={labelFor(agent.status)} tone={agent.status === 'ACTIVE' ? 'success' : 'warning'} />
          <button className="primary-button" type="button" disabled={agent.status === 'ARCHIVED'} onClick={() => setCreatingTask(true)}>New task</button>
          <button className="action-button" type="button" onClick={() => navigateTo(agentPath(companyId, agent.id, 'chat'))}>Chat</button>
          {agent.status !== 'ARCHIVED' && <div className="agent-menu" onKeyDown={(event) => {
            if (event.key === 'Escape') { setMenu(false); event.currentTarget.querySelector('button')?.focus() }
          }}>
            <button className="action-button work-icon" type="button" aria-label="Agent actions" aria-expanded={menu} onClick={() => setMenu(!menu)}>⋯</button>
            {menu && <div className="agent-menu__actions">
              <button className="action-button" type="button" disabled={action.busy} onClick={() => {
                void action.run(() => setAgentPaused(token, companyId, agent.id, agent.status !== 'PAUSED'), (updated) => {
                  resource.setData(updated); setMenu(false)
                })
              }}>{agent.status === 'PAUSED' ? 'Resume agent' : 'Pause agent'}</button>
              <button className="action-button" type="button" disabled={action.busy} onClick={() => setArchive(true)}>Archive agent</button>
            </div>}
          </div>}
        </div>
      </div>
      <ActionError message={action.message} />
      <AgentDetailHeaderNotice token={token} companyId={companyId} agent={agent} />
    </header>
    <div className="agent-layout">
      <div className="agent-section-picker work-form"><label>Agent section
        <select value={tab} onChange={(event) => navigateTo(agentPath(companyId, agent.id, event.target.value as AgentTab))}>
          {agentTabs.map((item) => <option key={item.id} value={item.id}>{item.label}</option>)}
          {!agentTabs.some((item) => item.id === tab) && <option value={tab}>{tabLabel}</option>}
        </select>
      </label></div>
      <nav className="agent-nav" aria-label="Agent sections">
        {[{ heading: 'Agent', tabs: mainTabs }, { heading: 'Audit', tabs: auditTabs }].map((group) => <div key={group.heading} className="agent-nav__group">
          <p className="work-meta">{group.heading}</p>
          {group.tabs.map((item) => <WorkspaceLink key={item.id} className="agent-nav__link"
            href={agentPath(companyId, agent.id, item.id)} aria-current={tab === item.id ? 'page' : undefined}>{item.label}</WorkspaceLink>)}
        </div>)}
      </nav>
      <div className="agent-panel" key={tab}>
        {tab === 'overview' && <AgentOverview {...props} />}
        {tab === 'identity' && <AgentIdentity {...props} />}
        {tab === 'runtime' && <AgentRuntimeTab {...props} />}
        {tab === 'permissions' && <AgentPermissionsTab {...props} />}
        {tab === 'secrets' && <AgentSecretsTab token={token} companyId={companyId} agentId={agent.id} />}
        {tab === 'memory' && <AgentMemoryTab token={token} companyId={companyId} agentId={agent.id} />}
        {tab === 'chat' && <Suspense fallback={<p role="status">Opening conversation…</p>}>
          <AgentDirectChat token={token} companyId={companyId} agent={agent} />
        </Suspense>}
        {tab === 'costs' && <AgentCostsTab token={token} agentId={agent.id} />}
        {tab === 'budgets' && <AgentBudgetTab token={token} agentId={agent.id} />}
        {tab === 'activity' && <AgentAudit {...props} />}
        {tab === 'runs' && <AgentRuns {...props} />}
        {!agentTabs.some((item) => item.id === tab) && <div className="work-panel"><h2>{tabLabel}</h2><p>This section is planned for a later release.</p></div>}
      </div>
    </div>
    {creatingTask && <NewTaskDialog token={token} companyId={companyId} agents={[]} assignedAgent={agent} onClose={() => setCreatingTask(false)}
      onSaved={(task) => { onRadarChanged?.(); navigateTo(taskPath(companyId, task.id)) }} />}
    {archive && <Dialog title="Archive agent" onClose={() => setArchive(false)}><div className="work-stack">
      <p>Archive {agent.name}? Archived agents cannot start new work.</p>
      <ActionError message={action.message} />
      <div><button className="primary-button" type="button" disabled={action.busy} onClick={() => void action.run(
        () => updateAgent(token, companyId, agent.id, { status: 'ARCHIVED' }),
        (updated) => { resource.setData(updated); setArchive(false); setMenu(false) },
      )}>Archive agent</button></div>
    </div></Dialog>}
  </section>
}

function AgentDetailHeaderNotice({ token, companyId, agent }: { token: string; companyId: string; agent: Agent }) {
  const [pendingProposals, setPendingProposals] = useState(0)
  const mode = resolveTaskCreationMode(agent.permissions)

  useEffect(() => {
    if (mode !== 'PROPOSE_APPROVAL') {
      setPendingProposals(0)
      return
    }
    const controller = new AbortController()
    fetchApprovals(token, companyId, controller.signal, { agentId: agent.id })
      .then((list) => {
        if (controller.signal.aborted || !Array.isArray(list)) return
        const count = list.filter(
          (item: ApprovalRequest) =>
            item.agentId === agent.id
            && item.status === 'PENDING'
            && (item.actionKind === 'CREATE_TASK' || item.actionKind === 'CREATE_SUBTASKS'),
        ).length
        setPendingProposals(count)
      })
      .catch(() => {})
    return () => controller.abort()
  }, [agent.id, companyId, mode, token])

  if (mode !== 'PROPOSE_APPROVAL' || pendingProposals <= 0) return null
  return (
    <div className="work-warning task-proposal-banner" role="status">
      <div className="work-heading">
        <span>
          {agent.name} has <strong>{pendingProposals}</strong> pending task proposal{pendingProposals === 1 ? '' : 's'} awaiting approval.
        </span>
        <WorkspaceLink className="action-button" href={companyPath(companyId, 'approvals')}>
          Review proposals
        </WorkspaceLink>
      </div>
    </div>
  )
}

function AgentOverview({ token, companyId, agent }: AgentProps) {
  const { id } = agent
  const overview = useResource(useCallback((signal) => fetchAgentOverview(token, companyId, id, signal), [token, companyId, id]))
  const instructions = useResource(useCallback((signal) => fetchAgentInstructions(token, companyId, id, signal), [token, companyId, id]))
  const summary = overview.state.status === 'ready' ? overview.state.data : undefined
  const permitted = Object.entries(permissionOptions).filter(([key]) => agent.permissions[key as keyof typeof permissionOptions])
  return <div className="work-stack">
    {overview.state.status === 'loading' && <p role="status">Loading overview…</p>}
    {overview.state.status === 'error' && <LoadError error={overview.state.error} onRetry={overview.reload} />}
    {summary && <div className="agent-metrics">
      <WorkspaceLink className="work-panel" href={agentPath(companyId, id, 'activity')}>
        <span className="work-meta">Events this week</span><strong>{summary.eventsThisWeek}</strong>
      </WorkspaceLink>
      <WorkspaceLink className="work-panel" href={agentPath(companyId, id, 'runs')}>
        <span className="work-meta">Recent runs</span><strong>{summary.recentRunsTotal}</strong><span className="work-meta">{summary.recentRunsFailed} failed recently</span>
      </WorkspaceLink>
      {summary.monthToDateBillingModel && <WorkspaceLink className="work-panel" href={agentPath(companyId, id, 'costs')}>
        <span className="work-meta">Month-to-date cost</span>
        <strong>{costLabel(summary.monthToDateCostUsd, summary.monthToDateBillingModel)}</strong>
      </WorkspaceLink>}
      {summary.monthlyBudgetLimitUsd != null && <WorkspaceLink className="work-panel" href={agentPath(companyId, id, 'budgets')}>
        <span className="work-meta">Budget used</span>
        <strong>{costLabel(summary.monthlyBudgetUsedUsd)}</strong>
        <span className="work-meta">of {costLabel(summary.monthlyBudgetLimitUsd)}</span>
      </WorkspaceLink>}
    </div>}
    <section className="work-panel work-stack"><h2>Profile</h2>
      {agent.description && <p className="work-prose">{agent.description}</p>}
      <dl className="work-definition">
        <div><dt>Owner</dt><dd>{agent.responsibleUserLabel}</dd></div>
        {agent.reportsToAgentName && <div><dt>Reports to</dt><dd>{agent.reportsToAgentName}</dd></div>}
        <div><dt>Created</dt><dd>{codeDate(agent.createdAt)}</dd></div>
        <div><dt>Status</dt><dd>{labelFor(agent.status)}</dd></div>
      </dl>
    </section>
    <section className="work-panel work-stack"><h2>Capabilities and instructions</h2>
      <div className="work-actions">
        <Badge value={`Task creation: ${taskCreationModeLabel(resolveTaskCreationMode(agent.permissions))}`} />
        {resolveCanAssignToAgents(agent.permissions) && <Badge value="Can assign to agents" />}
        {resolveCanAssignToHumans(agent.permissions) && <Badge value="Can assign to humans" />}
        {permitted.map(([key, label]) => <Badge key={key} value={label} />)}
      </div>
      {instructions.state.status === 'loading' && <p role="status">Loading instructions…</p>}
      {instructions.state.status === 'error' && <LoadError error={instructions.state.error} onRetry={instructions.reload} />}
      {instructions.state.status === 'ready' && <div className="work-actions">
        {instructions.state.data.map((file) => <WorkspaceLink className="action-button mono" key={file.id} href={agentPath(companyId, id, 'identity')}>{file.filename}</WorkspaceLink>)}
      </div>}
    </section>
    {summary && <section className="work-panel work-stack">
      <div className="work-heading"><h2>Recent tasks</h2><WorkspaceLink className="action-button" href={`${taskPath(companyId)}?${new URLSearchParams({ agentId: id })}`}>See all tasks</WorkspaceLink></div>
      {summary.recentTasks.length ? <ul className="work-list">{summary.recentTasks.map((task) => <li key={task.id} className="work-row">
        <WorkspaceLink className="work-row-link" href={taskPath(companyId, task.id)}>{task.title}</WorkspaceLink><Badge value={labelFor(task.status)} />
      </li>)}</ul> : <p className="work-meta">No recent tasks.</p>}
    </section>}
  </div>
}

function AgentIdentity({ token, companyId, agent, onSaved }: EditableAgent) {
  const { id } = agent
  const files = useResource(useCallback((signal) => fetchAgentInstructions(token, companyId, id, signal), [token, companyId, id]))
  const action = useAction()
  const [selected, setSelected] = useState('')
  const [draft, setDraft] = useState<{ filename: string; content: string }>()
  const [dirty, setDirty] = useState(false)
  const [discard, setDiscard] = useState<{ selected: string; draft?: typeof draft }>()
  const all = files.state.status === 'ready' ? files.state.data : []
  const current = all.find((file) => file.id === selected) ?? all.find((file) => file.isRoot) ?? all[0]
  const changeFile = (next: NonNullable<typeof discard>) => {
    if (dirty) { setDiscard(next); return }
    setSelected(next.selected)
    setDraft(next.draft)
  }

  return <div className="work-stack">
    <section className="work-panel work-stack">
      <h2>Identity</h2>
      <form className="work-form" key={agent.updatedAt} onSubmit={(event) => {
        event.preventDefault()
        const input = readIdentity(event.currentTarget)
        if (!input.name || !input.jobTitle) { action.setMessage('Enter a name and job title.'); return }
        void action.run(() => updateAgent(token, companyId, id, input), onSaved)
      }}>
        <AgentFields agent={agent} /><ActionError message={action.message} />
        <div><button className="primary-button" disabled={action.busy}>Save identity</button></div>
      </form>
    </section>
    <AgentManager token={token} companyId={companyId} agent={agent} onSaved={onSaved} />
    <section className="work-panel work-stack">
      <div className="work-heading"><h2>Instruction files</h2>
        <button className="action-button" type="button" onClick={() => changeFile({ selected: '', draft: { filename: '', content: '' } })}>Add file</button>
      </div>
      {files.state.status === 'loading' && <p role="status">Loading files…</p>}
      {files.state.status === 'error' && <LoadError error={files.state.error} onRetry={files.reload} />}
      {all.length > 0 && <div className="work-form"><label>File<select value={draft ? '' : current?.id ?? ''} onChange={(event) => changeFile({ selected: event.target.value })}>
        {draft && <option value="">New instruction file</option>}
        {all.map((file) => <option key={file.id} value={file.id}>{file.filename}{file.isRoot ? ' (root)' : ''}</option>)}
      </select></label></div>}
      {(draft || current) && <InstructionEditor key={draft ? JSON.stringify(draft) : current?.id}
        token={token} companyId={companyId} agentId={id} file={draft ? undefined : current} draft={draft}
        onDirty={setDirty} onDuplicate={(value) => changeFile({ selected: '', draft: value })}
        onSaved={(saved) => {
          if (saved) {
            files.setData(all.some((file) => file.id === saved.id)
              ? all.map((file) => file.id === saved.id ? saved : file)
              : [...all, saved])
          } else {
            files.setData(all.filter((file) => file.id !== current?.id))
          }
          setSelected(saved?.id ?? ''); setDraft(undefined); setDirty(false)
        }} />}
    </section>
    {discard && <Dialog title="Discard unsaved changes?" onClose={() => setDiscard(undefined)}>
      <div className="work-actions"><button className="primary-button" type="button" onClick={() => {
        setSelected(discard.selected); setDraft(discard.draft); setDirty(false); setDiscard(undefined)
      }}>Discard changes</button></div>
    </Dialog>}
  </div>
}

function InstructionEditor({ token, companyId, agentId, file, draft, onDirty, onSaved, onDuplicate }: {
  token: string; companyId: string; agentId: string; file?: AgentInstructionFile; draft?: { filename: string; content: string }
  onDirty: (value: boolean) => void; onSaved: (file?: AgentInstructionFile) => void
  onDuplicate: (draft: { filename: string; content: string }) => void
}) {
  const [filename, setFilename] = useState(file?.filename ?? draft?.filename ?? '')
  const [content, setContent] = useState(file?.content ?? draft?.content ?? '')
  const [deleting, setDeleting] = useState(false)
  const [history, setHistory] = useState(false)
  const action = useAction()
  const initialFilename = file?.filename ?? draft?.filename ?? ''
  const initialContent = file?.content ?? draft?.content ?? ''
  const dirty = filename !== initialFilename || content !== initialContent

  useEffect(() => { onDirty(dirty) }, [dirty, onDirty])

  return <form className="work-form" onSubmit={(event) => {
    event.preventDefault()
    const name = filename.trim()
    if (!name || name === '.' || name === '..' || /[\\/\0]/.test(name)) {
      action.setMessage('Enter a file name without a path.')
      return
    }
    void action.run(() => file ? updateAgentInstruction(token, companyId, agentId, file.id, { filename: name, content })
      : createAgentInstruction(token, companyId, agentId, { filename: name, content }), (saved) => {
      setFilename(saved.filename); setContent(saved.content); onSaved(saved)
    })
  }}>
    {file && <div className="work-actions">{file.isRoot && <Badge value="ROOT" />}
      <Badge value="Managed by Shiftwork Cloud" /><span className="work-meta">Version {file.version}</span>
    </div>}
    <label>File name<input value={filename} required maxLength={120} readOnly={file?.isRoot}
      onChange={(event) => setFilename(event.target.value)} /></label>
    <label>Instructions<textarea className="mono" rows={12} value={content} onChange={(event) => setContent(event.target.value)} /></label>
    {dirty && <p role="status" className="work-meta">Unsaved changes</p>}
    <ActionError message={action.message} />
    <div className="work-actions">
      <button className="primary-button" disabled={action.busy || (!dirty && Boolean(file))}>Save instruction file</button>
      {file && <><button className="action-button" type="button" disabled={action.busy || dirty} onClick={() => setHistory(true)}>View instruction history</button>
        <button className="action-button" type="button" disabled={action.busy} onClick={() =>
        onDuplicate({ filename: `${file.filename.slice(0, 109)}-copy`, content: file.content })}>Duplicate</button>
        <button className="action-button" type="button" disabled={file.isRoot || action.busy} onClick={() => setDeleting(true)}>Delete file</button></>}
    </div>
    {file && history && <InstructionHistory token={token} companyId={companyId} agentId={agentId} file={file}
      onClose={() => setHistory(false)} onRestored={(saved) => {
        setFilename(saved.filename); setContent(saved.content); setHistory(false); onSaved(saved)
      }} />}
    {file && deleting && <Dialog title="Delete instruction file" onClose={() => setDeleting(false)}>
      <div className="work-stack"><p>Delete {file.filename}?</p><ActionError message={action.message} />
        <div><button className="primary-button" type="button" disabled={action.busy} onClick={() => void action.run(
          () => deleteAgentInstruction(token, companyId, agentId, file.id), () => { setDeleting(false); onSaved() },
        )}>Delete file</button></div>
      </div>
    </Dialog>}
  </form>
}

function InstructionHistory({ token, companyId, agentId, file, onClose, onRestored }: {
  token: string; companyId: string; agentId: string; file: AgentInstructionFile
  onClose: () => void; onRestored: (saved: AgentInstructionFile) => void
}) {
  const versions = useResource(useCallback((signal) => fetchInstructionRevisions(token, companyId, agentId, file.id, signal), [token, companyId, agentId, file.id]))
  const [selected, setSelected] = useState<InstructionRevision>()
  const action = useAction()
  return <Dialog title="Instruction history" onClose={() => { if (!action.busy) onClose() }}>
    <div className="work-stack">
      {versions.state.status === 'loading' && <p role="status">Loading instruction history…</p>}
      {versions.state.status === 'error' && <LoadError error={versions.state.error} onRetry={versions.reload} />}
      {versions.state.status === 'ready' && (versions.state.data.length ? <ul className="work-list">
        {[...versions.state.data].sort((a, b) => b.version - a.version).map((version) => <li key={version.id} className="work-row">
          <div><strong>Version {version.version}</strong>
            <p className="work-meta">{[version.authorLabel, codeDate(version.createdAt)].filter(Boolean).join(' · ')}</p></div>
          <button type="button" className="action-button" disabled={action.busy} onClick={() => {
            action.setMessage(''); setSelected(version)
          }}>Preview version {version.version}</button>
        </li>)}
      </ul> : <p>No instruction versions are available.</p>)}
      {selected && <section className="work-panel work-stack"><h3>{selected.filename} · Version {selected.version}</h3>
        <pre className="work-prose">{selected.content}</pre>
        {selected.version !== file.version && <>
          <p>Restore this snapshot as a new current version?</p>
          <button type="button" className="action-button" disabled={action.busy} onClick={() => void action.run(
            () => restoreInstructionRevision(token, companyId, agentId, file.id, selected.id), onRestored,
          )}>Restore version {selected.version}</button>
        </>}
        <ActionError message={action.message} />
      </section>}
    </div>
  </Dialog>
}

const taskCreationModes: Array<{ value: AgentTaskCreationMode; label: string; description: string }> = [
  { value: 'DISABLED', label: 'Disabled', description: 'Agent cannot create new tasks or subtasks.' },
  { value: 'PROPOSE_APPROVAL', label: 'Require approval', description: 'Drafted tasks enter the Approvals inbox until a human approves.' },
  { value: 'DIRECT', label: 'Create directly', description: 'Agent creates tasks immediately within per-run and hourly caps.' },
]

function AgentPermissionsTab({ token, companyId, agent, onSaved }: EditableAgent) {
  const action = useAction()
  const [taskCreationMode, setTaskCreationMode] = useState<AgentTaskCreationMode>(() => resolveTaskCreationMode(agent.permissions))
  const [canAssignToAgents, setCanAssignToAgents] = useState<boolean>(() => resolveCanAssignToAgents(agent.permissions))
  const [canAssignToHumans, setCanAssignToHumans] = useState<boolean>(() => resolveCanAssignToHumans(agent.permissions))
  const [maxTasksPerRun, setMaxTasksPerRun] = useState<string>(() => agent.permissions.maxTasksPerRun != null ? String(agent.permissions.maxTasksPerRun) : '5')
  const [maxTasksPerHour, setMaxTasksPerHour] = useState<string>(() => agent.permissions.maxTasksPerHour != null ? String(agent.permissions.maxTasksPerHour) : '20')

  useEffect(() => {
    setTaskCreationMode(resolveTaskCreationMode(agent.permissions))
    setCanAssignToAgents(resolveCanAssignToAgents(agent.permissions))
    setCanAssignToHumans(resolveCanAssignToHumans(agent.permissions))
    setMaxTasksPerRun(agent.permissions.maxTasksPerRun != null ? String(agent.permissions.maxTasksPerRun) : '5')
    setMaxTasksPerHour(agent.permissions.maxTasksPerHour != null ? String(agent.permissions.maxTasksPerHour) : '20')
  }, [agent.updatedAt, agent.permissions])

  const checkboxOptions = Object.entries({
    ...permissionOptions,
    requireApprovalForExternalSend: 'Require approval for external messages',
    requireApprovalForDocPublish: 'Require approval to publish documents',
  }) as [keyof typeof permissionOptions | 'requireApprovalForExternalSend' | 'requireApprovalForDocPublish', string][]

  function parseCap(raw: string, fallback: number): number {
    const parsed = Number.parseInt(raw.trim(), 10)
    return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback
  }

  return <div className="work-stack"><section className="work-panel work-stack"><h2>Permissions</h2>
    <p>Actions are recorded on behalf of <strong>{agent.responsibleUserLabel}</strong>, the responsible owner.</p>
    <form className="work-form" key={agent.updatedAt} onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const permissions: AgentPermissions = {
        ...agent.permissions,
        taskCreationMode,
        canCreateTasks: taskCreationMode !== 'DISABLED',
        canAssignToAgents,
        canAssignTasksWithinCompany: canAssignToAgents,
        canAssignToHumans,
        maxTasksPerRun: taskCreationMode === 'DISABLED' ? agent.permissions.maxTasksPerRun ?? 5 : parseCap(maxTasksPerRun, 5),
        maxTasksPerHour: taskCreationMode === 'DISABLED' ? agent.permissions.maxTasksPerHour ?? 20 : parseCap(maxTasksPerHour, 20),
        maxAgentHierarchyDepth: agent.permissions.maxAgentHierarchyDepth ?? 2,
      }
      for (const [key] of checkboxOptions) permissions[key] = data.has(key)
      void action.run(() => updateAgent(token, companyId, agent.id, { permissions }), onSaved)
    }}>
      <fieldset className="work-document-options agent-task-allowances">
        <legend>Task creation &amp; assignment</legend>
        <div className="agent-allowance-modes" role="radiogroup" aria-label="Task creation mode">
          {taskCreationModes.map((option) => (
            <label key={option.value} className={`agent-allowance-mode${taskCreationMode === option.value ? ' is-selected' : ''}`}>
              <input
                type="radio"
                name="taskCreationMode"
                value={option.value}
                checked={taskCreationMode === option.value}
                onChange={() => setTaskCreationMode(option.value)}
              />
              <div>
                <strong>{option.label}</strong>
                <p className="work-meta">{option.description}</p>
              </div>
            </label>
          ))}
        </div>

        <label className="work-check">
          <input
            type="checkbox"
            checked={canAssignToAgents}
            onChange={(event) => setCanAssignToAgents(event.target.checked)}
          />
          Can assign tasks to other agents
        </label>
        <label className="work-check">
          <input
            type="checkbox"
            checked={canAssignToHumans}
            onChange={(event) => setCanAssignToHumans(event.target.checked)}
          />
          Can assign tasks to humans
        </label>

        {taskCreationMode !== 'DISABLED' && (
          <div className="work-fields">
            <label>
              Max tasks per run
              <input
                type="number"
                min={1}
                max={50}
                value={maxTasksPerRun}
                onChange={(event) => setMaxTasksPerRun(event.target.value)}
              />
            </label>
            <label>
              Max tasks per hour
              <input
                type="number"
                min={1}
                max={500}
                value={maxTasksPerHour}
                onChange={(event) => setMaxTasksPerHour(event.target.value)}
              />
            </label>
          </div>
        )}
        <p className="work-meta">
          Agent-created subtasks cap at Parent → Child depth (2); deeper child tasks automatically flatten as siblings.
        </p>
      </fieldset>

      {checkboxOptions.map(([key, label]) => <label className="work-check" key={key}>
        <input name={key} type="checkbox" defaultChecked={agent.permissions[key]} />{label}
      </label>)}
      <ActionError message={action.message} />
      <div><button className="primary-button" disabled={action.busy}>Save permissions</button></div>
    </form>
  </section>
    <AgentToolAccess token={token} companyId={companyId} agentId={agent.id} />
  </div>
}

function AgentAudit({ token, companyId, agent }: AgentProps) {
  const id = agent.id
  const [filter, setFilter] = useState<{ action?: string; entityType?: AuditEvent['entityType']; from?: string; to?: string }>({})
  const events = useResource(useCallback((signal) => fetchAgentActivity(token, companyId, id, filter, signal), [token, companyId, id, filter]))
  const exportAction = useAction()
  return <section className="work-panel work-stack"><h2>Activity</h2>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const from = String(data.get('from'))
      const to = String(data.get('to'))
      const end = to ? new Date(`${to}T23:59:59.999`).toISOString() : undefined
      setFilter({ action: String(data.get('action')).trim() || undefined,
        entityType: String(data.get('entityType')) as AuditEvent['entityType'] || undefined,
        from: from ? new Date(`${from}T00:00:00`).toISOString() : undefined, to: end })
    }}>
      <div className="work-fields"><label>Action<input name="action" /></label>
        <label>Entity type<select name="entityType"><option value="">All entities</option>
          {['AGENT','TASK','RUN','CONNECTION','RUNNER','DOC','BUDGET','COMPANY'].map((value) => <option value={value} key={value}>{labelFor(value)}</option>)}
        </select></label><label>From date<input type="date" name="from" /></label><label>To date<input type="date" name="to" /></label>
      </div><div className="work-actions"><button className="action-button">Filter activity</button>
        <button className="action-button" type="button" disabled={exportAction.busy} onClick={() => void exportAction.run(
          () => fetchAgentActivityCsv(token, companyId, id, filter), (file) => {
            const url = URL.createObjectURL(file)
            const download = document.createElement('a')
            download.href = url
            download.download = 'agent-activity.csv'
            document.body.append(download)
            download.click()
            download.remove()
            window.setTimeout(() => URL.revokeObjectURL(url), 1000)
          },
        )}>Export CSV</button></div>
      <ActionError message={exportAction.message} />
    </form>
    {events.state.status === 'loading' && <p role="status">Loading activity…</p>}
    {events.state.status === 'error' && <LoadError error={events.state.error} onRetry={events.reload} />}
    {events.state.status === 'ready' && (events.state.data.length ? <ul className="work-list">
      {[...events.state.data].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt)).map((event) => <li key={event.id} className="work-row">
        <div><h3>{event.summary}</h3><p className="mono work-meta">{event.eventCode}</p>
          <p className="work-meta">{codeDate(event.createdAt)}</p><Badge value={event.actorLabel} /></div>
        {event.runId && <WorkspaceLink className="action-button" href={`${agentPath(companyId, id, 'runs')}?${new URLSearchParams({ run: event.runId })}`}>View run</WorkspaceLink>}
      </li>)}
    </ul> : <p className="work-meta">No activity matches these filters.</p>)}
  </section>
}

function AgentRuns({ token, companyId, agent }: AgentProps) {
  const id = agent.id
  const path = agentPath(companyId, id, 'runs')
  const selected = new URLSearchParams(window.location.search).get('run')
  const [status, setStatus] = useState<RunStatus>()
  const runs = useResource(useCallback((signal) => fetchAgentRuns(token, companyId, id, { status, limit: 200 }, signal), [token, companyId, id, status]))

  return <section className="work-panel work-stack">
    <div className="work-heading"><div><h2>Execution history</h2><p className="work-meta">Showing up to 200 most recent runs</p></div>
      <div className="work-form"><label>Status<select value={status ?? ''} onChange={(event) => setStatus(event.target.value as RunStatus || undefined)}>
        <option value="">All statuses</option>{runStatuses.map((value) => <option value={value} key={value}>{labelFor(value)}</option>)}
      </select></label></div>
    </div>
    {runs.state.status === 'loading' && <p role="status">Loading runs…</p>}
    {runs.state.status === 'error' && <LoadError error={runs.state.error} onRetry={runs.reload} />}
    {runs.state.status === 'ready' && (runs.state.data.length ? <ul className="work-list">
      {[...runs.state.data].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt)).map((run) => {
        const connection = [runAuthModeLabel(run), run.connectionLabel, run.runnerName].filter(Boolean).join(' · ')
        return <li key={run.id} className="work-row">
          <div><WorkspaceLink className="mono work-row-link" href={`${path}?${new URLSearchParams({ run: run.id })}`}>{run.shortId}</WorkspaceLink>
            <p className="work-meta">{labelFor(run.trigger)} · {codeDate(run.createdAt)}{run.durationMs === null ? '' : ` · ${run.durationMs / 1000}s`}</p>
            {connection && <p className="work-meta">{connection}</p>}
            <RunWorkspaceStatus run={run} compact />
            <RunFailure run={run} />
            <RunRemediation run={run} companyId={companyId} />
          </div>
          <Badge value={labelFor(run.status)} tone={run.status === 'SUCCEEDED' ? 'success' : undefined} />
        </li>
      })}
    </ul> : <p className="work-meta">No runs match this filter.</p>)}
    {selected && <RunDetailDialog key={selected} token={token} companyId={companyId} runId={selected}
      onClose={() => navigateTo(path, { replace: true })} onChanged={runs.reload} />}
  </section>
}

function AgentManager({ token, companyId, agent, onSaved }: EditableAgent) {
  const [editing, setEditing] = useState(false)
  const action = useAction()
  const agents = useResource(useCallback((signal) => editing ? fetchAgents(token, companyId, signal) : Promise.resolve([]), [token, companyId, editing]))
  return <section className="work-panel work-stack"><h2>Reports to</h2>
    <p>{agent.reportsToAgentName ?? 'No manager assigned'}</p>
    {!editing ? <div><button className="action-button" type="button" onClick={() => setEditing(true)}>Change manager</button></div>
      : agents.state.status === 'loading' ? <p role="status">Loading agents…</p>
      : agents.state.status === 'error' ? <LoadError error={agents.state.error} onRetry={agents.reload} />
      : <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        const manager = String(new FormData(event.currentTarget).get('manager')) || null
        void action.run(() => updateAgent(token, companyId, agent.id, { reportsToAgentId: manager }), (updated) => {
          onSaved(updated); setEditing(false)
        })
      }}>
        <label>Manager<select name="manager" defaultValue={agent.reportsToAgentId ?? ''}>
          <option value="">No manager</option>
          {agents.state.data.filter((item) => item.id !== agent.id && (item.status !== 'ARCHIVED' || item.id === agent.reportsToAgentId))
            .map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
        </select></label>
        <ActionError message={action.message} />
        <div className="work-actions"><button className="primary-button" disabled={action.busy}>Save manager</button>
          <button className="action-button" type="button" disabled={action.busy} onClick={() => { setEditing(false); action.setMessage('') }}>Cancel</button></div>
      </form>}
  </section>
}
