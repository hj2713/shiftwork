import { useCallback, useId, useState } from 'react'
import { createTaskType, fetchTaskTypes, updateTaskType, type TaskTypeInput } from './api'
import { isEndpointUnavailable, resolveAvailableTaskTypes, reviewPolicyLabel } from './TaskHelpers'
import type { TaskFieldRequiredAt, TaskFieldSchema, TaskFieldType, TaskReviewPolicy, TaskType } from './types'
import { ActionError, Badge, Dialog, labelFor, useAction } from './WorkspaceControls'
import { useResource } from './workspaceData'

const fieldTypes: TaskFieldType[] = ['TEXT', 'MARKDOWN', 'SELECT', 'MULTI_SELECT', 'BOOLEAN', 'URL', 'NUMBER']
const requiredAtOptions: TaskFieldRequiredAt[] = ['NEVER', 'CREATE', 'READY', 'IN_PROGRESS']
const reviewPolicyOptions: TaskReviewPolicy[] = ['NONE', 'ANY_REVIEWER', 'ALL_REVIEWERS', 'HUMAN_REQUIRED']

function requiredAtBadge(requiredAt: TaskFieldRequiredAt): string {
  switch (requiredAt) {
    case 'CREATE': return 'At creation'
    case 'READY': return 'Before Ready'
    case 'IN_PROGRESS': return 'Before In Progress'
    case 'NEVER': return 'Optional'
  }
}

type TaskFieldDraft = TaskFieldSchema & { _rowId: string }

let draftRowSeq = 0
function nextRowId(): string {
  draftRowSeq += 1
  return `row-${draftRowSeq}`
}

function emptyField(): TaskFieldDraft {
  return {
    _rowId: nextRowId(),
    key: '',
    label: '',
    type: 'TEXT',
    options: [],
    requiredAt: 'NEVER',
    contractRelevant: false,
  }
}

const typeKeyPattern = /^[A-Z][A-Z0-9_]{1,63}$/
const fieldKeyPattern = /^[a-zA-Z][a-zA-Z0-9_]{0,63}$/

