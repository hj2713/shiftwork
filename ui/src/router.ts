import { useEffect, useState } from 'react'
import type { AgentTab, AppRoute, SettingsSubSection, WorkspaceSection } from './types'

const sections = new Set(['tasks', 'chat', 'agents', 'docs', 'settings', 'approvals', 'inbox', 'directory', 'org-chart'])
const agentTabs = new Set(['overview', 'chat', 'identity', 'runtime', 'permissions', 'activity', 'runs', 'secrets', 'memory', 'costs', 'budgets', 'comms'])
const settingsSections = new Set(['general', 'connections', 'runners', 'memory', 'github', 'team', 'compliance'])
const unknown: AppRoute = { kind: 'unknown' }

const chatMessageFragment = '#message-'

function parseChatMessageId(hash: string) {
  if (!hash.startsWith(chatMessageFragment)) return undefined
  try { return decodeURIComponent(hash.slice(chatMessageFragment.length)) || undefined }
  catch { return undefined }
}

export function parseRoute(pathname: string, hash = ''): AppRoute {
  const normalized = pathname.replace(/\/+$/, '') || '/'
  if (normalized === '/' || normalized === '/auth/callback') {
    return { kind: 'root' }
  }
  if (normalized === '/companies/new') {
    return { kind: 'new-company' }
  }

  const [, prefix, encodedCompany, section, entity, tab, ...extra] = normalized.split('/')
  if (prefix !== 'companies' || !encodedCompany || extra.length) return unknown
  try {
    const base = { kind: 'company' as const, companyId: decodeURIComponent(encodedCompany) }
    if (section === undefined) return { ...base, section: 'overview' }
    if (!sections.has(section)) return unknown
    if (section === 'settings') {
      const settingsSub = entity ?? 'general'
      return tab === undefined && settingsSections.has(settingsSub)
        ? { ...base, section, settingsSub: settingsSub as SettingsSubSection }
        : unknown
    }
    if (entity === undefined) return { ...base, section: section as WorkspaceSection }
    if (!entity) return unknown
    if (section === 'agents' && agentTabs.has(tab ?? 'overview')) {
      return { ...base, section, agentId: decodeURIComponent(entity), agentTab: (tab ?? 'overview') as AgentTab }
    }
    if (tab === undefined) {
      if (section === 'tasks') return { ...base, section, taskId: decodeURIComponent(entity) }
      if (section === 'chat') {
        const chatMessageId = parseChatMessageId(hash)
        return { ...base, section, threadId: decodeURIComponent(entity), ...(chatMessageId ? { chatMessageId } : {}) }
      }
      if (section === 'docs') return { ...base, section, docId: decodeURIComponent(entity) }
    }
  } catch {
    return unknown
  }

  return unknown
}

export function companyPath(companyId: string, section: WorkspaceSection = 'overview'): string {
  const base = `/companies/${encodeURIComponent(companyId)}`
  return section === 'overview' ? base : `${base}/${section}`
}

export function agentPath(companyId: string, agentId: string, tab: AgentTab = 'overview'): string {
  return `${companyPath(companyId, 'agents')}/${encodeURIComponent(agentId)}${tab === 'overview' ? '' : `/${tab}`}`
}

export function settingsPath(companyId: string, sub: SettingsSubSection = 'general'): string {
  const base = companyPath(companyId, 'settings')
  return sub === 'general' ? base : `${base}/${sub}`
}

export function taskPath(companyId: string, taskId?: string): string {
  const base = companyPath(companyId, 'tasks')
  return taskId === undefined ? base : `${base}/${encodeURIComponent(taskId)}`
}

export function chatPath(companyId: string, threadId?: string, messageId?: string): string {
  const base = companyPath(companyId, 'chat')
  if (threadId === undefined) return base
  const fragment = messageId ? chatMessageFragment + encodeURIComponent(messageId) : ''
  return `${base}/${encodeURIComponent(threadId)}${fragment}`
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
  const [route, setRoute] = useState<AppRoute>(() => parseRoute(window.location.pathname, window.location.hash))

  useEffect(() => {
    function handlePopState() {
      setRoute(parseRoute(window.location.pathname, window.location.hash))
    }
    window.addEventListener('popstate', handlePopState)
    window.addEventListener('hashchange', handlePopState)
    return () => {
      window.removeEventListener('popstate', handlePopState)
      window.removeEventListener('hashchange', handlePopState)
    }
  }, [])

  return route
}
