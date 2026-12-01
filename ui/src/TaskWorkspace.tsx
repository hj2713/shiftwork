import { useCallback, useEffect, useRef, useState } from 'react'
import {
  ApiError, cancelRun, createTask, fetchAgent, fetchAgents, fetchDocs, fetchRun, fetchTask, fetchTasks,
  generateManualHandoff, startTaskRun, submitManualHandoff, updateTask,
} from './api'
import { RunLiveActivity } from './RunLiveActivity'
import { chatPath, navigateTo, settingsPath, taskPath } from './router'
import type { Agent, Company, RunStatus, TaskDetail, TaskPriority, TaskRun, TaskStatus } from './types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { copyText, useResource } from './workspaceData'

export const runStatuses: RunStatus[] = [
  'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING',
  'AWAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT',
]
const taskStatuses: TaskStatus[] = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'DONE']
const priorities: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT']

export function isTerminal(status: RunStatus) {
  return status === 'SUCCEEDED' || status === 'FAILED' || status === 'CANCELLED' || status === 'TIMED_OUT'
}

export function RunRemediation({ run, companyId }: { run: TaskRun; companyId: string }) {
  if (run.status === 'AWAITING_LOCAL_RUNNER' || run.failureKind === 'RUNNER_OFFLINE') {
    return <p className="work-warning">The runner is offline. Start your runner or <WorkspaceLink href={settingsPath(companyId, 'runners')}>open local runners</WorkspaceLink>.</p>
  }
  if (run.status === 'QUEUED_NO_CONNECTION' || run.failureKind === 'AUTH_EXPIRED') {
    return <p className="work-warning">An active connection is required. <WorkspaceLink href={settingsPath(companyId, 'connections')}>Open connections</WorkspaceLink>.</p>
  }
  return null
}

function localScheduleValue(instant?: string | null) {
  if (!instant) return ''
  const date = new Date(instant)
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16)
}

export function NewTaskDialog({ token, companyId, agents, assignedAgent, task, onClose, onSaved }: {
  token: string; companyId: string; agents: Agent[]; assignedAgent?: Agent
  task?: TaskDetail; onClose: () => void; onSaved: (task: TaskDetail) => void
}) {
  const action = useAction()
  const [agentId, setAgentId] = useState(task?.assignedAgentId ?? assignedAgent?.id ?? '')
  const assigned = assignedAgent ?? agents.find((agent) => agent.id === agentId)
  const documents = useResource(useCallback((signal) => fetchDocs(token, companyId, signal), [token, companyId]))
  const [linkedDocIds, setLinkedDocIds] = useState(task?.linkedDocIds ?? [])
  const [linksChanged, setLinksChanged] = useState(false)
  const initialSchedule = localScheduleValue(task?.dueAt)

  return <Dialog title={task ? 'Edit task' : 'New task'} onClose={onClose}>
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const title = String(data.get('title')).trim()
      if (!title) { action.setMessage('Enter a task title.'); return }
      const schedule = String(data.get('schedule') || '')
      const changedSchedule = schedule !== initialSchedule
      const date = schedule ? new Date(schedule) : null
      if (date && (!Number.isFinite(date.getTime()) || localScheduleValue(date.toISOString()) !== schedule)) {
        action.setMessage('Enter a valid local schedule time.'); return
      }
      if (schedule && !agentId) { action.setMessage('Assign an agent before scheduling this task.'); return }
      const input = {
        title,
        description: String(data.get('description')).trim() || null,
        priority: String(data.get('priority')) as TaskPriority,
        assignedAgentId: agentId || null,
        ...(changedSchedule ? { dueAt: date?.toISOString() ?? null } : {}),
        ...(linksChanged ? { linkedDocIds } : {}),
      }
      void action.run(() => task ? updateTask(token, companyId, task.id, input) : createTask(token, companyId, input), onSaved)
    }}>
      <label>Title<input name="title" required maxLength={240} defaultValue={task?.title} /></label>
      <label>Description<textarea name="description" rows={5} defaultValue={task?.description ?? ''} /></label>
      <div className="work-fields">
        <label>Priority<select name="priority" defaultValue={task?.priority ?? 'MEDIUM'}>
          {priorities.map((value) => <option key={value} value={value}>{labelFor(value)}</option>)}
        </select></label>
        {assignedAgent ? <p>Assigned to {assignedAgent.name}</p> : <label>Assigned agent
          <select value={agentId} onChange={(event) => setAgentId(event.target.value)}>
            <option value="">Unassigned</option>
            {task?.assignedAgentId && !agents.some((agent) => agent.id === task.assignedAgentId) &&
              <option value={task.assignedAgentId}>{task.assignedAgentName ?? 'Assigned agent'}</option>}
            {agents.filter((agent) => agent.status !== 'ARCHIVED' || agent.id === task?.assignedAgentId)
              .map((agent) => <option key={agent.id} value={agent.id}>{agent.name}</option>)}
          </select>
        </label>}
      </div>
      <label>Schedule for
        <input type="datetime-local" name="schedule" defaultValue={initialSchedule} aria-describedby="task-schedule-note" />
      </label>
      <p id="task-schedule-note" className="work-meta">Local time. The assigned agent needs an enabled heartbeat schedule.</p>
      <fieldset className="work-document-options">
        <legend>Linked documents</legend>
        {documents.state.status === 'loading' && <p role="status">Loading documents…</p>}
        {documents.state.status === 'error' && <LoadError error={documents.state.error} onRetry={documents.reload} />}
        {documents.state.status === 'ready' && (documents.state.data.length
          ? documents.state.data.map((doc) => <label key={doc.id} className="work-check">
            <input type="checkbox" checked={linkedDocIds.includes(doc.id)}
              disabled={linkedDocIds.length >= 20 && !linkedDocIds.includes(doc.id)}
              onChange={(event) => {
                const checked = event.target.checked
                setLinksChanged(true)
                setLinkedDocIds((previous) => checked ? [...previous, doc.id] : previous.filter((id) => id !== doc.id))
              }} />{doc.title}
          </label>)
          : <p className="work-meta">No company documents yet.</p>)}
      </fieldset>
      {assigned?.status === 'PAUSED' && <p className="work-warning">This agent is paused. The task can be saved, and execution can start after the agent is resumed.</p>}
      <ActionError message={action.message} />
      <div className="work-actions"><button className="primary-button" disabled={action.busy}>{task ? 'Save task' : 'Create task'}</button></div>
    </form>
  </Dialog>
}

