import { useCallback, useEffect, useState } from 'react'
import { ApiError, decideApproval, fetchApprovals } from './api'
import type { ApprovalRequest } from './types'
import { ActionError, Badge, labelFor, LoadError, useAction } from './WorkspaceControls'
import { needsPermissionOption, PermissionApprovalFields } from './PermissionApprovalFields'
import { useResource } from './workspaceData'

type Decision = 'APPROVED' | 'REJECTED'

const closedStatuses = ['APPROVED', 'REJECTED', 'EXPIRED'] as const
const decisionMessage = {
  APPROVED: 'Request approved.', REJECTED: 'Request rejected.', EXPIRED: 'This approval expired.',
}

export function RunApprovals({ token, companyId, runId, approvalId, onDecision }: {
  token: string; companyId: string; runId: string; approvalId?: string; onDecision: (notice: string) => void
}) {
  const [attempt, setAttempt] = useState(0)
  const approvals = useResource(useCallback(async (signal: AbortSignal) => {
    const matching = (item: ApprovalRequest) => item.runId === runId && (!approvalId || item.id === approvalId)
    const pending = (await fetchApprovals(token, companyId, signal)).filter(matching)
    if (pending.length || !approvalId) return pending
    const decided = await Promise.all(closedStatuses.map((status) => fetchApprovals(token, companyId, signal, { status })))
    return decided.flat().filter(matching)
  }, [token, companyId, runId, approvalId, attempt]))
  const empty = approvals.state.status === 'ready' && approvals.state.data.length === 0
  useEffect(() => {
    if (!empty || attempt >= 2) return
    const timer = window.setTimeout(() => setAttempt((value) => value + 1), 3000)
    return () => window.clearTimeout(timer)
  }, [empty, attempt])

  return <section className="work-stack" aria-label="Run approvals">
    {(approvals.state.status === 'loading' || (empty && attempt < 2)) && <p className="work-meta">Waiting for approval details…</p>}
    {empty && attempt >= 2 && <div className="work-actions">
      <p>No approval request is available for this run.</p>
      <button type="button" className="action-button" onClick={approvals.reload}>Refresh approvals</button>
    </div>}
    {approvals.state.status === 'error' && (approvals.state.error instanceof ApiError && approvals.state.error.status === 403
      ? <p>A company owner can review this request.</p>
      : <LoadError error={approvals.state.error} onRetry={approvals.reload} />)}
    {approvals.state.status === 'ready' && approvals.state.data.map((item) => item.status === 'PENDING'
      ? <RunApprovalCard key={item.id} token={token} item={item} onDecided={(decision) => {
        onDecision(decisionMessage[decision])
        if (approvals.state.status === 'ready') {
          approvals.setData(approvals.state.data.map((entry) => entry.id === item.id ? { ...entry, status: decision } : entry))
        }
      }} />
      : <p key={item.id} className="work-meta">{item.summary} · {labelFor(item.status)}</p>)}
  </section>
}

function RunApprovalCard({ token, item, onDecided }: {
  token: string; item: ApprovalRequest; onDecided: (decision: Decision) => void
}) {
  const action = useAction()
  const [decision, setDecision] = useState<Decision>()
  const [selected, setSelected] = useState('')
  const permission = item.actionKind === 'TOOL_PERMISSION'
  const taskProposal = item.actionKind === 'CREATE_TASK' || item.actionKind === 'CREATE_SUBTASKS'
  const consequence = decision === 'APPROVED'
    ? taskProposal ? 'Create the proposed task.' : 'Approve this action and let the run continue.'
    : taskProposal ? 'Leave the proposed task uncreated.' : 'Reject this action and stop the run.'
  return <article className="work-panel work-stack">
    <header className="work-heading">
      <h3>{labelFor(item.actionKind)}</h3>
      {item.riskTier && <Badge value={labelFor(item.riskTier)} tone="warning" />}
    </header>
    <p className="work-prose">{item.summary}</p>
    {permission && <PermissionApprovalFields item={item} decision={decision} selected={selected} onSelect={setSelected} />}
    {decision ? <>
      <p>{consequence}</p>
      <div className="work-actions">
        <button className="primary-button" type="button" disabled={action.busy || (permission && needsPermissionOption(item, decision) && !selected)}
          onClick={() => void action.run(async () => {
            await decideApproval(token, item.id, decision, selected || undefined)
            onDecided(decision)
          })}>
          {decision === 'APPROVED' ? 'Confirm approval' : 'Confirm rejection'}
        </button>
        <button className="action-button" type="button" disabled={action.busy}
          onClick={() => { setDecision(undefined); setSelected(''); action.setMessage('') }}>Back</button>
      </div>
    </> : <div className="work-actions">
      <button className="primary-button" type="button" onClick={() => setDecision('APPROVED')}>Approve</button>
      <button className="action-button" type="button" onClick={() => setDecision('REJECTED')}>Reject</button>
    </div>}
    <ActionError message={action.message} />
  </article>
}
