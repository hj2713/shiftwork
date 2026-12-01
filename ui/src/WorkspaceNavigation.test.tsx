import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { AgentWorkspace } from './AgentWorkspace'
import { CompanyGitWorkspace } from './CompanyGitWorkspace'
import { makeAgent, makeCompany } from './test/fixtures'

const callbacks = { onVisit: () => {}, onList: () => {}, onMissing: () => {} }

it('retries Git workspace provisioning and renders only safe workspace metadata', async () => {
  const path = '/api/companies/company/workspace'
  const hostPath = '/var/lib/shiftwork/repos/company'
  const requests = vi.mocked(fetch).mockResolvedValueOnce(Response.json({ readiness: 'ERROR', lastError: hostPath }))
    .mockResolvedValueOnce(Response.json({ readiness: 'READY', mode: 'SHIFTWORK_MANAGED', defaultBranch: 'main',
      commitCount: 1, activeRunCount: 2, maxConcurrentRuns: 2, waitingSlotCount: 1 }))
  render(<CompanyGitWorkspace token="fixture" companyId="company" />)
  expect(screen.getByRole('status')).toHaveTextContent(/preparing/i)
  expect(await screen.findByRole('alert')).toHaveTextContent(/unavailable/i)
  expect(screen.queryByText(hostPath, { exact: false })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: 'Retry workspace setup' }))
  expect(await screen.findByText('main')).toBeVisible()
  expect(screen.getByText('2 of 2 in use')).toBeVisible()
  expect(requests.mock.calls.map(([input]) => input)).toEqual([path, path])
})

it('aborts a previous company load and discards a late agent response', async () => {
  const company = makeCompany()
  const second = makeCompany({ id: 'second', name: 'Second company' })
  let resolveFirst!: (response: Response) => void
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    if (input === '/api/companies/company/agents/agent') return new Promise((resolve) => { resolveFirst = resolve })
    if (input === '/api/companies/second/agents/agent') {
      return Response.json(makeAgent({ companyId: 'second', name: 'Second Scout' }))
    }
    throw new Error('Unknown URL')
  })
  const view = render(<AgentWorkspace token="fixture" company={company} agentId="agent" tab="permissions" {...callbacks} />)
  await waitFor(() => expect(request).toHaveBeenCalledTimes(1))
  view.rerender(<AgentWorkspace token="fixture" company={second} agentId="agent" tab="permissions" {...callbacks} />)
  expect(await screen.findByRole('heading', { name: 'Second Scout' })).toBeVisible()
  expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true)
  await act(async () => resolveFirst(Response.json(makeAgent({ name: 'Stale Scout' }))))
  expect(screen.queryByText('Stale Scout')).toBeNull()
})

it('offers a way back when an agent URL is unavailable', async () => {
  vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 404 }))
  render(<AgentWorkspace token="fixture" company={makeCompany()} agentId="missing" {...callbacks} />)
  expect(await screen.findByRole('heading', { name: 'Agent unavailable' })).toBeVisible()
  expect(screen.getByRole('link', { name: 'Back to Agents' })).toHaveAttribute('href', '/companies/company/agents')
  expect(screen.getByRole('button', { name: 'Create an agent' })).toBeEnabled()
})

it('saves workspace concurrency and confirms cleanup', async () => {
  const requests = vi.mocked(fetch).mockImplementation(async (url, init) => {
    if (String(url).endsWith('/prune')) return Response.json({ prunedCount: 1 })
    return Response.json({ readiness: 'READY', mode: 'SHIFTWORK_MANAGED', defaultBranch: 'main',
      commitCount: 1, activeRunCount: 1, maxConcurrentRuns: init?.method === 'PATCH' ? 4 : 2, waitingSlotCount: 0 })
  })
  render(<CompanyGitWorkspace token="fixture" companyId="company" />)
  fireEvent.change(await screen.findByLabelText('Maximum concurrent runs'), { target: { value: '4' } })
  fireEvent.click(screen.getByRole('button', { name: 'Save run limit' }))
  expect(await screen.findByText('1 of 4 in use')).toBeVisible()
  expect(requests).toHaveBeenCalledWith('/api/companies/company/workspace',
    expect.objectContaining({ method: 'PATCH', body: JSON.stringify({ maxConcurrentRuns: 4 }) }))
  fireEvent.click(screen.getByRole('button', { name: 'Clean up stale worktrees' }))
  expect(requests).not.toHaveBeenCalledWith('/api/companies/company/workspace/prune', expect.anything())
  fireEvent.click(screen.getByRole('button', { name: 'Confirm cleanup' }))
  expect(await screen.findByText('Removed 1 stale worktree.')).toBeVisible()
})
