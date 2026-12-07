import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  ApiError, cancelRun, createTask, createTaskLabel, fetchAgents, fetchCompanyMembers, fetchDocs,
  fetchRun, fetchTask, fetchTaskLabels, fetchTaskTypes, submitManualHandoff, updateTask,
} from './api'
import { RunDeliverableReview } from './DeliverableReview'
import { ActiveRunControls, MilestoneChecklist, supportsRunControls } from './Phase4RunControls'
import { RunLiveActivity } from './RunLiveActivity'
import { RunWorkspaceStatus } from './RunWorkspaceStatus'
import { runAuthModeLabel } from './connectionPresentation'
import { settingsPath } from './router'
import {
  allTaskStatuses, extractMissingFields, formatAssigneeSelectValue, isEndpointUnavailable,
  isFixtureOrUnavailableError, isMissingRequiredFieldsError, isVersionConflictError,
  labelChipStyle, labelColorOptions, localScheduleValue, mergeCompanyMembers,
  parseAssigneeSelectValue, pruneCustomFieldsForType, resolveAvailableTaskTypes,
  resolveTaskAssignee, resolveTaskType, taskPriorities,
} from './TaskHelpers'
import { TaskCustomFieldInputs } from './TaskTypeFields'
import type {
  Agent, CompanyMember, Profile, RunStatus, TaskLabel, TaskPriority, TaskRun, TaskStatus,
  TaskDetail, TaskType,
} from './types'
import { ActionError, Badge, codeDate, Dialog, labelFor, LoadError, useAction, WorkspaceLink } from './WorkspaceControls'
import { copyText, useResource } from './workspaceData'

export const runStatuses: RunStatus[] = [
  'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING',
  'AWAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT',
]

export function isTerminal(status: RunStatus) {
  return status === 'SUCCEEDED' || status === 'FAILED' || status === 'CANCELLED' || status === 'TIMED_OUT'
}

