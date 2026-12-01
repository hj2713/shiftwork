import { useState } from 'react'
import { createTaskRelation, deleteTaskRelation } from './api'
import { taskPath } from './router'
import { blockingKeysForTask, isEndpointUnavailable, splitTaskRelations } from './TaskHelpers'
import type { TaskDetail, TaskRelation, TaskRelationType, TaskSummary } from './types'
import { ActionError, Badge, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'

type LinkMode = 'BLOCKS_THIS' | 'THIS_BLOCKS' | 'DISCOVERED_FROM' | 'RELATES_TO'

function linkInputs(taskId: string, otherTaskId: string, mode: LinkMode): {
  sourceTaskId: string
  targetTaskId: string
  relationType: TaskRelationType
  direction: 'OUTGOING' | 'INCOMING'
} {
  switch (mode) {
    case 'BLOCKS_THIS':
      return { sourceTaskId: otherTaskId, targetTaskId: taskId, relationType: 'BLOCKS', direction: 'INCOMING' }
    case 'THIS_BLOCKS':
      return { sourceTaskId: taskId, targetTaskId: otherTaskId, relationType: 'BLOCKS', direction: 'OUTGOING' }
    case 'DISCOVERED_FROM':
      return { sourceTaskId: taskId, targetTaskId: otherTaskId, relationType: 'DISCOVERED_FROM', direction: 'OUTGOING' }
    case 'RELATES_TO':
      return { sourceTaskId: taskId, targetTaskId: otherTaskId, relationType: 'RELATES_TO', direction: 'OUTGOING' }
  }
}

export function TaskDependenciesSection({
  token,
  companyId,
  task,
  relations,
  allTasks,
  loading,
  error,
  unavailable = false,
  onChanged,
  onRetry,
}: {
  token: string
  companyId: string
  task: TaskDetail
  relations: TaskRelation[]
  allTasks: TaskSummary[]
  loading: boolean
  error: unknown
  unavailable?: boolean
  onChanged: () => void
  onRetry: () => void
}) {
  const action = useAction()
  const [adding, setAdding] = useState(false)
  const [linkMode, setLinkMode] = useState<LinkMode>('BLOCKS_THIS')
  const [otherTaskId, setOtherTaskId] = useState('')

  const groups = splitTaskRelations(task.id, relations)
  const unresolvedBlockers = groups.blockedBy.filter((r) => r.sourceTaskStatus !== 'DONE')
  const summaryKeys = blockingKeysForTask(task, relations, task.id)
  const candidateTasks = allTasks.filter((item) => item.id !== task.id)
  const hasAny = relations.length > 0 || summaryKeys.length > 0

  async function handleAdd(event: React.FormEvent) {
    event.preventDefault()
    if (!otherTaskId) {
      action.setMessage('Choose a task to link.')
      return
    }
    const payload = linkInputs(task.id, otherTaskId, linkMode)
    await action.run(async () => {
      await createTaskRelation(token, companyId, task.id, payload)
      setOtherTaskId('')
      setAdding(false)
      onChanged()
    })
  }

  async function handleRemove(relationId: string) {
    await action.run(async () => {
      try {
        await deleteTaskRelation(token, companyId, task.id, relationId)
        onChanged()
      } catch (err) {
        if (isEndpointUnavailable(err)) return
        throw err
      }
    })
  }

  return (
    <section className="work-panel work-stack task-dependencies-section" aria-labelledby="task-dependencies-heading">
      <div className="work-heading">
        <div className="work-actions">
          <h2 id="task-dependencies-heading">Dependencies &amp; links</h2>
          {unresolvedBlockers.length > 0 && (
            <Badge value={`${unresolvedBlockers.length} blocking`} tone="warning" />
          )}
        </div>
        {!unavailable && candidateTasks.length > 0 && (
          <button
            type="button"
            className="action-button"
            aria-expanded={adding}
            onClick={() => { action.setMessage(''); setAdding((v) => !v) }}
          >
            {adding ? 'Close' : '+ Add link'}
          </button>
        )}
      </div>

      {adding && (
        <form className="work-form task-dependency-form" onSubmit={(event) => void handleAdd(event)}>
          <div className="work-fields">
            <label>
              Relationship
              <select value={linkMode} onChange={(event) => setLinkMode(event.target.value as LinkMode)}>
                <option value="BLOCKS_THIS">Is blocked by…</option>
                <option value="THIS_BLOCKS">Blocks…</option>
                <option value="DISCOVERED_FROM">Discovered from…</option>
                <option value="RELATES_TO">Relates to…</option>
              </select>
            </label>
            <label>
              Task
              <select value={otherTaskId} onChange={(event) => setOtherTaskId(event.target.value)}>
                <option value="">Choose a task…</option>
                {candidateTasks.map((candidate) => (
                  <option key={candidate.id} value={candidate.id}>
                    {candidate.issueKey} — {candidate.title} ({labelFor(candidate.status)})
                  </option>
                ))}
              </select>
            </label>
          </div>
          <ActionError message={action.message} />
          <div className="work-actions">
            <button type="submit" className="primary-button" disabled={action.busy}>
              Save link
            </button>
          </div>
        </form>
      )}

      {!adding && <ActionError message={action.message} />}
      {loading && relations.length === 0 && <p role="status" className="work-meta">Loading links…</p>}
      {Boolean(error) && <LoadError error={error} onRetry={onRetry} />}

      {!loading && !error && !hasAny && (
        <p className="work-meta">No blockers, discoveries, or related links recorded.</p>
      )}

      {groups.blockedBy.length > 0 && (
        <div className="task-dependency-group work-stack">
          <h3>Blocked by</h3>
          <ul className="work-list">
            {groups.blockedBy.map((rel) => (
              <li key={rel.id} className="work-row task-dependency-row">
                <div className="task-list-row__title-line">
                  <span className="mono work-meta">{rel.sourceTaskKey}</span>
                  <WorkspaceLink className="work-row-link" href={taskPath(companyId, rel.sourceTaskId)}>
                    {rel.sourceTaskTitle}
                  </WorkspaceLink>
                </div>
                <div className="work-actions">
                  <Badge
                    value={labelFor(rel.sourceTaskStatus)}
                    tone={rel.sourceTaskStatus === 'DONE' ? 'success' : 'warning'}
                  />
                  <button
                    type="button"
                    className="text-button"
                    aria-label={`Remove blocker ${rel.sourceTaskKey}`}
                    disabled={action.busy}
                    onClick={() => void handleRemove(rel.id)}
                  >
                    Remove
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {groups.blockedBy.length === 0 && summaryKeys.length > 0 && (
        <p className="work-warning">Blocked by unresolved tasks: {summaryKeys.join(', ')}.</p>
      )}

      {groups.blocking.length > 0 && (
        <div className="task-dependency-group work-stack">
          <h3>Blocking</h3>
          <ul className="work-list">
            {groups.blocking.map((rel) => (
              <li key={rel.id} className="work-row task-dependency-row">
                <div className="task-list-row__title-line">
                  <span className="mono work-meta">{rel.targetTaskKey}</span>
                  <WorkspaceLink className="work-row-link" href={taskPath(companyId, rel.targetTaskId)}>
                    {rel.targetTaskTitle}
                  </WorkspaceLink>
                </div>
                <div className="work-actions">
                  <Badge value={labelFor(rel.targetTaskStatus)} />
                  <button
                    type="button"
                    className="text-button"
                    aria-label={`Remove link to ${rel.targetTaskKey}`}
                    disabled={action.busy}
                    onClick={() => void handleRemove(rel.id)}
                  >
                    Remove
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {(groups.discoveredFrom.length > 0 || groups.discoveredChildren.length > 0) && (
        <div className="task-dependency-group work-stack">
          <h3>Discovered work</h3>
          <ul className="work-list">
            {groups.discoveredFrom.map((rel) => (
              <li key={rel.id} className="work-row task-dependency-row">
                <div className="task-list-row__title-line">
                  <span className="work-meta">Discovered from</span>
                  <span className="mono work-meta">{rel.targetTaskKey}</span>
                  <WorkspaceLink className="work-row-link" href={taskPath(companyId, rel.targetTaskId)}>
                    {rel.targetTaskTitle}
                  </WorkspaceLink>
                </div>
                <div className="work-actions">
                  <Badge value={labelFor(rel.targetTaskStatus)} />
                  <button
                    type="button"
                    className="text-button"
                    aria-label={`Remove link to ${rel.targetTaskKey}`}
                    disabled={action.busy}
                    onClick={() => void handleRemove(rel.id)}
                  >
                    Remove
                  </button>
                </div>
              </li>
            ))}
            {groups.discoveredChildren.map((rel) => (
              <li key={rel.id} className="work-row task-dependency-row">
                <div className="task-list-row__title-line">
                  <span className="work-meta">Spawned discovery</span>
                  <span className="mono work-meta">{rel.sourceTaskKey}</span>
                  <WorkspaceLink className="work-row-link" href={taskPath(companyId, rel.sourceTaskId)}>
                    {rel.sourceTaskTitle}
                  </WorkspaceLink>
                </div>
                <div className="work-actions">
                  <Badge value={labelFor(rel.sourceTaskStatus)} />
                  <button
                    type="button"
                    className="text-button"
                    aria-label={`Remove link to ${rel.sourceTaskKey}`}
                    disabled={action.busy}
                    onClick={() => void handleRemove(rel.id)}
                  >
                    Remove
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {groups.related.length > 0 && (
        <div className="task-dependency-group work-stack">
          <h3>Related</h3>
          <ul className="work-list">
            {groups.related.map((rel) => {
              const otherId = rel.sourceTaskId === task.id ? rel.targetTaskId : rel.sourceTaskId
              const otherKey = rel.sourceTaskId === task.id ? rel.targetTaskKey : rel.sourceTaskKey
              const otherTitle = rel.sourceTaskId === task.id ? rel.targetTaskTitle : rel.sourceTaskTitle
              const otherStatus = rel.sourceTaskId === task.id ? rel.targetTaskStatus : rel.sourceTaskStatus
              return (
                <li key={rel.id} className="work-row task-dependency-row">
                  <div className="task-list-row__title-line">
                    <span className="mono work-meta">{otherKey}</span>
                    <WorkspaceLink className="work-row-link" href={taskPath(companyId, otherId)}>
                      {otherTitle}
                    </WorkspaceLink>
                  </div>
                  <div className="work-actions">
                    <Badge value={labelFor(otherStatus)} />
                    <button
                      type="button"
                      className="text-button"
                      aria-label={`Remove related link ${otherKey}`}
                      disabled={action.busy}
                      onClick={() => void handleRemove(rel.id)}
                    >
                      Remove
                    </button>
                  </div>
                </li>
              )
            })}
          </ul>
        </div>
      )}
    </section>
  )
}