export function TaskWorkspace({ token, company, taskId }: { token: string; company: Company; taskId?: string }) {
  return taskId
    ? <TaskDetailView key={taskId} token={token} company={company} taskId={taskId} />
    : <TaskList token={token} companyId={company.id} />
}

function TaskList({ token, companyId }: { token: string; companyId: string }) {
  const params = new URLSearchParams(window.location.search)
  const agentId = params.get('agentId') ?? undefined
  const [status, setStatus] = useState<TaskStatus>()
  const [creating, setCreating] = useState(false)
  const tasks = useResource(useCallback((signal) => fetchTasks(token, companyId, { status, agentId }, signal), [token, companyId, status, agentId]))

  return <section className="work-page">
    <header className="work-heading">
      <h1>Tasks</h1>
      <button type="button" className="primary-button" onClick={() => setCreating(true)}>New task</button>
    </header>
    <div className="work-form work-filters"><label>Status<select value={status ?? ''} onChange={(event) => setStatus(event.target.value as TaskStatus || undefined)}>
      <option value="">All statuses</option>
      {taskStatuses.map((value) => <option key={value} value={value}>{labelFor(value)}</option>)}
    </select></label>
    {agentId && <WorkspaceLink className="action-button" href={taskPath(companyId)}>Clear agent filter</WorkspaceLink>}</div>
    {tasks.state.status === 'loading' && <p role="status">Loading tasks…</p>}
    {tasks.state.status === 'error' && <LoadError error={tasks.state.error} onRetry={tasks.reload} />}
    {tasks.state.status === 'ready' && (tasks.state.data.length ? <ul className="work-list">
      {tasks.state.data.map((task) => <li key={task.id} className="work-row">
        <div><span className="mono work-meta">{task.issueKey}</span>
          <WorkspaceLink className="work-row-link" href={taskPath(companyId, task.id)}>{task.title}</WorkspaceLink>
          <p className="work-meta">{task.assignedAgentName ?? 'Unassigned'}</p>
        </div>
        <div className="work-actions"><Badge value={labelFor(task.priority)} /><Badge value={labelFor(task.status)} />
          {task.activeRunStatus && <Badge value={labelFor(task.activeRunStatus)} tone="warning" />}</div>
      </li>)}
    </ul> : <p className="work-panel">{status || agentId ? 'No tasks match these filters.' : 'No tasks yet.'}</p>)}
    {creating && <TaskEditor token={token} companyId={companyId} onClose={() => setCreating(false)}
      onSaved={(task) => { setCreating(false); navigateTo(taskPath(companyId, task.id)) }} />}
  </section>
}

