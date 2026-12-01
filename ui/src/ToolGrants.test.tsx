import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { AgentWorkspace } from './AgentWorkspace'
import { ConnectionsSettings } from './ConnectionSettings'
import { fixtureDate, makeAgent, makeCompany } from './test/fixtures'
import type { AgentToolGrant, ToolConnectionSummary } from './types'

const base = '/api/companies/company'
const connection: ToolConnectionSummary = {
  id: 'gmail-account', companyId: 'company', toolKind: 'GMAIL_READONLY', accountLabel: 'owner@example.test',
  status: 'CONNECTED', createdAt: fixtureDate,
}

it('shows the Gmail callback, starts authenticated OAuth, and disconnects the selected account', async () => {
  const user = userEvent.setup()
  window.history.replaceState({ page: 'settings' }, '', '/companies/company/settings/connections?gmail=connected&view=all#tools')
  let connected = true
  const request = vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (path === `${base}/tools/gmail/available`) return Response.json({ configured: true })
    if (path === `${base}/tools/connections`) return Response.json(connected ? [connection] : [])
    if (path === `${base}/tools/gmail/start`) return Response.json({ detail: 'Gmail sign-in is temporarily unavailable.' }, { status: 503 })
    if (path === `${base}/tools/connections/gmail-account` && init?.method === 'DELETE') {
      connected = false
      return new Response(null, { status: 204 })
    }
    return Response.json([])
  })

  render(<ConnectionsSettings token="fixture" companyId="company" />)
  expect(screen.getByText('Gmail connected.')).toBeVisible()
  expect(await screen.findByText(connection.accountLabel)).toBeVisible()
  expect(window.location.search).toBe('?view=all')
  expect(window.location.hash).toBe('#tools')
  expect(window.history.state).toEqual({ page: 'settings' })
  await user.click(await screen.findByRole('button', { name: 'Connect Gmail (Read-only)' }))
  expect(await screen.findByText('Gmail sign-in is temporarily unavailable.')).toBeVisible()
  expect(request).toHaveBeenCalledWith(`${base}/tools/gmail/start`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ returnOrigin: window.location.origin }),
    headers: expect.objectContaining({ Authorization: 'Bearer fixture' }),
  }))
  await user.click(screen.getByRole('button', { name: 'Disconnect owner@example.test' }))
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Disconnect Gmail' }))
  expect(await screen.findByText('No Gmail accounts connected.')).toBeVisible()
  expect(request).toHaveBeenCalledWith(`${base}/tools/connections/gmail-account`, expect.objectContaining({ method: 'DELETE' }))
})

it('grants and revokes access for the specific agent and disables grants for an account needing sign-in', async () => {
  const user = userEvent.setup()
  const reconnect: ToolConnectionSummary = { ...connection, id: 'expired', accountLabel: 'expired@example.test', status: 'NEEDS_REAUTH' }
  let grant: AgentToolGrant | undefined
  const request = vi.mocked(fetch).mockImplementation(async (path, init) => {
    if (path === `${base}/agents/agent`) return Response.json(makeAgent())
    if (path === `${base}/tools/connections`) return Response.json([connection, reconnect])
    if (path === `${base}/agents/agent/tool-grants`) {
      if (init?.method === 'PUT') {
        grant = { id: 'grant', agentId: 'agent', toolConnectionId: connection.id, toolKind: 'GMAIL_READONLY',
          accountLabel: connection.accountLabel, capabilityMask: JSON.parse(String(init.body)).capabilityMask, updatedAt: fixtureDate }
        return Response.json(grant)
      }
      return Response.json(grant ? [grant] : [])
    }
    if (path === `${base}/agents/agent/tool-grants/grant` && init?.method === 'DELETE') {
      grant = undefined
      return new Response(null, { status: 204 })
    }
    throw new Error(`Unexpected path: ${path}`)
  })

  render(<AgentWorkspace token="fixture" company={makeCompany()} agentId="agent" tab="permissions"
    onVisit={() => {}} onList={() => {}} onMissing={() => {}} />)
  expect(await screen.findByText(/Only this agent can use the tools granted here/)).toBeVisible()
  const select = await screen.findByRole('combobox', { name: `Gmail access level for ${connection.accountLabel}` })
  expect(select).toHaveValue('1')
  const expiredSelect = screen.getByRole('combobox', { name: `Gmail access level for ${reconnect.accountLabel}` })
  expect(expiredSelect).toBeDisabled()
  await user.selectOptions(select, '3')
  await user.click(within(select.closest('li')!).getByRole('button', { name: 'Grant access' }))
  expect(await screen.findByText('Access granted')).toBeVisible()
  expect(request).toHaveBeenCalledWith(`${base}/agents/agent/tool-grants`, expect.objectContaining({
    method: 'PUT', body: JSON.stringify({ toolConnectionId: connection.id, capabilityMask: 3 }),
  }))
  const savedLevel = screen.getByRole('combobox', { name: `Gmail access level for ${connection.accountLabel}` })
  await user.selectOptions(savedLevel, '1')
  await user.click(screen.getByRole('button', { name: 'Save access' }))
  await waitFor(() => expect(request).toHaveBeenCalledWith(`${base}/agents/agent/tool-grants`, expect.objectContaining({
    method: 'PUT', body: JSON.stringify({ toolConnectionId: connection.id, capabilityMask: 1 }),
  })))
  await user.click(await screen.findByRole('button', { name: 'Revoke access' }))
  await waitFor(() => expect(screen.queryByText('Access granted')).toBeNull())
  expect(request).toHaveBeenCalledWith(`${base}/agents/agent/tool-grants/grant`, expect.objectContaining({ method: 'DELETE' }))
})