export function RunFailure({ run }: { run: TaskRun }) {
  if (run.failureKind === 'AUTH_EXPIRED' || run.failureKind === 'RUNNER_OFFLINE') return null
  if (!run.failureKind && !run.failureMessage) return null
  if (run.failureKind === 'WATCHDOG_HALTED') return <p role="status">The Progress Watchdog stopped this run.</p>
  if (run.failureKind === 'QUOTA_EXHAUSTED') return <p role="status">Provider quota exhausted.</p>
  if (run.failureKind === 'RATE_LIMITED_WINDOW') return <p role="status">The provider temporarily limited this connection.</p>
  const message = run.failureMessage
  // Some legacy workspace failures contain diagnostic paths.
  const safeMessage = message && !/(?:^|[\s"'=])(?:\/(?:[^/\s]+\/)|[A-Za-z]:[/\\])/.test(message) ? message : null
  return <p role="status">{[run.failureKind && labelFor(run.failureKind), safeMessage].filter(Boolean).join(' · ') || 'Run failed.'}</p>
}

export function RunRemediation({ run, companyId }: { run: TaskRun; companyId: string }) {
  if (run.failureKind === 'AUTH_EXPIRED') {
    return <p className="work-warning">This run’s connection needs reauthorization. <WorkspaceLink href={settingsPath(companyId, 'connections')}>Open connections</WorkspaceLink>.</p>
  }
  if (run.failureKind === 'RUNNER_OFFLINE') {
    return <aside className="work-warning work-stack">
      <strong>{run.runnerName ? `${run.runnerName} is offline` : 'The runner is offline'}</strong>
      <p>Start the Shiftwork runner on the paired device or <WorkspaceLink href={settingsPath(companyId, 'runners')}>open local runners</WorkspaceLink>.</p>
    </aside>
  }
  if (run.status === 'AWAITING_LOCAL_RUNNER' && run.workspace?.state !== 'WAITING_SLOT') {
    return <p className="work-meta">Waiting for a paired runner. <WorkspaceLink href={settingsPath(companyId, 'runners')}>Open local runners</WorkspaceLink>.</p>
  }
  if (run.status === 'QUEUED_NO_CONNECTION') {
    return <p className="work-warning">An active connection is required. <WorkspaceLink href={settingsPath(companyId, 'connections')}>Open connections</WorkspaceLink>.</p>
  }
  return null
}

export function NewTaskDialog({
  token, companyId, agents, assignedAgent, members: initialMembers, labels: initialLabels,
  taskTypes: initialTaskTypes, initialDraft, profile, task, parentTask, onClose, onSaved, onReloadTask, onLabelCreated,
}: {
  token: string; companyId: string; agents: Agent[]; assignedAgent?: Agent
  members?: CompanyMember[]; labels?: TaskLabel[]; taskTypes?: TaskType[]
  initialDraft?: { title?: string; taskTypeKey?: string; status?: TaskStatus }
  profile?: Profile; task?: TaskDetail
  parentTask?: { id: string; issueKey: string; title: string; hierarchyDepth?: number } | null
  onClose: () => void; onSaved: (task: TaskDetail) => void
  onReloadTask?: (latest: TaskDetail) => void; onLabelCreated?: (label: TaskLabel) => void
}) {
  const action = useAction()
  const labelAction = useAction()
  const initialAssignee = task ? resolveTaskAssignee(task) : null
  const [assigneeValue, setAssigneeValue] = useState(() => {
    if (assignedAgent) return `AGENT:${assignedAgent.id}`
    if (initialAssignee) return formatAssigneeSelectValue(initialAssignee.type, initialAssignee.id)
    return ''
  })
  const [status, setStatus] = useState<TaskStatus>(task?.status ?? initialDraft?.status ?? 'TODO')
  const [selectedLabelIds, setSelectedLabelIds] = useState<string[]>(() => (task?.labels ?? []).map((l) => l.id))
  const [labelsChanged, setLabelsChanged] = useState(false)
  const [linkedDocIds, setLinkedDocIds] = useState<string[]>(task?.linkedDocIds ?? [])
  const [linksChanged, setLinksChanged] = useState(false)
  const [fetchedMembers, setFetchedMembers] = useState<CompanyMember[]>([])
  const [fetchedLabels, setFetchedLabels] = useState<TaskLabel[]>([])
  const [fetchedTaskTypes, setFetchedTaskTypes] = useState<TaskType[]>([])
  const [taskTypesError, setTaskTypesError] = useState('')
  const [taskTypeKey, setTaskTypeKey] = useState<string>(() => task?.taskTypeKey ?? initialDraft?.taskTypeKey ?? '')
  const [typeChanged, setTypeChanged] = useState(false)
  const [customFields, setCustomFields] = useState<Record<string, unknown>>(() => ({ ...(task?.customFields ?? {}) }))
  const [customFieldsChanged, setCustomFieldsChanged] = useState(false)
  const [missingFieldErrors, setMissingFieldErrors] = useState<Record<string, string>>({})
  const [creatingLabel, setCreatingLabel] = useState(false)
  const [newLabelName, setNewLabelName] = useState('')
  const [newLabelColor, setNewLabelColor] = useState(labelColorOptions[0].color)
  const [labelsUnavailable, setLabelsUnavailable] = useState(false)
  const [conflictDetected, setConflictDetected] = useState(false)
  const [formKey, setFormKey] = useState(0)

  const documents = useResource(useCallback((signal) => fetchDocs(token, companyId, signal), [token, companyId]))

  useEffect(() => {
    if (initialMembers !== undefined) return
    const controller = new AbortController()
    fetchCompanyMembers(token, companyId, controller.signal)
      .then((list) => { if (!controller.signal.aborted && Array.isArray(list)) setFetchedMembers(list) })
      .catch(() => {})
    return () => controller.abort()
  }, [companyId, initialMembers, token])

  useEffect(() => {
    if (initialLabels !== undefined) return
    const controller = new AbortController()
    fetchTaskLabels(token, companyId, controller.signal)
      .then((list) => { if (!controller.signal.aborted && Array.isArray(list)) setFetchedLabels(list) })
      .catch((err) => { if (!controller.signal.aborted && isEndpointUnavailable(err)) setLabelsUnavailable(true) })
    return () => controller.abort()
  }, [companyId, initialLabels, token])

  useEffect(() => {
    if (initialTaskTypes !== undefined) return
    const controller = new AbortController()
    fetchTaskTypes(token, companyId, controller.signal)
      .then((list) => {
        if (!controller.signal.aborted && Array.isArray(list)) {
          setFetchedTaskTypes(list)
          setTaskTypesError('')
        }
      })
      .catch((err) => {
        if (controller.signal.aborted || isFixtureOrUnavailableError(err)) return
        setTaskTypesError(err instanceof Error ? err.message : 'Could not load custom task types.')
      })
    return () => controller.abort()
  }, [companyId, initialTaskTypes, token])

  const availableTaskTypes = useMemo(
    () => resolveAvailableTaskTypes(initialTaskTypes ?? fetchedTaskTypes, companyId),
    [companyId, fetchedTaskTypes, initialTaskTypes],
  )
  const activeTaskType = useMemo(() => {
    const resolvedKey = taskTypeKey || (availableTaskTypes.find((t) => t.isDefault)?.key ?? availableTaskTypes[0]?.key ?? 'GENERAL')
    return resolveTaskType(
      {
        taskTypeId: typeChanged ? undefined : task?.taskTypeId,
        taskTypeKey: resolvedKey,
        taskTypeName: typeChanged ? undefined : task?.taskTypeName,
      },
      availableTaskTypes,
    ) ?? availableTaskTypes[0]
  }, [availableTaskTypes, task?.taskTypeId, task?.taskTypeName, taskTypeKey, typeChanged])

  const members = useMemo(
    () => mergeCompanyMembers(initialMembers ?? fetchedMembers, profile),
    [fetchedMembers, initialMembers, profile],
  )

  const allLabels = useMemo(() => {
    const merged = new Map<string, TaskLabel>()
    for (const label of Array.isArray(initialLabels) ? initialLabels : fetchedLabels) merged.set(label.id, label)
    for (const label of fetchedLabels) merged.set(label.id, label)
    for (const label of Array.isArray(task?.labels) ? task.labels : []) merged.set(label.id, label)
    return Array.from(merged.values())
  }, [fetchedLabels, initialLabels, task?.labels])

  const parsedAssignee = assignedAgent
    ? { assigneeType: 'AGENT' as const, assignedAgentId: assignedAgent.id, assigneeUserId: null }
    : parseAssigneeSelectValue(assigneeValue)

  const selectedAgent = assignedAgent ?? (
    parsedAssignee.assigneeType === 'AGENT' && parsedAssignee.assignedAgentId
      ? agents.find((agent) => agent.id === parsedAssignee.assignedAgentId)
      : undefined
  )
  const initialSchedule = localScheduleValue(task?.dueAt)

  async function handleCreateLabel() {
    const name = newLabelName.trim()
    if (!name) {
      labelAction.setMessage('Enter a label name.')
      return
    }
    await labelAction.run(async () => {
      try {
        const created = await createTaskLabel(token, companyId, { name, color: newLabelColor })
        setFetchedLabels((prev) => [...prev, created])
        setSelectedLabelIds((prev) => prev.includes(created.id) ? prev : [...prev, created.id])
        setLabelsChanged(true)
        setNewLabelName('')
        setCreatingLabel(false)
        onLabelCreated?.(created)
      } catch (error) {
        if (isEndpointUnavailable(error)) {
          setLabelsUnavailable(true)
          return
        }
        throw error
      }
    })
  }

  async function handleReloadLatest() {
    if (!task) return
    await action.run(async () => {
      const fresh = await fetchTask(token, companyId, task.id)
      onReloadTask?.(fresh)
      const freshAssignee = resolveTaskAssignee(fresh)
      setAssigneeValue(formatAssigneeSelectValue(freshAssignee.type, freshAssignee.id))
      setStatus(fresh.status)
      setTaskTypeKey(fresh.taskTypeKey ?? '')
      setTypeChanged(false)
      setCustomFields({ ...(fresh.customFields ?? {}) })
      setCustomFieldsChanged(false)
      setMissingFieldErrors({})
      setLinkedDocIds(fresh.linkedDocIds)
      setLinksChanged(false)
      setSelectedLabelIds((fresh.labels ?? []).map((l) => l.id))
      setLabelsChanged(false)
      setConflictDetected(false)
      setFormKey((k) => k + 1)
    })
  }

  return (
    <Dialog title={task ? 'Edit task' : parentTask ? `New subtask under ${parentTask.issueKey}` : 'New task'} onClose={onClose}>
      <form
        key={`${task?.id ?? 'new'}-${task?.version ?? 0}-${formKey}`}
        className="work-form"
        onSubmit={(event) => {
          event.preventDefault()
          const data = new FormData(event.currentTarget)
          const title = String(data.get('title')).trim()
          if (!title) { action.setMessage('Enter a task title.'); return }
          const schedule = String(data.get('schedule') || '')
          const changedSchedule = schedule !== initialSchedule
          const date = schedule ? new Date(schedule) : null
          if (date && (!Number.isFinite(date.getTime()) || localScheduleValue(date.toISOString()) !== schedule)) {
            action.setMessage('Enter a valid local schedule time.'); return
          }
          if (schedule && parsedAssignee.assigneeType !== 'AGENT') {
            action.setMessage('Assign an agent before scheduling this task.'); return
          }
          const criteriaValue = String(data.get('acceptanceCriteria') ?? '').trim()
          const initialCriteria = (task?.acceptanceCriteria ?? '').trim()
          const criteriaChanged = criteriaValue !== initialCriteria
          const shouldSendType = typeChanged || Boolean(!task && activeTaskType && activeTaskType.key !== 'GENERAL')
          const savedKeys = Object.keys(task?.customFields ?? {})
          const submittedCustomFields = typeChanged
            ? pruneCustomFieldsForType(customFields, activeTaskType, savedKeys)
            : customFields
          const hasCustomFields = Object.keys(submittedCustomFields).length > 0

          const input = {
            title,
            description: String(data.get('description')).trim() || null,
            priority: String(data.get('priority')) as TaskPriority,
            assignedAgentId: parsedAssignee.assignedAgentId,
            ...(parsedAssignee.assigneeType !== 'AGENT' || task?.assigneeType || parsedAssignee.assigneeUserId
              ? { assigneeType: parsedAssignee.assigneeType, assigneeUserId: parsedAssignee.assigneeUserId }
              : {}),
            ...(parentTask && !task ? { parentTaskId: parentTask.id } : {}),
            ...(task || initialDraft?.status ? { status } : {}),
            ...(shouldSendType && activeTaskType ? {
              taskTypeKey: activeTaskType.key,
              ...(!activeTaskType.id.startsWith('default-') ? { taskTypeId: activeTaskType.id } : {}),
            } : {}),
            ...((customFieldsChanged || (typeChanged && hasCustomFields) || (!task && hasCustomFields))
              ? { customFields: submittedCustomFields }
              : {}),
            ...(criteriaChanged || (!task && criteriaValue) ? { acceptanceCriteria: criteriaValue || null } : {}),
            ...(changedSchedule ? { dueAt: date?.toISOString() ?? null } : {}),
            ...(linksChanged ? { linkedDocIds } : {}),
            ...(labelsChanged ? { labelIds: selectedLabelIds } : {}),
            ...(task && task.version !== undefined ? { expectedVersion: task.version } : {}),
          }

          setMissingFieldErrors({})
          void action.run(async () => {
            try {
              const saved = task
                ? await updateTask(token, companyId, task.id, input)
                : await createTask(token, companyId, input)
              setConflictDetected(false)
              onSaved(saved)
            } catch (error) {
              if (isMissingRequiredFieldsError(error)) {
                const missing = extractMissingFields(error)
                const errorMap: Record<string, string> = {}
                for (const item of missing) {
                  errorMap[item.fieldKey] = item.reason ?? `${item.label} is required.`
                }
                setMissingFieldErrors(errorMap)
                const summary = missing.map((item) => item.label).join(', ')
                throw new ApiError(
                  422,
                  summary ? `Complete required fields: ${summary}.` : 'Complete required fields to proceed.',
                  undefined,
                  error instanceof ApiError ? error.data : undefined,
                )
              }
              if (isVersionConflictError(error)) {
                setConflictDetected(true)
                throw new ApiError(
                  409,
                  'This task was updated elsewhere while you were editing. Reload the latest version before saving.',
                  undefined,
                  error instanceof ApiError ? error.data : undefined,
                )
              }
              throw error
            }
          })
        }}
      >
        {parentTask && !task && (
          <p className="work-meta" role="note">
            Parent task: <strong>{parentTask.issueKey}</strong> — {parentTask.title}
          </p>
        )}
        <label>
          Title
          <input name="title" required maxLength={240} defaultValue={task?.title ?? initialDraft?.title} />
        </label>

        {taskTypesError && (
          <p className="work-warning" role="status">{taskTypesError} Showing standard task types.</p>
        )}

        <label>
          Task type
          <select
            value={activeTaskType?.key ?? 'GENERAL'}
            onChange={(event) => {
              const nextKey = event.target.value
              const nextType = resolveTaskType({ taskTypeKey: nextKey }, availableTaskTypes)
              setTaskTypeKey(nextKey)
              setTypeChanged(true)
              setCustomFields((prev) => pruneCustomFieldsForType(prev, nextType, Object.keys(task?.customFields ?? {})))
              setCustomFieldsChanged(true)
              setMissingFieldErrors({})
            }}
          >
            {availableTaskTypes.map((type) => (
              <option key={type.id} value={type.key}>{type.name}</option>
            ))}
          </select>
        </label>

        {activeTaskType && activeTaskType.fieldSchema.length > 0 && (
          <TaskCustomFieldInputs
            schema={activeTaskType.fieldSchema}
            values={customFields}
            stage={status === 'BACKLOG' ? 'CREATE' : status === 'IN_PROGRESS' ? 'IN_PROGRESS' : 'READY'}
            fieldErrors={missingFieldErrors}
            onChange={(key, value) => {
              setCustomFields((prev) => ({ ...prev, [key]: value }))
              setCustomFieldsChanged(true)
              if (missingFieldErrors[key]) {
                setMissingFieldErrors((prev) => {
                  const next = { ...prev }
                  delete next[key]
                  return next
                })
              }
            }}
          />
        )}

        <label>
          Description
          <textarea name="description" rows={4} defaultValue={task?.description ?? ''} />
        </label>

        <label>
          Acceptance criteria <span className="work-meta">(optional)</span>
          <textarea
            name="acceptanceCriteria"
            rows={3}
            defaultValue={task?.acceptanceCriteria ?? ''}
            aria-describedby="task-criteria-hint"
          />
          <span id="task-criteria-hint" className="work-meta">
            One criterion per line or Markdown checklist (- [ ] ...). Editing requirements bumps the contract version.
          </span>
        </label>

        <div className="work-fields">
          {task && (
            <label>
              Status
              <select value={status} onChange={(event) => setStatus(event.target.value as TaskStatus)}>
                {allTaskStatuses.map((value) => (
                  <option key={value} value={value}>{labelFor(value)}</option>
                ))}
              </select>
            </label>
          )}
          <label>
            Priority
            <select name="priority" defaultValue={task?.priority ?? 'MEDIUM'}>
              {taskPriorities.map((value) => <option key={value} value={value}>{labelFor(value)}</option>)}
            </select>
          </label>
          {assignedAgent ? (
            <p className="work-meta">Assigned to {assignedAgent.name} (Agent)</p>
          ) : (
            <label>
              Assignee
              <select value={assigneeValue} onChange={(event) => setAssigneeValue(event.target.value)}>
                <option value="">Unassigned</option>
                {initialAssignee?.type === 'AGENT' && initialAssignee.id && !agents.some((a) => a.id === initialAssignee.id) && (
                  <option value={`AGENT:${initialAssignee.id}`}>{initialAssignee.name} (Agent)</option>
                )}
                {initialAssignee?.type === 'USER' && initialAssignee.id && !members.some((m) => m.userId === initialAssignee.id) && (
                  <option value={`USER:${initialAssignee.id}`}>{initialAssignee.name} (Person)</option>
                )}
                {agents.some((a) => a.status !== 'ARCHIVED' || a.id === initialAssignee?.id) && (
                  <optgroup label="Agents">
                    {agents
                      .filter((agent) => agent.status !== 'ARCHIVED' || agent.id === initialAssignee?.id)
                      .map((agent) => (
                        <option key={`AGENT:${agent.id}`} value={`AGENT:${agent.id}`}>
                          {agent.name} ({labelFor(agent.status)})
                        </option>
                      ))}
                  </optgroup>
                )}
                {members.length > 0 && (
                  <optgroup label="People">
                    {members.map((member) => (
                      <option key={`USER:${member.userId}`} value={`USER:${member.userId}`}>
                        {member.displayName}
                      </option>
                    ))}
                  </optgroup>
                )}
              </select>
            </label>
          )}
        </div>

        <fieldset className="work-document-options">
          <legend>Labels</legend>
          {allLabels.length > 0 ? (
            <div className="task-label-picker">
              {allLabels.map((label) => (
                <label key={label.id} className="task-label-option">
                  <input
                    type="checkbox"
                    checked={selectedLabelIds.includes(label.id)}
                    onChange={(event) => {
                      const checked = event.target.checked
                      setLabelsChanged(true)
                      setSelectedLabelIds((prev) =>
                        checked ? [...prev, label.id] : prev.filter((id) => id !== label.id),
                      )
                    }}
                  />
                  <span className="task-label-chip" style={labelChipStyle(label.color)}>
                    <span className="task-label-chip__dot" aria-hidden="true" />
                    {label.name}
                  </span>
                </label>
              ))}
            </div>
          ) : (
            <p className="work-meta">No company labels yet.</p>
          )}

          {!labelsUnavailable && (
            <div className="task-label-create">
              {!creatingLabel ? (
                <button type="button" className="text-button" onClick={() => setCreatingLabel(true)}>
                  + New label
                </button>
              ) : (
                <div className="task-label-create__panel">
                  <label>
                    Label name
                    <input
                      type="text"
                      maxLength={40}
                      value={newLabelName}
                      onChange={(event) => setNewLabelName(event.target.value)}
                    />
                  </label>
                  <div className="task-color-swatches" role="radiogroup" aria-label="Label color">
                    {labelColorOptions.map((option) => (
                      <label key={option.color} className="task-color-swatch">
                        <input
                          type="radio"
                          name="newLabelColor"
                          value={option.color}
                          checked={newLabelColor === option.color}
                          onChange={() => setNewLabelColor(option.color)}
                        />
                        <span style={{ backgroundColor: option.color }} aria-hidden="true" />
                        <span className="visually-hidden">{option.name}</span>
                      </label>
                    ))}
                  </div>
                  <div className="work-actions">
                    <button type="button" className="action-button" disabled={labelAction.busy} onClick={() => void handleCreateLabel()}>
                      Save label
                    </button>
                    <button type="button" className="text-button" onClick={() => { setCreatingLabel(false); labelAction.setMessage('') }}>
                      Cancel
                    </button>
                  </div>
                  <ActionError message={labelAction.message} />
                </div>
              )}
            </div>
          )}
        </fieldset>

        <label>
          Schedule for
          <input type="datetime-local" name="schedule" defaultValue={initialSchedule} aria-describedby="task-schedule-note" />
        </label>
        <p id="task-schedule-note" className="work-meta">Local time. The assigned agent needs an enabled heartbeat schedule.</p>

        <fieldset className="work-document-options">
          <legend>Linked documents</legend>
          {documents.state.status === 'loading' && <p role="status">Loading documents…</p>}
          {documents.state.status === 'error' && <LoadError error={documents.state.error} onRetry={documents.reload} />}
          {documents.state.status === 'ready' && (documents.state.data.length
            ? documents.state.data.map((doc) => (
              <label key={doc.id} className="work-check">
                <input
                  type="checkbox"
                  checked={linkedDocIds.includes(doc.id)}
                  disabled={linkedDocIds.length >= 20 && !linkedDocIds.includes(doc.id)}
                  onChange={(event) => {
                    const checked = event.target.checked
                    setLinksChanged(true)
                    setLinkedDocIds((previous) => checked ? [...previous, doc.id] : previous.filter((id) => id !== doc.id))
                  }}
                />
                {doc.title}
              </label>
            ))
            : <p className="work-meta">No company documents yet.</p>)}
        </fieldset>

        {selectedAgent?.status === 'PAUSED' && (
          <p className="work-warning">This agent is paused. The task can be saved, and execution can start after the agent is resumed.</p>
        )}
        {parsedAssignee.assigneeType === 'USER' && (
          <p className="work-meta">Assigned to a person. Automatic agent runs are paused while a human owns this task.</p>
        )}

        <ActionError message={action.message} />

        {conflictDetected && task && (
          <div className="work-actions">
            <button type="button" className="action-button" disabled={action.busy} onClick={() => void handleReloadLatest()}>
              Reload latest task
            </button>
          </div>
        )}

        <div className="work-actions">
          <button className="primary-button" disabled={action.busy}>
            {task ? 'Save task' : 'Create task'}
          </button>
        </div>
      </form>
    </Dialog>
  )
}

export function TaskEditor(props: Omit<Parameters<typeof NewTaskDialog>[0], 'agents'>) {
  const { token, companyId, onClose } = props
  const agents = useResource(useCallback((signal) => fetchAgents(token, companyId, signal), [token, companyId]))
  if (agents.state.status === 'ready') return <NewTaskDialog {...props} agents={agents.state.data} />
  return (
    <Dialog title={props.task ? 'Edit task' : 'New task'} onClose={onClose}>
      {agents.state.status === 'loading'
        ? <p role="status">Loading agents…</p>
        : <LoadError error={agents.state.error} onRetry={agents.reload} />}
    </Dialog>
  )
}

export function RunDetailDialog({ token, companyId, runId, initial, onClose, onChanged }: {
  token: string; companyId: string; runId: string; initial?: TaskRun; onClose: () => void; onChanged?: () => void
}) {
  const { run, current, refreshError, refresh } = useRunSnapshot(token, companyId, runId, initial, onChanged)
  const action = useAction()
  const [reviewingDeliverable, setReviewingDeliverable] = useState(false)
  const cancelRequested = current?.cancelRequested === true
  const authMode = current && runAuthModeLabel(current)

  return (
    <Dialog title={current?.status === 'AWAITING_MANUAL' ? 'Manual handoff' : 'Run details'} onClose={onClose}>
      {run.state.status === 'loading' && !current && <p role="status">Loading run…</p>}
      {(run.state.status === 'error' || refreshError) && <RunRefreshError onRetry={refresh} />}
      {current && (
        <div className="work-stack">
          <div className="work-heading">
            <span className="mono">{current.shortId}</span>
            <div className="work-actions">
              {current.taskContractVersion && <Badge value={`Contract v${current.taskContractVersion}`} />}
              <Badge value={labelFor(current.status)} />
            </div>
          </div>
          <p className="work-meta">{current.agentName} · {labelFor(current.trigger)} · {codeDate(current.createdAt)}</p>
          {(authMode || current.connectionLabel) && (
            <div className="work-actions">
              {authMode && <Badge value={authMode} />}
              {current.connectionLabel && <p>{[current.connectionLabel, current.credentialOwnerLabel, current.runnerName].filter(Boolean).join(' · ')}</p>}
            </div>
          )}
          {current.durationMs !== null && <p className="work-meta">Duration {current.durationMs / 1000}s</p>}
          <RunFailure run={current} />
          <RunWorkspaceStatus run={current} />
          <RunRemediation run={current} companyId={companyId} />
          {current.status !== 'AWAITING_MANUAL' &&
            <MilestoneChecklist token={token} companyId={companyId} runId={current.id} live={!isTerminal(current.status)} />}
          {supportsRunControls(current.status) &&
            <ActiveRunControls key={`controls-${current.id}`} token={token} companyId={companyId} run={current}
              onStopped={(updated) => { run.setData(updated); onChanged?.() }} />}
          {current.taskId && current.workspace?.runBranch === `shiftwork/run/${current.id}` && isTerminal(current.status) && (
            <div><button type="button" className="action-button" onClick={() => setReviewingDeliverable(true)}>
              Review deliverable
            </button></div>
          )}
          {reviewingDeliverable && current.taskId && (
            <RunDeliverableReview token={token} companyId={companyId} taskId={current.taskId} runId={current.id}
              onClose={() => { setReviewingDeliverable(false); refresh() }} onChanged={() => onChanged?.()} />
          )}
          <RunLiveActivity key={current.id} token={token} companyId={companyId} run={current} includeHistory />
          {current.status === 'AWAITING_MANUAL' && (current.manualHandoffPacket
            ? (
              <ManualHandoff
                key={runId}
                token={token}
                companyId={companyId}
                run={current}
                onSaved={(updated) => {
                  run.setData(updated)
                  onChanged?.()
                  onClose()
                }}
              />
            ) : (
              <p role="status">
                The packet is not available yet.{' '}
                <button type="button" className="action-button" onClick={run.reload}>Reload run</button>
              </p>
            ))}
          {!isTerminal(current.status) && !supportsRunControls(current.status) && (
            <div className="work-actions">
              <button
                className="action-button"
                type="button"
                disabled={action.busy || cancelRequested}
                onClick={() => void action.run(() => cancelRun(token, companyId, runId), (updated) => {
                  run.setData(updated)
                  onChanged?.()
                })}
              >
                Cancel run
              </button>
              {cancelRequested && <p role="status">Cancellation requested. Waiting for the run to stop.</p>}
            </div>
          )}
          <ActionError message={action.message} />
        </div>
      )}
    </Dialog>
  )
}

export function ActiveTaskRun({ token, companyId, runId, status, onTerminal }: {
  token: string; companyId: string; runId: string; status: RunStatus; onTerminal: () => void
}) {
  const { current, run, refreshError, refresh } = useRunSnapshot(token, companyId, runId)
  const onFinish = useRef(onTerminal)
  onFinish.current = onTerminal
  const reported = useRef(false)
  const reportTerminal = useCallback(() => {
    if (reported.current) return
    reported.current = true
    onFinish.current()
  }, [])
  const nextStatus = current?.status
  useEffect(() => {
    if (nextStatus === 'AWAITING_MANUAL' || (nextStatus && isTerminal(nextStatus))) reportTerminal()
  }, [nextStatus, reportTerminal])
  const active = current ?? { id: runId, status, outputText: null }
  const authMode = current && runAuthModeLabel(current)
  return (
    <section className="work-panel work-stack">
      <div className="work-heading">
        <h2>Active run</h2>
        <div className="work-actions">
          {authMode && <Badge value={authMode} />}
          <Badge value={labelFor(active.status)} />
        </div>
      </div>
      {(run.state.status === 'error' || refreshError) && <RunRefreshError onRetry={refresh} />}
      {current && <><RunFailure run={current} /><RunWorkspaceStatus run={current} /><RunRemediation run={current} companyId={companyId} /></>}
      <MilestoneChecklist token={token} companyId={companyId} runId={runId} live={!isTerminal(active.status)} />
      {current && supportsRunControls(current.status) &&
        <ActiveRunControls key={`controls-${current.id}`} token={token} companyId={companyId} run={current} onStopped={run.setData} />}
      <RunLiveActivity key={active.id} token={token} companyId={companyId} run={active} onTerminal={reportTerminal} />
    </section>
  )
}

function RunRefreshError({ onRetry }: { onRetry: () => void }) {
  return (
    <div className="work-stack" role="alert">
      <p>Could not load the latest run status.</p>
      <div><button className="action-button" type="button" onClick={onRetry}>Refresh run status</button></div>
    </div>
  )
}

function useRunSnapshot(token: string, companyId: string, runId: string, initial?: TaskRun, onChanged?: (next: TaskRun) => void) {
  const run = useResource(useCallback((signal) => fetchRun(token, companyId, runId, signal), [token, companyId, runId]))
  const current = run.state.status === 'ready' ? run.state.data : initial?.id === runId ? initial : undefined
  const [refreshError, setRefreshError] = useState(false)
  const changed = useRef(onChanged)
  changed.current = onChanged
  useEffect(() => {
    if (!current || refreshError || run.state.status !== 'ready' || isTerminal(current.status) || current.status === 'AWAITING_MANUAL') return
    const controller = new AbortController()
    const timer = window.setTimeout(async () => {
      try {
        const next = await fetchRun(token, companyId, runId, controller.signal)
        if (controller.signal.aborted) return
        run.setData(next)
        if (next.status !== current.status) changed.current?.(next)
      } catch {
        if (!controller.signal.aborted) setRefreshError(true)
      }
    }, 3000)
    return () => { window.clearTimeout(timer); controller.abort() }
  }, [current, companyId, refreshError, run.state.status, runId, token])
  return { run, current, refreshError, refresh: () => { setRefreshError(false); run.reload() } }
}

function ManualHandoff({ token, companyId, run, onSaved }: {
  token: string; companyId: string; run: TaskRun; onSaved: (updated: TaskRun) => void
}) {
  const packet = run.manualHandoffPacket!
  const action = useAction()
  const clipboard = useRef<HTMLTextAreaElement>(null)
  const [copyStatus, setCopyStatus] = useState('')
  return (
    <div className="work-stack">
      <form
        className="work-form"
        onSubmit={(event) => {
          event.preventDefault()
          const data = new FormData(event.currentTarget)
          const resultText = String(data.get('result')).trim()
          if (!resultText) { action.setMessage('Enter a result before submitting.'); return }
          void action.run(() => submitManualHandoff(token, companyId, run.id, {
            resultText, markTaskDone: data.has('markTaskDone'),
          }), onSaved)
        }}
      >
        <label>
          Shiftwork Packet
          <textarea ref={clipboard} readOnly rows={7} value={packet.packetMarkdown} />
        </label>
        <div className="work-actions">
          <button
            className="action-button"
            type="button"
            onClick={async () => {
              const copied = await copyText(packet.packetMarkdown, clipboard.current)
              setCopyStatus(copied ? 'Copied' : 'Press Cmd/Ctrl+C to copy the selected packet.')
            }}
          >
            Copy Shiftwork Packet
          </button>
          <span role="status">{copyStatus}</span>
        </div>
        {packet.contextDocTitles.length > 0 && (
          <div>
            <h3>Context documents</h3>
            <ul>{packet.contextDocTitles.map((title, index) => <li key={index}>{title}</li>)}</ul>
          </div>
        )}
        {packet.acceptanceChecklist.length > 0 && (
          <div>
            <h3>Acceptance checklist</h3>
            <ul>{packet.acceptanceChecklist.map((item, index) => <li key={index}>{item}</li>)}</ul>
          </div>
        )}
        <label>
          Result
          <textarea name="result" rows={5} aria-invalid={Boolean(action.message)} />
        </label>
        <label className="work-check">
          <input name="markTaskDone" type="checkbox" />Mark task done after saving
        </label>
        <ActionError message={action.message} />
        <div className="work-actions">
          <button className="primary-button" disabled={action.busy}>Submit manual result</button>
        </div>
      </form>
    </div>
  )
}
