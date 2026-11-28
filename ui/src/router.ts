import { useEffect, useState } from 'react'
import type { AppRoute, WorkspaceSection } from './types'

const sectionSet = new Set<WorkspaceSection>(['overview', 'tasks', 'agents', 'docs', 'settings'])

export function parseRoute(pathname: string): AppRoute {
  const normalized = pathname.replace(/\/+$/, '') || '/'
  if (normalized === '/' || normalized === '/auth/callback') {
    return { kind: 'root' }
  }
  if (normalized === '/companies/new') {
    return { kind: 'new-company' }
  }

  const segments = normalized.split('/').filter(Boolean)
  if (segments[0] === 'companies' && segments.length >= 2 && segments.length <= 3) {
    const companyId = decodeURIComponent(segments[1])
    if (!companyId) return { kind: 'unknown' }
    if (segments.length === 2) {
      return { kind: 'company', companyId, section: 'overview' }
    }
    const section = segments[2] as WorkspaceSection
    if (sectionSet.has(section) && section !== 'overview') {
      return { kind: 'company', companyId, section }
    }
  }

  return { kind: 'unknown' }
}

export function companyPath(companyId: string, section: WorkspaceSection = 'overview'): string {
  const base = `/companies/${encodeURIComponent(companyId)}`
  return section === 'overview' ? base : `${base}/${section}`
}

export function navigateTo(path: string, options?: { replace?: boolean }) {
  const current = `${window.location.pathname}${window.location.search}${window.location.hash}`
  if (current === path) return
  if (options?.replace) {
    window.history.replaceState(null, '', path)
  } else {
    window.history.pushState(null, '', path)
  }
  window.dispatchEvent(new PopStateEvent('popstate'))
}

export function useAppRoute(): AppRoute {
  const [route, setRoute] = useState<AppRoute>(() => parseRoute(window.location.pathname))

  useEffect(() => {
    function handlePopState() {
      setRoute(parseRoute(window.location.pathname))
    }
    window.addEventListener('popstate', handlePopState)
    return () => window.removeEventListener('popstate', handlePopState)
  }, [])

  return route
}
