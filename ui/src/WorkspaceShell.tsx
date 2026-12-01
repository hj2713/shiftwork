import { useEffect, useRef, useState, type ReactNode } from 'react'
import { companyMonogram } from './companyHelpers'
import { AgentAvatar } from './AgentAvatar'
import type { AgentRecent } from './AgentWorkspace'
import { WorkspaceLink } from './WorkspaceControls'
import { agentPath, companyPath } from './router'
import type { Company, Profile, WorkspaceSection } from './types'

const navItems: Array<{ id: WorkspaceSection; label: string }> = [
  { id: 'overview', label: 'Overview' },
  { id: 'tasks', label: 'Tasks' },
  { id: 'chat', label: 'Chat' },
  { id: 'agents', label: 'Agents' },
  { id: 'docs', label: 'Docs' },
  { id: 'approvals', label: 'Approvals' },
  { id: 'settings', label: 'Settings' },
]

function NavIcon({ id }: { id: WorkspaceSection }) {
  switch (id) {
    case 'overview':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
          <rect x="3" y="3" width="6" height="6" rx="1.5" stroke="currentColor" strokeWidth="1.6" />
          <rect x="11" y="3" width="6" height="6" rx="1.5" stroke="currentColor" strokeWidth="1.6" />
          <rect x="3" y="11" width="6" height="6" rx="1.5" stroke="currentColor" strokeWidth="1.6" />
          <rect x="11" y="11" width="6" height="6" rx="1.5" stroke="currentColor" strokeWidth="1.6" />
        </svg>
      )
    case 'tasks':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
          <path d="M4.5 6.2 6.3 8l3.2-3.5" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
          <path d="M11.5 6.5h5M4.5 13.5h12M4.5 10h12" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
        </svg>
      )
    case 'chat':
      return <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
        <path d="M16.5 10a6.5 6.5 0 0 1-6.5 6.5H4l.9-2.7A6.5 6.5 0 1 1 16.5 10Z" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" />
        <path d="M7.6 10h4.8" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
      </svg>
    case 'agents':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
          <circle cx="10" cy="6.5" r="2.75" stroke="currentColor" strokeWidth="1.6" />
          <path d="M4.5 15.8c.7-2.6 2.8-4 5.5-4s4.8 1.4 5.5 4" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
        </svg>
      )
    case 'docs':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
          <path d="M6 3.5h5.5L15 7v9.5a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-12a1 1 0 0 1 1-1Z" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" />
          <path d="M11.5 3.5V7H15M7.5 10.5h5M7.5 13.5h3.5" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
        </svg>
      )
    case 'approvals':
      return <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
        <path d="m10 2.5 6 2v4.4c0 3.7-2.5 6.6-6 8.6-3.5-2-6-4.9-6-8.6V4.5l6-2Z" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" />
        <path d="m7.2 9.5 1.8 1.8 3.8-3.7" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
    case 'settings':
      return (
        <svg viewBox="0 0 20 20" width="18" height="18" fill="none" aria-hidden="true">
          <circle cx="10" cy="10" r="2.5" stroke="currentColor" strokeWidth="1.6" />
          <path d="M10 3.2v1.6M10 15.2v1.6M3.2 10h1.6M15.2 10h1.6M5.2 5.2l1.1 1.1M13.7 13.7l1.1 1.1M14.8 5.2l-1.1 1.1M6.3 13.7l-1.1 1.1" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
        </svg>
      )
  }
}