function TaskTypeEditorDialog({
  token,
  companyId,
  existing,
  onClose,
  onSaved,
}: {
  token: string
  companyId: string
  existing?: TaskType
  onClose: () => void
  onSaved: () => void
}) {
  const action = useAction()
  const [name, setName] = useState(existing?.name ?? '')
  const [key, setKey] = useState(existing?.key ?? '')
  const [description, setDescription] = useState(existing?.description ?? '')
  const [reviewPolicy, setReviewPolicy] = useState<TaskReviewPolicy>(existing?.reviewPolicy ?? 'NONE')
  const [fields, setFields] = useState<TaskFieldDraft[]>(
    existing?.fieldSchema?.length ? existing.fieldSchema.map((f) => ({ ...f, _rowId: nextRowId() })) : [],
  )

  function updateField(index: number, patch: Partial<TaskFieldDraft>) {
    setFields((prev) => prev.map((f, idx) => (idx === index ? { ...f, ...patch } : f)))
  }

  function removeField(index: number) {
    setFields((prev) => prev.filter((_, idx) => idx !== index))
  }

  function handleSave(event: React.FormEvent) {
    event.preventDefault()
    const trimmedName = name.trim()
    const normalizedKey = (key.trim() || trimmedName).toUpperCase().replace(/[^A-Z0-9]+/g, '_').replace(/^_|_$/g, '')
    if (!trimmedName || !normalizedKey) {
      action.setMessage('Enter a task type name and key.')
      return
    }
    if (!typeKeyPattern.test(normalizedKey)) {
      action.setMessage('Type key must start with a letter (A–Z), use A–Z, 0–9, or _, and be 2–64 characters.')
      return
    }
    const cleanedFields: TaskFieldSchema[] = []
    for (const field of fields) {
      const label = field.label.trim()
      const fieldKey = (field.key.trim() || label).toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_|_$/g, '')
      if (!label || !fieldKey) {
        action.setMessage('Every custom field needs a label.')
        return
      }
      if (!fieldKeyPattern.test(fieldKey)) {
        action.setMessage(`Field key "${fieldKey}" must start with a letter and use letters, digits, or underscores.`)
        return
      }
      const cleanedOptions = (field.options ?? []).map((o) => o.trim()).filter(Boolean)
      if ((field.type === 'SELECT' || field.type === 'MULTI_SELECT') && cleanedOptions.length === 0) {
        action.setMessage(`Add at least one option for "${label}".`)
        return
      }
      cleanedFields.push({
        key: fieldKey,
        label,
        type: field.type,
        requiredAt: field.requiredAt,
        contractRelevant: Boolean(field.contractRelevant),
        ...(field.type === 'SELECT' || field.type === 'MULTI_SELECT'
          ? { options: cleanedOptions }
          : {}),
      })
    }

    const payload: TaskTypeInput = {
      key: normalizedKey,
      name: trimmedName,
      description: description.trim() || null,
      reviewPolicy,
      fieldSchema: cleanedFields,
    }

    void action.run(async () => {
      if (existing && !existing.id.startsWith('default-')) {
        await updateTaskType(token, companyId, existing.id, payload)
      } else {
        await createTaskType(token, companyId, payload)
      }
      onSaved()
    })
  }

  return (
    <Dialog title={existing ? `Edit ${existing.name}` : 'New task type'} onClose={onClose}>
      <form className="work-form" onSubmit={handleSave}>
        <div className="work-fields">
          <label>
            Name
            <input
              value={name}
              required
              maxLength={80}
              placeholder="e.g. Incident triage"
              onChange={(event) => {
                setName(event.target.value)
                if (!existing && !key) {
                  // Auto-suggest uppercase key before manual edits.
                }
              }}
            />
          </label>
          <label>
            Type key
            <input
              value={key}
              maxLength={40}
              placeholder="INCIDENT"
              disabled={Boolean(existing && !existing.id.startsWith('default-'))}
              autoCorrect="off"
              autoCapitalize="characters"
              spellCheck={false}
              onChange={(event) => setKey(event.target.value.toUpperCase())}
            />
          </label>
        </div>

        <label>
          Description <span className="work-meta">(optional)</span>
          <input value={description} maxLength={200} onChange={(event) => setDescription(event.target.value)} />
        </label>

        <label>
          Default review gate
          <select value={reviewPolicy} onChange={(event) => setReviewPolicy(event.target.value as TaskReviewPolicy)}>
            {reviewPolicyOptions.map((p) => (
              <option key={p} value={p}>{reviewPolicyLabel(p)}</option>
            ))}
          </select>
        </label>

        <fieldset className="work-document-options work-stack">
          <legend>Custom fields</legend>
          {fields.length === 0 ? (
            <p className="work-meta">No custom fields yet. Tasks keep fast Backlog capture by default.</p>
          ) : (
            <div className="work-stack">
              {fields.map((field, index) => (
                <div key={field._rowId} className="work-panel work-stack task-type-field-row">
                  <div className="work-fields">
                    <label>
                      Field label
                      <input
                        value={field.label}
                        required
                        placeholder="Reproduction steps"
                        onChange={(event) => updateField(index, { label: event.target.value })}
                      />
                    </label>
                    <label>
                      Field key
                      <input
                        value={field.key}
                        placeholder="repro_steps"
                        autoCorrect="off"
                        autoCapitalize="none"
                        spellCheck={false}
                        onChange={(event) => updateField(index, { key: event.target.value })}
                      />
                    </label>
                  </div>
                  <div className="work-fields">
                    <label>
                      Control type
                      <select
                        value={field.type}
                        onChange={(event) => updateField(index, { type: event.target.value as TaskFieldType })}
                      >
                        {fieldTypes.map((t) => <option key={t} value={t}>{labelFor(t)}</option>)}
                      </select>
                    </label>
                    <label>
                      Mandatory gate
                      <select
                        value={field.requiredAt}
                        onChange={(event) => updateField(index, { requiredAt: event.target.value as TaskFieldRequiredAt })}
                      >
                        {requiredAtOptions.map((req) => <option key={req} value={req}>{requiredAtBadge(req)}</option>)}
                      </select>
                    </label>
                  </div>
                  {(field.type === 'SELECT' || field.type === 'MULTI_SELECT') && (
                    <label>
                      Options (comma-separated)
                      <input
                        value={(field.options ?? []).join(', ')}
                        placeholder="LOW, MEDIUM, HIGH, CRITICAL"
                        onChange={(event) => updateField(index, {
                          options: event.target.value.split(',').map((item) => item.trim()),
                        })}
                      />
                    </label>
                  )}
                  <div className="work-heading">
                    <label className="work-check">
                      <input
                        type="checkbox"
                        checked={Boolean(field.contractRelevant)}
                        onChange={(event) => updateField(index, { contractRelevant: event.target.checked })}
                      />
                      Part of Frozen Acceptance Contract
                    </label>
                    <button type="button" className="text-button" onClick={() => removeField(index)}>
                      Remove field
                    </button>
                  </div>
                </div>
              ))}
            </div>
          )}
          <div>
            <button type="button" className="action-button" onClick={() => setFields((prev) => [...prev, emptyField()])}>
              + Add custom field
            </button>
          </div>
        </fieldset>

        <ActionError message={action.message} />
        <div className="work-actions">
          <button type="submit" className="primary-button" disabled={action.busy}>
            {action.busy ? 'Saving…' : 'Save task type'}
          </button>
          <button type="button" className="action-button" disabled={action.busy} onClick={onClose}>
            Cancel
          </button>
        </div>
      </form>
    </Dialog>
  )
}

