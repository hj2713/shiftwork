import { lazy, Suspense, useCallback, useEffect, useMemo, useState } from 'react'
import { ApiError, fetchCompanies, fetchCompany, fetchTaskRadarCounts } from './api'
import {
  CompanyNotFound,
  CompanyOverview,
  CompanySettings,
} from './CompanyViews'
import type { AgentRecent } from './AgentWorkspace'
import { WorkspaceLink, labelFor } from './WorkspaceControls'
import { NewCompanyPage } from './NewCompanyPage'
import { companyPath, navigateTo, settingsPath, useAppRoute } from './router'
import { BrandMark } from './SignInPage'
import type { Agent, Company, Profile, WorkspaceSection } from './types'
import { WorkspaceShell } from './WorkspaceShell'

const AgentWorkspace = lazy(() => import('./AgentWorkspace').then((module) => ({ default: module.AgentWorkspace })))
const ChatWorkspace = lazy(() => import('./ChatWorkspace').then((module) => ({ default: module.ChatWorkspace })))
const TaskWorkspace = lazy(() => import('./TaskWorkspace').then((module) => ({ default: module.TaskWorkspace })))
const CompanyMemory = lazy(() => import('./CompanyMemory').then((module) => ({ default: module.CompanyMemory })))
const GitHubSettings = lazy(() => import('./GitHubSettings').then((module) => ({ default: module.GitHubSettings })))
const ConnectionsSettings = lazy(() => import('./ConnectionSettings').then((module) => ({ default: module.ConnectionsSettings })))
const ApprovalsWorkspace = lazy(() => import('./CompanyGovernance').then((module) => ({ default: module.ApprovalsWorkspace })))
const EmergencyPause = lazy(() => import('./CompanyGovernance').then((module) => ({ default: module.EmergencyPause })))
const DocsWorkspace = lazy(() => import('./DocsWorkspace').then((module) => ({ default: module.DocsWorkspace })))
const RunnersSettings = lazy(() => import('./ConnectionSettings').then((module) => ({ default: module.RunnersSettings })))

type CompaniesState =
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | { status: 'ready'; companies: Company[] }

function lastCompanyStorageKey(userId: string) {
  return `shiftwork.lastCompanyId.${userId}`
}

function readLastCompanyId(userId: string): string | null {
  try {
    return window.localStorage.getItem(lastCompanyStorageKey(userId))
  } catch {
    return null
  }
}

function writeLastCompanyId(userId: string, companyId: string) {
  try {
    window.localStorage.setItem(lastCompanyStorageKey(userId), companyId)
  } catch {
    // Ignore storage quota or private browsing errors.
  }
}

