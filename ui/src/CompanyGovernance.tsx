import { useCallback, useState } from 'react'
import { decideApproval, fetchApprovals, fetchCompanyPause, setCompanyPause } from './api'
import { agentPath, taskPath } from './router'
import { parseProposedTasksFromApproval } from './TaskHelpers'
import type { ApprovalRequest } from './types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { needsPermissionOption, PermissionApprovalFields } from './PermissionApprovalFields'
import { useResource } from './workspaceData'

export function ApprovalsWorkspace({ token, companyId, onRadarChanged }: { token: string; companyId: string; onRadarChanged?: () => void }) {
  const approvals = useResource(useCallback((signal) => fetchApprovals(token, companyId, signal), [token, companyId]))
  const [notice, setNotice] = useState<{ text: string; taskId?: string | null } | null>(null)
  return <section className="work-page"><h1>Approvals</h1>
    {notice && (
      <p role="status">
        {notice.text}{' '}
        {notice.taskId && <WorkspaceLink href={taskPath(companyId, notice.taskId)}>Open created task</WorkspaceLink>}
      </p>
    )}
    {approvals.state.status === 'loading' && <p role="status">Loading pending approvals…</p>}
    {approvals.state.status === 'error' && <LoadError error={approvals.state.error} onRetry={approvals.reload} />}
    {approvals.state.status === 'ready' && (approvals.state.data.length
      ? <div className="work-stack">{approvals.state.data.map((item) => <ApprovalCard key={item.id} item={item} token={token}
        companyId={companyId} onDecided={(decision, approvedTaskId) => {
          setNotice({
            text: decision === 'APPROVED' ? 'Request approved.' : 'Request rejected.',
            taskId: decision === 'APPROVED' ? approvedTaskId : null,
          })
          approvals.reload()
          onRadarChanged?.()
        }} />)}</div> : <p className="work-panel">No pending approvals.</p>)}
  </section>
}

function ApprovalCard({ token, companyId, item, onDecided }: {
  token: string; companyId: string; item: ApprovalRequest; onDecided: (decision: 'APPROVED' | 'REJECTED', approvedTaskId?: string | null) => void
}) {
  const action = useAction()
  const [decision, setDecision] = useState<'APPROVED' | 'REJECTED'>()
  const [selected, setSelected] = useState('')
  const permission = item.actionKind === 'TOOL_PERMISSION'
  const preview = permission || item.payloadDiffJson == null ? null : typeof item.payloadDiffJson === 'string' ? item.payloadDiffJson : JSON.stringify(item.payloadDiffJson, null, 2)
  const isTaskProposal = item.actionKind === 'CREATE_TASK' || item.actionKind === 'CREATE_SUBTASKS'
  const proposedTasks = isTaskProposal ? parseProposedTasksFromApproval(item.payloadDiffJson) : []

  return <article className="work-panel work-stack">
    <header className="work-heading"><h2>{labelFor(item.actionKind)}</h2>
      {item.riskTier && <Badge value={labelFor(item.riskTier)} tone="warning" />}</header>
    <p>{item.summary}</p>
    <p className="work-meta">{item.agentName} · {codeDate(item.requestedAt)}</p>
    {proposedTasks.length > 0 && (
      <div className="approval-proposed-tasks work-stack" aria-label="Proposed tasks">
        {proposedTasks.map((draft, idx) => {
          const suggestedAssignee = draft.assigneeUserName
            ? `${draft.assigneeUserName} (Person)`
            : draft.assignedAgentName
              ? `${draft.assignedAgentName} (Agent)`
              : draft.assignedAgentId
                ? 'Assigned agent'
                : draft.assigneeUserId
                  ? 'Assigned person'
                  : 'Unassigned'
          return (
            <div key={`${draft.title}-${idx}`} className="approval-proposed-task work-stack">
              <div className="work-heading">
                <strong>{draft.title}</strong>
                {draft.priority && <Badge value={labelFor(draft.priority)} />}
              </div>
              {draft.description && <p className="work-prose">{draft.description}</p>}
              <div className="work-actions work-meta">
                <span>Assignee: {suggestedAssignee}</span>
                {draft.parentTaskId && (
                  <>
                    <span aria-hidden="true">·</span>
                    <WorkspaceLink href={taskPath(companyId, draft.parentTaskId)}>
                      Parent: {draft.parentIssueKey ?? 'Open parent task'}
                    </WorkspaceLink>
                  </>
                )}
              </div>
              {draft.acceptanceCriteria && (
                <p className="work-meta">Acceptance criteria: {draft.acceptanceCriteria}</p>
              )}
            </div>
          )
        })}
      </div>
    )}
    {permission && <PermissionApprovalFields item={item} decision={undefined} selected="" onSelect={setSelected} />}
    {preview && <details className="work-details"><summary>Proposed changes</summary><pre className="work-prose">{preview}</pre></details>}
    <div className="work-actions">
      <WorkspaceLink className="action-button" href={agentPath(companyId, item.agentId)}>View agent</WorkspaceLink>
      {item.taskId && <WorkspaceLink className="action-button" href={taskPath(companyId, item.taskId)}>View task</WorkspaceLink>}
      {item.runId && <WorkspaceLink className="action-button" href={`${agentPath(companyId, item.agentId, 'runs')}?${new URLSearchParams({ run: item.runId })}`}>View run</WorkspaceLink>}
    </div>
    <div className="work-actions">
      <button className="primary-button" type="button" onClick={() => setDecision('APPROVED')}>
        {isTaskProposal ? 'Approve & create' : 'Approve'}
      </button>
      <button className="action-button" type="button" onClick={() => setDecision('REJECTED')}>Reject</button>
    </div>
    {decision && <Dialog title={decision === 'APPROVED' ? (isTaskProposal ? 'Approve and create task' : 'Approve request') : 'Reject request'} onClose={() => {
      if (!action.busy) { setDecision(undefined); setSelected(''); action.setMessage('') }
    }}>
      <div className="work-stack">
        <p>{item.summary}</p>
        {permission && <PermissionApprovalFields item={item} decision={decision} selected={selected} onSelect={setSelected} />}
        <ActionError message={action.message} />
        <div><button type="button" className="primary-button" disabled={action.busy || (permission && needsPermissionOption(item, decision) && !selected)}
          onClick={() => void action.run(() => decideApproval(token, item.id, decision, selected || undefined), (result) => {
            setDecision(undefined)
            const approvedTaskId = result && typeof result === 'object' ? result.approvedTaskId : null
            onDecided(decision, approvedTaskId)
          })}>{decision === 'APPROVED' ? (isTaskProposal ? 'Confirm & create' : 'Confirm approval') : 'Confirm rejection'}</button></div>
      </div>
    </Dialog>}
  </article>
}

