import { taskPath } from './router'
import { TaskLabelChips } from './TaskBoard'
import {
  actorTypeLabel, blockingKeysForTask, isTaskBlockedByDependencies, isTaskReadyForWork,
  resolveTaskAssignee, resolveTaskCreator, resolveTaskTypeBadgeName, sortReadyTasks, unresolvedBlockerTotal,
} from './TaskHelpers'
import { ActorGlyph } from './TaskParticipantsPanel'
import type { Agent, CompanyMember, TaskSummary } from './types'
import { Badge, codeDate, labelFor, WorkspaceLink } from './WorkspaceControls'

export function TaskReadyQueueView({
  companyId,
  tasks,
  agents,
  members,
  updatingTaskId,
  onAssignTask,
}: {
  companyId: string
  tasks: TaskSummary[]
  agents: Agent[]
  members: CompanyMember[]
  updatingTaskId: string | null
  onAssignTask: (task: TaskSummary, assigneeSelectValue: string) => void
}) {
  const readyTasks = sortReadyTasks(tasks.filter((task) => isTaskReadyForWork(task)))
  const readyUnassigned = readyTasks.filter((task) => resolveTaskAssignee(task).type === 'NONE')
  const readyAssigned = readyTasks.filter((task) => resolveTaskAssignee(task).type !== 'NONE')
  const blockedByDependencies = sortReadyTasks(
    tasks.filter((task) => task.status !== 'DONE' && task.status !== 'CANCELLED' && isTaskBlockedByDependencies(task)),
  )

  return (
    <div className="task-ready-queue work-stack" aria-label="Ready-to-Work Queue">
      <section className="work-panel work-stack" aria-labelledby="ready-unassigned-heading">
        <header className="work-heading">
          <div>
            <h2 id="ready-unassigned-heading">Ready &amp; Unassigned</h2>
            <p className="work-meta">Actionable unblocked tasks waiting for an owner.</p>
          </div>
          <span className="work-badge">{readyUnassigned.length}</span>
        </header>
        {readyUnassigned.length === 0 ? (
          <p className="work-meta">No unassigned ready tasks right now.</p>
        ) : (
          <ul className="work-list">
            {readyUnassigned.map((task) => {
              const creator = resolveTaskCreator(task)
              const typeBadge = resolveTaskTypeBadgeName(task)
              return (
                <li key={task.id} className="work-row task-list-row">
                  <div className="task-list-row__main">
                    <div className="task-list-row__title-line">
                      <span className="mono work-meta">{task.issueKey}</span>
                      {typeBadge && <Badge value={typeBadge} />}
                      <WorkspaceLink className="work-row-link" href={taskPath(companyId, task.id)}>
                        {task.title}
                      </WorkspaceLink>
                    </div>
                    <TaskLabelChips labels={task.labels} />
                    <div className="task-list-row__meta work-meta">
                      <span>Created by {creator.label} ({actorTypeLabel(creator.type)})</span>
                      {(task.parentIssueKey ?? task.parentTaskKey) && (
                        <>
                          <span aria-hidden="true">·</span>
                          <span>Subtask of {task.parentIssueKey ?? task.parentTaskKey}</span>
                        </>
                      )}
                      {task.dueAt && (
                        <>
                          <span aria-hidden="true">·</span>
                          <span>Due {codeDate(task.dueAt)}</span>
                        </>
                      )}
                    </div>
                  </div>
                  <div className="work-actions">
                    <Badge value={labelFor(task.priority)} />
                    <label className="task-ready-assign">
                      <span className="visually-hidden">Assign {task.issueKey}</span>
                      <select
                        aria-label={`Assign ${task.issueKey}`}
                        value=""
                        disabled={updatingTaskId === task.id}
                        onChange={(event) => {
                          if (event.target.value) onAssignTask(task, event.target.value)
                        }}
                      >
                        <option value="">Assign to…</option>
                        {agents.some((a) => a.status !== 'ARCHIVED') && (
                          <optgroup label="Agents">
                            {agents.filter((a) => a.status !== 'ARCHIVED').map((a) => (
                              <option key={`AGENT:${a.id}`} value={`AGENT:${a.id}`}>{a.name}</option>
                            ))}
                          </optgroup>
                        )}
                        {members.length > 0 && (
                          <optgroup label="People">
                            {members.map((m) => (
                              <option key={`USER:${m.userId}`} value={`USER:${m.userId}`}>{m.displayName}</option>
                            ))}
                          </optgroup>
                        )}
                      </select>
                    </label>
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </section>

      <section className="work-panel work-stack" aria-labelledby="ready-assigned-heading">
        <header className="work-heading">
          <div>
            <h2 id="ready-assigned-heading">Ready &amp; Assigned</h2>
            <p className="work-meta">Unblocked work owned by an agent or teammate and ready to run.</p>
          </div>
          <span className="work-badge">{readyAssigned.length}</span>
        </header>
        {readyAssigned.length === 0 ? (
          <p className="work-meta">No assigned ready tasks right now.</p>
        ) : (
          <ul className="work-list">
            {readyAssigned.map((task) => {
              const assignee = resolveTaskAssignee(task)
              const assignedAgent = assignee.type === 'AGENT' && assignee.id
                ? agents.find((a) => a.id === assignee.id)
                : undefined
              return (
                <li key={task.id} className="work-row task-list-row">
                  <div className="task-list-row__main">
                    <div className="task-list-row__title-line">
                      <span className="mono work-meta">{task.issueKey}</span>
                      <WorkspaceLink className="work-row-link" href={taskPath(companyId, task.id)}>
                        {task.title}
                      </WorkspaceLink>
                    </div>
                    <TaskLabelChips labels={task.labels} />
                    <div className="task-list-row__meta work-meta">
                      <span className="task-inline-actor">
                        {assignee.type !== 'NONE' && (
                          <ActorGlyph
                            type={assignee.type}
                            name={assignee.name}
                            agentId={assignee.type === 'AGENT' ? assignee.id : null}
                            characterVersion={assignedAgent?.characterVersion}
                            paletteId={assignedAgent?.paletteId}
                            size={18}
                          />
                        )}
                        <span>
                          {assignee.name} ({actorTypeLabel(assignee.type === 'USER' ? 'USER' : 'AGENT')})
                        </span>
                      </span>
                      {(task.parentIssueKey ?? task.parentTaskKey) && (
                        <>
                          <span aria-hidden="true">·</span>
                          <span>Subtask of {task.parentIssueKey ?? task.parentTaskKey}</span>
                        </>
                      )}
                    </div>
                  </div>
                  <div className="work-actions">
                    <Badge value={labelFor(task.priority)} />
                    <Badge value={labelFor(task.status)} />
                    {task.activeRunStatus && <Badge value={labelFor(task.activeRunStatus)} tone="warning" />}
                    <WorkspaceLink className="action-button" href={taskPath(companyId, task.id)}>
                      Open
                    </WorkspaceLink>
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </section>

      <section className="work-panel work-stack" aria-labelledby="ready-blocked-heading">
        <header className="work-heading">
          <div>
            <h2 id="ready-blocked-heading">Blocked by Dependencies</h2>
            <p className="work-meta">Tasks waiting for prerequisite deliverables to finish.</p>
          </div>
          <span className="work-badge">{blockedByDependencies.length}</span>
        </header>
        {blockedByDependencies.length === 0 ? (
          <p className="work-meta">No tasks are waiting on dependency blockers.</p>
        ) : (
          <ul className="work-list">
            {blockedByDependencies.map((task) => {
              const keys = blockingKeysForTask(task)
              const assignee = resolveTaskAssignee(task)
              return (
                <li key={task.id} className="work-row task-list-row">
                  <div className="task-list-row__main">
                    <div className="task-list-row__title-line">
                      <span className="mono work-meta">{task.issueKey}</span>
                      <WorkspaceLink className="work-row-link" href={taskPath(companyId, task.id)}>
                        {task.title}
                      </WorkspaceLink>
                    </div>
                    <div className="task-list-row__meta work-meta">
                      <span>
                        Waiting on{' '}
                        <strong>
                          {keys.length > 0 ? keys.join(', ') : `${unresolvedBlockerTotal(task) || 1} prerequisite`}
                        </strong>
                      </span>
                      {assignee.type !== 'NONE' && (
                        <>
                          <span aria-hidden="true">·</span>
                          <span>{assignee.name}</span>
                        </>
                      )}
                    </div>
                  </div>
                  <div className="work-actions">
                    <Badge value="Waiting on blocker" tone="warning" />
                    <Badge value={labelFor(task.priority)} />
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </section>
    </div>
  )
}
