import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react'
import { fetchDocs, suggestTaskTriage, updateTask } from './api'
import {
  extractMissingFields, formatAssigneeSelectValue, isEndpointUnavailable, isMissingRequiredFieldsError,
  isVersionConflictError, localScheduleValue, parseAssigneeSelectValue, pruneCustomFieldsForType,
  resolveTaskAssignee, resolveTaskType, taskPriorities,
} from './TaskHelpers'
import { TaskCustomFieldInputs } from './TaskTypeFields'
import type {
  Agent, CompanyMember, TaskDetail, TaskFieldSchema, TaskMissingField, TaskPriority, TaskStatus, TaskTriageSuggestion, TaskType,
} from './types'
import { ActionError, Badge, Dialog, labelFor, LoadError, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

const coreFieldKeys = new Set([
  'title',
  'description',
  'acceptanceCriteria',
  'acceptance_criteria',
  'assignee',
  'assignedAgentId',
  'assigneeUserId',
  'priority',
  'dueAt',
  'linkedDocIds',
])

export function TaskGateModal({
  token,
  companyId,
  task,
  taskTypes,
  agents,
  members,
  missingFields: initialMissingFields,
  pendingStatus,
  targetActionLabel,
  autoSuggestOnOpen = false,
  onClose,
  onCompleted,
}: {
  token: string
  companyId: string
  task: TaskDetail
  taskTypes: TaskType[]
  agents: Agent[]
  members: CompanyMember[]
  missingFields: TaskMissingField[]
  pendingStatus?: TaskStatus
  targetActionLabel: string
  autoSuggestOnOpen?: boolean
  onClose: () => void
  onCompleted: (updated: TaskDetail) => void
}) {
  const action = useAction()
  const triageAction = useAction()
  const triageActionRef = useRef(triageAction)
  triageActionRef.current = triageAction
  const hasAutoSuggestedRef = useRef(false)
  const baseId = useId()

  const [missingFields, setMissingFields] = useState<TaskMissingField[]>(initialMissingFields)
  const [taskTypeKey, setTaskTypeKey] = useState<string>(task.taskTypeKey ?? '')
  const [description, setDescription] = useState(task.description ?? '')
  const [acceptanceCriteria, setAcceptanceCriteria] = useState(task.acceptanceCriteria ?? '')
  const [priority, setPriority] = useState<TaskPriority>(task.priority ?? 'MEDIUM')
  const [dueAtValue, setDueAtValue] = useState(() => localScheduleValue(task.dueAt))
  const [assigneeValue, setAssigneeValue] = useState(() => {
    const resolved = resolveTaskAssignee(task)
    return formatAssigneeSelectValue(resolved.type, resolved.id)
  })
  const [linkedDocIds, setLinkedDocIds] = useState<string[]>(task.linkedDocIds ?? [])
  const [customValues, setCustomValues] = useState<Record<string, unknown>>({ ...(task.customFields ?? {}) })
  const [suggestion, setSuggestion] = useState<TaskTriageSuggestion | null>(null)
  const [triageUnavailable, setTriageUnavailable] = useState(false)

  const stateSnapshotRef = useRef({
    acceptanceCriteria,
    description,
    assigneeValue,
    dueAtValue,
    linkedDocIdsLength: linkedDocIds.length,
    taskTypeKey,
  })
  stateSnapshotRef.current = {
    acceptanceCriteria,
    description,
    assigneeValue,
    dueAtValue,
    linkedDocIdsLength: linkedDocIds.length,
    taskTypeKey,
  }

  const missingKeySet = useMemo(() => {
    const keys = new Set<string>()
    for (const f of missingFields) {
      keys.add(f.fieldKey)
      if (f.key) keys.add(f.key)
    }
    if (suggestion?.acceptanceCriteria && !acceptanceCriteria.trim()) keys.add('acceptanceCriteria')
    if (suggestion?.description && !description.trim()) keys.add('description')
    if (suggestion?.linkedDocIds?.length) keys.add('linkedDocIds')
    if (suggestion?.assignedAgentId || suggestion?.assigneeUserId) keys.add('assignee')
    return keys
  }, [acceptanceCriteria, description, missingFields, suggestion])

  const needsDocs = missingKeySet.has('linkedDocIds') || Boolean(suggestion?.linkedDocIds?.length)
  const docsRes = useResource(
    useCallback((signal) => (needsDocs ? fetchDocs(token, companyId, signal) : Promise.resolve([])), [companyId, needsDocs, token]),
  )

  const typeChanged = Boolean(taskTypeKey && taskTypeKey !== (task.taskTypeKey ?? ''))
  const activeType = resolveTaskType(
    {
      taskTypeId: typeChanged ? undefined : task.taskTypeId,
      taskTypeKey: taskTypeKey || task.taskTypeKey,
      taskTypeName: typeChanged ? undefined : task.taskTypeName,
    },
    taskTypes,
  )

  const customMissingSchema: TaskFieldSchema[] = useMemo(() => {
    const byKey = new Map<string, TaskFieldSchema>()
    for (const field of activeType?.fieldSchema ?? []) {
      byKey.set(field.key, field)
    }
    const result: TaskFieldSchema[] = []
    for (const missing of missingFields) {
      if (coreFieldKeys.has(missing.fieldKey)) continue
      const existing = byKey.get(missing.fieldKey)
      if (existing) {
        result.push(existing)
      } else {
        result.push({
          key: missing.fieldKey,
          label: missing.label,
          type: missing.fieldType ?? 'TEXT',
          options: missing.options ?? null,
          requiredAt: missing.requiredAt ?? 'READY',
        })
      }
    }
    if (suggestion?.customFields) {
      for (const key of Object.keys(suggestion.customFields)) {
        if (result.some((item) => item.key === key)) continue
        const schemaField = byKey.get(key)
        if (schemaField) result.push(schemaField)
      }
    }
    return result
  }, [activeType?.fieldSchema, missingFields, suggestion?.customFields])

  const runTriage = useCallback(async () => {
    await triageActionRef.current.run(async () => {
      try {
        const draft = await suggestTaskTriage(token, companyId, task.id)
        const snap = stateSnapshotRef.current
        setSuggestion(draft)
        const nextTypeKey = draft.taskTypeKey || snap.taskTypeKey
        const nextType = nextTypeKey
          ? resolveTaskType({ taskTypeKey: nextTypeKey, taskTypeId: draft.taskTypeId ?? undefined }, taskTypes)
          : activeType
        if (draft.taskTypeKey && draft.taskTypeKey !== snap.taskTypeKey) {
          setTaskTypeKey(draft.taskTypeKey)
          setCustomValues((prev) => pruneCustomFieldsForType(
            { ...(draft.customFields ?? {}), ...prev },
            nextType,
            Object.keys(task.customFields ?? {}),
          ))
        } else if (draft.customFields && typeof draft.customFields === 'object') {
          setCustomValues((prev) => pruneCustomFieldsForType(
            { ...draft.customFields, ...prev },
            nextType,
          ))
        }
        if (draft.acceptanceCriteria && !snap.acceptanceCriteria.trim()) {
          setAcceptanceCriteria(draft.acceptanceCriteria)
        }
        if (draft.description && !snap.description.trim()) {
          setDescription(draft.description)
        }
        if (draft.priority) setPriority(draft.priority)
        if (!snap.assigneeValue) {
          if (draft.assigneeType === 'USER' && draft.assigneeUserId) {
            setAssigneeValue(`USER:${draft.assigneeUserId}`)
          } else if (draft.assignedAgentId) {
            setAssigneeValue(`AGENT:${draft.assignedAgentId}`)
          }
        }
        if (Array.isArray(draft.linkedDocIds) && draft.linkedDocIds.length > 0 && snap.linkedDocIdsLength === 0) {
          setLinkedDocIds(draft.linkedDocIds)
        }
      } catch (error) {
        if (isEndpointUnavailable(error)) {
          setTriageUnavailable(true)
          return
        }
        throw error
      }
    })
  }, [activeType, companyId, task.customFields, task.id, taskTypes, token])

  useEffect(() => {
    if (autoSuggestOnOpen && !hasAutoSuggestedRef.current && !suggestion && !triageUnavailable) {
      hasAutoSuggestedRef.current = true
      void runTriage()
    }
  }, [autoSuggestOnOpen, runTriage, suggestion, triageUnavailable])

  function handleSubmit(event: React.FormEvent) {
    event.preventDefault()
    const parsedAssignee = parseAssigneeSelectValue(assigneeValue)
    let parsedDueAtIso: string | null | undefined
    if (missingKeySet.has('dueAt') || dueAtValue !== localScheduleValue(task.dueAt)) {
      if (dueAtValue) {
        const parsed = new Date(dueAtValue)
        if (!Number.isFinite(parsed.getTime())) {
          action.setMessage('Enter a valid due date and time.')
          return
        }
        parsedDueAtIso = parsed.toISOString()
      } else {
        parsedDueAtIso = null
      }
    }
    const typeSwitched = Boolean(taskTypeKey && taskTypeKey !== task.taskTypeKey)
    const prunedCustom = typeSwitched
      ? pruneCustomFieldsForType(customValues, activeType, Object.keys(task.customFields ?? {}))
      : customValues
    const input = {
      ...(missingKeySet.has('description') || description !== (task.description ?? '')
        ? { description: description.trim() || null }
        : {}),
      ...(missingKeySet.has('acceptanceCriteria') || missingKeySet.has('acceptance_criteria') || acceptanceCriteria !== (task.acceptanceCriteria ?? '')
        ? { acceptanceCriteria: acceptanceCriteria.trim() || null }
        : {}),
      ...(missingKeySet.has('priority') || suggestion?.priority ? { priority } : {}),
      ...(parsedDueAtIso !== undefined ? { dueAt: parsedDueAtIso } : {}),
      ...(missingKeySet.has('assignee') || missingKeySet.has('assignedAgentId') || missingKeySet.has('assigneeUserId')
        ? {
          assigneeType: parsedAssignee.assigneeType,
          assignedAgentId: parsedAssignee.assignedAgentId,
          assigneeUserId: parsedAssignee.assigneeUserId,
        }
        : {}),
      ...(missingKeySet.has('linkedDocIds') ? { linkedDocIds } : {}),
      ...(typeSwitched ? {
        taskTypeKey,
        ...(activeType && !activeType.id.startsWith('default-') ? { taskTypeId: activeType.id } : {}),
      } : {}),
      ...(Object.keys(prunedCustom).length > 0 ? { customFields: prunedCustom } : {}),
      ...(pendingStatus ? { status: pendingStatus } : {}),
      ...(task.version !== undefined ? { expectedVersion: task.version } : {}),
    }

    void action.run(async () => {
      try {
        const updated = await updateTask(token, companyId, task.id, input)
        onCompleted(updated)
      } catch (error) {
        if (isMissingRequiredFieldsError(error)) {
          const remaining = extractMissingFields(error)
          if (remaining.length > 0) setMissingFields(remaining)
        }
        if (isVersionConflictError(error)) {
          throw new Error('This task changed elsewhere. Close and reload to see the latest version.')
        }
        throw error
      }
    })
  }

  return (
    <Dialog title="Complete required fields" onClose={onClose}>
      <form className="work-form" onSubmit={handleSubmit}>
        <div className="work-heading">
          <p className="work-meta">
            Fill in these details on <strong>{task.issueKey}</strong> to {targetActionLabel}.
          </p>
          {!triageUnavailable && (
            <button
              type="button"
              className="action-button"
              disabled={triageAction.busy || action.busy}
              onClick={() => void runTriage()}
            >
              {triageAction.busy ? 'Drafting…' : 'Draft missing details with AI'}
            </button>
          )}
        </div>

        {triageUnavailable && (
          <p className="work-meta">AI triage drafting is not configured for this workspace yet.</p>
        )}
        <ActionError message={triageAction.message} />

        {suggestion && (
          <div className="work-panel task-triage-banner" role="status">
            <div className="work-actions">
              <Badge value="AI draft ready" tone="success" />
              <span className="work-meta">Review and adjust before saving. Nothing is saved until you confirm.</span>
            </div>
            {suggestion.rationale && <p className="work-meta">{suggestion.rationale}</p>}
          </div>
        )}

        {missingFields.length > 0 && (
          <ul className="task-missing-list work-meta" aria-label="Missing requirements">
            {missingFields.map((field) => (
              <li key={field.fieldKey}>
                <strong>{field.label}</strong>
                {field.reason ? ` — ${field.reason}` : ''}
              </li>
            ))}
          </ul>
        )}

        {(missingKeySet.has('description')) && (
          <label htmlFor={`${baseId}-desc`}>
            Description *
            <textarea
              id={`${baseId}-desc`}
              rows={3}
              required
              value={description}
              onChange={(event) => setDescription(event.target.value)}
            />
          </label>
        )}

        {(missingKeySet.has('acceptanceCriteria') || missingKeySet.has('acceptance_criteria')) && (
          <label htmlFor={`${baseId}-ac`}>
            Acceptance criteria *
            <textarea
              id={`${baseId}-ac`}
              rows={3}
              required
              placeholder="- [ ] Specific verifiable outcome"
              value={acceptanceCriteria}
              onChange={(event) => setAcceptanceCriteria(event.target.value)}
            />
          </label>
        )}

        {(missingKeySet.has('assignee') || missingKeySet.has('assignedAgentId') || missingKeySet.has('assigneeUserId')) && (
          <label htmlFor={`${baseId}-assignee`}>
            Assignee *
            <select
              id={`${baseId}-assignee`}
              value={assigneeValue}
              required
              onChange={(event) => setAssigneeValue(event.target.value)}
            >
              <option value="">Choose an owner…</option>
              {agents.some((a) => a.status !== 'ARCHIVED') && (
                <optgroup label="Agents">
                  {agents.filter((a) => a.status !== 'ARCHIVED').map((a) => (
                    <option key={`AGENT:${a.id}`} value={`AGENT:${a.id}`}>
                      {a.name} ({labelFor(a.status)})
                    </option>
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
        )}

        {missingKeySet.has('priority') && (
          <label htmlFor={`${baseId}-priority`}>
            Priority *
            <select
              id={`${baseId}-priority`}
              value={priority}
              onChange={(event) => setPriority(event.target.value as TaskPriority)}
            >
              {taskPriorities.map((p) => <option key={p} value={p}>{labelFor(p)}</option>)}
            </select>
          </label>
        )}

        {missingKeySet.has('dueAt') && (
          <label htmlFor={`${baseId}-dueAt`}>
            Due date *
            <input
              id={`${baseId}-dueAt`}
              type="datetime-local"
              required
              value={dueAtValue}
              onChange={(event) => setDueAtValue(event.target.value)}
            />
          </label>
        )}

        {needsDocs && (
          <fieldset className="work-document-options">
            <legend>Linked documents *</legend>
            {docsRes.state.status === 'loading' && <p role="status">Loading documents…</p>}
            {docsRes.state.status === 'error' && <LoadError error={docsRes.state.error} onRetry={docsRes.reload} />}
            {docsRes.state.status === 'ready' && (
              docsRes.state.data.length > 0 ? (
                docsRes.state.data.map((doc) => (
                  <label key={doc.id} className="work-check">
                    <input
                      type="checkbox"
                      checked={linkedDocIds.includes(doc.id)}
                      onChange={(event) => {
                        const checked = event.target.checked
                        setLinkedDocIds((prev) => checked ? [...prev, doc.id] : prev.filter((id) => id !== doc.id))
                      }}
                    />
                    {doc.title}
                  </label>
                ))
              ) : (
                <p className="work-meta">No company documents yet.</p>
              )
            )}
          </fieldset>
        )}

        {customMissingSchema.length > 0 && (
          <TaskCustomFieldInputs
            schema={customMissingSchema}
            values={customValues}
            stage={pendingStatus === 'IN_PROGRESS' ? 'IN_PROGRESS' : 'READY'}
            onChange={(key, value) => setCustomValues((prev) => ({ ...prev, [key]: value }))}
          />
        )}

        <ActionError message={action.message} />

        <div className="work-actions">
          <button type="submit" className="primary-button" disabled={action.busy}>
            {action.busy ? 'Saving…' : 'Save & proceed'}
          </button>
          <button type="button" className="action-button" disabled={action.busy} onClick={onClose}>
            Cancel
          </button>
        </div>
      </form>
    </Dialog>
  )
}