export function EmergencyPause({ token, companyId }: { token: string; companyId: string }) {
  const [open, setOpen] = useState(false)
  const pause = useResource(useCallback((signal) => fetchCompanyPause(token, companyId, signal), [token, companyId]))
  const current = pause.state.status === 'ready' ? pause.state.data : undefined
  const paused = current?.paused === true
  const action = useAction()
  return <section className="work-panel work-stack emergency-pause">
    <h2>Emergency pause</h2>
    <p>Pause company agent schedules, request cancellation of active runs, and block new starts.</p>
    {pause.state.status === 'loading' && <p role="status">Loading company pause status…</p>}
    {pause.state.status === 'error' && <LoadError error={pause.state.error} onRetry={pause.reload} />}
    {current && <>
      <p role="status">{paused ? 'Company is paused.' : 'Company is running.'}{current.reason && ` ${current.reason}`}</p>
      <div><button className="action-button" type="button" onClick={() => { action.setMessage(''); setOpen(true) }}>
        {paused ? 'Resume company' : 'Pause all agents'}
      </button></div>
    </>}
    {open && <Dialog title={paused ? 'Resume company' : 'Pause all agents'} onClose={() => { if (!action.busy) { setOpen(false); action.setMessage('') } }}>
      <form className="work-form" onSubmit={(event) => {
        event.preventDefault()
        const reason = new FormData(event.currentTarget).get('reason')?.toString().trim()
        void action.run(() => setCompanyPause(token, companyId, !paused, reason), (next) => { pause.setData(next); setOpen(false) })
      }}>
        <p>{paused ? 'Allow new runs and scheduled work to start again.' : 'New starts will be blocked across this company. Active runs may take time to stop.'}</p>
        {!paused && <label>Reason (optional)<textarea name="reason" rows={3} maxLength={500} /></label>}
        <ActionError message={action.message} />
        <div><button className="primary-button" disabled={action.busy}>{paused ? 'Confirm resume' : 'Confirm company pause'}</button></div>
      </form>
    </Dialog>}
  </section>
}