export function WorkspaceShell({
  companies,
  activeCompany,
  recentAgents = [],
  tasksBadgeCount = 0,
  section,
  profile,
  onSelectCompany,
  onSelectSection,
  onNewCompany,
  onSignOut,
  signingOut,
  signOutError,
  children,
}: {
  companies: Company[]
  recentAgents?: AgentRecent[]
  tasksBadgeCount?: number
  activeCompany: Company | undefined
  section: WorkspaceSection
  profile: Profile
  onSelectCompany: (companyId: string) => void
  onSelectSection: (section: WorkspaceSection) => void
  onNewCompany: () => void
  onSignOut: () => void
  signingOut: boolean
  signOutError: string
  children: ReactNode
}) {
  const [switcherOpen, setSwitcherOpen] = useState(false)
  const [mobileNavOpen, setMobileNavOpen] = useState(false)

  const switcherContainerRef = useRef<HTMLDivElement>(null)
  const switcherButtonRef = useRef<HTMLButtonElement>(null)
  const menuRef = useRef<HTMLDivElement>(null)
  const mobileMenuToggleRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!switcherOpen) return

    function handlePointerDown(event: PointerEvent) {
      if (!switcherContainerRef.current?.contains(event.target as Node)) {
        setSwitcherOpen(false)
      }
    }

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        event.preventDefault()
        setSwitcherOpen(false)
        switcherButtonRef.current?.focus()
      }
    }

    document.addEventListener('pointerdown', handlePointerDown)
    document.addEventListener('keydown', handleKeyDown)
    return () => {
      document.removeEventListener('pointerdown', handlePointerDown)
      document.removeEventListener('keydown', handleKeyDown)
    }
  }, [switcherOpen])

  useEffect(() => {
    if (!mobileNavOpen) return

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setMobileNavOpen(false)
        mobileMenuToggleRef.current?.focus()
      }
    }

    document.addEventListener('keydown', handleKeyDown)
    return () => document.removeEventListener('keydown', handleKeyDown)
  }, [mobileNavOpen])

  useEffect(() => {
    if (!switcherOpen) return
    const firstItem = menuRef.current?.querySelector<HTMLButtonElement>('[role="menuitemradio"], [role="menuitem"]')
    firstItem?.focus()
  }, [switcherOpen])

  function handleMenuKeyDown(event: React.KeyboardEvent<HTMLDivElement>) {
    const items = Array.from(
      event.currentTarget.querySelectorAll<HTMLButtonElement>('[role="menuitemradio"], [role="menuitem"]'),
    )
    if (items.length === 0) return

    const currentIndex = items.indexOf(document.activeElement as HTMLButtonElement)
    if (event.key === 'ArrowDown') {
      event.preventDefault()
      items[(currentIndex + 1) % items.length].focus()
    } else if (event.key === 'ArrowUp') {
      event.preventDefault()
      items[(currentIndex - 1 + items.length) % items.length].focus()
    } else if (event.key === 'Home') {
      event.preventDefault()
      items[0].focus()
    } else if (event.key === 'End') {
      event.preventDefault()
      items[items.length - 1].focus()
    }
  }

  function chooseCompany(companyId: string) {
    setSwitcherOpen(false)
    setMobileNavOpen(false)
    onSelectCompany(companyId)
  }

  function chooseNewCompany() {
    setSwitcherOpen(false)
    setMobileNavOpen(false)
    onNewCompany()
  }

  const activeMonogram = activeCompany ? companyMonogram(activeCompany.name) : 'SW'
  const activeLabel = activeCompany ? activeCompany.name : 'Select a company'

  return (
    <div className="workspace-shell">
      <a className="skip-link" href="#main-content">Skip to content</a>

      <header className="mobile-header">
        <button
          ref={mobileMenuToggleRef}
          type="button"
          className="mobile-menu-button"
          aria-label={mobileNavOpen ? 'Close workspace menu' : 'Open workspace menu'}
          aria-expanded={mobileNavOpen}
          aria-controls="workspace-sidebar"
          onClick={() => setMobileNavOpen((prev) => !prev)}
        >
          <svg viewBox="0 0 20 20" width="20" height="20" fill="none" aria-hidden="true">
            {mobileNavOpen ? (
              <path d="M5 5l10 10M15 5 5 15" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" />
            ) : (
              <path d="M3.5 5.5h13M3.5 10h13M3.5 14.5h13" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" />
            )}
          </svg>
        </button>

        <div className="mobile-header__workspace">
          <span className="company-badge company-badge--sm" aria-hidden="true">{activeMonogram}</span>
          <span className="mobile-header__name">{activeLabel}</span>
        </div>
      </header>

      {mobileNavOpen && (
        <div
          className="sidebar-backdrop"
          aria-hidden="true"
          onClick={() => setMobileNavOpen(false)}
        />
      )}

      <aside
        id="workspace-sidebar"
        className={`workspace-sidebar${mobileNavOpen ? ' is-open' : ''}`}
        aria-label="Workspace sidebar"
      >
        <div className="workspace-sidebar__top">
          <div className="workspace-switcher" ref={switcherContainerRef}>
            <button
              ref={switcherButtonRef}
              type="button"
              className="switcher-trigger"
              aria-haspopup="menu"
              aria-expanded={switcherOpen}
              aria-controls="workspace-switcher-menu"
              onClick={() => setSwitcherOpen((prev) => !prev)}
            >
              <span className="company-badge" aria-hidden="true">{activeMonogram}</span>
              <span className="switcher-trigger__text">
                <span className="switcher-trigger__eyebrow">Company</span>
                <span className="switcher-trigger__name">{activeLabel}</span>
              </span>
              <svg className="switcher-trigger__chevron" viewBox="0 0 16 16" width="16" height="16" fill="none" aria-hidden="true">
                <path d="m4.5 6.25 3.5 3.5 3.5-3.5" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
              </svg>
            </button>

            {switcherOpen && (
              <div
                ref={menuRef}
                id="workspace-switcher-menu"
                className="switcher-menu"
                role="menu"
                aria-label="Switch workspace"
                onKeyDown={handleMenuKeyDown}
              >
                <p className="switcher-menu__heading">Your companies</p>
                <div className="switcher-menu__list">
                  {companies.map((company) => {
                    const isSelected = company.id === activeCompany?.id
                    return (
                      <button
                        key={company.id}
                        type="button"
                        role="menuitemradio"
                        aria-checked={isSelected}
                        className={`switcher-menu__item${isSelected ? ' is-active' : ''}`}
                        onClick={() => chooseCompany(company.id)}
                      >
                        <span className="company-badge company-badge--sm" aria-hidden="true">
                          {companyMonogram(company.name)}
                        </span>
                        <span className="switcher-menu__item-name">{company.name}</span>
                        {isSelected && (
                          <svg className="switcher-menu__check" viewBox="0 0 16 16" width="16" height="16" fill="none" aria-hidden="true">
                            <path d="m3.5 8.5 3 3 6-6.5" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round" />
                          </svg>
                        )}
                      </button>
                    )
                  })}
                </div>
                <hr className="switcher-menu__divider" />
                <button
                  type="button"
                  role="menuitem"
                  className="switcher-menu__create"
                  onClick={chooseNewCompany}
                >
                  <span className="switcher-menu__plus" aria-hidden="true">+</span>
                  <span>New company</span>
                </button>
              </div>
            )}
          </div>

          {activeCompany && (
            <nav className="sidebar-nav" aria-label="Company navigation">
              {navItems.map((item) => {
                const isActive = section === item.id
                return (
                  <a
                    key={item.id}
                    href={companyPath(activeCompany.id, item.id)}
                    aria-current={isActive ? 'page' : undefined}
                    className={`sidebar-nav__link${isActive ? ' is-active' : ''}`}
                    onClick={(event) => {
                      event.preventDefault()
                      setMobileNavOpen(false)
                      onSelectSection(item.id)
                    }}
                  >
                    <NavIcon id={item.id} />
                    <span>{item.label}</span>
                    {item.id === 'tasks' && tasksBadgeCount > 0 && (
                      <span className="sidebar-nav__badge" aria-label={`${tasksBadgeCount} tasks need your input`}>
                        {tasksBadgeCount}
                      </span>
                    )}
                  </a>
                )
              })}
            </nav>
          )}
          {activeCompany && recentAgents.length > 0 && <nav className="sidebar-nav" aria-label="Recent agents">
            <p className="recent-heading">Recents</p>
            {recentAgents.map((agent) => <WorkspaceLink key={agent.id} className="sidebar-nav__link"
              href={agentPath(activeCompany.id, agent.id)} onClick={() => setMobileNavOpen(false)}>
              <AgentAvatar agent={agent} size={24} /><span>{agent.name}</span>
            </WorkspaceLink>)}
          </nav>}
        </div>

        <div className="workspace-sidebar__footer">
          <div className="sidebar-brand-mark" aria-hidden="true">Shiftwork</div>
          <div className="sidebar-user">
            <p className="sidebar-user__name">{profile.displayName || 'Shiftwork owner'}</p>
            <p className="sidebar-user__email">{profile.email}</p>
          </div>
          <button
            type="button"
            className="action-button sidebar-signout"
            onClick={onSignOut}
            disabled={signingOut}
          >
            {signingOut ? 'Signing out…' : 'Sign out'}
          </button>
          {signOutError && (
            <p className="feedback" role="alert">
              {signOutError}
            </p>
          )}
        </div>
      </aside>

      <main id="main-content" className="workspace-main" tabIndex={-1}>
        <div className="workspace-content">{children}</div>
      </main>
    </div>
  )
}
