import { useState } from 'react'
import { answerTaskClarification, dismissTaskClarification } from './api'
import { clarificationPolicyLabel, deliveryModeLabel } from './TaskHelpers'
import type { TaskClarification } from './types'
import { ActionError, Badge, codeDate, labelFor, useAction } from './WorkspaceControls'

export function TaskClarificationCard({
  token,
  companyId,
  taskId,
  clarification,
  compact = false,
  onResolved,
}: {
  token: string
  companyId: string
  taskId: string
  clarification: TaskClarification
  compact?: boolean
  onResolved: (updated: TaskClarification) => void
}) {
  const action = useAction()
  const [selectedOption, setSelectedOption] = useState('')
  const [answerText, setAnswerText] = useState('')

  const promptText = clarification.questionPayload.prompt ?? clarification.questionPayload.question ?? ''
  const rawOptions = clarification.questionPayload.options ?? []
  const options = rawOptions.map((opt, idx) =>
    typeof opt === 'string'
      ? { id: `opt-${idx}`, label: opt, value: opt }
      : { id: opt.id ?? `opt-${idx}`, label: opt.label, value: opt.value ?? opt.label },
  )
  const allowFreeText = clarification.questionPayload.allowFreeText !== false
  const waitingLabel = clarification.addresseeLabel
    ?? clarification.addresseeUserName
    ?? clarification.addresseeAgentName
    ?? 'Owner'

  if (clarification.status !== 'PENDING') {
    const answerSummary = [
      clarification.answerPayload?.selectedOption,
      clarification.answerPayload?.answerText ?? clarification.answerPayload?.text,
    ].filter(Boolean).join(' — ')
    return (
      <details className="task-clarification-settled">
        <summary>
          <span className="task-clarification-settled__summary">
            <Badge value={labelFor(clarification.status)} tone={clarification.status === 'ANSWERED' ? 'success' : undefined} />
            <strong>{promptText}</strong>
            <span className="work-meta">
              {clarification.status === 'ANSWERED'
                ? `Answered by ${clarification.resolvedByLabel ?? 'Owner'} · ${deliveryModeLabel(clarification.deliveryMode)}`
                : `${labelFor(clarification.status)}`}
            </span>
          </span>
        </summary>
        <div className="task-clarification-settled__body work-stack">
          <p className="work-meta">
            Asked by {clarification.requestedByLabel} · <time dateTime={clarification.createdAt}>{codeDate(clarification.createdAt)}</time>
          </p>
          {clarification.escalatedFromAgentName && (
            <p className="work-meta">Escalated from {clarification.escalatedFromAgentName}</p>
          )}
          {answerSummary && <p className="work-prose">{answerSummary}</p>}
          {clarification.resolvedAt && (
            <p className="work-meta">
              Resolved <time dateTime={clarification.resolvedAt}>{codeDate(clarification.resolvedAt)}</time>
              {clarification.resumedRunId && (
                <> · Run <code title={clarification.resumedRunId}>#{clarification.resumedRunId.slice(0, 8)}</code></>
              )}
            </p>
          )}
        </div>
      </details>
    )
  }

  function submitAnswer(event: React.FormEvent) {
    event.preventDefault()
    const trimmedText = answerText.trim()
    if (!selectedOption && !trimmedText) {
      action.setMessage(options.length ? 'Choose an option or write an answer.' : 'Enter an answer before submitting.')
      return
    }
    void action.run(async () => {
      const updated = await answerTaskClarification(token, companyId, taskId, clarification.id, {
        ...(selectedOption ? { selectedOption } : {}),
        ...(trimmedText ? { answerText: trimmedText } : {}),
      })
      setSelectedOption('')
      setAnswerText('')
      onResolved(updated)
    })
  }

  function handleDismiss() {
    void action.run(async () => {
      const updated = await dismissTaskClarification(token, companyId, taskId, clarification.id)
      onResolved(updated)
    })
  }

  return (
    <article
      className={`task-clarification-card${compact ? ' is-compact' : ''}`}
      aria-label={`Clarification from ${clarification.requestedByLabel}`}
    >
      <header className="work-heading">
        <div className="work-actions">
          <Badge value={clarificationPolicyLabel(clarification.resolverPolicy)} tone="warning" />
          <span className="work-meta">
            Waiting on <strong>{waitingLabel}</strong>
          </span>
        </div>
        <time className="work-meta" dateTime={clarification.createdAt}>{codeDate(clarification.createdAt)}</time>
      </header>

      {clarification.escalatedFromAgentName && (
        <p className="task-escalation-note" role="status">
          Escalated from {clarification.escalatedFromAgentName} ({clarification.escalationReason ?? 'paused or unavailable'})
        </p>
      )}

      <p className="task-clarification-card__prompt work-prose">{promptText}</p>
      <p className="work-meta">Requested by {clarification.requestedByLabel}</p>

      <form className="work-form task-clarification-form" onSubmit={submitAnswer}>
        {options.length > 0 && (
          <fieldset className="task-clarification-options">
            <legend className="work-meta">Quick options</legend>
            <div className="task-clarification-option-pills">
              {options.map((opt, idx) => {
                const value = opt.value ?? opt.label
                const chosen = selectedOption === value
                return (
                  <button
                    key={opt.id ?? `${value}-${idx}`}
                    type="button"
                    className="task-pill-button"
                    aria-pressed={chosen}
                    onClick={() => setSelectedOption(chosen ? '' : value)}
                  >
                    {opt.label}
                  </button>
                )
              })}
            </div>
          </fieldset>
        )}

        {(allowFreeText || options.length === 0) && (
          <label>
            {options.length > 0 ? 'Additional details (optional)' : 'Your answer'}
            <textarea
              maxLength={8000}
              rows={compact ? 2 : 3}
              value={answerText}
              onChange={(event) => setAnswerText(event.target.value)}
              placeholder="Write your decision or context…"
            />
          </label>
        )}

        <ActionError message={action.message} />

        <div className="work-actions">
          <button type="submit" className="primary-button" disabled={action.busy}>
            {action.busy ? 'Submitting…' : 'Submit answer & resume'}
          </button>
          <button type="button" className="action-button" disabled={action.busy} onClick={handleDismiss}>
            Dismiss
          </button>
        </div>
      </form>
    </article>
  )
}
