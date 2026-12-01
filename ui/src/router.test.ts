import { describe, expect, it } from 'vitest'
import { agentPath, chatPath, companyPath, parseRoute, settingsPath, taskPath } from './router'
import type { AgentTab, SettingsSubSection, WorkspaceSection } from './types'

const companyId = 'first company/one'
const agentId = 'agent/one'
const tabCases: AgentTab[] = ['overview', 'chat', 'identity', 'runtime', 'permissions', 'activity', 'runs', 'secrets', 'costs', 'budgets', 'comms']
const settingsCases: SettingsSubSection[] = ['general', 'connections', 'runners', 'team', 'compliance']
const directoryCases: WorkspaceSection[] = ['overview', 'tasks', 'chat', 'agents', 'docs', 'approvals', 'inbox', 'directory', 'org-chart']

describe('workspace routes', () => {
  it.each(['/', '/auth/callback', '/auth/callback/'])('preserves the root flow on %s', (path) => {
    expect(parseRoute(path)).toEqual({ kind: 'root' })
  })
  it('preserves the new company flow', () => {
    expect(parseRoute('/companies/new')).toEqual({ kind: 'new-company' })
  })
  it.each(directoryCases)('round trips the %s section', (section) => {
    expect(parseRoute(companyPath(companyId, section))).toEqual({ kind: 'company', companyId, section })
  })
  it.each(tabCases)('round trips the %s agent tab', (agentTab) => {
    expect(parseRoute(agentPath(companyId, agentId, agentTab))).toEqual({
      kind: 'company', companyId, section: 'agents', agentId, agentTab,
    })
  })
  it.each(settingsCases)('round trips the %s settings screen', (settingsSub) => {
    expect(parseRoute(settingsPath(companyId, settingsSub))).toEqual({
      kind: 'company', companyId, section: 'settings', settingsSub,
    })
  })
  it('encodes detail IDs and keeps default links short', () => {
    expect(agentPath('c', 'a')).toBe('/companies/c/agents/a')
    expect(settingsPath('c')).toBe('/companies/c/settings')
    expect(taskPath('c', 'draft/one')).toBe('/companies/c/tasks/draft%2Fone')
    expect(parseRoute(taskPath('c', 'draft/one'))).toEqual({ kind: 'company', companyId: 'c', section: 'tasks', taskId: 'draft/one' })
    expect(chatPath('c', 'channel/one')).toBe('/companies/c/chat/channel%2Fone')
    expect(parseRoute(chatPath('c', 'channel/one'))).toEqual({ kind: 'company', companyId: 'c', section: 'chat', threadId: 'channel/one' })
    expect(parseRoute('/companies/c/docs/doc%2Fone')).toEqual({ kind: 'company', companyId: 'c', section: 'docs', docId: 'doc/one' })
  })
  it('round trips the source message fragment without making the thread depend on it', () => {
    const url = new URL(chatPath(companyId, 'channel/one', 'message #1'), 'http://localhost')
    const thread = { kind: 'company', companyId, section: 'chat', threadId: 'channel/one' }
    expect(url.hash).toBe('#message-message%20%231')
    expect(parseRoute(url.pathname, url.hash)).toEqual({ ...thread, chatMessageId: 'message #1' })
    expect(parseRoute(url.pathname, '#message-%invalid')).toEqual(thread)
  })
  it.each([
    '/companies/%E0%A4%A', '/companies/c/agents/%invalid', '/companies/c/agents/a/invalid',
    '/companies/c/agents/a/runtime/extra', '/companies/c/settings/connections/extra',
    '/companies/c/tasks/t/extra', '/companies/c/chat/thread/extra', '/companies/c/directory/extra', '/companies/c//tasks',
  ])('rejects malformed or unknown routes at %s', (path) => {
    expect(parseRoute(path)).toEqual({ kind: 'unknown' })
  })
})
