import { useId } from 'react'
import { formatCustomFieldDisplay, isCustomFieldPopulated } from './TaskHelpers'
import type { TaskDetail, TaskFieldRequiredAt, TaskFieldSchema, TaskType } from './types'
import { Badge } from './WorkspaceControls'

function requiredAtLabel(requiredAt: TaskFieldRequiredAt): string | null {
  switch (requiredAt) {
    case 'CREATE': return 'Required at creation'
    case 'READY': return 'Required for To do'
    case 'IN_PROGRESS': return 'Required for In progress'
    case 'NEVER':
    default:
      return null
  }
}

export function TaskCustomFieldInputs({
  schema,
  values,
  onChange,
  stage = 'CREATE',
  fieldErrors = {},
}: {
  schema: TaskFieldSchema[]
  values: Record<string, unknown>
  onChange: (key: string, value: unknown) => void
  stage?: 'CREATE' | 'READY' | 'IN_PROGRESS'
  fieldErrors?: Record<string, string>
}) {
  const baseId = useId()
  if (!Array.isArray(schema) || schema.length === 0) return null

  return (
    <div className="task-custom-fields-form work-stack">
      {schema.map((field) => {
        const inputId = `${baseId}-${field.key}`
        const hintId = `${baseId}-${field.key}-hint`
        const errorId = `${baseId}-${field.key}-err`
        const rawValue = Object.prototype.hasOwnProperty.call(values, field.key) && values[field.key] !== undefined
          ? values[field.key]
          : field.defaultValue
        const errorMsg = fieldErrors[field.key]
        const reqLabel = requiredAtLabel(field.requiredAt)
        const strictlyRequiredHere =
          (stage === 'CREATE' && field.requiredAt === 'CREATE')
          || (stage === 'READY' && (field.requiredAt === 'CREATE' || field.requiredAt === 'READY'))
          || (stage === 'IN_PROGRESS' && field.requiredAt !== 'NEVER')

        const hints: string[] = []
        if (field.description) hints.push(field.description)
        if (reqLabel) hints.push(reqLabel)
        if (field.contractRelevant) hints.push('Part of Acceptance Contract')
        const describedBy = [hints.length > 0 ? hintId : '', errorMsg ? errorId : ''].filter(Boolean).join(' ') || undefined

        if (field.type === 'BOOLEAN') {
          return (
            <div key={field.key} className="task-custom-field">
              <label className="work-check" htmlFor={inputId}>
                <input
                  id={inputId}
                  name={`custom_${field.key}`}
                  type="checkbox"
                  checked={Boolean(rawValue)}
                  aria-invalid={errorMsg ? 'true' : 'false'}
                  aria-describedby={describedBy}
                  onChange={(event) => onChange(field.key, event.target.checked)}
                />
                <span>
                  {field.label}
                  {strictlyRequiredHere && <span aria-hidden="true"> *</span>}
                </span>
              </label>
              {hints.length > 0 && <p id={hintId} className="work-meta">{hints.join(' · ')}</p>}
              {errorMsg && <p id={errorId} className="field-error" role="alert">{errorMsg}</p>}
            </div>
          )
        }

        if (field.type === 'MULTI_SELECT') {
          const selected = Array.isArray(rawValue) ? rawValue.map(String) : []
          const options = field.options ?? []
          return (
            <fieldset key={field.key} className="work-document-options task-custom-field" aria-describedby={describedBy}>
              <legend>
                {field.label}
                {strictlyRequiredHere && <span aria-hidden="true"> *</span>}
              </legend>
              {hints.length > 0 && <p id={hintId} className="work-meta">{hints.join(' · ')}</p>}
              <div className="task-label-picker">
                {options.map((opt) => (
                  <label key={opt} className="work-check">
                    <input
                      type="checkbox"
                      checked={selected.includes(opt)}
                      onChange={(event) => {
                        const checked = event.target.checked
                        onChange(
                          field.key,
                          checked ? [...selected, opt] : selected.filter((v) => v !== opt),
                        )
                      }}
                    />
                    <span>{opt}</span>
                  </label>
                ))}
              </div>
              {errorMsg && <p id={errorId} className="field-error" role="alert">{errorMsg}</p>}
            </fieldset>
          )
        }

        return (
          <div key={field.key} className="task-custom-field">
            <label htmlFor={inputId}>
              {field.label}
              {strictlyRequiredHere ? (
                <span aria-hidden="true"> *</span>
              ) : (
                field.requiredAt === 'NEVER' && <span className="work-meta"> (optional)</span>
              )}
            </label>
            {field.type === 'MARKDOWN' ? (
              <textarea
                id={inputId}
                name={`custom_${field.key}`}
                rows={3}
                required={strictlyRequiredHere}
                value={typeof rawValue === 'string' ? rawValue : ''}
                aria-invalid={errorMsg ? 'true' : 'false'}
                aria-describedby={describedBy}
                onChange={(event) => onChange(field.key, event.target.value)}
              />
            ) : field.type === 'SELECT' ? (
              <select
                id={inputId}
                name={`custom_${field.key}`}
                required={strictlyRequiredHere}
                value={typeof rawValue === 'string' ? rawValue : ''}
                aria-invalid={errorMsg ? 'true' : 'false'}
                aria-describedby={describedBy}
                onChange={(event) => onChange(field.key, event.target.value)}
              >
                <option value="">Choose {field.label.toLowerCase()}…</option>
                {(field.options ?? []).map((opt) => (
                  <option key={opt} value={opt}>{opt}</option>
                ))}
              </select>
            ) : (
              <input
                id={inputId}
                name={`custom_${field.key}`}
                type={field.type === 'URL' ? 'url' : field.type === 'NUMBER' ? 'number' : 'text'}
                required={strictlyRequiredHere}
                value={rawValue === undefined || rawValue === null ? '' : String(rawValue)}
                autoCorrect={field.type === 'URL' ? 'off' : undefined}
                autoCapitalize={field.type === 'URL' ? 'none' : undefined}
                spellCheck={field.type === 'URL' ? false : undefined}
                aria-invalid={errorMsg ? 'true' : 'false'}
                aria-describedby={describedBy}
                onChange={(event) => {
                  const val = event.target.value
                  if (field.type === 'NUMBER') {
                    if (val === '') {
                      onChange(field.key, null)
                    } else {
                      const num = Number(val)
                      onChange(field.key, Number.isFinite(num) ? num : null)
                    }
                  } else {
                    onChange(field.key, val)
                  }
                }}
              />
            )}
            {hints.length > 0 && <p id={hintId} className="work-meta">{hints.join(' · ')}</p>}
            {errorMsg && <p id={errorId} className="field-error" role="alert">{errorMsg}</p>}
          </div>
        )
      })}
    </div>
  )
}

