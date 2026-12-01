import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { AgentRuntimeTab } from './AgentRuntimeTab'
import { makeAgent } from './test/fixtures'

it('renders credential ownership, empty resolution, and smoke-run remediation', async () => {
  vi.mocked(fetch).mockImplementation(async (input) => {
    if (String(input).endsWith('/effective-connection')) return Response.json({
      resolvedConnection: null, winningTier: 'RESPONSIBLE_USER_DEFAULT', credentialOwnerLabel: 'Taylor',
      billingModel: 'LOCAL_BYO', blockedReason: null, trace: [],
    })
    if (String(input).endsWith('/test')) return Response.json({
      status: 'FAILED', failureKind: 'RUNNER_OFFLINE', durationMs: 85,
    })
    throw new Error('Unknown URL')
  })
  const user = userEvent.setup()
  render(<AgentRuntimeTab token="fixture" companyId="company" agent={makeAgent()} onSaved={() => {}} />)
  expect(await screen.findByText('Responsible user default', { exact: true })).toBeVisible()
  expect(screen.getByText('Taylor')).toBeVisible()
  expect(screen.getByText(/No active connection\. Tasks will queue/)).toHaveTextContent('Tasks will queue')
  await user.click(screen.getByRole('button', { name: 'Run test' }))
  expect(await screen.findByText(/Test failed/)).toHaveTextContent('85 ms')
  expect(screen.getByRole('link', { name: 'open local runners' })).toHaveAttribute('href', '/companies/company/settings/runners')
})