function TaskEditor(props: Omit<Parameters<typeof NewTaskDialog>[0], 'agents'>) {
  const { token, companyId, onClose } = props
  const agents = useResource(useCallback((signal) => fetchAgents(token, companyId, signal), [token, companyId]))
  if (agents.state.status === 'ready') return <NewTaskDialog {...props} agents={agents.state.data} />
  return <Dialog title={props.task ? 'Edit task' : 'New task'} onClose={onClose}>
    {agents.state.status === 'loading' ? <p role="status">Loading agents…</p>
      : <LoadError error={agents.state.error} onRetry={agents.reload} />}
  </Dialog>
}

function TaskDetailView({ token, company, taskId }: { token: string; company: Company; taskId: string }) {
  const companyId = company.id
  const task = useResource(useCallback((signal) => fetchTask(token, companyId, taskId, signal), [token, companyId, taskId]))
  const current = task.state.status === 'ready' ? task.state.data : null
  const agentId = current?.assignedAgentId
  const hasLinks = Boolean(current?.linkedDocIds.length)
  const documents = useResource(useCallback((signal) => hasLinks ? fetchDocs(token, companyId, signal)
    : Promise.resolve([]), [token, companyId, hasLinks]))
  const agent = useResource(useCallback((signal) => agentId ? fetchAgent(token, companyId, agentId, signal)
    : Promise.resolve(null), [token, companyId, agentId]))
  const action = useAction()
  const [editing, setEditing] = useState(false)
  const [selectedRun, setSelectedRun] = useState<{ id: string; initial?: TaskRun }>()
  const [closedManualRun, setClosedManualRun] = useState<string>()
  const [notice, setNotice] = useState('')
  const manualRunId = current?.activeRunStatus === 'AWAITING_MANUAL' ? current.activeRunId : null
  const openRun = selectedRun ?? (manualRunId && closedManualRun !== manualRunId ? { id: manualRunId } : undefined)

  async function start(manual: boolean) {
    await action.run(async () => {
      setNotice('')
      try {
        const run = await (manual ? generateManualHandoff(token, companyId, taskId)
          : startTaskRun(token, companyId, taskId, { allowManualFallback: true }))
        return { runId: run.id, initial: run }
      } catch (error) {
        if (!(error instanceof ApiError && error.status === 409)) throw error
        const fresh = await fetchTask(token, companyId, taskId)
        const runId = fresh.activeRunId ?? error.data?.activeRunId
        if (!runId) throw error
        return { runId, fresh }
      }
    }, (result) => {
      if (result.fresh) {
        task.setData(result.fresh)
        setNotice('A run is already active for this task.')
      } else {
        task.reload()
      }
      setSelectedRun({ id: result.runId, initial: result.initial })
    })
  }

  if (task.state.status === 'loading' && !openRun) return <p role="status">Loading task…</p>
  if (task.state.status === 'error' && !openRun) return <section className="work-page">
    <WorkspaceLink href={taskPath(companyId)}>Back to Tasks</WorkspaceLink>
    <LoadError error={task.state.error} onRetry={task.reload} />
  </section>

  const assigned = agent.state.status === 'ready' ? agent.state.data : null
  const blocked = assigned?.status !== 'ACTIVE'

  return <section className="work-page">
    <WorkspaceLink className="work-back" href={taskPath(companyId)}>Back to Tasks</WorkspaceLink>
    {current && <>
      <header className="work-heading"><div><p className="mono work-meta">{current.issueKey}</p><h1>{current.title}</h1></div>
        <div className="work-actions">
          {current.sourceChat && <WorkspaceLink className="action-button"
            href={chatPath(companyId, current.sourceChat.threadId, current.sourceChat.messageId)}>Open source message</WorkspaceLink>}
          <button className="action-button" type="button" onClick={() => setEditing(true)}>Edit task</button>
        </div>
      </header>
      {(company.goal || current.goalSnapshot) && <div className="work-panel"><h2>Company goal</h2><p>{current.goalSnapshot ?? company.goal}</p></div>}
      <div className="work-panel work-stack">
        <div className="work-heading"><h2>Task status</h2><Badge value={labelFor(current.status)} /></div>
        <p>{current.description || 'No description provided.'}</p>
        <p className="work-meta">Assigned to {current.assignedAgentName ?? 'no agent'} · {labelFor(current.priority)} priority</p>
        {current.dueAt && <p className="work-meta">Scheduled for <time dateTime={current.dueAt}>{codeDate(current.dueAt)}</time></p>}
        {current.linkedDocIds.length > 0 && <section><h3>Linked documents</h3><ul>
          {current.linkedDocIds.map((id, index) => {
            const title = documents.state.status === 'ready' ? documents.state.data.find((doc) => doc.id === id)?.title : null
            return <li key={id}><WorkspaceLink href={`/companies/${encodeURIComponent(companyId)}/docs/${encodeURIComponent(id)}`}>
              {title ?? `Open linked document ${index + 1}`}</WorkspaceLink></li>
          })}
        </ul></section>}
        {assigned?.status === 'PAUSED' && <p className="work-warning" id="run-disabled">Agent is paused. Resume the agent to start a run.</p>}
        {assigned?.status === 'ARCHIVED' && <p className="work-warning" id="run-disabled">Agent is archived. Assign an active agent to start a run.</p>}
        {agent.state.status === 'error' && <LoadError error={agent.state.error} onRetry={agent.reload} />}
        {!agentId && <p className="work-meta">Assign an active agent to start a run or use manual handoff.</p>}
        <div className="work-actions">
          <button className="primary-button" type="button" disabled={blocked || action.busy || Boolean(current.activeRunId) || current.status === 'DONE'}
            aria-describedby={assigned?.status === 'PAUSED' || assigned?.status === 'ARCHIVED' ? 'run-disabled' : undefined}
            onClick={() => void start(false)}>Start run</button>
          {current.activeRunId
            ? <button className="action-button" type="button" onClick={() => setSelectedRun({ id: current.activeRunId! })}>View active run</button>
            : <button className="action-button" type="button" disabled={blocked || action.busy || current.status === 'DONE'} onClick={() => void start(true)}>Run manually / Copy brief</button>}
        </div>
        {notice && <p role="status">{notice}</p>}
        <ActionError message={action.message} />
      </div>
      {!openRun && current.activeRunId && (current.activeRunStatus === 'RUNNING' || current.activeRunStatus === 'AWAITING_APPROVAL') &&
        <section className="work-panel work-stack">
          <div className="work-heading"><h2>Active run</h2><Badge value={labelFor(current.activeRunStatus)} /></div>
          <RunLiveActivity key={current.activeRunId} token={token} companyId={companyId}
            run={{ id: current.activeRunId, status: current.activeRunStatus, outputText: null }} onTerminal={task.reload} />
        </section>}
      <section className="work-panel work-stack">
        <h2>Agent report</h2>
        {current.latestReportSource && <p className="work-meta">{labelFor(current.latestReportSource)}</p>}
        <p className="work-prose">{current.latestReportText || 'No result has been saved.'}</p>
        {current.latestReportRunId && <div><button className="action-button" type="button"
          onClick={() => setSelectedRun({ id: current.latestReportRunId! })}>View report run</button></div>}
        {(current.status === 'IN_REVIEW' || current.status === 'BLOCKED') && <div className="work-actions">
          <button className="primary-button" type="button" disabled={!current.latestReportText?.trim() || action.busy}
            onClick={() => void action.run(() => updateTask(token, companyId, taskId, { status: 'DONE' }), task.setData)}>Accept result</button>
          <button className="action-button" type="button" disabled={action.busy}
            onClick={() => void action.run(() => updateTask(token, companyId, taskId, { status: 'IN_PROGRESS' }), task.setData)}>Request changes</button>
        </div>}
      </section>
      {editing && <TaskEditor token={token} companyId={companyId} task={current} onClose={() => setEditing(false)}
        onSaved={(updated) => { task.setData(updated); setEditing(false) }} />}
    </>}
    {openRun && <RunDetailDialog key={openRun.id} token={token} companyId={companyId} runId={openRun.id} initial={openRun.initial}
      onClose={() => { setClosedManualRun(openRun.id); setSelectedRun(undefined) }}
      onChanged={() => task.reload()} />}
  </section>
}

