import { useEffect, useId, useRef, useState } from 'react'
import { updateCompany } from './api'
import {
  COMPANY_GOAL_MAX,
  COMPANY_NAME_MAX,
  formatCompanySaveError,
  formatCreatedDate,
  validateCompanyInput,
} from './companyHelpers'
import { companyPath } from './router'
import type { Company, WorkspaceSection } from './types'

export function CompanyOverview({
  company,
  onNavigateSection,
  onEditGoal,
}: {
  company: Company
  onNavigateSection: (section: WorkspaceSection) => void
  onEditGoal: () => void
}) {
  const createdDate = formatCreatedDate(company.createdAt)
  const goalText = company.goal?.trim() ?? ''

  const stageCards: Array<{
    section: Extract<WorkspaceSection, 'tasks' | 'agents' | 'docs'>
    title: string
    status: string
    body: string
    cta: string
  }> = [
    {
      section: 'tasks',
      title: 'Tasks',
      status: 'Planned for Stage 1',
      body: 'No tasks yet. You will create work items here, assign them to an agent or take a brief to your own AI app, and keep each result on the task.',
      cta: 'Open Tasks',
    },
    {
      section: 'agents',
      title: 'Agents',
      status: 'Planned for Stage 1',
      body: 'No agents configured yet. You will add named roles such as Researcher or Writer and link each role to a supported AI account.',
      cta: 'Open Agents',
    },
    {
      section: 'docs',
      title: 'Company docs',
      status: 'Planned for Stage 1',
      body: 'No company docs yet. Plans, briefs, and decisions saved here will give future tasks and agents shared project context.',
      cta: 'Open Docs',
    },
  ]

  return (
    <div className="workspace-page">
      <header className="workspace-header">
        <p className="eyebrow">Company overview</p>
        <h1>{company.name}</h1>
        <p className="workspace-meta">
          Private workspace{createdDate ? ` · Created ${createdDate}` : ''}
        </p>
      </header>

      <section className="goal-panel" aria-labelledby="company-goal-heading">
        <div className="goal-panel__header">
          <h2 id="company-goal-heading">Project goal</h2>
          {goalText && (
            <button type="button" className="text-button" onClick={onEditGoal}>
              Edit goal
            </button>
          )}
        </div>

        {goalText ? (
          <p className="goal-panel__text">{goalText}</p>
        ) : (
          <div className="goal-panel__empty">
            <p>
              No project goal added yet. Write down why this project matters so future tasks and agents stay anchored to the same outcome.
            </p>
            <button type="button" className="action-button" onClick={onEditGoal}>
              Add a goal
            </button>
          </div>
        )}
      </section>

      <section className="stage-section" aria-labelledby="stage-areas-heading">
        <div className="stage-section__header">
          <h2 id="stage-areas-heading">Workspace areas</h2>
          <p className="stage-section__sub">
            Your workspace is ready. Tasks, agent roles, and company docs arrive next in Stage 1.
          </p>
        </div>

        <div className="stage-grid">
          {stageCards.map((card) => (
            <article key={card.section} className="stage-card">
              <div className="stage-card__top">
                <p className="stage-card__status">{card.status}</p>
                <h3>{card.title}</h3>
                <p className="stage-card__body">{card.body}</p>
              </div>
              <a
                href={companyPath(company.id, card.section)}
                className="stage-card__link"
                onClick={(event) => {
                  event.preventDefault()
                  onNavigateSection(card.section)
                }}
              >
                {card.cta}
              </a>
            </article>
          ))}
        </div>
      </section>
    </div>
  )
}

const sectionDetails: Record<
  Extract<WorkspaceSection, 'tasks' | 'agents' | 'docs'>,
  { title: string; lead: string; nextStep: string }