export function TaskCustomFieldsSummary({
  task,
  taskType,
}: {
  task: Pick<TaskDetail, 'customFields' | 'taskTypeKey' | 'taskTypeName'>
  taskType?: TaskType
}) {
  const customFields = task.customFields
  if (!customFields || typeof customFields !== 'object') return null

  const schema = taskType?.fieldSchema ?? []
  const schemaMap = new Map(schema.map((f) => [f.key, f]))
  const entries: Array<{ key: string; label: string; value: unknown; field?: TaskFieldSchema }> = []

  // First preserve schema order
  for (const field of schema) {
    const val = customFields[field.key]
    if (isCustomFieldPopulated(val)) {
      entries.push({ key: field.key, label: field.label, value: val, field })
    }
  }
  // Include any extra keys returned by backend
  for (const [key, val] of Object.entries(customFields)) {
    if (schemaMap.has(key) || !isCustomFieldPopulated(val)) continue
    const label = key.slice(0, 1).toUpperCase() + key.slice(1).replace(/[_-]/g, ' ')
    entries.push({ key, label, value: val })
  }

  if (entries.length === 0) return null

  return (
    <section className="task-custom-fields-grid" aria-label="Task type details">
      <div className="work-heading">
        <h3>{taskType?.name ?? task.taskTypeName ?? 'Details'} fields</h3>
        {taskType?.key && <Badge value={taskType.key} />}
      </div>
      <dl className="work-definition task-custom-fields-dl">
        {entries.map((entry) => {
          const display = formatCustomFieldDisplay(entry.field, entry.value)
          const isUrl = entry.field?.type === 'URL' && /^https?:\/\//i.test(display)
          return (
            <div key={entry.key} className="task-custom-field-entry">
              <dt>{entry.label}</dt>
              <dd className="work-prose">
                {isUrl ? (
                  <a href={display} target="_blank" rel="noopener noreferrer">{display}</a>
                ) : (
                  display
                )}
              </dd>
            </div>
          )
        })}
      </dl>
    </section>
  )
}