export function RunDetailDialog({ token, companyId, runId, initial, onClose, onChanged }: {
  token: string; companyId: string; runId: string; initial?: TaskRun; onClose: () => void; onChanged?: () => void
}) {
  const run = useResource(useCallback((signal) => fetchRun(token, companyId, runId, signal), [token, companyId, runId]))
  const current = run.state.status === 'ready' ? run.state.data : initial
  const action = useAction()
  const cancelRequested = current?.cancelRequested === true
  const changed = useRef(onChanged)
  changed.current = onChanged
  useEffect(() => {
    if (!current || isTerminal(current.status) || current.status === 'AWAITING_MANUAL') return
    const controller = new AbortController()
    const timer = window.setTimeout(async () => {
      try {
        const next = await fetchRun(token, companyId, runId, controller.signal)
        if (controller.signal.aborted) return
        if (next.status !== current.status) changed.current?.()
        run.setData(next)
      } catch (error) {
        if (!controller.signal.aborted) action.setMessage('Could not refresh this run. Reopen the run to retry.')
      }
    }, 3000)
    return () => { window.clearTimeout(timer); controller.abort() }
  }, [current, token, companyId, runId])

  return <Dialog title={current?.status === 'AWAITING_MANUAL' ? 'Manual handoff' : 'Run details'} onClose={onClose}>
    {run.state.status === 'loading' && !current && <p role="status">Loading run…</p>}
    {run.state.status === 'error' && <LoadError error={run.state.error} onRetry={run.reload} />}
    {current && <div className="work-stack">
      <div className="work-heading"><span className="mono">{current.shortId}</span><Badge value={labelFor(current.status)} /></div>
      <p className="work-meta">{current.agentName} · {labelFor(current.trigger)} · {codeDate(current.createdAt)}</p>
      {current.connectionLabel && <p>{[current.connectionLabel, current.credentialOwnerLabel, current.runnerName].filter(Boolean).join(' · ')}</p>}
      {current.durationMs !== null && <p className="work-meta">Duration {current.durationMs / 1000}s</p>}
      {current.failureKind && <p role="status">{labelFor(current.failureKind)}{current.failureMessage ? ` · ${current.failureMessage}` : ''}</p>}
      <RunRemediation run={current} companyId={companyId} />
      <RunLiveActivity key={current.id} token={token} companyId={companyId} run={current} />
      {current.status === 'AWAITING_MANUAL' && (current.manualHandoffPacket
        ? <ManualHandoff key={runId} token={token} companyId={companyId} run={current} onSaved={(updated) => {
          run.setData(updated)
          onChanged?.()
          onClose()
        }} />
        : <p role="status">The packet is not available yet. <button type="button" className="action-button" onClick={run.reload}>Reload run</button></p>)}
      {!isTerminal(current.status) && <div className="work-actions">
        <button className="action-button" type="button" disabled={action.busy || cancelRequested}
          onClick={() => void action.run(() => cancelRun(token, companyId, runId), (updated) => {
            run.setData(updated)
            onChanged?.()
          })}>Cancel run</button>
        {cancelRequested && <p role="status">Cancellation requested. Waiting for the run to stop.</p>}
      </div>}
      <ActionError message={action.message} />
    </div>}
  </Dialog>
}