> = {
  tasks: {
    title: 'Tasks',
    lead: 'Create, assign, and track tasks for this company—whether an agent runs them or you hand a brief to your own AI app.',
    nextStep: 'Task lists, manual handoff briefs, and scheduled runs are being added next in Stage 1.',
  },
  agents: {
    title: 'Agents',
    lead: 'Define named roles such as Researcher or Writer and choose which supported AI connection each role uses.',
    nextStep: 'The agent directory and provider connection settings are being added next in Stage 1.',
  },
  docs: {
    title: 'Company docs',
    lead: 'Keep project plans, working notes, and confirmed decisions in one place so every task has shared context.',
    nextStep: 'Document creation, editing, and task linking are being added next in Stage 1.',
  },
}

export function CompanyStagePlaceholder({
  company,
  section,
  onBackToOverview,
  onEditGoal,
}: {
  company: Company
  section: Extract<WorkspaceSection, 'tasks' | 'agents' | 'docs'>
  onBackToOverview: () => void
  onEditGoal: () => void
}) {
  const details = sectionDetails[section]
  const goalText = company.goal?.trim() ?? ''

  return (
    <div className="workspace-page">
      <header className="workspace-header">
        <p className="eyebrow">{company.name}</p>
        <h1>{details.title}</h1>
        <p className="workspace-lead">{details.lead}</p>
      </header>

      <section className="goal-banner" aria-labelledby="section-goal-label">
        <div>
          <p id="section-goal-label" className="goal-banner__label">Company goal</p>
          <p className="goal-banner__text">
            {goalText || 'No goal set yet. Add a project goal in Settings so work here stays focused.'}
          </p>
        </div>
        <button type="button" className="text-button" onClick={onEditGoal}>
          {goalText ? 'Edit goal' : 'Add a goal'}
        </button>
      </section>

      <section className="empty-panel">
        <p className="stage-card__status">Stage 1 · Coming next</p>
        <h2>Nothing saved in {details.title.toLowerCase()} yet</h2>
        <p>{details.nextStep}</p>
        <div className="empty-panel__actions">
          <a
            href={companyPath(company.id, 'overview')}
            className="action-button link-button"
            onClick={(event) => {
              event.preventDefault()
              onBackToOverview()
            }}
          >
            Back to Overview
          </a>
        </div>
      </section>
    </div>
  )
}