export function CompanyTaskTypesSection({ token, companyId }: { token: string; companyId: string }) {
  const headingId = useId()
  const [unavailable, setUnavailable] = useState(false)
  const [editing, setEditing] = useState<TaskType | 'new' | null>(null)

  const typesRes = useResource(useCallback(
    (signal) =>
      fetchTaskTypes(token, companyId, signal)
        .then((list) => {
          setUnavailable(false)
          return Array.isArray(list) ? list : []
        })
        .catch((err) => {
          if (isEndpointUnavailable(err)) {
            setUnavailable(true)
            return [] as TaskType[]
          }
          throw err
        }),
    [companyId, token],
  ))

  const remote = typesRes.state.status === 'ready' ? typesRes.state.data : []
  const taskTypes = resolveAvailableTaskTypes(remote, companyId)

  return (
    <section className="settings-meta work-stack" aria-labelledby={headingId}>
      <div className="work-heading">
        <div>
          <h2 id={headingId}>Task types &amp; fields</h2>
          <p className="work-meta">
            Define templates, custom fields, and two-stage required gates for tasks across this company.
          </p>
        </div>
        {!unavailable && (
          <button type="button" className="action-button" onClick={() => setEditing('new')}>
            New task type
          </button>
        )}
      </div>

      {unavailable && (
        <p className="work-meta">Using built-in defaults (General, Code change, Bug, Research).</p>
      )}

      <ul className="work-list">
        {taskTypes.map((type) => (
          <li key={type.id} className="work-row task-list-row">
            <div className="task-list-row__main">
              <div className="task-list-row__title-line">
                <strong>{type.name}</strong>
                <span className="mono work-meta">{type.key}</span>
                {type.isDefault && <Badge value="Default" tone="success" />}
              </div>
              {type.description && <p className="work-meta">{type.description}</p>}
              <div className="task-list-row__meta work-meta">
                <span>
                  {type.fieldSchema.length === 0
                    ? 'No custom fields'
                    : `${type.fieldSchema.length} field${type.fieldSchema.length === 1 ? '' : 's'}`}
                </span>
                {type.reviewPolicy && type.reviewPolicy !== 'NONE' && (
                  <>
                    <span aria-hidden="true">·</span>
                    <span>{reviewPolicyLabel(type.reviewPolicy)}</span>
                  </>
                )}
              </div>
            </div>
            {!unavailable && (
              <div className="work-actions">
                <button type="button" className="action-button" onClick={() => setEditing(type)}>
                  Configure
                </button>
              </div>
            )}
          </li>
        ))}
      </ul>

      {editing && (
        <TaskTypeEditorDialog
          token={token}
          companyId={companyId}
          existing={editing === 'new' ? undefined : editing}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null)
            typesRes.reload()
          }}
        />
      )}
    </section>
  )
}
