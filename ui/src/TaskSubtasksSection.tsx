import { taskPath } from './router'
import { actorTypeLabel, blockingKeysForTask, resolveTaskAssignee, unresolvedBlockerTotal } from './TaskHelpers'
import { ActorGlyph } from './TaskParticipantsPanel'
import type { Agent, TaskDetail, TaskSummary } from './types'
import { Badge, labelFor, LoadError, WorkspaceLink } from './WorkspaceControls'

export function TaskSubtasksSection({
  companyId,
  task,
  subtasks,
  agents,
  loading,
  error,
  onAddSubtask,
  onRetry,
}: {
  companyId: string
  task: TaskDetail
  subtasks: TaskSummary[]
  agents: Agent[]
  loading: boolean
  error: unknown
  onAddSubtask: () => void
  onRetry: () => void
}) {
  const totalCount = subtasks.length || task.subtaskCount || 0
  const doneCount = subtasks.length
    ? subtasks.filter((sub) => sub.status === 'DONE').length
    : (task.completedSubtaskCount ?? 0)
  const depth = task.hierarchyDepth ?? (task.parentTaskId ? 1 : 0)

  return (
    <section className="work-panel work-stack task-subtasks-section" aria-labelledby="task-subtasks-heading">
      <div className="work-heading">
        <div className="work-actions">
          <h2 id="task-subtasks-heading">Subtasks</h2>
          {totalCount > 0 && (
            <span className="work-meta" aria-label={`${doneCount} of ${totalCount} subtasks done`}>
              {doneCount}/{totalCount} done
            </span>
          )}
        </div>
        <button type="button" className="action-button" onClick={onAddSubtask}>
          + Add subtask
        </button>
      </div>

      {totalCount > 0 && (
        <div className="task-subtasks-progress-wrap">
          <progress
            className="task-subtasks-progress"
            value={doneCount}
            max={totalCount}
            aria-label="Subtasks completion"
            aria-valuetext={`${doneCount} of ${totalCount} done`}
          />
        </div>
      )}

      {depth >= 1 && (
        <p className="work-meta">
          {depth >= 2
            ? 'Nested subtask depth 2+. Agent-created subtasks under this item flatten to siblings automatically.'
            : 'Subtask under a parent task.'}
        </p>
      )}

      {loading && subtasks.length === 0 && <p role="status" className="work-meta">Loading subtasks…</p>}
      {Boolean(error) && <LoadError error={error} onRetry={onRetry} />}

      {!loading && !error && subtasks.length === 0 && (
        <p className="work-meta">No subtasks yet. Break larger work into smaller deliverables.</p>
      )}

      {subtasks.length > 0 && (
        <ul className="work-list task-subtasks-list">
          {subtasks.map((sub) => {
            const assignee = resolveTaskAssignee(sub)
            const assignedAgent = assignee.type === 'AGENT' && assignee.id
              ? agents.find((a) => a.id === assignee.id)
              : undefined
            const blockers = blockingKeysForTask(sub)
            const blockerCount = blockers.length > 0 ? blockers.length : unresolvedBlockerTotal(sub)
            return (
              <li key={sub.id} className="work-row task-subtask-row">
                <div className="task-subtask-row__main">
                  <div className="task-list-row__title-line">
                    <span className="mono work-meta">{sub.issueKey || sub.taskKey}</span>
                    <WorkspaceLink className="work-row-link" href={taskPath(companyId, sub.id)}>
                      {sub.title}
                    </WorkspaceLink>
                  </div>
                  <div className="work-actions work-meta">
                    <span className="task-inline-actor">
                      {assignee.type !== 'NONE' && (
                        <ActorGlyph
                          type={assignee.type}
                          name={assignee.name}
                          agentId={assignee.type === 'AGENT' ? assignee.id : null}
                          characterVersion={assignedAgent?.characterVersion}
                          paletteId={assignedAgent?.paletteId}
                          size={16}
                        />
                      )}
                      <span>
                        {assignee.type === 'NONE'
                          ? 'Unassigned'
                          : `${assignee.name} (${actorTypeLabel(assignee.type)})`}
                      </span>
                    </span>
                    {blockerCount > 0 && (
                      <span>
                        {blockers.length > 0
                          ? `Waiting on ${blockers.join(', ')}`
                          : `Blocked by ${blockerCount} prerequisite${blockerCount === 1 ? '' : 's'}`}
                      </span>
                    )}
                  </div>
                </div>
                <div className="work-actions">
                  <Badge value={labelFor(sub.priority)} />
                  <Badge value={labelFor(sub.status)} tone={sub.status === 'DONE' ? 'success' : sub.status === 'BLOCKED' ? 'warning' : undefined} />
                </div>
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}
