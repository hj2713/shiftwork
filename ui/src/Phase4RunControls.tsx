import { useCallback, useId, useState, type FormEvent } from 'react'
import { fetchRunMilestones, fetchRunSpeculation, steerRun, stopRun } from './api'
import { PHASE4_LIVE_INTERVAL_MS, usePhase4Snapshot } from './phase4Data'
import type { RunStatus, TaskRun } from './types'
import { ActionError, Badge, useAction } from './WorkspaceControls'

type RunScope = { token: string; companyId: string; runId: string }

export function supportsRunControls(status: RunStatus) {
  return status === 'QUEUED' || status === 'AWAITING_LOCAL_RUNNER' || status === 'RUNNING' || status === 'AWAITING_APPROVAL'
}

export function MilestoneChecklist({ token, companyId, runId, live }: RunScope & { live: boolean }) {
  const load = useCallback((signal: AbortSignal) => fetchRunMilestones(token, companyId, runId, signal),
    [token, companyId, runId])
  const progress = usePhase4Snapshot(load, live ? PHASE4_LIVE_INTERVAL_MS : undefined)
  const heading = useId()
  if (progress?.runId !== runId || !progress.items?.length) return null
  const passed = progress.items.filter((item) => item.passes).length

  return <section className="work-stack phase4-milestones" aria-labelledby={heading}>
    <div className="work-heading">
      <h3 id={heading}>Milestone checklist</h3>
      <span className="work-meta" role="status">{passed} of {progress.items.length} verified</span>
    </div>
    <progress aria-label="Verified milestones" value={passed} max={progress.items.length} />
    <ol>
      {progress.items.map((item) => <li key={item.id}>
        <Badge value={item.passes ? 'Verified' : 'Pending'} tone={item.passes ? 'success' : undefined} />
        <div>
          <p>{item.description}</p>
          {(Boolean(item.steps?.length) || (item.passes && item.verifiedCommitSha)) && <details>
            <summary>Verification details</summary>
            {Boolean(item.steps?.length) && <ul>{item.steps?.map((step, index) => <li key={index}>{step}</li>)}</ul>}
            {item.passes && item.verifiedCommitSha && <code>{item.verifiedCommitSha}</code>}
          </details>}
        </div>
      </li>)}
    </ol>
  </section>
}

export function ReadOnlyPreparation({ token, companyId, runId, approvalId }: RunScope & { approvalId?: string }) {
  const load = useCallback((signal: AbortSignal) => fetchRunSpeculation(token, companyId, runId, signal),
    [token, companyId, runId])
  const sessions = usePhase4Snapshot(load, PHASE4_LIVE_INTERVAL_MS)
  if (!Array.isArray(sessions) || !sessions.some((session) =>
    session.parentRunId === runId && (!approvalId || session.approvalId === approvalId) &&
    session.status === 'RUNNING' && session.readOnlyEnforced === true)) return null
  return <p className="work-warning" role="status">Waiting for your approval. A read-only preparation session is active.</p>
}

export function ActiveRunControls({ token, companyId, run, onStopped }: {
  token: string; companyId: string; run: TaskRun; onStopped: (updated: TaskRun) => void
}) {
  const inputId = useId()
  const [guidance, setGuidance] = useState('')
  const [confirmStop, setConfirmStop] = useState(false)
  const [receipt, setReceipt] = useState('')
  const action = useAction()
  const canSend = supportsRunControls(run.status) && run.status !== 'AWAITING_APPROVAL' && !run.cancelRequested && !confirmStop

  function send(event: FormEvent) {
    event.preventDefault()
    if (!canSend || !guidance.trim() || guidance.includes('\0')) return
    void action.run(async () => {
      const response = await steerRun(token, companyId, run.id, guidance.trim())
      if (response?.runId !== run.id) throw new Error('Invalid guidance receipt')
      return response.status
    }, (status) => {
      if (status !== 'CANCELLED') setGuidance('')
      setReceipt(status === 'APPLIED' ? 'Guidance applied.' : status === 'DELIVERED' ? 'Guidance delivered to the worker.'
        : status === 'CANCELLED' ? 'Guidance was cancelled.' : 'Guidance queued for this run.')
    }, 'Could not send guidance. Check whether the run is still active and try again.')
  }

  return <div className="work-stack phase4-run-controls">
    {canSend && <form className="work-stack" onSubmit={send}>
      <label htmlFor={inputId}>Guide this run</label>
      <textarea id={inputId} placeholder="Send guidance…" rows={2} maxLength={16000}
        value={guidance} disabled={action.busy} onChange={(event) => { setGuidance(event.target.value); setReceipt('') }} />
      <div><button className="action-button" type="submit" disabled={action.busy || !guidance.trim() || guidance.includes('\0')}>
        Send guidance
      </button></div>
    </form>}
    {receipt && <p className="work-meta" role="status">{receipt}</p>}
    {run.cancelRequested ? <p role="status">Cancellation requested. Waiting for the run to stop.</p> : confirmStop ? (
      <div className="work-stack">
        <p>Stop this run? Shiftwork will request that committed work be kept.</p>
        <div className="work-actions">
          <button className="action-button" type="button" disabled={action.busy}
            onClick={() => void action.run(() => stopRun(token, companyId, run.id), onStopped, 'Could not stop the run. Try again.')}>
            Confirm stop
          </button>
          <button className="action-button" type="button" disabled={action.busy} onClick={() => setConfirmStop(false)}>Keep running</button>
        </div>
      </div>
    ) : <div><button className="action-button" type="button" disabled={action.busy} onClick={() => {
      action.setMessage('')
      setConfirmStop(true)
    }}>Stop run</button></div>}
    <ActionError message={action.message} />
  </div>
}