export function CompanySettings({
  accessToken,
  company,
  focusGoalOnMount,
  onFocusHandled,
  onUpdated,
}: {
  accessToken: string
  company: Company
  focusGoalOnMount: boolean
  onFocusHandled: () => void
  onUpdated: (company: Company) => void
}) {
  const [name, setName] = useState(company.name)
  const [goal, setGoal] = useState(company.goal ?? '')
  const [nameError, setNameError] = useState<string>()
  const [goalError, setGoalError] = useState<string>()
  const [saveError, setSaveError] = useState('')
  const [savedMessage, setSavedMessage] = useState('')
  const [saving, setSaving] = useState(false)

  const nameId = useId()
  const nameHintId = useId()
  const nameErrorId = useId()
  const goalId = useId()
  const goalHintId = useId()
  const goalErrorId = useId()
  const goalRef = useRef<HTMLTextAreaElement>(null)

  useEffect(() => {
    setName(company.name)
    setGoal(company.goal ?? '')
  }, [company.id, company.name, company.goal])

  useEffect(() => {
    setNameError(undefined)
    setGoalError(undefined)
    setSaveError('')
    setSavedMessage('')
  }, [company.id])

  useEffect(() => {
    if (!focusGoalOnMount) return
    goalRef.current?.focus()
    onFocusHandled()
  }, [focusGoalOnMount, onFocusHandled])

  async function handleSubmit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const validation = validateCompanyInput(name, goal)
    if (!validation.valid) {
      setNameError(validation.nameError)
      setGoalError(validation.goalError)
      setSaveError('')
      setSavedMessage('')
      return
    }

    setNameError(undefined)
    setGoalError(undefined)
    setSaveError('')
    setSavedMessage('')
    setSaving(true)

    try {
      const updated = await updateCompany(accessToken, company.id, {
        name: validation.name,
        goal: validation.goal,
      })
      onUpdated(updated)
      setSavedMessage('Company settings saved.')
    } catch (error) {
      setSaveError(formatCompanySaveError(error, 'update'))
    } finally {
      setSaving(false)
    }
  }

  const createdDate = formatCreatedDate(company.createdAt)

  return (
    <div className="workspace-page">
      <header className="workspace-header">
        <p className="eyebrow">{company.name}</p>
        <h1>Company settings</h1>
        <p className="workspace-lead">Update the name and project goal for this private workspace.</p>
      </header>

      <section className="settings-panel" aria-label="Company details">
        <form className="company-form" onSubmit={handleSubmit} noValidate>
          <div className="form-field">
            <label htmlFor={nameId}>Company name</label>
            <p id={nameHintId} className="field-hint">
              Shown in your workspace switcher and page headings (up to {COMPANY_NAME_MAX} characters).
            </p>
            <input
              id={nameId}
              name="name"
              type="text"
              required
              maxLength={COMPANY_NAME_MAX}
              value={name}
              onChange={(event) => {
                setName(event.target.value)
                if (nameError) setNameError(undefined)
                if (savedMessage) setSavedMessage('')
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
              <span className="char-count" aria-live="polite">
                {goal.length.toLocaleString()} / {COMPANY_GOAL_MAX.toLocaleString()}
              </span>
            </div>
            <p id={goalHintId} className="field-hint">
              Shown on the company overview and alongside tasks so work stays connected to the bigger picture.
            </p>
            <textarea
              ref={goalRef}
              id={goalId}
              name="goal"
              rows={5}
              maxLength={COMPANY_GOAL_MAX}
              value={goal}
              onChange={(event) => {
                setGoal(event.target.value)
                if (goalError) setGoalError(undefined)
                if (savedMessage) setSavedMessage('')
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
            <button type="submit" className="primary-button" disabled={saving}>
              {saving ? 'Saving changes…' : 'Save changes'}
            </button>
          </div>

          {savedMessage && (
            <p className="feedback feedback--success" role="status">
              {savedMessage}
            </p>
          )}
          {saveError && (
            <p className="feedback" role="alert">
              {saveError}
            </p>
          )}
        </form>
      </section>

      <section className="settings-meta" aria-labelledby="workspace-details-heading">
        <h2 id="workspace-details-heading">Workspace record</h2>
        <dl className="meta-list">
          <div>
            <dt>Access</dt>
            <dd>Private to you (owner)</dd>
          </div>
          {createdDate && (
            <div>
              <dt>Created</dt>
              <dd>{createdDate}</dd>
            </div>
          )}
          <div>
            <dt>Workspace ID</dt>
            <dd className="mono">{company.id}</dd>
          </div>
        </dl>
      </section>
    </div>
  )
}

export function CompanyNotFound({
  companies,
  onSelectCompany,
  onNewCompany,
}: {
  companies: Company[]
  onSelectCompany: (companyId: string) => void
  onNewCompany: () => void
}) {
  const firstCompany = companies[0]

  return (
    <div className="workspace-page">
      <section className="empty-panel empty-panel--alert" aria-labelledby="not-found-title">
        <p className="eyebrow">Workspace unavailable</p>
        <h1 id="not-found-title">We couldn’t open that company.</h1>
        <p>
          The link may point to a company that doesn’t exist or belongs to a different Shiftwork account.
        </p>
        <div className="empty-panel__actions">
          {firstCompany ? (
            <>
              <button
                type="button"
                className="primary-button"
                onClick={() => onSelectCompany(firstCompany.id)}
              >
                Open {firstCompany.name}
              </button>
              <button type="button" className="action-button" onClick={onNewCompany}>
                Create a new company
              </button>
            </>
          ) : (
            <button type="button" className="primary-button" onClick={onNewCompany}>
              Create your first company
            </button>
          )}
        </div>
      </section>
    </div>
  )
}
