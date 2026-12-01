import { useCallback, useState } from 'react'
import { decideApproval, fetchApprovals, fetchCompanyPause, setCompanyPause } from './api'
import { agentPath, taskPath } from './router'
import type { ApprovalRequest } from './types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { useResource } from './workspaceData'

export function ApprovalsWorkspace({ token, companyId }: { token: string; companyId: string }) {
  const approvals = useResource(useCallback((signal) => fetchApprovals(token, companyId, signal), [token, companyId]))
  const [notice, setNotice] = useState('')
  return <section className="work-page"><h1>Approvals</h1>
    {notice && <p role="status">{notice}</p>}
    {approvals.state.status === 'loading' && <p role="status">Loading pending approvals…</p>}
    {approvals.state.status === 'error' && <LoadError error={approvals.state.error} onRetry={approvals.reload} />}
    {approvals.state.status === 'ready' && (approvals.state.data.length
      ? <div className="work-stack">{approvals.state.data.map((item) => <ApprovalCard key={item.id} item={item} token={token}
        companyId={companyId} onDecided={(decision) => {
          setNotice(decision === 'APPROVED' ? 'Request approved.' : 'Request rejected.')
          approvals.reload()
        }} />)}</div> : <p className="work-panel">No pending approvals.</p>)}
  </section>
}

function ApprovalCard({ token, companyId, item, onDecided }: {
  token: string; companyId: string; item: ApprovalRequest; onDecided: (decision: 'APPROVED' | 'REJECTED') => void
}) {
  const action = useAction()
  const [decision, setDecision] = useState<'APPROVED' | 'REJECTED'>()
  const preview = item.payloadDiffJson == null ? null : typeof item.payloadDiffJson === 'string' ? item.payloadDiffJson : JSON.stringify(item.payloadDiffJson, null, 2)
  return <article className="work-panel work-stack">
    <header className="work-heading"><h2>{labelFor(item.actionKind)}</h2>
      {item.riskTier && <Badge value={labelFor(item.riskTier)} tone="warning" />}</header>
    <p>{item.summary}</p>
    <p className="work-meta">{item.agentName} · {codeDate(item.requestedAt)}</p>
    {preview && <details className="work-details"><summary>Proposed changes</summary><pre className="work-prose">{preview}</pre></details>}
    <div className="work-actions">
      <WorkspaceLink className="action-button" href={agentPath(companyId, item.agentId)}>View agent</WorkspaceLink>
      {item.taskId && <WorkspaceLink className="action-button" href={taskPath(companyId, item.taskId)}>View task</WorkspaceLink>}
      {item.runId && <WorkspaceLink className="action-button" href={`${agentPath(companyId, item.agentId, 'runs')}?${new URLSearchParams({ run: item.runId })}`}>View run</WorkspaceLink>}
    </div>
    <div className="work-actions">
      <button className="primary-button" type="button" onClick={() => setDecision('APPROVED')}>Approve</button>
      <button className="action-button" type="button" onClick={() => setDecision('REJECTED')}>Reject</button>
    </div>
    {decision && <Dialog title={decision === 'APPROVED' ? 'Approve request' : 'Reject request'} onClose={() => {
      if (!action.busy) { setDecision(undefined); action.setMessage('') }
    }}>
      <div className="work-stack">
        <p>{item.summary}</p><ActionError message={action.message} />
        <div><button type="button" className="primary-button" disabled={action.busy}
          onClick={() => void action.run(() => decideApproval(token, item.id, decision), () => {
            setDecision(undefined); onDecided(decision)
          })}>{decision === 'APPROVED' ? 'Confirm approval' : 'Confirm rejection'}</button></div>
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
