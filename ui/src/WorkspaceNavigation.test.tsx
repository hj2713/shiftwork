import { act, render, screen, waitFor } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { AgentWorkspace } from './AgentWorkspace'
import { makeAgent, makeCompany } from './test/fixtures'

const callbacks = { onVisit: () => {}, onList: () => {}, onMissing: () => {} }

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
