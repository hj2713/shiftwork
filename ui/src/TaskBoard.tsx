import { useState } from 'react'
import {
  actorTypeLabel, allTaskStatuses, blockedReasonLabel, blockingKeysForTask, boardStatuses,
  labelChipStyle, resolveTaskAssignee, resolveTaskCreator, resolveTaskTypeBadgeName,
  resolveTaskUnblockDescriptor, resolveWorkProductCounts, unresolvedBlockerTotal,
} from './TaskHelpers'
import { ActorGlyph } from './TaskParticipantsPanel'
import { agentPath, taskPath } from './router'
import type { Agent, TaskLabel, TaskStatus, TaskSummary } from './types'
import { Badge, labelFor, WorkspaceLink } from './WorkspaceControls'

export function TaskLabelChips({ labels }: { labels?: TaskLabel[] }) {
  if (!labels?.length) return null
  return (
    <ul className="task-label-list" aria-label="Task labels">
      {labels.map((label) => (
        <li key={label.id}>
          <span className="task-label-chip" style={labelChipStyle(label.color)}>
            <span className="task-label-chip__dot" aria-hidden="true" />
            {label.name}
          </span>
        </li>
      ))}
    </ul>
  )
}

export function TaskListView({
  companyId,
  tasks,
  agents,
}: {
  companyId: string
  tasks: TaskSummary[]
  agents: Agent[]
}) {
  return (
    <ul className="work-list">
      {tasks.map((task) => {
        const assignee = resolveTaskAssignee(task)
        const creator = resolveTaskCreator(task)
        const assignedAgent = assignee.type === 'AGENT' && assignee.id
          ? agents.find((a) => a.id === assignee.id)
          : undefined
        const unblock = resolveTaskUnblockDescriptor(task)
        const blockers = blockingKeysForTask(task)
        const blockerCount = blockers.length > 0 ? blockers.length : unresolvedBlockerTotal(task)
        const typeBadge = resolveTaskTypeBadgeName(task)
        const wpCounts = resolveWorkProductCounts(task)
        return (
          <li key={task.id} className={`work-row task-list-row${task.hasUnreadUpdates ? ' is-unread' : ''}`}>
            <div className="task-list-row__main">
              <div className="task-list-row__title-line">
                {task.hasUnreadUpdates && (
                  <span className="task-unread-dot" role="img" aria-label="Unread updates" title="Unread updates" />
                )}
                <span className="mono work-meta">{task.issueKey}</span>
                {typeBadge && <Badge value={typeBadge} />}
                <WorkspaceLink className="work-row-link" href={taskPath(companyId, task.id)}>
                  {task.title}
                </WorkspaceLink>
                {(task.parentIssueKey ?? task.parentTaskKey) && task.parentTaskId && (
                  <WorkspaceLink className="work-meta task-parent-chip" href={taskPath(companyId, task.parentTaskId)}>
                    Subtask of {task.parentIssueKey ?? task.parentTaskKey}
                  </WorkspaceLink>
                )}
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
                    {assignee.type === 'NONE'
                      ? 'Unassigned'
                      : `${assignee.name} (${actorTypeLabel(assignee.type)})`}
                  </span>
                </span>
                <span aria-hidden="true">·</span>
                <span>
                  Created by {creator.label} ({actorTypeLabel(creator.type)})
                  {task.createdByType === 'AGENT' && task.createdByAgentId && task.createdByRunId && (
                    <>
                      {' · '}
                      <WorkspaceLink
                        href={`${agentPath(companyId, task.createdByAgentId, 'runs')}?${new URLSearchParams({ run: task.createdByRunId })}`}
                      >
                        Run
                      </WorkspaceLink>
                    </>
                  )}
                </span>
                {task.subtaskCount !== undefined && task.subtaskCount > 0 && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>{task.completedSubtaskCount ?? 0}/{task.subtaskCount} subtasks</span>
                  </>
                )}
                {task.contractVersion !== undefined && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>Contract v{task.contractVersion}</span>
                  </>
                )}
                {blockerCount > 0 && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>
                      {blockers.length > 0
                        ? `Blocked by ${blockers.join(', ')}`
                        : `Blocked by ${blockerCount} blocker${blockerCount === 1 ? '' : 's'}`}
                    </span>
                  </>
                )}
                {task.status === 'BLOCKED' && (unblock?.resolvedWaitingOnLabel || unblock?.reasonCode) && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>
                      {unblock.resolvedWaitingOnLabel
                        ? `Waiting on ${unblock.resolvedWaitingOnLabel}`
                        : blockedReasonLabel(unblock.reasonCode)}
                    </span>
                  </>
                )}
              </div>
            </div>
            <div className="work-actions">
              {wpCounts.commits > 0 && (
                <Badge value={`${wpCounts.commits} commit${wpCounts.commits === 1 ? '' : 's'}`} />
              )}
              {wpCounts.prs > 0 && (
                <Badge value={`${wpCounts.prs} PR${wpCounts.prs === 1 ? '' : 's'}`} />
              )}
              {wpCounts.previews > 0 && <Badge value="Preview ready" tone="success" />}
              {task.hasEscalatedClarification && <Badge value="Escalated" tone="warning" />}
              {Boolean(task.pendingClarificationCount && task.pendingClarificationCount > 0) && (
                <Badge value={`${task.pendingClarificationCount} question${task.pendingClarificationCount === 1 ? '' : 's'}`} tone="warning" />
              )}
              <Badge value={labelFor(task.priority)} />
              <Badge value={labelFor(task.status)} />
              {task.activeRunStatus && <Badge value={labelFor(task.activeRunStatus)} tone="warning" />}
            </div>
          </li>
        )
      })}
    </ul>
  )
}

