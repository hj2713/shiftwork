import { useId, useState } from 'react'
import { submitTaskReview } from './api'
import { buildReviewerVerdictViews, reviewPolicyLabel } from './TaskHelpers'
import { ActorGlyph } from './TaskParticipantsPanel'
import type { TaskDetail, TaskPendingReviewer, TaskReviewDecision, TaskReviewOutcome } from './types'
import { ActionError, Badge, codeDate, LoadError, useAction } from './WorkspaceControls'

export function TaskReviewBar({
  token,
  companyId,
  task,
  decisions,
  loading,
  error,
  unavailable = false,
  pendingRequiredReviewers = [],
  onSubmitted,
  onRetry,
}: {
  token: string
  companyId: string
  task: TaskDetail
  decisions: TaskReviewDecision[]
  loading: boolean
  error: unknown
  unavailable?: boolean
  pendingRequiredReviewers?: TaskPendingReviewer[]
  onSubmitted: () => void
  onRetry: () => void
}) {
  const headingId = useId()
  const noteId = useId()
  const action = useAction()
  const [note, setNote] = useState('')
  const [statusNotice, setStatusNotice] = useState('')

  const verdicts = buildReviewerVerdictViews(task, decisions)
  const policy = task.reviewPolicy ?? task.reviewSummary?.policy ?? 'NONE'
  const shouldRender =
    task.status === 'IN_REVIEW'
    || verdicts.length > 0
    || policy !== 'NONE'
    || pendingRequiredReviewers.length > 0

  if (!shouldRender) return null

  const contractVersion = task.contractVersion ?? 1
  const terminalTask = task.status === 'DONE' || task.status === 'CANCELLED'
  const canSubmit = !unavailable && !terminalTask && (task.status === 'IN_REVIEW' || policy !== 'NONE' || verdicts.length > 0)

  function handleDecision(outcome: TaskReviewOutcome) {
    setStatusNotice('')
    void action.run(async () => {
      await submitTaskReview(token, companyId, task.id, {
        outcome,
        note: note.trim() || null,
        runId: task.latestReportRunId ?? null,
      })
      setNote('')
      setStatusNotice(
        outcome === 'APPROVED'
          ? `Approved against Contract v${contractVersion}.`
          : 'Changes requested. Task returned for follow-up.',
      )
      onSubmitted()
    })
  }

  return (
    <section className="work-panel work-stack task-review-bar" aria-labelledby={headingId}>
      <div className="work-heading">
        <div>
          <h2 id={headingId}>Reviewer sign-offs</h2>
          <p className="work-meta">
            Sign-offs bind to <strong>Contract v{contractVersion}</strong>. Spec edits automatically mark earlier approvals stale.
          </p>
        </div>
        <Badge value={reviewPolicyLabel(policy)} />
      </div>

      {pendingRequiredReviewers.length > 0 && (
        <div className="work-warning" role="alert">
          <strong>Review required before marking Done:</strong>{' '}
          {pendingRequiredReviewers.map((r) => (r.reason ? `${r.name} (${r.reason})` : r.name)).join(', ')}.
        </div>
      )}

      {loading && <p role="status">Loading review decisions…</p>}
      {error ? <LoadError error={error} onRetry={onRetry} /> : null}

      {!loading && !error && (
        verdicts.length === 0 ? (
          <p className="work-meta">
            No reviewers assigned yet. Add a Reviewer in People &amp; agents or submit your sign-off below.
          </p>
        ) : (
          <ul className="task-reviewer-list">
            {verdicts.map((item) => (
              <li key={item.key} className="task-reviewer-row">
                <div className="task-reviewer-row__main">
                  <div className="task-actor-row">
                    <ActorGlyph
                      type={item.reviewerType}
                      name={item.name}
                      agentId={item.agentId}
                      size={24}
                    />
                    <strong>{item.name}</strong>
                    <Badge value={item.statusLabel} tone={item.tone} />
                  </div>
                  {item.decision?.note && <p className="work-prose work-meta">{item.decision.note}</p>}
                </div>
                {item.decision?.createdAt && (
                  <time className="work-meta" dateTime={item.decision.createdAt}>
                    {codeDate(item.decision.createdAt)}
                  </time>
                )}
              </li>
            ))}
          </ul>
        )
      )}

      {canSubmit && (
        <div className="task-review-form work-stack">
          <label htmlFor={noteId}>
            Review note <span className="work-meta">(optional)</span>
            <textarea
              id={noteId}
              rows={2}
              value={note}
              placeholder="Summarize verification results or changes requested…"
              onChange={(event) => setNote(event.target.value)}
            />
          </label>
          {statusNotice && <p className="work-meta" role="status">{statusNotice}</p>}
          <ActionError message={action.message} />
          <div className="work-actions">
            <button
              type="button"
              className="primary-button"
              disabled={action.busy}
              onClick={() => handleDecision('APPROVED')}
            >
              {action.busy ? 'Submitting…' : `Approve v${contractVersion}`}
            </button>
            <button
              type="button"
              className="action-button"
              disabled={action.busy}
              onClick={() => handleDecision('CHANGES_REQUESTED')}
            >
              Request changes
            </button>
          </div>
        </div>
      )}
    </section>
  )
}
