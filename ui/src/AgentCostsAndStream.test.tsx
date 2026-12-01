import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { AgentCostsTab } from './AgentFinance'
import { RunDetailDialog } from './TaskWorkspace'

it('shows unpriced usage separately across subscription, local, and manual runs', async () => {
  const request = vi.mocked(fetch).mockResolvedValue(Response.json({
    totalUsdSpend: null, ledgerEventCount: 3, tokenBreakdown: { input: 123, cached: 10, output: 22 },
    runSplit: { apiRuns: 0, subscriptionRuns: 1, localByoRuns: 1, manualRuns: 1 },
    byModel: ['SUBSCRIPTION_ALLOWANCE', 'LOCAL_BYO', 'MANUAL_UNKNOWN'].map((billingModel) => ({
      billingModel, modelId: null, provider: null, runsCount: 1, totalTokens: 7, estimatedCostUsd: null,
    })),
  }))
  render(<AgentCostsTab token="fixture" agentId="a/id" />)
  expect(await screen.findByText('Subscription (allowance)')).toBeVisible()
  expect(screen.getByText('Local BYO')).toBeVisible()
  expect(screen.getAllByText('Unknown').length).toBeGreaterThan(0)
  expect(screen.queryByText('$0.00')).toBeNull()
  expect(request.mock.calls[0][0]).toBe('/api/agents/a%2Fid/costs?window=MTD')
})

it('appends live deltas, ignores duplicate sequences, and requests cooperative cancellation', async () => {
  const base = { id: 'run', shortId: 'short', status: 'RUNNING', outputText: null, durationMs: null,
    agentName: 'Scout', trigger: 'ON_DEMAND', createdAt: '2026-11-28T00:00:00Z' }
  const enc = new TextEncoder()
  const cancelled = vi.fn()
  const fetchMock = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = String(input)
    if (path.endsWith('/stream')) return new Response(new ReadableStream({
      start(controller) {
        for (const [sequence, text] of [[1, 'Hello'], [1, 'Hello'], [2, ' world']]) {
          controller.enqueue(enc.encode(`event: run.delta\ndata: ${JSON.stringify({ sequence, text })}\n\n`))
        }
      },
      cancel: cancelled,
    }), { headers: { 'Content-Type': 'text/event-stream' } })
    if (path.endsWith('/cancel')) return Response.json({ ...base, cancelRequested: true })
    return Response.json(base)
  })
  const user = userEvent.setup()
  const app = render(<RunDetailDialog token="fixture" companyId="company" runId="run" onClose={() => {}} />)
  expect(await screen.findByText('Hello world')).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Cancel run' }))
  expect(await screen.findByText(/Cancellation requested/)).toBeVisible()
  expect(fetchMock).toHaveBeenCalledWith('/api/companies/company/runs/run/cancel', expect.objectContaining({ method: 'POST' }))
  app.unmount()
  await waitFor(() => expect(cancelled).toHaveBeenCalledOnce())
})