export function TaskBoardView({
  companyId,
  tasks,
  agents,
  movingTaskId,
  onMoveStatus,
}: {
  companyId: string
  tasks: TaskSummary[]
  agents: Agent[]
  movingTaskId: string | null
  onMoveStatus: (task: TaskSummary, nextStatus: TaskStatus) => void
}) {
  const [draggingTaskId, setDraggingTaskId] = useState<string | null>(null)
  const [dropTarget, setDropTarget] = useState<TaskStatus | null>(null)

  const hasCancelled = tasks.some((task) => task.status === 'CANCELLED')
  const columns = hasCancelled ? allTaskStatuses : boardStatuses

  return (
    <div className="task-board" role="region" aria-label="Task status board">
      {columns.map((columnStatus) => {
        const columnTasks = tasks.filter((task) => task.status === columnStatus)
        const headingId = `board-col-${columnStatus}`
        return (
          <section
            key={columnStatus}
            className={`task-board-col${dropTarget === columnStatus ? ' is-drop-target' : ''}`}
            aria-labelledby={headingId}
            onDragOver={(event) => {
              if (!draggingTaskId) return
              event.preventDefault()
              if (dropTarget !== columnStatus) setDropTarget(columnStatus)
            }}
            onDragLeave={(event) => {
              if (!event.currentTarget.contains(event.relatedTarget as Node | null) && dropTarget === columnStatus) {
                setDropTarget(null)
              }
            }}
            onDrop={(event) => {
              event.preventDefault()
              const droppedId = event.dataTransfer.getData('text/plain') || draggingTaskId
              setDraggingTaskId(null)
              setDropTarget(null)
              if (!droppedId) return
              const found = tasks.find((t) => t.id === droppedId)
              if (found && found.status !== columnStatus) {
                onMoveStatus(found, columnStatus)
              }
            }}
          >
            <header className="task-board-col__header">
              <h2 id={headingId}>{labelFor(columnStatus)}</h2>
              <span className="work-badge">{columnTasks.length}</span>
            </header>

            {columnTasks.length === 0 ? (
              <p className="task-board-col__empty work-meta">No tasks</p>
            ) : (
              <div className="task-board-col__cards">
                {columnTasks.map((task) => {
                  const assignee = resolveTaskAssignee(task)
                  const creator = resolveTaskCreator(task)
                  const assignedAgent = assignee.type === 'AGENT' && assignee.id
                    ? agents.find((a) => a.id === assignee.id)
                    : undefined
                  const unblock = resolveTaskUnblockDescriptor(task)
                  const blockers = blockingKeysForTask(task)
                  const blockerCount = blockers.length > 0 ? blockers.length : unresolvedBlockerTotal(task)
                  const typeBadge = resolveTaskTypeBadgeName(task)
                  const wpCounts = resolveWorkProductCounts(task)
                  return (
                    <article
                      key={task.id}
                      className={`task-card${task.hasUnreadUpdates ? ' is-unread' : ''}`}
                      draggable={movingTaskId !== task.id}
                      onDragStart={(event) => {
                        setDraggingTaskId(task.id)
                        event.dataTransfer.setData('text/plain', task.id)
                        event.dataTransfer.effectAllowed = 'move'
                      }}
                      onDragEnd={() => {
                        setDraggingTaskId(null)
                        setDropTarget(null)
                      }}
                    >
                      <header className="task-card__top">
                        <div className="task-card__key-wrap">
                          {task.hasUnreadUpdates && (
                            <span className="task-unread-dot" role="img" aria-label="Unread updates" title="Unread updates" />
                          )}
                          <span className="mono work-meta">{task.issueKey}</span>
                          {typeBadge && <Badge value={typeBadge} />}
                        </div>
                        <div className="task-card__badges">
                          {blockerCount > 0 && <Badge value={`Blocked (${blockerCount})`} tone="warning" />}
                          {wpCounts.commits > 0 && (
                            <Badge value={`${wpCounts.commits} commit${wpCounts.commits === 1 ? '' : 's'}`} />
                          )}
                          {wpCounts.prs > 0 && (
                            <Badge value={`${wpCounts.prs} PR${wpCounts.prs === 1 ? '' : 's'}`} />
                          )}
                          {wpCounts.previews > 0 && <Badge value="Preview ready" tone="success" />}
                          {task.hasEscalatedClarification && <Badge value="Escalated" tone="warning" />}
                          <Badge value={labelFor(task.priority)} />
                          {task.activeRunStatus && <Badge value={labelFor(task.activeRunStatus)} tone="warning" />}
                        </div>
                      </header>

                      <h3 className="task-card__heading">
                        <WorkspaceLink className="task-card__title" href={taskPath(companyId, task.id)}>
                          {task.title}
                        </WorkspaceLink>
                      </h3>

                      <TaskLabelChips labels={task.labels} />

                      {blockerCount > 0 && (
                        <p className="task-card__waiting work-meta">
                          {blockers.length > 0
                            ? `Blocked by ${blockers.join(', ')}`
                            : `Blocked by ${blockerCount} prerequisite${blockerCount === 1 ? '' : 's'}`}
                        </p>
                      )}

                      {task.status === 'BLOCKED' && (unblock?.resolvedWaitingOnLabel || unblock?.reasonCode) && (
                        <p className="task-card__waiting work-meta">
                          {unblock.resolvedWaitingOnLabel ? `Waiting on ${unblock.resolvedWaitingOnLabel}` : blockedReasonLabel(unblock.reasonCode)}
                        </p>
                      )}

                      <footer className="task-card__footer">
                        <div className="task-card__people work-meta">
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
                            <span>{assignee.name}</span>
                          </span>
                          <span>By {creator.label}</span>
                        </div>

                        <label className="task-card__move">
                          <span className="visually-hidden">Status for {task.issueKey}</span>
                          <select
                            aria-label={`Status for ${task.issueKey}`}
                            value={task.status}
                            disabled={movingTaskId === task.id}
                            onChange={(event) => {
                              const nextStatus = event.target.value as TaskStatus
                              if (nextStatus !== task.status) onMoveStatus(task, nextStatus)
                            }}
                          >
                            {allTaskStatuses.map((s) => (
                              <option key={s} value={s}>{labelFor(s)}</option>
                            ))}
                          </select>
                        </label>
                      </footer>
                    </article>
                  )
                })}
              </div>
            )}
          </section>
        )
      })}
    </div>
  )
}
