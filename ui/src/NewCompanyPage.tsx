import { useId, useState } from 'react'
import { createCompany } from './api'
import { COMPANY_GOAL_MAX, COMPANY_NAME_MAX, formatCompanySaveError, validateCompanyInput } from './companyHelpers'
import { BrandMark } from './SignInPage'
import type { Company, Profile } from './types'

export function NewCompanyPage({
  accessToken,
  profile,
  isFirstCompany,
  onCreated,
  onCancel,
  onSignOut,
  signingOut,
  signOutError,
}: {
  accessToken: string
  profile: Profile
  isFirstCompany: boolean
  onCreated: (company: Company) => void
  onCancel?: () => void
  onSignOut: () => void
  signingOut: boolean
  signOutError: string
}) {
  const [name, setName] = useState('')
  const [goal, setGoal] = useState('')
  const [nameError, setNameError] = useState<string>()
  const [goalError, setGoalError] = useState<string>()
  const [submitError, setSubmitError] = useState('')
  const [submitting, setSubmitting] = useState(false)

  const nameId = useId()
  const nameHintId = useId()
  const nameErrorId = useId()
  const goalId = useId()
  const goalHintId = useId()
  const goalErrorId = useId()

  async function handleSubmit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const validation = validateCompanyInput(name, goal)
    if (!validation.valid) {
      setNameError(validation.nameError)
      setGoalError(validation.goalError)
      setSubmitError('')
      return
    }

    setNameError(undefined)
    setGoalError(undefined)
    setSubmitError('')
    setSubmitting(true)

    try {
      const created = await createCompany(accessToken, {
        name: validation.name,
        goal: validation.goal,
      })
      onCreated(created)
    } catch (error) {
      setSubmitError(formatCompanySaveError(error, 'create'))
      setSubmitting(false)
    }
  }

  return (
    <div className="standalone-shell">
      <a className="skip-link" href="#main-content">Skip to content</a>

      <header className="standalone-topbar">
        <div className="brand">
          <BrandMark />
          <span>Shiftwork</span>
        </div>

        <div className="standalone-topbar__actions">
          <span className="standalone-topbar__user">{profile.displayName || profile.email}</span>
          {onCancel && (
            <button type="button" className="action-button" onClick={onCancel} disabled={submitting}>
              Back to workspace
            </button>
          )}
          <button type="button" className="action-button" onClick={onSignOut} disabled={signingOut || submitting}>
            {signingOut ? 'Signing out…' : 'Sign out'}
          </button>
        </div>
      </header>

      <main id="main-content" className="standalone-main" tabIndex={-1}>
        <section className="new-company-panel" aria-labelledby="new-company-title">
          <p className="eyebrow">{isFirstCompany ? 'First workspace' : 'New workspace'}</p>
          <h1 id="new-company-title">
            {isFirstCompany ? 'Name your first company.' : 'Create a new company.'}
          </h1>
          <p className="new-company-panel__lead">
            A company is a private workspace for one project—holding its goal, tasks, named agent roles, and docs.
          </p>

          <form className="company-form" onSubmit={handleSubmit} noValidate>
            <div className="form-field">
              <label htmlFor={nameId}>Company name</label>
              <p id={nameHintId} className="field-hint">
                Give this project workspace a clear name (up to {COMPANY_NAME_MAX} characters).
              </p>
              <input
                id={nameId}
                name="name"
                type="text"
                required
                maxLength={COMPANY_NAME_MAX}
                autoComplete="organization"
                autoFocus
                value={name}
                onChange={(event) => {
                  setName(event.target.value)
                  if (nameError) setNameError(undefined)
                }}
                aria-invalid={Boolean(nameError)}
                aria-describedby={nameError ? `${nameHintId} ${nameErrorId}` : nameHintId}
              />
              {nameError && (
                <p id={nameErrorId} className="field-error" role="alert">
                  {nameError}
                </p>
              )}
            </div>

            <div className="form-field">
              <div className="form-field__label-row">
                <label htmlFor={goalId}>
                  Project goal <span className="label-optional">(optional)</span>
                </label>
                {goal.length > 0 && (
                  <span className="char-count" aria-live="polite">
                    {goal.length.toLocaleString()} / {COMPANY_GOAL_MAX.toLocaleString()}
                  </span>
                )}
              </div>
              <p id={goalHintId} className="field-hint">
                Explain why this project matters so every task and agent stays aligned. You can edit this anytime.
              </p>
              <textarea
                id={goalId}
                name="goal"
                rows={4}
                maxLength={COMPANY_GOAL_MAX}
                value={goal}
                onChange={(event) => {
                  setGoal(event.target.value)
                  if (goalError) setGoalError(undefined)
                }}
                aria-invalid={Boolean(goalError)}
                aria-describedby={goalError ? `${goalHintId} ${goalErrorId}` : goalHintId}
              />
              {goalError && (
                <p id={goalErrorId} className="field-error" role="alert">
                  {goalError}
                </p>
              )}
            </div>

            <div className="company-form__actions">
              <button type="submit" className="primary-button" disabled={submitting}>
                {submitting ? 'Creating company…' : 'Create company'}
              </button>
              {onCancel && (
                <button type="button" className="action-button" onClick={onCancel} disabled={submitting}>
                  Cancel
                </button>
              )}
            </div>

            {submitError && (
              <p className="feedback" role="alert">
                {submitError}
              </p>
            )}
            {signOutError && (
              <p className="feedback" role="alert">
                {signOutError}
              </p>
            )}
          </form>
        </section>
      </main>
    </div>
  )
}
