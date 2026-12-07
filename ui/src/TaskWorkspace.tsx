import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  ApiError, createTask, fetchAgent, fetchAgents, fetchApprovals,
  fetchCompanyMembers, fetchDocs, fetchTask, fetchTaskClarifications, fetchTaskLabels,
  fetchTaskRadarCounts, fetchTaskRelations, fetchTaskReviews, fetchTasks, fetchTaskSubtasks,
  fetchTaskTypes, fetchTaskWorkProducts, generateManualHandoff, markTaskRead, startTaskRun,
  updateTask, wakeTaskNow,
} from './api'
import { agentPath, chatPath, companyPath, navigateTo, taskPath } from './router'
import { RelatedContext } from './Phase4Context'
import { TaskBlackboard } from './TaskBlackboard'
import { TaskBoardView, TaskLabelChips, TaskListView } from './TaskBoard'
import { TaskClarificationCard } from './TaskClarificationCard'
import { TaskContractModal } from './TaskContractModal'
import { TaskDependenciesSection } from './TaskDependenciesSection'
import {
  ActiveTaskRun, isTerminal, NewTaskDialog, RunDetailDialog, RunFailure, RunRemediation, runStatuses, TaskEditor,
} from './TaskDialogs'
import { TaskGateModal } from './TaskGateModal'
import {
  actorTypeLabel, allTaskStatuses, blockedReasonLabel, blockingKeysForTask, extractMissingFields,
  extractPendingReviewers, filterTasksClientFallback, formatCooldownRemaining,
  isBlockerDependencyError, isEndpointUnavailable, isFixtureOrUnavailableError,
  isMissingRequiredFieldsError, isReviewRequiredError, isTaskBlockedByDependencies,
  isTaskReadyForWork, isVersionConflictError, mergeCompanyMembers, normalizeTaskWakeupStatus,
  parseAcceptanceItems, parseAssigneeSelectValue, resolveAvailableTaskTypes, resolveTaskAssignee,
  resolveTaskCreationMode, resolveTaskCreator, resolveTaskType, resolveTaskUnblockDescriptor,
  splitTaskRelations, taskPriorities, unresolvedBlockerTotal,
} from './TaskHelpers'
import { ActorGlyph, TaskParticipantsPanel } from './TaskParticipantsPanel'
import { TaskReadyQueueView } from './TaskReadyQueue'
import { TaskReviewBar } from './TaskReviewBar'
import { TaskSubtasksSection } from './TaskSubtasksSection'
import { TaskCustomFieldsSummary } from './TaskTypeFields'
import { TaskWorkProductsPanel } from './TaskWorkProductsPanel'
import type {
  Agent, ApprovalRequest, Company, CompanyMember, Profile, TaskClarification, TaskDetail,
  TaskLabel, TaskMissingField, TaskPendingReviewer, TaskPriority, TaskQueryFilters, TaskRadarCounts,
  TaskRelation, TaskReviewDecision, TaskRun, TaskStatus, TaskSummary, TaskType, TaskWorkProduct,
} from './types'
import { ActionError, Badge, codeDate, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { useResource } from './workspaceData'

export { isTerminal, NewTaskDialog, RunDetailDialog, RunFailure, RunRemediation, runStatuses }

function blockedTargetLabel(status?: TaskStatus): string {
  if (status === 'DONE') return 'Done'
  if (!status || status === 'IN_PROGRESS') return 'In Progress'
  return labelFor(status)
}

export function TaskWorkspace({
  token, company, profile, taskId, onRadarChanged,
}: {
  token: string; company: Company; profile?: Profile; taskId?: string; onRadarChanged?: () => void
}) {
  return taskId
    ? <TaskDetailView key={taskId} token={token} company={company} profile={profile} taskId={taskId} onRadarChanged={onRadarChanged} />
    : <TaskList token={token} companyId={company.id} profile={profile} onRadarChanged={onRadarChanged} />
}

type TaskViewMode = 'list' | 'board' | 'ready'

function readViewMode(): TaskViewMode {
  try {
    const raw = window.localStorage.getItem('shiftwork.tasksViewMode')
    if (raw === 'board' || raw === 'ready') return raw
    return 'list'
  } catch {
    return 'list'
  }
}

function writeViewMode(mode: TaskViewMode) {
  try {
    window.localStorage.setItem('shiftwork.tasksViewMode', mode)
  } catch {
    // Ignore storage errors in restricted environments.
  }
}

function TaskList({
  token, companyId, profile, onRadarChanged,
}: {
  token: string; companyId: string; profile?: Profile; onRadarChanged?: () => void
}) {
  const params = new URLSearchParams(window.location.search)
  const initialAgentId = params.get('agentId') ?? undefined
  const [status, setStatus] = useState<TaskStatus | undefined>()
  const [priority, setPriority] = useState<TaskPriority | undefined>()
  const [assigneeFilter, setAssigneeFilter] = useState(() => initialAgentId ? `AGENT:${initialAgentId}` : '')
  const [labelId, setLabelId] = useState<string | undefined>()
  const [searchText, setSearchText] = useState('')
  const [unreadOnly, setUnreadOnly] = useState(false)
  const [involvingMe, setInvolvingMe] = useState(false)
  const [reviewingOnly, setReviewingOnly] = useState(false)
  const [waitingOnMe, setWaitingOnMe] = useState(false)
  const [blockedOnly, setBlockedOnly] = useState(false)
  const [needsClarificationOnly, setNeedsClarificationOnly] = useState(false)
  const [viewMode, setViewMode] = useState<TaskViewMode>(readViewMode)
  const [creating, setCreating] = useState(false)
  const [quickDraft, setQuickDraft] = useState<{ title?: string; taskTypeKey?: string; status?: TaskStatus }>()
  const [quickTitle, setQuickTitle] = useState('')
  const [quickTypeKey, setQuickTypeKey] = useState('')
  const [quickBusy, setQuickBusy] = useState(false)
  const mountedRef = useRef(true)
  useEffect(() => {
    mountedRef.current = true
    return () => { mountedRef.current = false }
  }, [])

  const [gatePrompt, setGatePrompt] = useState<{
    task: TaskDetail
    missingFields: TaskMissingField[]
    pendingStatus?: TaskStatus
    targetActionLabel: string
  } | null>(null)
  const [movingTaskId, setMovingTaskId] = useState<string | null>(null)
  const [moveConflict, setMoveConflict] = useState<string>('')
  const [moveError, setMoveError] = useState<string>('')
  const [moveNotice, setMoveNotice] = useState<string>('')
  const [radarCounts, setRadarCounts] = useState<TaskRadarCounts | null>(null)
  const [pendingAgentProposals, setPendingAgentProposals] = useState<number>(0)

  const agentsRes = useResource(useCallback((signal) => fetchAgents(token, companyId, signal).catch(() => [] as Agent[]), [token, companyId]))
  const membersRes = useResource(useCallback((signal) => fetchCompanyMembers(token, companyId, signal).catch(() => [] as CompanyMember[]), [token, companyId]))
  const labelsRes = useResource(useCallback((signal) => fetchTaskLabels(token, companyId, signal).catch(() => [] as TaskLabel[]), [token, companyId]))
  const taskTypesRes = useResource(useCallback((signal) =>
    fetchTaskTypes(token, companyId, signal).catch((err) => {
      if (isFixtureOrUnavailableError(err)) return [] as TaskType[]
      throw err
    }), [token, companyId]))

  useEffect(() => {
    const controller = new AbortController()
    fetchTaskRadarCounts(token, companyId, controller.signal)
      .then((counts) => {
        if (!controller.signal.aborted && counts && typeof counts.needsInputCount === 'number') {
          setRadarCounts(counts)
        }
      })
      .catch(() => {})
    return () => controller.abort()
  }, [companyId, token])

  const agents = agentsRes.state.status === 'ready' && Array.isArray(agentsRes.state.data) ? agentsRes.state.data : []
  const selectedFilteredAgent = useMemo(() => {
    if (!assigneeFilter.startsWith('AGENT:')) return undefined
    const id = assigneeFilter.slice('AGENT:'.length)
    return agents.find((a) => a.id === id)
  }, [agents, assigneeFilter])

  useEffect(() => {
    if (!selectedFilteredAgent || resolveTaskCreationMode(selectedFilteredAgent.permissions) !== 'PROPOSE_APPROVAL') {
      setPendingAgentProposals(0)
      return
    }
    const controller = new AbortController()
    fetchApprovals(token, companyId, controller.signal, { agentId: selectedFilteredAgent.id })
      .then((list) => {
        if (controller.signal.aborted || !Array.isArray(list)) return
        const count = list.filter(
          (item: ApprovalRequest) =>
            item.agentId === selectedFilteredAgent.id
            && item.status === 'PENDING'
            && (item.actionKind === 'CREATE_TASK' || item.actionKind === 'CREATE_SUBTASKS'),
        ).length
        setPendingAgentProposals(count)
      })
      .catch(() => {})
    return () => controller.abort()
  }, [companyId, selectedFilteredAgent, token])
  const members = useMemo(
    () => mergeCompanyMembers(membersRes.state.status === 'ready' && Array.isArray(membersRes.state.data) ? membersRes.state.data : [], profile),
    [membersRes.state, profile],
  )
  const labels = labelsRes.state.status === 'ready' && Array.isArray(labelsRes.state.data) ? labelsRes.state.data : []
  const taskTypes = useMemo(
    () => resolveAvailableTaskTypes(taskTypesRes.state.status === 'ready' ? taskTypesRes.state.data : [], companyId),
    [companyId, taskTypesRes.state],
  )
  const defaultQuickTypeKey = quickTypeKey || (taskTypes.find((t) => t.isDefault)?.key ?? taskTypes[0]?.key ?? 'GENERAL')

  const queryFilters = useMemo<TaskQueryFilters>(() => {
    const query: TaskQueryFilters = {
      status,
      priority,
      labelId,
      q: searchText.trim() || undefined,
      unreadOnly: unreadOnly || undefined,
      involvingMe: involvingMe || undefined,
      participantRole: reviewingOnly ? 'REVIEWER' : undefined,
      waitingOnMe: waitingOnMe || undefined,
      blocked: blockedOnly || undefined,
      needsClarification: needsClarificationOnly || undefined,
    }
    if (assigneeFilter === 'UNASSIGNED') {
      query.unassigned = true
    } else if (assigneeFilter.startsWith('AGENT:')) {
      const id = assigneeFilter.slice('AGENT:'.length)
      query.assigneeType = 'AGENT'
      query.assignedAgentId = id
      query.agentId = id
    } else if (assigneeFilter.startsWith('USER:')) {
      query.assigneeType = 'USER'
      query.assigneeUserId = assigneeFilter.slice('USER:'.length)
    }
    return query
  }, [assigneeFilter, blockedOnly, involvingMe, labelId, needsClarificationOnly, priority, reviewingOnly, searchText, status, unreadOnly, waitingOnMe])

  const tasks = useResource(
    useCallback((signal) => fetchTasks(token, companyId, queryFilters, signal), [companyId, queryFilters, token]),
  )

  const filteredTasks = useMemo(() => {
    if (tasks.state.status !== 'ready') return []
    const clientFilters = {
      ...queryFilters,
      q: undefined,
      ...(radarCounts ? { waitingOnMe: undefined, needsClarification: undefined, blocked: undefined } : {}),
    }
    return filterTasksClientFallback(tasks.state.data, clientFilters, profile?.id)
  }, [profile?.id, queryFilters, radarCounts, tasks.state])

  const needsInputCount = useMemo(() => {
    if (radarCounts) return radarCounts.needsInputCount
    if (tasks.state.status !== 'ready') return 0
    return tasks.state.data.filter((t) => {
      const assignee = resolveTaskAssignee(t)
      const assignedToMe = Boolean(profile?.id && assignee.type === 'USER' && assignee.id === profile.id)
      const descriptor = resolveTaskUnblockDescriptor(t)
      const waitingOnUser = t.status === 'BLOCKED' && descriptor?.waitingOnType === 'USER'
        && (!profile?.id || !descriptor.waitingOnUserId || descriptor.waitingOnUserId === profile.id)
      return assignedToMe || waitingOnUser
    }).length
  }, [profile?.id, radarCounts, tasks.state])

  const readyCount = useMemo(() => {
    if (radarCounts?.readyCount !== undefined) return radarCounts.readyCount
    if (tasks.state.status !== 'ready') return 0
    return tasks.state.data.filter((t) => isTaskReadyForWork(t)).length
  }, [radarCounts, tasks.state])

  const hasActiveFilters = Boolean(
    status || priority || assigneeFilter || labelId || searchText.trim() || unreadOnly || involvingMe || reviewingOnly
    || waitingOnMe || blockedOnly || needsClarificationOnly,
  )

  function clearAllFilters() {
    setStatus(undefined)
    setPriority(undefined)
    setAssigneeFilter('')
    setLabelId(undefined)
    setSearchText('')
    setUnreadOnly(false)
    setInvolvingMe(false)
    setReviewingOnly(false)
    setWaitingOnMe(false)
    setBlockedOnly(false)
    setNeedsClarificationOnly(false)
    if (initialAgentId) navigateTo(taskPath(companyId))
  }

  function switchView(mode: TaskViewMode) {
    setViewMode(mode)
    writeViewMode(mode)
  }

  function handleListMutationError(task: TaskSummary, error: unknown, pendingStatus?: TaskStatus) {
    if (isVersionConflictError(error)) {
      setMoveConflict(`${task.issueKey} was updated in another session. Reload tasks to see the latest status.`)
      return
    }
    if (isMissingRequiredFieldsError(error)) {
      const missing = extractMissingFields(error)
      const fallbackDetail: TaskDetail = {
        ...task,
        description: null,
        goalSnapshot: null,
        linkedDocIds: [],
        latestReportText: null,
        latestReportRunId: null,
        latestReportSource: null,
        createdByLabel: task.createdByLabel ?? 'Owner',
        createdAt: task.createdAt ?? task.updatedAt,
      }
      const targetActionLabel = pendingStatus ? `move to ${labelFor(pendingStatus)}` : 'complete assignment'
      void fetchTask(token, companyId, task.id)
        .catch(() => fallbackDetail)
        .then((detail) => {
          if (mountedRef.current) {
            setGatePrompt({ task: detail, missingFields: missing, pendingStatus, targetActionLabel })
          }
        })
      return
    }
    if (isReviewRequiredError(error)) {
      const reviewers = extractPendingReviewers(error)
      const names = reviewers.map((r) => r.name).join(', ')
      setMoveError(
        names
          ? `Cannot mark ${task.issueKey} Done until review sign-off from ${names}.`
          : error instanceof Error ? error.message : 'Reviewer sign-off is required before marking Done.',
      )
      return
    }
    if (isBlockerDependencyError(error)) {
      const keys = error instanceof ApiError ? error.data?.blockingTaskKeys ?? [] : []
      const targetLabel = blockedTargetLabel(pendingStatus)
      setMoveError(
        keys.length > 0
          ? `Cannot move ${task.issueKey} to ${targetLabel} until ${keys.join(', ')} finish.`
          : error instanceof Error ? error.message : `Cannot move ${task.issueKey} to ${targetLabel} while blocked by prerequisite tasks.`,
      )
      return
    }
    setMoveError(error instanceof Error ? error.message : 'Could not update task.')
  }

  async function handleMoveStatus(task: TaskSummary, nextStatus: TaskStatus) {
    setMovingTaskId(task.id)
    setMoveConflict('')
    setMoveError('')
    setMoveNotice('')

    if ((nextStatus === 'IN_PROGRESS' || nextStatus === 'DONE') && isTaskBlockedByDependencies(task)) {
      const keys = blockingKeysForTask(task)
      const targetLabel = blockedTargetLabel(nextStatus)
      setMovingTaskId(null)
      setMoveError(
        keys.length > 0
          ? `Cannot move ${task.issueKey} to ${targetLabel} until ${keys.join(', ')} ${keys.length === 1 ? 'is' : 'are'} Done.`
          : `Cannot move ${task.issueKey} to ${targetLabel} while prerequisite blockers remain open.`,
      )
      return
    }

    try {
      const updated = await updateTask(token, companyId, task.id, {
        status: nextStatus,
        ...(task.version !== undefined ? { expectedVersion: task.version } : {}),
      })
      if (tasks.state.status === 'ready') {
        tasks.setData(tasks.state.data.map((item) => item.id === task.id ? { ...item, ...updated } : item))
      } else {
        tasks.reload()
      }
      if (nextStatus === 'DONE' && Array.isArray(updated.unblockedTasks) && updated.unblockedTasks.length > 0) {
        const list = updated.unblockedTasks.map((t) => t.issueKey ?? t.taskKey ?? t.id).filter(Boolean).join(', ')
        if (list) setMoveNotice(`Completing ${task.issueKey} unblocked ${list}.`)
      }
      onRadarChanged?.()
    } catch (error) {
      handleListMutationError(task, error, nextStatus)
    } finally {
      setMovingTaskId(null)
    }
  }

  async function handleQuickCapture(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (quickBusy) return
    const title = quickTitle.trim()
    if (!title) {
      setMoveError('Enter a title to capture a Backlog task.')
      return
    }
    setMoveError('')
    setMoveNotice('')
    setQuickBusy(true)
    const matchedType = taskTypes.find((t) => t.key === defaultQuickTypeKey)
    try {
      const created = await createTask(token, companyId, {
        title,
        status: 'BACKLOG',
        ...(matchedType && matchedType.key !== 'GENERAL' ? {
          taskTypeKey: matchedType.key,
          ...(!matchedType.id.startsWith('default-') ? { taskTypeId: matchedType.id } : {}),
        } : {}),
      })
      setQuickTitle('')
      if (tasks.state.status === 'ready') {
        tasks.setData([created, ...tasks.state.data])
      } else {
        tasks.reload()
      }
      setMoveNotice(`Captured ${created.issueKey} to Backlog.`)
      onRadarChanged?.()
    } catch (error) {
      if (isMissingRequiredFieldsError(error)) {
        setQuickDraft({ title, taskTypeKey: defaultQuickTypeKey, status: 'BACKLOG' })
        setCreating(true)
      } else {
        setMoveError(error instanceof Error ? error.message : 'Could not capture task.')
      }
    } finally {
      setQuickBusy(false)
    }
  }

  async function handleAssignTask(task: TaskSummary, assigneeSelectValue: string) {
    const parsed = parseAssigneeSelectValue(assigneeSelectValue)
    if (parsed.assigneeType === 'NONE') return
    setMovingTaskId(task.id)
    setMoveConflict('')
    setMoveError('')
    setMoveNotice('')
    try {
      const updated = await updateTask(token, companyId, task.id, {
        assignedAgentId: parsed.assignedAgentId,
        assigneeType: parsed.assigneeType,
        assigneeUserId: parsed.assigneeUserId,
        ...(task.version !== undefined ? { expectedVersion: task.version } : {}),
      })
      if (tasks.state.status === 'ready') {
        tasks.setData(tasks.state.data.map((item) => item.id === task.id ? { ...item, ...updated } : item))
      } else {
        tasks.reload()
      }
      onRadarChanged?.()
    } catch (error) {
      handleListMutationError(task, error)
    } finally {
      setMovingTaskId(null)
    }
  }

  return (
    <section className="work-page">
      <header className="work-heading">
        <div>
          <h1>Tasks</h1>
        </div>
        <div className="work-actions">
          <div className="task-view-toggle" role="group" aria-label="Task view mode">
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={viewMode === 'list'}
              onClick={() => switchView('list')}
            >
              List
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={viewMode === 'board'}
              onClick={() => switchView('board')}
            >
              Board
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={viewMode === 'ready'}
              onClick={() => switchView('ready')}
            >
              <span>Ready</span>
              {readyCount > 0 && <span className="task-pill-count">{readyCount}</span>}
            </button>
          </div>
          <button type="button" className="primary-button" onClick={() => { setQuickDraft(undefined); setCreating(true) }}>
            New task
          </button>
        </div>
      </header>

      <form className="work-panel task-quick-capture" onSubmit={(event) => void handleQuickCapture(event)}>
        <label className="task-quick-capture__input">
          <span className="visually-hidden">Quick capture task to Backlog</span>
          <input
            type="text"
            name="quickTitle"
            maxLength={240}
            value={quickTitle}
            placeholder="Quick capture to Backlog (title + Enter)…"
            onKeyDown={(event) => {
              if (event.key === 'Enter' && event.nativeEvent.isComposing) event.preventDefault()
            }}
            onChange={(event) => setQuickTitle(event.target.value)}
          />
        </label>
        <label className="task-quick-capture__type">
          <span className="visually-hidden">Task type</span>
          <select
            aria-label="Quick capture task type"
            value={defaultQuickTypeKey}
            onChange={(event) => setQuickTypeKey(event.target.value)}
          >
            {taskTypes.map((type) => (
              <option key={type.id} value={type.key}>{type.name}</option>
            ))}
          </select>
        </label>
        <button type="submit" className="action-button" disabled={quickBusy}>
          {quickBusy ? 'Adding…' : 'Add to Backlog'}
        </button>
      </form>

      <div role="search" className="work-panel work-stack task-filter-bar" aria-label="Filter tasks">
        <div className="work-form task-filter-grid">
          <label>
            Search
            <input
              type="search"
              value={searchText}
              placeholder="SW-12 or title"
              autoCorrect="off"
              autoCapitalize="none"
              spellCheck={false}
              onChange={(event) => setSearchText(event.target.value)}
            />
          </label>
          <label>
            Status
            <select value={status ?? ''} onChange={(event) => setStatus((event.target.value as TaskStatus) || undefined)}>
              <option value="">All statuses</option>
              {allTaskStatuses.map((value) => <option key={value} value={value}>{labelFor(value)}</option>)}
            </select>
          </label>
          <label>
            Priority
            <select value={priority ?? ''} onChange={(event) => setPriority((event.target.value as TaskPriority) || undefined)}>
              <option value="">All priorities</option>
              {taskPriorities.map((value) => <option key={value} value={value}>{labelFor(value)}</option>)}
            </select>
          </label>
          <label>
            Assignee
            <select value={assigneeFilter} onChange={(event) => setAssigneeFilter(event.target.value)}>
              <option value="">All assignees</option>
              <option value="UNASSIGNED">Unassigned</option>
              {members.length > 0 && (
                <optgroup label="People">
                  {members.map((m) => (
                    <option key={`USER:${m.userId}`} value={`USER:${m.userId}`}>{m.displayName}</option>
                  ))}
                </optgroup>
              )}
              {agents.length > 0 && (
                <optgroup label="Agents">
                  {agents.filter((a) => a.status !== 'ARCHIVED').map((a) => (
                    <option key={`AGENT:${a.id}`} value={`AGENT:${a.id}`}>{a.name}</option>
                  ))}
                </optgroup>
              )}
            </select>
          </label>
          {labels.length > 0 && (
            <label>
              Label
              <select value={labelId ?? ''} onChange={(event) => setLabelId(event.target.value || undefined)}>
                <option value="">All labels</option>
                {labels.map((label) => (
                  <option key={label.id} value={label.id}>{label.name}</option>
                ))}
              </select>
            </label>
          )}
        </div>

        <div className="task-quick-row">
          <div className="task-filter-pills" role="group" aria-label="Quick filters">
            <button
              type="button"
              className="task-pill-button task-pill-button--radar"
              aria-pressed={waitingOnMe}
              onClick={() => setWaitingOnMe((v) => !v)}
            >
              <span>Needs your input</span>
              {needsInputCount > 0 && <span className="task-pill-count">{needsInputCount}</span>}
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={involvingMe}
              onClick={() => setInvolvingMe((v) => !v)}
            >
              Involving me
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={reviewingOnly}
              onClick={() => setReviewingOnly((v) => !v)}
            >
              Reviewing
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={unreadOnly}
              onClick={() => setUnreadOnly((v) => !v)}
            >
              Unread
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={blockedOnly}
              onClick={() => setBlockedOnly((v) => !v)}
            >
              Blocked
            </button>
            <button
              type="button"
              className="task-pill-button"
              aria-pressed={needsClarificationOnly}
              onClick={() => setNeedsClarificationOnly((v) => !v)}
            >
              Needs clarification
            </button>
          </div>
          {hasActiveFilters && (
            <button type="button" className="text-button" onClick={clearAllFilters}>
              Clear filters
            </button>
          )}
        </div>
      </div>

      {selectedFilteredAgent && resolveTaskCreationMode(selectedFilteredAgent.permissions) === 'PROPOSE_APPROVAL' && pendingAgentProposals > 0 && (
        <div className="work-warning task-proposal-banner" role="status">
          <div className="work-heading">
            <span>
              {selectedFilteredAgent.name} creates tasks via Approvals and has <strong>{pendingAgentProposals}</strong> pending task proposal{pendingAgentProposals === 1 ? '' : 's'}.
            </span>
            <WorkspaceLink className="action-button" href={companyPath(companyId, 'approvals')}>
              Review proposals
            </WorkspaceLink>
          </div>
        </div>
      )}

      {taskTypesRes.state.status === 'error' && (
        <p className="work-warning" role="status">Could not load custom task types. Showing defaults.</p>
      )}
      {moveNotice && <p className="work-panel" role="status">{moveNotice}</p>}
      {moveConflict && (
        <div className="work-warning work-heading" role="alert">
          <span>{moveConflict}</span>
          <button type="button" className="action-button" onClick={() => { setMoveConflict(''); tasks.reload() }}>
            Reload tasks
          </button>
        </div>
      )}
      {moveError && <p className="feedback" role="alert">{moveError}</p>}

      {tasks.state.status === 'loading' && <p role="status">Loading tasks…</p>}
      {tasks.state.status === 'error' && <LoadError error={tasks.state.error} onRetry={tasks.reload} />}
      {tasks.state.status === 'ready' && (filteredTasks.length ? (
        viewMode === 'ready' ? (
          <TaskReadyQueueView
            companyId={companyId}
            tasks={filteredTasks}
            agents={agents}
            members={members}
            updatingTaskId={movingTaskId}
            onAssignTask={(task, value) => void handleAssignTask(task, value)}
          />
        ) : viewMode === 'board' ? (
          <TaskBoardView
            companyId={companyId}
            tasks={filteredTasks}
            agents={agents}
            movingTaskId={movingTaskId}
            onMoveStatus={(task, nextStatus) => void handleMoveStatus(task, nextStatus)}
          />
        ) : (
          <TaskListView companyId={companyId} tasks={filteredTasks} agents={agents} />
        )
      ) : (
        <p className="work-panel">{hasActiveFilters ? 'No tasks match these filters.' : 'No tasks yet.'}</p>
      ))}

      {creating && (
        <TaskEditor
          token={token}
          companyId={companyId}
          members={members}
          labels={labels}
          taskTypes={taskTypes}
          initialDraft={quickDraft}
          profile={profile}
          onLabelCreated={() => labelsRes.reload()}
          onClose={() => { setCreating(false); setQuickDraft(undefined) }}
          onSaved={(task) => { setCreating(false); setQuickDraft(undefined); navigateTo(taskPath(companyId, task.id)) }}
        />
      )}

      {gatePrompt && (
        <TaskGateModal
          token={token}
          companyId={companyId}
          task={gatePrompt.task}
          taskTypes={taskTypes}
          agents={agents}
          members={members}
          missingFields={gatePrompt.missingFields}
          pendingStatus={gatePrompt.pendingStatus}
          targetActionLabel={gatePrompt.targetActionLabel}
          onClose={() => setGatePrompt(null)}
          onCompleted={(updated) => {
            setGatePrompt(null)
            if (tasks.state.status === 'ready') {
              tasks.setData(tasks.state.data.map((item) => item.id === updated.id ? { ...item, ...updated } : item))
            } else {
              tasks.reload()
            }
            setMoveNotice(`Updated ${updated.issueKey} (${labelFor(updated.status)}).`)
            onRadarChanged?.()
          }}
        />
      )}
    </section>
  )
}

function WakeupRetryTime({ eligibleAt, seconds }: { eligibleAt?: string | null; seconds?: number | null }) {
  const [, setTick] = useState(0)
  useEffect(() => {
    if (!eligibleAt) return
    const timer = window.setInterval(() => setTick((tick) => tick + 1), 15_000)
    return () => window.clearInterval(timer)
  }, [eligibleAt])
  if (eligibleAt && Date.parse(eligibleAt) <= Date.now()) return <span>The cooldown has ended.</span>
  return <span>Next retry in {formatCooldownRemaining(eligibleAt, seconds)}.</span>
}

function TaskDetailView({
  token, company, profile, taskId, onRadarChanged,
}: {
  token: string; company: Company; profile?: Profile; taskId: string; onRadarChanged?: () => void
}) {
  const companyId = company.id
  const task = useResource(useCallback((signal) => fetchTask(token, companyId, taskId, signal), [token, companyId, taskId]))
  const [cachedTask, setCachedTask] = useState<TaskDetail | null>(null)
  useEffect(() => {
    if (task.state.status === 'ready') setCachedTask(task.state.data)
  }, [task.state])
  const current = task.state.status === 'ready' ? task.state.data : cachedTask
  const assignee = current ? resolveTaskAssignee(current) : null
  const agentId = assignee?.type === 'AGENT' ? assignee.id : null
  const hasLinks = Boolean(current?.linkedDocIds.length)

  const documents = useResource(useCallback((signal) => hasLinks ? fetchDocs(token, companyId, signal)
    : Promise.resolve([]), [token, companyId, hasLinks]))
  const agent = useResource(useCallback((signal) => agentId ? fetchAgent(token, companyId, agentId, signal)
    : Promise.resolve(null), [token, companyId, agentId]))
  const allAgentsRes = useResource(useCallback((signal) => fetchAgents(token, companyId, signal).catch(() => [] as Agent[]), [token, companyId]))
  const membersRes = useResource(useCallback((signal) => fetchCompanyMembers(token, companyId, signal).catch(() => [] as CompanyMember[]), [token, companyId]))
  const labelsRes = useResource(useCallback((signal) => fetchTaskLabels(token, companyId, signal).catch(() => [] as TaskLabel[]), [token, companyId]))
  const clarificationsRes = useResource(useCallback((signal) =>
    fetchTaskClarifications(token, companyId, taskId, signal).catch((err) => {
      if (isEndpointUnavailable(err)) return [] as TaskClarification[]
      throw err
    }), [token, companyId, taskId]))
  const subtasksRes = useResource(useCallback((signal) =>
    fetchTaskSubtasks(token, companyId, taskId, signal).catch((err) => {
      if (isEndpointUnavailable(err)) return [] as TaskSummary[]
      throw err
    }), [token, companyId, taskId]))
  const [relationsUnavailable, setRelationsUnavailable] = useState(false)
  const relationsRes = useResource(useCallback((signal) =>
    fetchTaskRelations(token, companyId, taskId, signal)
      .then((list) => { setRelationsUnavailable(false); return Array.isArray(list) ? list : [] })
      .catch((err) => {
        if (isEndpointUnavailable(err)) { setRelationsUnavailable(true); return [] as TaskRelation[] }
        throw err
      }), [token, companyId, taskId]))
  const allTasksRes = useResource(useCallback((signal) =>
    fetchTasks(token, companyId, {}, signal).catch(() => [] as TaskSummary[]), [token, companyId]))
  const taskTypesRes = useResource(useCallback((signal) =>
    fetchTaskTypes(token, companyId, signal).catch((err) => {
      if (isFixtureOrUnavailableError(err)) return [] as TaskType[]
      throw err
    }), [token, companyId]))
  const [workProductsUnavailable, setWorkProductsUnavailable] = useState(false)
  const workProductsRes = useResource(useCallback((signal) =>
    fetchTaskWorkProducts(token, companyId, taskId, signal)
      .then((list) => { setWorkProductsUnavailable(false); return Array.isArray(list) ? list : [] })
      .catch((err) => {
        if (isFixtureOrUnavailableError(err)) {
          setWorkProductsUnavailable(true)
          return [] as TaskWorkProduct[]
        }
        throw err
      }), [token, companyId, taskId]))
  const [reviewsUnavailable, setReviewsUnavailable] = useState(false)
  const reviewsRes = useResource(useCallback((signal) =>
    fetchTaskReviews(token, companyId, taskId, signal)
      .then((list) => { setReviewsUnavailable(false); return Array.isArray(list) ? list : [] })
      .catch((err) => {
        if (isFixtureOrUnavailableError(err)) {
          setReviewsUnavailable(true)
          return [] as TaskReviewDecision[]
        }
        throw err
      }), [token, companyId, taskId]))

  const action = useAction()
  const readAction = useAction()
  const wakeAction = useAction()
  const [editing, setEditing] = useState(false)
  const [creatingSubtask, setCreatingSubtask] = useState(false)
  const [showContractHistory, setShowContractHistory] = useState(false)
  const [gateModalState, setGateModalState] = useState<{
    missingFields: TaskMissingField[]
    pendingStatus?: TaskStatus
    retryRunManual?: boolean
    targetActionLabel: string
    autoSuggestOnOpen?: boolean
  } | null>(null)
  const [pendingRequiredReviewers, setPendingRequiredReviewers] = useState<TaskPendingReviewer[]>([])
  const [selectedRun, setSelectedRun] = useState<{ id: string; initial?: TaskRun }>()
  const [closedManualRun, setClosedManualRun] = useState<string>()
  const [notice, setNotice] = useState('')
  const [activityTick, setActivityTick] = useState(0)
  const [timelineWakeup, setTimelineWakeup] = useState<TaskDetail['wakeupStatus']>(null)
  const [readSupported, setReadSupported] = useState(true)
  const [clarificationOverrides, setClarificationOverrides] = useState<Record<string, TaskClarification>>({})
  const [cachedClarifications, setCachedClarifications] = useState<TaskClarification[]>([])
  const [cachedSubtasks, setCachedSubtasks] = useState<TaskSummary[]>([])
  const [cachedRelations, setCachedRelations] = useState<TaskRelation[]>([])
  const [cachedWorkProducts, setCachedWorkProducts] = useState<TaskWorkProduct[] | null>(null)
  const [cachedReviewDecisions, setCachedReviewDecisions] = useState<TaskReviewDecision[] | null>(null)
  const markedReadFor = useRef<string | null>(null)
  const currentSnapshotRef = useRef(current)
  currentSnapshotRef.current = current

  useEffect(() => {
    if (clarificationsRes.state.status === 'ready' && Array.isArray(clarificationsRes.state.data)) {
      setCachedClarifications(clarificationsRes.state.data)
    }
  }, [clarificationsRes.state])

  useEffect(() => {
    if (subtasksRes.state.status === 'ready' && Array.isArray(subtasksRes.state.data)) {
      setCachedSubtasks(subtasksRes.state.data)
    }
  }, [subtasksRes.state])

  useEffect(() => {
    if (relationsRes.state.status === 'ready' && Array.isArray(relationsRes.state.data)) {
      setCachedRelations(relationsRes.state.data)
    }
  }, [relationsRes.state])

  useEffect(() => {
    if (workProductsRes.state.status === 'ready' && Array.isArray(workProductsRes.state.data)) {
      setCachedWorkProducts(workProductsRes.state.data)
    }
  }, [workProductsRes.state])

  useEffect(() => {
    if (reviewsRes.state.status === 'ready' && Array.isArray(reviewsRes.state.data)) {
      setCachedReviewDecisions(reviewsRes.state.data)
    }
  }, [reviewsRes.state])

  const clarifications = useMemo(() => {
    const raw = clarificationsRes.state.status === 'ready' && Array.isArray(clarificationsRes.state.data)
      ? clarificationsRes.state.data
      : cachedClarifications
    const byId = new Map(raw.map((item) => [item.id, item]))
    for (const item of Object.values(clarificationOverrides)) {
      const saved = byId.get(item.id)
      if (!saved?.updatedAt || !item.updatedAt || Date.parse(saved.updatedAt) <= Date.parse(item.updatedAt)) byId.set(item.id, item)
    }
    return [...byId.values()]
  }, [cachedClarifications, clarificationOverrides, clarificationsRes.state])

  const allCompanyTasks = allTasksRes.state.status === 'ready' && Array.isArray(allTasksRes.state.data) ? allTasksRes.state.data : []

  const subtasks = useMemo(() => {
    const direct = subtasksRes.state.status === 'ready' && Array.isArray(subtasksRes.state.data)
      ? subtasksRes.state.data
      : cachedSubtasks
    if (direct.length > 0) return direct
    return allCompanyTasks.filter((t) => t.parentTaskId === taskId)
  }, [allCompanyTasks, cachedSubtasks, subtasksRes.state, taskId])

  const relations = useMemo(() => (
    relationsRes.state.status === 'ready' && Array.isArray(relationsRes.state.data)
      ? relationsRes.state.data
      : cachedRelations
  ), [cachedRelations, relationsRes.state])

  const detailTaskTypes = useMemo(
    () => resolveAvailableTaskTypes(taskTypesRes.state.status === 'ready' ? taskTypesRes.state.data : [], companyId),
    [companyId, taskTypesRes.state],
  )
  const allAgents = useMemo(
    () => (allAgentsRes.state.status === 'ready' && Array.isArray(allAgentsRes.state.data) ? allAgentsRes.state.data : []),
    [allAgentsRes.state],
  )
  const members = useMemo(
    () => mergeCompanyMembers(
      membersRes.state.status === 'ready' && Array.isArray(membersRes.state.data) ? membersRes.state.data : [],
      profile,
    ),
    [membersRes.state, profile],
  )
  const workProducts = workProductsRes.state.status === 'ready' && Array.isArray(workProductsRes.state.data)
    ? workProductsRes.state.data
    : (cachedWorkProducts ?? [])
  const reviewDecisions = useMemo(() => {
    if (reviewsRes.state.status === 'ready' && Array.isArray(reviewsRes.state.data) && reviewsRes.state.data.length > 0) {
      return reviewsRes.state.data
    }
    if (cachedReviewDecisions && cachedReviewDecisions.length > 0) {
      return cachedReviewDecisions
    }
    return current?.reviewDecisions ?? current?.reviewSummary?.decisions ?? []
  }, [cachedReviewDecisions, current?.reviewDecisions, current?.reviewSummary?.decisions, reviewsRes.state])

  const manualRunId = current?.activeRunStatus === 'AWAITING_MANUAL' ? current.activeRunId : null
  const openRun = selectedRun ?? (manualRunId && closedManualRun !== manualRunId ? { id: manualRunId } : undefined)

  // Auto-mark as read on opening task detail when unread (Phase 1.2).
  useEffect(() => {
    if (!current || markedReadFor.current === current.id) return
    if (current.hasUnreadUpdates !== true) return
    markedReadFor.current = current.id
    const targetId = current.id
    const startVersion = current.version
    const startUpdatedAt = current.updatedAt
    void markTaskRead(token, companyId, targetId, false)
      .then(() => {
        const latest = currentSnapshotRef.current
        if (latest && latest.id === targetId && latest.version === startVersion && latest.updatedAt === startUpdatedAt) {
          task.setData({ ...latest, hasUnreadUpdates: false })
        } else {
          task.reload()
        }
        onRadarChanged?.()
      })
      .catch((err) => {
        if (isEndpointUnavailable(err)) setReadSupported(false)
      })
  }, [companyId, current, onRadarChanged, task, token])

  async function toggleUnread() {
    if (!current) return
    const nextUnread = !(current.hasUnreadUpdates === true)
    await readAction.run(async () => {
      try {
        await markTaskRead(token, companyId, current.id, nextUnread)
        const latest = currentSnapshotRef.current
        if (latest && latest.id === current.id && latest.version === current.version) {
          task.setData({ ...latest, hasUnreadUpdates: nextUnread })
        } else {
          task.reload()
        }
        onRadarChanged?.()
      } catch (err) {
        if (isEndpointUnavailable(err)) {
          setReadSupported(false)
          return
        }
        throw err
      }
    })
  }

  async function start(manual: boolean) {
    await action.run(async () => {
      setNotice('')
      try {
        const run = await (manual ? generateManualHandoff(token, companyId, taskId)
          : startTaskRun(token, companyId, taskId, { allowManualFallback: true }))
        return { runId: run.id, initial: run }
      } catch (error) {
        if (isMissingRequiredFieldsError(error)) {
          const missing = extractMissingFields(error)
          setGateModalState({
            missingFields: missing,
            retryRunManual: manual,
            targetActionLabel: manual ? 'prepare manual handoff' : 'start a run',
          })
          return { gated: true as const }
        }
        if (!(error instanceof ApiError && error.status === 409)) throw error
        const fresh = await fetchTask(token, companyId, taskId)
        const runId = fresh.activeRunId ?? error.data?.activeRunId
        if (!runId) throw error
        return { runId, fresh }
      }
    }, (result) => {
      if ('gated' in result && result.gated) return
      if (result.fresh) {
        task.setData(result.fresh)
        setNotice('A run is already active for this task.')
      } else {
        task.reload()
        setActivityTick((t) => t + 1)
      }
      setSelectedRun({ id: result.runId, initial: result.initial })
    })
  }

  async function updateStatus(nextStatus: TaskStatus) {
    if (!current) return
    setPendingRequiredReviewers([])
    await action.run(async () => {
      try {
        return await updateTask(token, companyId, taskId, {
          status: nextStatus,
          ...(current.version !== undefined ? { expectedVersion: current.version } : {}),
        })
      } catch (error) {
        if (isMissingRequiredFieldsError(error)) {
          const missing = extractMissingFields(error)
          setGateModalState({
            missingFields: missing,
            pendingStatus: nextStatus,
            targetActionLabel: `move to ${labelFor(nextStatus)}`,
          })
          return null
        }
        if (isReviewRequiredError(error)) {
          const reviewers = extractPendingReviewers(error)
          setPendingRequiredReviewers(reviewers)
          const names = reviewers.map((r) => r.name).join(', ')
          throw new ApiError(
            422,
            names
              ? `Reviewer sign-off required before marking Done: waiting on ${names}.`
              : error instanceof Error ? error.message : 'Reviewer sign-off is required before marking Done.',
            undefined,
            error instanceof ApiError ? error.data : undefined,
          )
        }
        if (isBlockerDependencyError(error)) {
          const keys = error instanceof ApiError ? error.data?.blockingTaskKeys ?? [] : []
          const targetLabel = blockedTargetLabel(nextStatus)
          throw new ApiError(
            422,
            keys.length > 0
              ? `Cannot move ${current.issueKey} to ${targetLabel} until ${keys.join(', ')} finish.`
              : error instanceof Error ? error.message : `Cannot move ${current.issueKey} to ${targetLabel} while blocked by prerequisite tasks.`,
            undefined,
            error instanceof ApiError ? error.data : undefined,
          )
        }
        if (isVersionConflictError(error)) {
          throw new ApiError(409, 'This task changed elsewhere. Reload the task to review the latest state.')
        }
        throw error
      }
    }, (updated) => {
      if (!updated) return
      task.setData(updated)
      setActivityTick((t) => t + 1)
      if (nextStatus === 'DONE') {
        const fromResponse = updated.unblockedTasks?.map((t) => t.issueKey ?? t.taskKey ?? '').filter(Boolean) ?? []
        const fromRelations = splitTaskRelations(taskId, relations).blocking
          .filter((r) => r.targetTaskStatus !== 'DONE')
          .map((r) => r.targetTaskKey)
          .filter(Boolean)
        const unblockedKeys = fromResponse.length > 0 ? fromResponse : fromRelations
        if (unblockedKeys.length > 0) {
          setNotice(`Completing ${current.issueKey} unblocked ${unblockedKeys.join(' and ')}.`)
        }
        relationsRes.reload()
      }
      onRadarChanged?.()
    })
  }

  async function handleWakeNow() {
    if (!current) return
    await wakeAction.run(async () => {
      try {
        const result = await wakeTaskNow(token, companyId, taskId)
        setNotice(result.status === 'RUNNING' ? 'Agent wakeup run started.' : 'Agent wakeup requested.')
        task.reload()
        setActivityTick((t) => t + 1)
        onRadarChanged?.()
      } catch (error) {
        if (isEndpointUnavailable(error)) {
          await start(false)
          return
        }
        throw error
      }
    })
  }

  if (task.state.status === 'loading' && !current && !openRun) return <p role="status">Loading task…</p>
  if (task.state.status === 'error' && !current && !openRun) {
    return (
      <section className="work-page">
        <WorkspaceLink href={taskPath(companyId)}>Back to Tasks</WorkspaceLink>
        <LoadError error={task.state.error} onRetry={task.reload} />
      </section>
    )
  }

  const assigned = agent.state.status === 'ready' ? agent.state.data : null
  const labels = labelsRes.state.status === 'ready' && Array.isArray(labelsRes.state.data) ? labelsRes.state.data : []
  const resolvedTaskType = current ? resolveTaskType(current, detailTaskTypes) : undefined
  const pendingClarifications = clarifications.filter((c) => c.status === 'PENDING')
  const unblock = current?.status === 'BLOCKED' ? resolveTaskUnblockDescriptor(current) : null
  const wakeup = normalizeTaskWakeupStatus(timelineWakeup ?? current?.wakeupStatus)
  const relationGroups = current ? splitTaskRelations(current.id, relations) : null
  const unresolvedBlockers = relationGroups?.blockedBy.filter((rel) => rel.sourceTaskStatus !== 'DONE') ?? []
  const blockerKeys = current ? blockingKeysForTask(current, relations, current.id) : []
  const blockedByDeps = Boolean(current && (blockerKeys.length > 0 || unresolvedBlockerTotal(current) > 0))
  const parentKey = current?.parentIssueKey ?? current?.parentTaskKey

  function recordClarification(updated: TaskClarification) {
    setClarificationOverrides((prev) => {
      const known = prev[updated.id]
      if (known?.updatedAt && updated.updatedAt && Date.parse(known.updatedAt) > Date.parse(updated.updatedAt)) return prev
      return { ...prev, [updated.id]: { ...updated, deliveryMode: updated.deliveryMode ?? known?.deliveryMode,
        resumedRunId: updated.resumedRunId ?? known?.resumedRunId } }
    })
  }

  function handleClarificationResolved(updated: TaskClarification) {
    recordClarification(updated)
    clarificationsRes.reload()
    task.reload()
    setActivityTick((t) => t + 1)
    onRadarChanged?.()
  }

  const isHumanAssigned = assignee?.type === 'USER'
  const isUnassigned = assignee?.type === 'NONE'
  const blocked = isHumanAssigned || isUnassigned || assigned?.status !== 'ACTIVE' || blockedByDeps
  const terminalTask = current?.status === 'DONE' || current?.status === 'CANCELLED'
  const creator = current ? resolveTaskCreator(current) : null
  const criteriaItems = parseAcceptanceItems(current?.acceptanceCriteria)
  const contractVersion = current?.contractVersion ?? 1

  return (
    <section className="work-page">
      {current?.parentTaskId ? (
        <nav className="task-breadcrumbs" aria-label="Task hierarchy">
          <ol>
            <li><WorkspaceLink href={taskPath(companyId)}>Tasks</WorkspaceLink></li>
            <li>
              <WorkspaceLink href={taskPath(companyId, current.parentTaskId)}>
                {parentKey
                  ? `${parentKey}${current.parentTitle ? ` ${current.parentTitle}` : ''}`
                  : (current.parentTitle ?? 'Parent task')}
              </WorkspaceLink>
            </li>
            <li><WorkspaceLink href={taskPath(companyId, current.id)} aria-current="page">{current.issueKey}</WorkspaceLink></li>
          </ol>
        </nav>
      ) : (
        <WorkspaceLink className="work-back" href={taskPath(companyId)}>Back to Tasks</WorkspaceLink>
      )}
      {current && creator && assignee && (
        <>
          <header className="work-heading task-detail-header">
            <div className="task-detail-header__title">
              <div className="work-actions">
                <span className="mono work-meta">{current.issueKey}</span>
                <button
                  type="button"
                  className="task-contract-pill"
                  onClick={() => setShowContractHistory(true)}
                >
                  Contract v{contractVersion}
                </button>
                {current.hasUnreadUpdates && <Badge value="Unread" tone="warning" />}
              </div>
              <h1>{current.title}</h1>
              <div className="task-detail-provenance work-meta">
                <span className="task-inline-actor">
                  <ActorGlyph
                    type={creator.type}
                    name={creator.label}
                    agentId={current.createdByAgentId}
                    size={20}
                  />
                  <span>
                    Created by {creator.label} ({actorTypeLabel(creator.type)})
                    {current.createdByType === 'AGENT' && current.createdByAgentId && current.createdByRunId && (
                      <>
                        {' during '}
                        <WorkspaceLink
                          href={`${agentPath(companyId, current.createdByAgentId, 'runs')}?${new URLSearchParams({ run: current.createdByRunId })}`}
                        >
                          Run #{current.createdByRunId.slice(0, 8)}
                        </WorkspaceLink>
                      </>
                    )}
                  </span>
                </span>
                <span aria-hidden="true">·</span>
                <time dateTime={current.createdAt}>{codeDate(current.createdAt)}</time>
                {current.startedAt && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>Started <time dateTime={current.startedAt}>{codeDate(current.startedAt)}</time></span>
                  </>
                )}
                {current.completedAt && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>Completed <time dateTime={current.completedAt}>{codeDate(current.completedAt)}</time></span>
                  </>
                )}
                {current.cancelledAt && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>Cancelled <time dateTime={current.cancelledAt}>{codeDate(current.cancelledAt)}</time></span>
                  </>
                )}
              </div>
            </div>
            <div className="work-actions">
              {current.sourceChat && (
                <WorkspaceLink
                  className="action-button"
                  href={chatPath(companyId, current.sourceChat.threadId, current.sourceChat.messageId)}
                >
                  Open source message
                </WorkspaceLink>
              )}
              {readSupported && current.hasUnreadUpdates !== undefined && (
                <button
                  type="button"
                  className="action-button"
                  disabled={readAction.busy}
                  onClick={() => void toggleUnread()}
                >
                  {current.hasUnreadUpdates ? 'Mark read' : 'Mark unread'}
                </button>
              )}
              {current.status === 'BACKLOG' && (
                <button
                  type="button"
                  className="action-button"
                  onClick={() => setGateModalState({
                    missingFields: [],
                    pendingStatus: 'TODO',
                    targetActionLabel: 'prepare for To do',
                    autoSuggestOnOpen: true,
                  })}
                >
                  Draft missing details with AI
                </button>
              )}
              <button className="action-button" type="button" onClick={() => setEditing(true)}>Edit task</button>
            </div>
          </header>

          <RelatedContext token={token} companyId={companyId} rootType="TASK" rootId={current.id}
            live={Boolean(current.activeRunId)} revision={activityTick} products={workProducts}
            tasks={allTasksRes.state.status === 'ready' && Array.isArray(allTasksRes.state.data) ? allTasksRes.state.data : []} />

          {(pendingClarifications.length > 0 || unblock) && (
            <section className="task-waiting-banner work-stack" aria-label="Waiting for clarification">
              <div className="work-heading">
                <div className="work-actions">
                  <Badge value={blockedReasonLabel(unblock?.reasonCode ?? current.blockedReason ?? 'NEEDS_CLARIFICATION')} tone="warning" />
                  <strong>
                    Waiting on {unblock?.waitingOnLabel ?? pendingClarifications[0]?.addresseeLabel
                      ?? pendingClarifications[0]?.addresseeUserName ?? pendingClarifications[0]?.addresseeAgentName
                      ?? current.waitingOnLabel ?? 'input'}
                  </strong>
                </div>
                {unblock?.escalatedFromAgentName && (
                  <span className="work-meta">Escalated from {unblock.escalatedFromAgentName}</span>
                )}
              </div>
              {unblock?.nextAction && <p className="work-meta">{unblock.nextAction}</p>}
              {current.status === 'BLOCKED' && current.activeRunId && (
                <p className="work-meta" role="status">
                  {(unblock?.waitingOnType === 'AGENT' || pendingClarifications[0]?.addresseeType === 'AGENT')
                    ? (() => {
                      const addresseeName = unblock?.waitingOnAgentName ?? unblock?.waitingOnLabel
                        ?? pendingClarifications[0]?.addresseeAgentName ?? pendingClarifications[0]?.addresseeLabel
                        ?? 'the requested agent'
                      const resumeName = assignee.type === 'AGENT'
                        ? assignee.name
                        : (pendingClarifications[0]?.requestedByLabel || 'the assignee')
                      return addresseeName !== resumeName
                        ? `Active run in progress: ${addresseeName} is replying to this clarification before ${resumeName} resumes.`
                        : `Active run in progress to resolve this clarification before ${resumeName} resumes.`
                    })()
                    : 'Active run in progress before this blocked task resumes.'}
                </p>
              )}
              {pendingClarifications.map((clarification) => (
                <TaskClarificationCard
                  key={clarification.id}
                  token={token}
                  companyId={companyId}
                  taskId={current.id}
                  clarification={clarification}
                  onResolved={handleClarificationResolved}
                />
              ))}
            </section>
          )}

          {wakeup && wakeup.state !== 'IDLE' && (
            <div className="work-warning task-wakeup-banner" role="status">
              <div className="work-heading">
                <div className="work-stack">
                  <p>
                    {wakeup.state === 'THROTTLED' && (
                      <>
                        Automatic wake paused after {wakeup.noProgressStreak ?? 2} runs with no progress.
                        {' '}<WakeupRetryTime eligibleAt={wakeup.eligibleAt} seconds={wakeup.cooldownRemainingSec} />
                        {' '}Post guidance or select Run now to wake the agent sooner.
                      </>
                    )}
                    {wakeup.state === 'PAUSED_AGENT' && (wakeup.message || 'Agent is paused — automatic wakeups are skipped until resumed.')}
                    {wakeup.state === 'CYCLE_BLOCKED' && (wakeup.message || 'Auto-wake skipped to prevent an agent delegation loop.')}
                    {(wakeup.state === 'COALESCED' || wakeup.state === 'PENDING') && (wakeup.message || 'Agent wakeup queued — waiting on cooldown or active slot.')}
                  </p>
                  <ActionError message={wakeAction.message} />
                </div>
                {wakeup.state === 'THROTTLED' && !terminalTask && (
                  <button
                    type="button"
                    className="primary-button"
                    disabled={wakeAction.busy || action.busy}
                    onClick={() => void handleWakeNow()}
                  >
                    {wakeAction.busy ? 'Waking…' : 'Run now'}
                  </button>
                )}
              </div>
            </div>
          )}

          {current.isContractStale && (
            <div className="work-warning task-contract-banner" role="status">
              <div className="work-stack">
                <p>
                  <strong>
                    Task requirements were updated to v{contractVersion} after{' '}
                    {current.activeRunId ? 'this run' : 'the latest run'} started
                    {current.latestRunContractVersion ? ` on v${current.latestRunContractVersion}` : ''}.
                  </strong>
                </p>
                <div className="work-actions">
                  {!current.activeRunId && !blocked && !terminalTask && (
                    <button
                      type="button"
                      className="primary-button"
                      disabled={action.busy}
                      onClick={() => void start(false)}
                    >
                      Re-run with v{contractVersion}
                    </button>
                  )}
                  {(current.status === 'IN_REVIEW' || current.status === 'BLOCKED') && current.latestReportText?.trim() && (
                    <button
                      type="button"
                      className="action-button"
                      disabled={action.busy}
                      onClick={() => void updateStatus('DONE')}
                    >
                      Accept result anyway
                    </button>
                  )}
                  <button type="button" className="action-button" onClick={() => setShowContractHistory(true)}>
                    Inspect contract changes
                  </button>
                </div>
              </div>
            </div>
          )}

          <div className="task-detail-layout">
            <div className="task-detail-main work-stack">
              {(company.goal || current.goalSnapshot) && (
                <div className="work-panel">
                  <h2>Company goal</h2>
                  <p>{current.goalSnapshot ?? company.goal}</p>
                </div>
              )}

              <div className="work-panel work-stack">
                <div className="work-heading">
                  <h2>Task status</h2>
                  <div className="work-actions">
                    {(resolvedTaskType?.name ?? current.taskTypeName) && (
                      <Badge value={resolvedTaskType?.name ?? current.taskTypeName!} />
                    )}
                    <Badge value={labelFor(current.priority)} />
                    <Badge value={labelFor(current.status)} />
                  </div>
                </div>

                <TaskLabelChips labels={current.labels} />

                <p className="work-prose">{current.description || 'No description provided.'}</p>

                <TaskCustomFieldsSummary task={current} taskType={resolvedTaskType} />

                <section className="task-criteria-section" aria-labelledby="acceptance-criteria-heading">
                  <div className="work-heading">
                    <h3 id="acceptance-criteria-heading">Acceptance criteria</h3>
                    <button type="button" className="text-button" onClick={() => setShowContractHistory(true)}>
                      View contract v{contractVersion}
                    </button>
                  </div>
                  {criteriaItems.length > 0 ? (
                    <ul className="task-criteria-list">
                      {criteriaItems.map((item, idx) => (
                        <li key={idx} className="task-criteria-item">
                          {item.checked !== null && (
                            <span className="task-criteria-check" aria-hidden="true">
                              {item.checked ? '☑' : '☐'}
                            </span>
                          )}
                          <span>{item.text}</span>
                        </li>
                      ))}
                    </ul>
                  ) : (
                    <p className="work-meta">No acceptance criteria defined yet.</p>
                  )}
                </section>

                <p className="work-meta">
                  Assigned to {assignee.type === 'NONE'
                    ? 'no one'
                    : `${assignee.name} (${actorTypeLabel(assignee.type)})`}
                  {' · '}
                  {labelFor(current.priority)} priority
                </p>

                {current.dueAt && (
                  <p className="work-meta">
                    Scheduled for <time dateTime={current.dueAt}>{codeDate(current.dueAt)}</time>
                  </p>
                )}

                {current.linkedDocIds.length > 0 && (
                  <section>
                    <h3>Linked documents</h3>
                    <ul>
                      {current.linkedDocIds.map((id, index) => {
                        const title = documents.state.status === 'ready'
                          ? documents.state.data.find((doc) => doc.id === id)?.title
                          : null
                        return (
                          <li key={id}>
                            <WorkspaceLink href={`/companies/${encodeURIComponent(companyId)}/docs/${encodeURIComponent(id)}`}>
                              {title ?? `Open linked document ${index + 1}`}
                            </WorkspaceLink>
                          </li>
                        )
                      })}
                    </ul>
                  </section>
                )}

                {isHumanAssigned && (
                  <p className="work-warning" id="run-disabled">
                    Assigned to {assignee.name}. Reassign to an active agent to run automatically.
                  </p>
                )}
                {!isHumanAssigned && assigned?.status === 'PAUSED' && (
                  <p className="work-warning" id="run-disabled">Agent is paused. Resume the agent to start a run.</p>
                )}
                {!isHumanAssigned && assigned?.status === 'ARCHIVED' && (
                  <p className="work-warning" id="run-disabled">Agent is archived. Assign an active agent to start a run.</p>
                )}
                {agent.state.status === 'error' && <LoadError error={agent.state.error} onRetry={agent.reload} />}
                {isUnassigned && (
                  <p className="work-meta">Assign an active agent to start a run or use manual handoff.</p>
                )}
                {blockedByDeps && (
                  <div className="work-warning task-blocker-warning" id="run-blocked-deps" role="status">
                    <span>
                      {unresolvedBlockers.length > 0 || blockerKeys.length > 0 ? (
                        <>
                          Blocked by unresolved prerequisite{blockerKeys.length === 1 ? '' : 's'}:{' '}
                          {unresolvedBlockers.length > 0 ? (
                            unresolvedBlockers.map((rel, idx) => (
                              <span key={rel.id}>
                                {idx > 0 && ', '}
                                <WorkspaceLink href={taskPath(companyId, rel.sourceTaskId)}>{rel.sourceTaskKey}</WorkspaceLink>
                              </span>
                            ))
                          ) : (
                            <strong>{blockerKeys.join(', ')}</strong>
                          )}
                          .{' '}
                        </>
                      ) : (
                        <>Blocked by {unresolvedBlockerTotal(current)} unresolved prerequisite{unresolvedBlockerTotal(current) === 1 ? '' : 's'}.{' '}</>
                      )}
                      Finish blocking tasks before starting a run.
                    </span>
                  </div>
                )}

                <div className="work-actions">
                  <button
                    className="primary-button"
                    type="button"
                    disabled={blocked || action.busy || Boolean(current.activeRunId) || terminalTask}
                    aria-describedby={
                      blockedByDeps
                        ? 'run-blocked-deps'
                        : isHumanAssigned || assigned?.status === 'PAUSED' || assigned?.status === 'ARCHIVED'
                          ? 'run-disabled'
                          : undefined
                    }
                    onClick={() => void start(false)}
                  >
                    Start run
                  </button>
                  {current.activeRunId ? (
                    <button className="action-button" type="button" onClick={() => setSelectedRun({ id: current.activeRunId! })}>
                      View active run
                    </button>
                  ) : (
                    <button
                      className="action-button"
                      type="button"
                      disabled={blocked || action.busy || terminalTask}
                      onClick={() => void start(true)}
                    >
                      Run manually / Copy brief
                    </button>
                  )}
                </div>

                {notice && <p role="status">{notice}</p>}
                <ActionError message={action.message} />
                {action.message.includes('changed elsewhere') && (
                  <div>
                    <button type="button" className="action-button" onClick={() => task.reload()}>
                      Reload task
                    </button>
                  </div>
                )}
              </div>

              {!openRun && current.activeRunId && current.activeRunStatus && current.activeRunStatus !== 'AWAITING_MANUAL' && (
                <ActiveTaskRun
                  key={current.activeRunId}
                  token={token}
                  companyId={companyId}
                  runId={current.activeRunId}
                  status={current.activeRunStatus}
                  onTerminal={() => { task.reload(); setActivityTick((t) => t + 1) }}
                />
              )}

              <TaskBlackboard
                token={token}
                companyId={companyId}
                task={current}
                agents={allAgents}
                members={members}
                clarifications={clarifications}
                refreshTrigger={activityTick}
                onWakeupStatus={setTimelineWakeup}
                onClarificationChanged={recordClarification}
                onClarificationResolved={handleClarificationResolved}
                onTaskChanged={() => {
                  task.reload()
                  clarificationsRes.reload()
                  setActivityTick((t) => t + 1)
                  onRadarChanged?.()
                }}
              />

              <section className="work-panel work-stack">
                <h2>Agent report</h2>
                {current.latestReportSource && <p className="work-meta">{labelFor(current.latestReportSource)}</p>}
                <p className="work-prose">{current.latestReportText || 'No result has been saved.'}</p>
                {current.latestReportRunId && (
                  <div>
                    <button
                      className="action-button"
                      type="button"
                      onClick={() => setSelectedRun({ id: current.latestReportRunId! })}
                    >
                      View report run
                    </button>
                  </div>
                )}
                {(current.status === 'IN_REVIEW' || current.status === 'BLOCKED') && (
                  <div className="work-actions">
                    <button
                      className="primary-button"
                      type="button"
                      disabled={!current.latestReportText?.trim() || action.busy}
                      onClick={() => void updateStatus('DONE')}
                    >
                      {current.isContractStale ? 'Accept result anyway' : 'Accept result'}
                    </button>
                    {(reviewsUnavailable || current.status === 'BLOCKED') && (
                      <button
                        className="action-button"
                        type="button"
                        disabled={action.busy}
                        onClick={() => void updateStatus('IN_PROGRESS')}
                      >
                        Request changes
                      </button>
                    )}
                  </div>
                )}
              </section>

              <TaskReviewBar
                token={token}
                companyId={companyId}
                task={current}
                decisions={reviewDecisions}
                loading={reviewsRes.state.status === 'loading' && cachedReviewDecisions === null}
                error={reviewsRes.state.status === 'error' ? reviewsRes.state.error : null}
                unavailable={reviewsUnavailable}
                pendingRequiredReviewers={pendingRequiredReviewers}
                onSubmitted={() => {
                  setPendingRequiredReviewers([])
                  reviewsRes.reload()
                  task.reload()
                  setActivityTick((t) => t + 1)
                  onRadarChanged?.()
                }}
                onRetry={() => reviewsRes.reload()}
              />

              <TaskWorkProductsPanel
                token={token}
                companyId={companyId}
                task={current}
                products={workProducts}
                loading={workProductsRes.state.status === 'loading' && cachedWorkProducts === null}
                error={workProductsRes.state.status === 'error' ? workProductsRes.state.error : null}
                unavailable={workProductsUnavailable}
                onChanged={() => {
                  workProductsRes.reload()
                  reviewsRes.reload()
                  task.reload()
                  setActivityTick((t) => t + 1)
                }}
                onRetry={() => workProductsRes.reload()}
                onOpenRun={(runId) => setSelectedRun({ id: runId })}
              />

              <TaskSubtasksSection
                companyId={companyId}
                task={current}
                subtasks={subtasks}
                agents={allAgents}
                loading={subtasksRes.state.status === 'loading'}
                error={subtasksRes.state.status === 'error' ? subtasksRes.state.error : null}
                onAddSubtask={() => setCreatingSubtask(true)}
                onRetry={() => subtasksRes.reload()}
              />

              <TaskDependenciesSection
                token={token}
                companyId={companyId}
                task={current}
                relations={relations}
                allTasks={allCompanyTasks}
                loading={relationsRes.state.status === 'loading'}
                error={relationsRes.state.status === 'error' ? relationsRes.state.error : null}
                unavailable={relationsUnavailable}
                onChanged={() => {
                  relationsRes.reload()
                  task.reload()
                  setActivityTick((t) => t + 1)
                }}
                onRetry={() => relationsRes.reload()}
              />

            </div>

            <TaskParticipantsPanel
              token={token}
              companyId={companyId}
              task={current}
              agents={allAgents}
              members={members}
              onChanged={() => {
                task.reload()
                setActivityTick((t) => t + 1)
              }}
            />
          </div>

          {editing && (
            <TaskEditor
              token={token}
              companyId={companyId}
              members={members}
              labels={labels}
              taskTypes={detailTaskTypes}
              profile={profile}
              task={current}
              onLabelCreated={() => labelsRes.reload()}
              onReloadTask={(latest) => {
                task.setData(latest)
                setActivityTick((t) => t + 1)
              }}
              onClose={() => setEditing(false)}
              onSaved={(updated) => {
                task.setData(updated)
                setEditing(false)
                setActivityTick((t) => t + 1)
              }}
            />
          )}

          {creatingSubtask && (
            <TaskEditor
              token={token}
              companyId={companyId}
              members={members}
              labels={labels}
              taskTypes={detailTaskTypes}
              profile={profile}
              parentTask={{
                id: current.id,
                issueKey: current.issueKey,
                title: current.title,
                hierarchyDepth: current.hierarchyDepth,
              }}
              onLabelCreated={() => labelsRes.reload()}
              onClose={() => setCreatingSubtask(false)}
              onSaved={() => {
                setCreatingSubtask(false)
                subtasksRes.reload()
                allTasksRes.reload()
                task.reload()
                setActivityTick((t) => t + 1)
                onRadarChanged?.()
              }}
            />
          )}

          {gateModalState && (
            <TaskGateModal
              token={token}
              companyId={companyId}
              task={current}
              taskTypes={detailTaskTypes}
              agents={allAgents}
              members={members}
              missingFields={gateModalState.missingFields}
              pendingStatus={gateModalState.pendingStatus}
              targetActionLabel={gateModalState.targetActionLabel}
              autoSuggestOnOpen={gateModalState.autoSuggestOnOpen}
              onClose={() => setGateModalState(null)}
              onCompleted={(updated) => {
                const retryManual = gateModalState.retryRunManual
                setGateModalState(null)
                task.setData(updated)
                setActivityTick((t) => t + 1)
                onRadarChanged?.()
                if (retryManual !== undefined) {
                  void start(retryManual)
                }
              }}
            />
          )}

          {showContractHistory && (
            <TaskContractModal
              token={token}
              companyId={companyId}
              task={current}
              onClose={() => setShowContractHistory(false)}
            />
          )}
        </>
      )}

      {openRun && (
        <RunDetailDialog
          key={openRun.id}
          token={token}
          companyId={companyId}
          runId={openRun.id}
          initial={openRun.initial}
          onClose={() => { setClosedManualRun(openRun.id); setSelectedRun(undefined) }}
          onChanged={() => {
            task.reload()
            workProductsRes.reload()
            reviewsRes.reload()
            setActivityTick((t) => t + 1)
          }}
        />
      )}
    </section>
  )
}
