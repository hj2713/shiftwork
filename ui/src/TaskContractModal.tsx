import { useCallback, useMemo } from 'react'
import { fetchTaskContractRevisions } from './api'
import { computeContractFieldDiffs, isEndpointUnavailable, resolveTaskCreator } from './TaskHelpers'
import type { TaskContractRevision, TaskDetail } from './types'
import { Badge, codeDate, Dialog, LoadError } from './WorkspaceControls'
import { useResource } from './workspaceData'

export function TaskContractModal({
  token,
  companyId,
  task,
  onClose,
}: {
  token: string
  companyId: string
  task: TaskDetail
  onClose: () => void
}) {
  const revisions = useResource(
    useCallback((signal) => fetchTaskContractRevisions(token, companyId, task.id, signal), [token, companyId, task.id]),
  )

  const list = useMemo(() => {
    if (revisions.state.status === 'ready' && revisions.state.data.length > 0) {
      return [...revisions.state.data].sort((a, b) => a.version - b.version)
    }
    const creator = resolveTaskCreator(task)
    const fallback: TaskContractRevision = {
      id: `current-${task.id}`,
      version: task.contractVersion ?? 1,
      title: task.title,
      description: task.description,
      acceptanceCriteria: task.acceptanceCriteria ?? null,
      linkedDocIds: task.linkedDocIds,
      customFields: task.customFields ?? null,
      authorType: creator.type,
      authorLabel: creator.label,
      createdAt: task.contractUpdatedAt ?? task.createdAt,
    }
    return [fallback]
  }, [revisions.state, task])

  const unavailable = revisions.state.status === 'error' && isEndpointUnavailable(revisions.state.error)

  return (
    <Dialog title="Acceptance contract history" onClose={onClose}>
      <div className="work-stack">
        <p className="work-meta">
          Every change to title, description, acceptance criteria, or linked docs increments the contract version so runs never get evaluated silently against stale instructions.
        </p>

        {revisions.state.status === 'loading' && <p role="status">Loading contract revisions…</p>}
        {revisions.state.status === 'error' && !unavailable && (
          <LoadError error={revisions.state.error} onRetry={revisions.reload} />
        )}

        {(revisions.state.status === 'ready' || unavailable) && (
          <ol className="task-revision-list">
            {[...list].reverse().map((rev) => {
              const previous = list.find((item) => item.version === rev.version - 1)
              const diffs = computeContractFieldDiffs(previous, rev)
              return (
                <li key={rev.id} className="work-panel work-stack task-revision-item">
                  <div className="work-heading">
                    <div className="work-actions">
                      <Badge value={`Contract v${rev.version}`} tone={rev.version === (task.contractVersion ?? 1) ? 'success' : undefined} />
                      <strong>{rev.authorLabel}</strong>
                    </div>
                    <time className="work-meta" dateTime={rev.createdAt}>{codeDate(rev.createdAt)}</time>
                  </div>
                  {previous && diffs.length > 0 ? (
                    <dl className="task-revision-diffs">
                      {diffs.map((diff) => (
                        <div key={diff.field} className="task-revision-diff">
                          <dt>{diff.field}</dt>
                          <dd>
                            <div className="task-diff-before">
                              <span className="work-meta">Before:</span>
                              <span className="work-prose">{diff.before}</span>
                            </div>
                            <div className="task-diff-after">
                              <span className="work-meta">After:</span>
                              <span className="work-prose">{diff.after}</span>
                            </div>
                          </dd>
                        </div>
                      ))}
                    </dl>
                  ) : (
                    <div className="work-stack">
                      <p><strong>{rev.title}</strong></p>
                      {rev.description && <p className="work-prose work-meta">{rev.description}</p>}
                      {rev.acceptanceCriteria && (
                        <div>
                          <p className="work-meta">Acceptance criteria</p>
                          <p className="work-prose">{rev.acceptanceCriteria}</p>
                        </div>
                      )}
                    </div>
                  )}
                </li>
              )
            })}
          </ol>
        )}
      </div>
    </Dialog>
  )
}