export function WorkspaceFlow({
  accessToken,
  profile,
  onSignOut,
  signingOut,
  signOutError,
}: {
  accessToken: string
  profile: Profile
  onSignOut: () => void
  signingOut: boolean
  signOutError: string
}) {
  const route = useAppRoute()
  const scope = route.kind === 'company' ? route.companyId : ''
  const recentKey = `shiftwork.recentAgents.${scope}`
  const [recentRevision, setRecentRevision] = useState(0)
  const recentAgents = useMemo(() => readRecents(recentKey), [recentKey, recentRevision])
  const saveRecents = useCallback((update: (agents: AgentRecent[]) => AgentRecent[]) => {
    try {
      const previous = localStorage.getItem(recentKey)
      const next = JSON.stringify(update(readRecents(recentKey)).slice(0, 5))
      if (previous === next) return
      localStorage.setItem(recentKey, next)
      setRecentRevision((value) => value + 1)
    } catch { /* Storage may be restricted. */ }
  }, [recentKey])
  const visit = useCallback((agent: AgentRecent) => saveRecents((items) => {
    const { id, name, paletteId, characterVersion } = agent
    return [{ id, name, paletteId, characterVersion }, ...items.filter((item) => item.id !== id)]
  }), [saveRecents])
  const prune = useCallback((agents: Agent[]) => saveRecents((items) =>
    items.filter((item) => agents.some((agent) => agent.id === item.id && agent.status !== 'ARCHIVED'))), [saveRecents])
  const removeRecent = useCallback((id: string) => saveRecents((items) =>
    items.filter((item) => item.id !== id)), [saveRecents])
  const [state, setState] = useState<CompaniesState>({ status: 'loading' })
  const [attempt, setAttempt] = useState(0)
  const [missingCompanyIds, setMissingCompanyIds] = useState<Record<string, true>>({})
  const [checkingCompanyId, setCheckingCompanyId] = useState<string | null>(null)
  const [focusGoalPending, setFocusGoalPending] = useState(false)
  const [tasksBadgeCount, setTasksBadgeCount] = useState(0)
  const [radarTick, setRadarTick] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    setState({ status: 'loading' })

    async function load() {
      try {
        const companies = await fetchCompanies(accessToken, controller.signal)
        if (!controller.signal.aborted) {
          setState({ status: 'ready', companies })
        }
      } catch (error) {
        if (controller.signal.aborted) return
        const message =
          error instanceof ApiError
            ? error.message
            : 'Could not reach Shiftwork while loading your workspaces. Check your connection and try again.'
        setState({ status: 'error', message })
      }
    }

    void load()
    return () => controller.abort()
  }, [accessToken, attempt])

  const companies = state.status === 'ready' ? state.companies : []

  const activeCompany = useMemo(() => {
    if (route.kind !== 'company' || state.status !== 'ready') return undefined
    return companies.find((company) => company.id === route.companyId)
  }, [companies, route, state.status])

  // Verify directly via GET /api/companies/{companyId} if a URL company isn't in the list yet.
  useEffect(() => {
    if (state.status !== 'ready' || route.kind !== 'company') {
      setCheckingCompanyId(null)
      return
    }
    const targetId = route.companyId
    if (activeCompany || missingCompanyIds[targetId]) {
      setCheckingCompanyId(null)
      return
    }

    const controller = new AbortController()
    setCheckingCompanyId(targetId)

    async function verifyCompany() {
      try {
        const company = await fetchCompany(accessToken, targetId, controller.signal)
        if (controller.signal.aborted) return
        setState((prev) => {
          if (prev.status !== 'ready') return prev
          if (prev.companies.some((item) => item.id === company.id)) return prev
          return { status: 'ready', companies: [company, ...prev.companies] }
        })
      } catch (error) {
        if (controller.signal.aborted) return
        if (error instanceof ApiError && (error.status === 404 || error.status === 400 || error.status === 403)) {
          setMissingCompanyIds((prev) => ({ ...prev, [targetId]: true }))
        } else {
          setMissingCompanyIds((prev) => ({ ...prev, [targetId]: true }))
        }
      } finally {
        if (!controller.signal.aborted) {
          setCheckingCompanyId(null)
        }
      }
    }

    void verifyCompany()
    return () => controller.abort()
  }, [accessToken, activeCompany, missingCompanyIds, route, state.status])

  // Redirect '/' cleanly to the preferred owned company when >= 1 exists.
  useEffect(() => {
    if (state.status !== 'ready') return
    if (route.kind !== 'root') return
    if (companies.length === 0) return

    const preferredId = readLastCompanyId(profile.id)
    const target = (preferredId && companies.find((item) => item.id === preferredId)) || companies[0]
    navigateTo(companyPath(target.id, 'overview'), { replace: true })
  }, [companies, profile.id, route.kind, state.status])

  // Remember the active company for subsequent visits to '/'.
  useEffect(() => {
    if (activeCompany) {
      writeLastCompanyId(profile.id, activeCompany.id)
    }
  }, [activeCompany, profile.id])

  useEffect(() => {
    if (!activeCompany) {
      setTasksBadgeCount(0)
      return
    }
    const controller = new AbortController()
    fetchTaskRadarCounts(accessToken, activeCompany.id, controller.signal)
      .then((counts) => {
        if (!controller.signal.aborted && typeof counts?.needsInputCount === 'number') {
          setTasksBadgeCount(counts.needsInputCount)
        }
      })
      .catch(() => {
        if (!controller.signal.aborted) setTasksBadgeCount(0)
      })
    return () => controller.abort()
  }, [accessToken, activeCompany, radarTick])

  // Keep browser document title aligned with the active screen.
  useEffect(() => {
    if (state.status !== 'ready') {
      document.title = 'Shiftwork'
      return
    }
    if ((companies.length === 0 && route.kind === 'root') || route.kind === 'new-company') {
      document.title = 'Shiftwork · New company'
      return
    }
    if (route.kind === 'company' && activeCompany) {
      const sectionLabels: Record<WorkspaceSection, string> = {
        overview: '',
        tasks: ' · Tasks',
        chat: ' · Chat',
        agents: ' · Agents',
        docs: ' · Docs',
        settings: ' · Settings',
        approvals: ' · Approvals',
        inbox: ' · Inbox',
        directory: ' · Directory',
        'org-chart': ' · Org chart',
      }
      if (route.section === 'agents' && route.agentId) return
      document.title = `Shiftwork · ${activeCompany.name}${sectionLabels[route.section]}`
      return
    }
    document.title = 'Shiftwork · Workspace unavailable'
  }, [activeCompany, companies.length, route, state.status])

  const handleCreated = useCallback((created: Company) => {
    setState((prev) => {
      if (prev.status !== 'ready') return { status: 'ready', companies: [created] }
      const filtered = prev.companies.filter((item) => item.id !== created.id)
      return { status: 'ready', companies: [created, ...filtered] }
    })
    setMissingCompanyIds((prev) => {
      if (!prev[created.id]) return prev
      const next = { ...prev }
      delete next[created.id]
      return next
    })
    writeLastCompanyId(profile.id, created.id)
    navigateTo(companyPath(created.id, 'overview'))
  }, [profile.id])

  const handleUpdated = useCallback((updated: Company) => {
    setState((prev) => {
      if (prev.status !== 'ready') return prev
      return {
        status: 'ready',
        companies: prev.companies.map((item) => (item.id === updated.id ? updated : item)),
      }
    })
  }, [])

  const handleSelectCompany = useCallback((companyId: string) => {
    writeLastCompanyId(profile.id, companyId)
    navigateTo(companyPath(companyId, 'overview'))
  }, [profile.id])

  const handleSelectSection = useCallback(
    (section: WorkspaceSection) => {
      if (!activeCompany) return
      navigateTo(companyPath(activeCompany.id, section))
    },
    [activeCompany],
  )

  const handleEditGoal = useCallback(() => {
    if (!activeCompany) return
    setFocusGoalPending(true)
    navigateTo(companyPath(activeCompany.id, 'settings'))
  }, [activeCompany])

  const clearFocusGoal = useCallback(() => {
    setFocusGoalPending(false)
  }, [])

  if (state.status === 'loading') {
    return (
      <div className="standalone-shell">
        <header className="standalone-topbar">
          <div className="brand">
            <BrandMark />
            <span>Shiftwork</span>
          </div>
          <button type="button" className="action-button" onClick={onSignOut} disabled={signingOut}>
            {signingOut ? 'Signing out…' : 'Sign out'}
          </button>
        </header>
        <main className="standalone-main">
          <div className="status-panel" role="status">
            <p className="eyebrow">Loading</p>
            <h1>Opening your workspaces…</h1>
            <p>Checking your private companies in Shiftwork.</p>
          </div>
        </main>
      </div>
    )
  }

  if (state.status === 'error') {
    return (
      <div className="standalone-shell">
        <header className="standalone-topbar">
          <div className="brand">
            <BrandMark />
            <span>Shiftwork</span>
          </div>
          <button type="button" className="action-button" onClick={onSignOut} disabled={signingOut}>
            {signingOut ? 'Signing out…' : 'Sign out'}
          </button>
        </header>
        <main className="standalone-main">
          <div className="status-panel">
            <p className="eyebrow">Connection error</p>
            <h1>Could not load your workspaces.</h1>
            <p role="alert" className="feedback">{state.message}</p>
            <div className="empty-panel__actions">
              <button
                type="button"
                className="primary-button"
                onClick={() => setAttempt((prev) => prev + 1)}
              >
                Try again
              </button>
              <button type="button" className="action-button" onClick={onSignOut} disabled={signingOut}>
                {signingOut ? 'Signing out…' : 'Sign out'}
              </button>
            </div>
            {signOutError && <p className="feedback" role="alert">{signOutError}</p>}
          </div>
        </main>
      </div>
    )
  }

  const isFirstCompanyFlow = companies.length === 0 && (route.kind === 'root' || route.kind === 'new-company')

  if (isFirstCompanyFlow || route.kind === 'new-company') {
    const preferredId = readLastCompanyId(profile.id)
    const fallbackCompany = (preferredId && companies.find((c) => c.id === preferredId)) || companies[0]
    return (
      <NewCompanyPage
        accessToken={accessToken}
        profile={profile}
        isFirstCompany={companies.length === 0}
        onCreated={handleCreated}
        onCancel={
          fallbackCompany
            ? () => navigateTo(companyPath(fallbackCompany.id, 'overview'))
            : undefined
        }
        onSignOut={onSignOut}
        signingOut={signingOut}
        signOutError={signOutError}
      />
    )
  }

  if (route.kind === 'company' && checkingCompanyId === route.companyId) {
    return (
      <WorkspaceShell
        companies={companies}
        activeCompany={undefined}
        section="overview"
        profile={profile}
        onSelectCompany={handleSelectCompany}
        onSelectSection={handleSelectSection}
        onNewCompany={() => navigateTo('/companies/new')}
        onSignOut={onSignOut}
        signingOut={signingOut}
        signOutError={signOutError}
      >
        <div className="workspace-page">
          <div className="empty-panel" role="status">
            <p className="eyebrow">Loading</p>
            <h1>Checking workspace access…</h1>
          </div>
        </div>
      </WorkspaceShell>
    )
  }

  // Missing or unauthorized company URL (or unknown path)
  if (route.kind !== 'company' || !activeCompany) {
    return (
      <WorkspaceShell
        companies={companies}
        activeCompany={undefined}
        section="overview"
        profile={profile}
        onSelectCompany={handleSelectCompany}
        onSelectSection={handleSelectSection}
        onNewCompany={() => navigateTo('/companies/new')}
        onSignOut={onSignOut}
        signingOut={signingOut}
        signOutError={signOutError}
      >
        <CompanyNotFound
          companies={companies}
          onSelectCompany={handleSelectCompany}
          onNewCompany={() => navigateTo('/companies/new')}
        />
      </WorkspaceShell>
    )
  }

  if (route.section === 'chat') {
    return (
      <Suspense fallback={<p role="status" className="chat-loading-fullscreen">Opening chat workspace…</p>}>
        <ChatWorkspace
          key={activeCompany.id}
          token={accessToken}
          companyId={activeCompany.id}
          companyName={activeCompany.name}
          threadId={route.threadId}
          messageId={route.chatMessageId}
          onExitChat={() => handleSelectSection('overview')}
        />
      </Suspense>
    )
  }

  return (
    <WorkspaceShell
      companies={companies}
      activeCompany={activeCompany}
      section={route.section}
      recentAgents={recentAgents}
      tasksBadgeCount={tasksBadgeCount}
      profile={profile}
      onSelectCompany={handleSelectCompany}
      onSelectSection={handleSelectSection}
      onNewCompany={() => navigateTo('/companies/new')}
      onSignOut={onSignOut}
      signingOut={signingOut}
      signOutError={signOutError}
    >
      <Suspense fallback={<p role="status">Opening workspace section…</p>}>
      {route.section === 'overview' && (
        <CompanyOverview
          company={activeCompany}
          onNavigateSection={handleSelectSection}
          onEditGoal={handleEditGoal}
        />
      )}
      {route.section === 'docs' && <DocsWorkspace key={activeCompany.id} token={accessToken}
        companyId={activeCompany.id} docId={route.docId} />}
      {route.section === 'agents' && <AgentWorkspace key={activeCompany.id} token={accessToken} company={activeCompany}
        agentId={route.agentId} tab={route.agentTab} onVisit={visit} onList={prune} onMissing={removeRecent} onRadarChanged={() => setRadarTick((t) => t + 1)} />}
      {route.section === 'tasks' && <TaskWorkspace key={activeCompany.id} token={accessToken} company={activeCompany} profile={profile} taskId={route.taskId} onRadarChanged={() => setRadarTick((t) => t + 1)} />}
      {route.section === 'settings' && <nav className="settings-sections" aria-label="Settings sections">
        {(['general', 'connections', 'runners', 'memory', 'github'] as const).map((sub) => <WorkspaceLink className="agent-nav__link"
          aria-current={route.settingsSub === sub ? 'page' : undefined} key={sub}
          href={settingsPath(activeCompany.id, sub)}>{sub === 'memory' ? 'Memory & Skills' : sub === 'github' ? 'GitHub App' : labelFor(sub)}</WorkspaceLink>)}
      </nav>}
      {route.section === 'settings' && route.settingsSub === 'connections' &&
        <ConnectionsSettings key={activeCompany.id} token={accessToken} companyId={activeCompany.id} />}
      {route.section === 'settings' && route.settingsSub === 'runners' &&
        <RunnersSettings key={activeCompany.id} token={accessToken} companyId={activeCompany.id} />}
      {route.section === 'settings' && route.settingsSub === 'memory' &&
        <CompanyMemory key={activeCompany.id} token={accessToken} companyId={activeCompany.id} />}
      {route.section === 'settings' && route.settingsSub === 'github' &&
        <GitHubSettings key={activeCompany.id} token={accessToken} companyId={activeCompany.id} />}
      {(route.section === 'settings' && (route.settingsSub === 'team' || route.settingsSub === 'compliance')
        || ['directory', 'org-chart', 'inbox'].includes(route.section)) &&
        <section className="work-page"><h1>{labelFor(route.settingsSub ?? route.section)}</h1><p>This section is planned for a later release.</p></section>}
      {route.section === 'approvals' && <ApprovalsWorkspace key={activeCompany.id} token={accessToken} companyId={activeCompany.id} onRadarChanged={() => setRadarTick((t) => t + 1)} />}
      {route.section === 'settings' && route.settingsSub === 'general' && (
        <CompanySettings key={`company-settings-${activeCompany.id}`}
          accessToken={accessToken}
          company={activeCompany}
          focusGoalOnMount={focusGoalPending}
          onFocusHandled={clearFocusGoal}
          onUpdated={handleUpdated}
        />
      )}
      {route.section === 'settings' && route.settingsSub === 'general' &&
        <EmergencyPause key={`emergency-pause-${activeCompany.id}`} token={accessToken} companyId={activeCompany.id} />}
      </Suspense>
    </WorkspaceShell>
  )
}

function readRecents(key: string): AgentRecent[] {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(key) ?? '[]')
    return Array.isArray(value) ? value.filter((item): item is AgentRecent =>
      item && ['id', 'name', 'paletteId', 'characterVersion'].every((field) => typeof item[field] === 'string')).slice(0, 5) : []
  } catch {
    return []
  }
}
