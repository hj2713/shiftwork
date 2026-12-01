import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { ApprovalsWorkspace, EmergencyPause } from './CompanyGovernance'

it('requests a company pause only after confirmation and reports the server response', async () => {
  const user = userEvent.setup()
  let state = { companyId: 'company', paused: false, reason: null, pausedAt: null, cancelledRuns: 0 }
  const request = vi.mocked(fetch).mockImplementation(async (_path, options) => {
    if (options?.method === 'POST') state = { ...state, ...JSON.parse(String(options.body)) }
    return Response.json(state)
  })
  const view = render(<EmergencyPause token="fixture" companyId="company" />)
  await user.click(await screen.findByRole('button', { name: 'Pause all agents' }))
  expect(request).toHaveBeenCalledOnce()
  const dialog = screen.getByRole('dialog', { name: 'Pause all agents' })
  await user.type(within(dialog).getByLabelText('Reason (optional)'), 'Investigating a run')
  await user.click(within(dialog).getByRole('button', { name: 'Confirm company pause' }))
  expect(await screen.findByText('Company is paused. Investigating a run')).toBeVisible()
  expect(request).toHaveBeenCalledWith('/api/companies/company/kill-switch', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ paused: true, reason: 'Investigating a run' }),
  }))
  view.unmount()
  render(<EmergencyPause token="fixture" companyId="company" />)
  await user.click(await screen.findByRole('button', { name: 'Resume company' }))
  await user.click(screen.getByRole('button', { name: 'Confirm resume' }))
  expect(await screen.findByText(/Company is running/)).toBeVisible()
})

it('shows a rejected write and retains the pending request', async () => {
  const user = userEvent.setup()
  const request = vi.mocked(fetch).mockImplementation(async (_path, options) => options?.method === 'POST'
    ? Response.json({ message: 'Already decided.' }, { status: 409 })
    : Response.json([{
      id: 'approval', agentId: 'agent', agentName: 'Scout', actionKind: 'PUBLISH_DOC',
      summary: 'Publish the field guide.', requestedAt: '2026-11-28T00:00:00Z', riskTier: 'MEDIUM',
    }]))
  render(<ApprovalsWorkspace token="fixture" companyId="company" />)
  await user.click(await screen.findByRole('button', { name: 'Approve' }))
  expect(request).toHaveBeenCalledWith('/api/companies/company/approvals?status=PENDING', expect.anything())
  await user.click(screen.getByRole('button', { name: 'Confirm approval' }))
  expect(await screen.findByRole('alert')).toHaveTextContent('Already decided.')
  expect(request).toHaveBeenCalledWith('/api/approvals/approval/decide', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ decision: 'APPROVED' }),
  }))
  expect(screen.queryByText('Request approved.')).toBeNull()
})
