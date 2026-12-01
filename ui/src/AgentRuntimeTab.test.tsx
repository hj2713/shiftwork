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

it('groups connections by authentication and saves the selected runtime connection', async () => {
  const offline = { id: 'local', provider: 'ANTHROPIC', authKind: 'LOCAL_CLAUDE_SUBSCRIPTION', health: 'OFFLINE',
    runnerId: 'runner', runnerName: 'Field laptop', label: 'Claude subscription', capabilities: {} }
  const server = { id: 'api', provider: 'ANTHROPIC', authKind: 'SERVER_API_KEY', health: 'HEALTHY', label: 'Team key', capabilities: {} }
  const onSaved = vi.fn()
  const requests = vi.mocked(fetch).mockImplementation(async (input, init) => {
    if (String(input).endsWith('/effective-connection')) return Response.json({
      resolvedConnection: null, winningTier: 'MANUAL_FALLBACK', credentialOwnerLabel: null, billingModel: 'MANUAL_UNKNOWN', trace: [],
    })
    if (String(input).endsWith('/runtime/engines')) return Response.json([
      { engineId: 'claude-agent-acp', provider: 'ANTHROPIC', displayName: 'Claude Code',
        supportedAuthKinds: ['SERVER_API_KEY', 'LOCAL_CLAUDE_SUBSCRIPTION'], availableOnServer: false },
    ])
    if (String(input) === '/api/me/connections') return Response.json([offline])
    if (String(input).endsWith('/connections')) return Response.json([server])
    if (init?.method === 'PATCH') return Response.json(makeAgent({ provider: 'ANTHROPIC' }))
    throw new Error('Unknown URL')
  })
  const user = userEvent.setup()
  render(<AgentRuntimeTab token="fixture" companyId="company" agent={makeAgent()} onSaved={onSaved} />)
  await user.selectOptions(screen.getByLabelText('Runtime'), 'ANTHROPIC')
  await user.selectOptions(screen.getByLabelText('Authentication'), 'pinned')
  expect(await screen.findByRole('group', { name: 'API keys' })).toBeInTheDocument()
  expect(screen.getByRole('group', { name: 'Paired local subscriptions' })).toBeInTheDocument()
  await user.selectOptions(screen.getByLabelText('Connection', { exact: true }), 'local')
  await user.selectOptions(screen.getByLabelText('Runtime engine'), 'claude-agent-acp')
  expect(screen.getByText('Field laptop is offline')).toBeVisible()
  expect(screen.getByRole('link', { name: 'Manage local runners' })).toHaveAttribute('href', '/companies/company/settings/runners')
  await user.click(screen.getByRole('button', { name: 'Save execution settings' }))
  const saved = requests.mock.calls.find(([, init]) => init?.method === 'PATCH')
  expect(JSON.parse(String(saved?.[1]?.body))).toMatchObject({
    provider: 'ANTHROPIC', preferredAuthKind: 'LOCAL_CLAUDE_SUBSCRIPTION', connectionOverrideId: 'local', engineId: 'claude-agent-acp',
  })
  expect(onSaved).toHaveBeenCalled()
})