function ManualHandoff({ token, companyId, run, onSaved }: {
  token: string; companyId: string; run: TaskRun; onSaved: (updated: TaskRun) => void
}) {
  const packet = run.manualHandoffPacket!
  const action = useAction()
  const clipboard = useRef<HTMLTextAreaElement>(null)
  const [copyStatus, setCopyStatus] = useState('')
  return <div className="work-stack">
    <form className="work-form" onSubmit={(event) => {
      event.preventDefault()
      const data = new FormData(event.currentTarget)
      const resultText = String(data.get('result')).trim()
      if (!resultText) { action.setMessage('Enter a result before submitting.'); return }
      void action.run(() => submitManualHandoff(token, companyId, run.id, {
        resultText, markTaskDone: data.has('markTaskDone'),
      }), onSaved)
    }}>
      <label>Shiftwork Packet<textarea ref={clipboard} readOnly rows={7} value={packet.packetMarkdown} /></label>
      <div className="work-actions"><button className="action-button" type="button" onClick={async () => {
        const copied = await copyText(packet.packetMarkdown, clipboard.current)
        setCopyStatus(copied ? 'Copied' : 'Press Cmd/Ctrl+C to copy the selected packet.')
      }}>Copy Shiftwork Packet</button><span role="status">{copyStatus}</span></div>
      {packet.contextDocTitles.length > 0 && <div><h3>Context documents</h3><ul>{packet.contextDocTitles.map((title, index) => <li key={index}>{title}</li>)}</ul></div>}
      {packet.acceptanceChecklist.length > 0 && <div><h3>Acceptance checklist</h3><ul>{packet.acceptanceChecklist.map((item, index) => <li key={index}>{item}</li>)}</ul></div>}
      <label>Result<textarea name="result" rows={5} aria-invalid={Boolean(action.message)} /></label>
      <label className="work-check"><input name="markTaskDone" type="checkbox" />Mark task done after saving</label>
      <ActionError message={action.message} />
      <div className="work-actions"><button className="primary-button" disabled={action.busy}>Submit manual result</button></div>
    </form>
  </div>
}
