import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { AgentCostsTab } from './AgentFinance'
import { RunLiveActivity } from './RunLiveActivity'
import { RunApprovals } from './RunApprovals'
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
  let guidanceAttempts = 0
  const fetchMock = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = String(input)
    if (path.endsWith('/stream')) return new Response(new ReadableStream({
      start(controller) {
        for (const [sequence, text] of [[1, 'Hello\n'], [1, 'Hello\n'], [2, 'world\n']]) {
          controller.enqueue(enc.encode(`event: run.delta\ndata: ${JSON.stringify({ sequence, text })}\n\n`))
        }
      },
      cancel: cancelled,
    }), { headers: { 'Content-Type': 'text/event-stream' } })
    if (path.endsWith('/stop')) return Response.json({ ...base, cancelRequested: true })
    if (path.endsWith('/steer')) {
      return ++guidanceAttempts === 1 ? new Response(null, { status: 409 })
        : Response.json({ runId: 'run', status: 'PENDING' })
    }
    if (path.endsWith('/milestones')) return Response.json({
      runId: 'run', items: [
        { id: 'first', description: 'Build the page', steps: ['Run checks'], passes: true, verifiedCommitSha: '123456789abcdef' },
        { id: 'second', description: 'Verify mobile layout', steps: [], passes: false },
      ],
    })
    return Response.json(base)
  })
  const user = userEvent.setup()
  const app = render(<RunDetailDialog token="fixture" companyId="company" runId="run" onClose={() => {}} />)
  expect(await screen.findByText('Hello world')).toBeVisible()
  expect(await screen.findByText('1 of 2 verified')).toBeVisible()
  const guidance = screen.getByRole('textbox', { name: 'Guide this run' })
  await user.type(guidance, 'Check the mobile layout.')
  await user.click(screen.getByRole('button', { name: 'Send guidance' }))
  expect(await screen.findByRole('alert')).toHaveTextContent('Could not send guidance')
  expect(guidance).toHaveValue('Check the mobile layout.')
  await user.click(screen.getByRole('button', { name: 'Send guidance' }))
  expect(await screen.findByText('Guidance queued for this run.')).toBeVisible()
  expect(guidance).toHaveValue('')
  expect(fetchMock).toHaveBeenCalledWith('/api/companies/company/runs/run/steer', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ guidance: 'Check the mobile layout.' }),
  }))
  await user.click(screen.getByRole('button', { name: 'Stop run' }))
  expect(screen.getByText(/request that committed work be kept/)).toBeVisible()
  expect(fetchMock.mock.calls.some(([path]) => String(path).endsWith('/stop'))).toBe(false)
  await user.click(screen.getByRole('button', { name: 'Confirm stop' }))
  expect(await screen.findByText(/Cancellation requested/)).toBeVisible()
  expect(fetchMock).toHaveBeenCalledWith('/api/companies/company/runs/run/stop', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ preserveWorktree: true }),
  }))
  app.unmount()
  await waitFor(() => expect(cancelled).toHaveBeenCalledOnce())
})

it('groups replayed tool calls and decides only a pending request from the displayed run', async () => {
  const base = { id: 'run', shortId: 'short', status: 'RUNNING', outputText: null, durationMs: null,
    agentName: 'Scout', trigger: 'ON_DEMAND', createdAt: '2026-11-28T00:00:00Z' }
  const approval = { id: 'approval', runId: 'run', status: 'PENDING', actionKind: 'EXTERNAL_SEND',
    riskTier: 'HIGH', summary: 'Send the report to the client.' }
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = String(input)
    if (path.endsWith('/stream')) return new Response(new ReadableStream({
      start(controller) {
        const events = [
          ['run.tool_call', { sequence: 1, toolName: 'Read', summary: 'Read project instructions' }],
          ['run.tool_call', { sequence: 2, toolName: 'Grep', summary: 'Find the report' }],
          ['run.tool_call', { sequence: 3, toolName: 'gmail_search_recent', summary: 'Find the latest reply' }],
          ['run.status', { status: 'AWAITING_APPROVAL', approvalId: 'approval' }],
        ]
        controller.enqueue(new TextEncoder().encode(events.map(([name, payload]) =>
          `event: ${name}\ndata: ${JSON.stringify(payload)}\n\n`).join('')))
      },
    }), { headers: { 'Content-Type': 'text/event-stream' } })
    if (path.endsWith('/approvals?status=PENDING')) return Response.json([
      { ...approval, id: 'other', runId: 'other-run', summary: 'Unrelated request' }, approval,
    ])
    if (path.endsWith('/speculative')) return Response.json([
      { parentRunId: 'other-run', approvalId: 'other', status: 'RUNNING', readOnlyEnforced: true },
      { parentRunId: 'run', approvalId: 'approval', status: 'RUNNING', readOnlyEnforced: true },
    ])
    if (path.endsWith('/approval/decide')) return Response.json({})
    return Response.json(base)
  })
  const user = userEvent.setup()
  render(<RunDetailDialog token="fixture" companyId="company" runId="run" onClose={() => {}} />)
  expect(await screen.findByText('Send the report to the client.')).toBeVisible()
  expect(await screen.findByText(/read-only preparation session is active/)).toBeVisible()
  expect(screen.getByRole('heading', { name: 'Workspace read' })).toBeVisible()
  expect(screen.getByRole('heading', { name: 'Connected tool · Gmail read' })).toBeVisible()
  expect(screen.queryByText('Unrelated request')).not.toBeInTheDocument()
  await user.click(screen.getByRole('button', { name: 'Reject' }))
  expect(screen.getByText('Reject this action and stop the run.')).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Confirm rejection' }))
  expect(await screen.findByText('Request rejected.')).toBeVisible()
  expect(screen.queryByText(/read-only preparation session is active/)).toBeNull()
  expect(request).toHaveBeenCalledWith('/api/approvals/approval/decide', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ decision: 'REJECTED' }),
  }))
})

it('merges ACP step updates, pages a spilled log on demand, and sends the selected permission option', async () => {
  const run = { id: 'run', status: 'QUEUED' as const, outputText: null }
  const approval = { id: 'permission', runId: run.id, status: 'PENDING', actionKind: 'TOOL_PERMISSION',
    summary: 'Approve the build command.', payloadDiffJson: {
      toolCall: { title: 'Run build', rawInput: { command: 'npm run build' } },
      options: [{ optionId: 'allow-build', name: 'Allow once', kind: 'allow_once' }],
    } }
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = String(input)
    if (path.endsWith('/stream')) return new Response(new ReadableStream({
      start(controller) {
        const events = [
          ['run.status', { status: 'RUNNING', runtimePhase: 'RUNNING_COMMAND' }],
          ['run.tool_call', { sequence: 1, stepId: 'step', category: 'execute', toolName: 'Run build', stepStatus: 'IN_PROGRESS', summary: 'Building' }],
          ['run.tool_call', { sequence: 2, stepId: 'step', toolName: 'Tool', stepStatus: 'COMPLETED', summary: 'Build complete', spillId: 'log', spillByteSize: 12000000 }],
          ['run.status', { status: 'AWAITING_APPROVAL', runtimePhase: 'AWAITING_APPROVAL', approvalId: 'permission' }],
        ]
        controller.enqueue(new TextEncoder().encode(events.map(([name, payload]) =>
          `event: ${name}\ndata: ${JSON.stringify(payload)}\n\n`).join('')))
      },
    }), { headers: { 'Content-Type': 'text/event-stream' } })
    if (path.endsWith('/approvals?status=PENDING')) return Response.json([approval])
    if (path.endsWith('/permission/decide')) return Response.json({})
    if (path.includes('grep=error')) return Response.json({
      byteSize: 12000000, lineCount: 700, nextCursor: null, hasMore: false, content: 'L500: error',
    })
    if (path.includes('/spills/log?')) {
      const second = path.includes('byteOffset=16')
      return Response.json({ byteSize: 12000000, lineCount: 700, nextCursor: second ? null : '16',
        hasMore: !second, content: second ? 'second part' : 'first part' })
    }
    throw new Error('Unexpected request')
  })
  const user = userEvent.setup()
  render(<RunLiveActivity token="fixture" companyId="company" run={run} />)
  expect(await screen.findByText('Build complete')).toBeVisible()
  expect(screen.getAllByRole('heading', { name: 'Command' })).toHaveLength(1)
  expect(screen.queryByText('Building')).toBeNull()
  expect(request.mock.calls.some(([path]) => String(path).includes('/spills'))).toBe(false)
  await user.click(screen.getByRole('button', { name: 'View full log (12.0 MB)' }))
  const drawer = within(screen.getByRole('dialog', { name: 'Full log' }))
  expect(await drawer.findByText('first part')).toBeVisible()
  await user.click(drawer.getByRole('button', { name: 'Next page' }))
  expect(await drawer.findByText('second part')).toBeVisible()
  expect(drawer.queryByText('first part')).toBeNull()
  await user.type(drawer.getByRole('searchbox'), 'error')
  await user.click(drawer.getByRole('button', { name: 'Search log' }))
  expect(await drawer.findByText('L500: error')).toBeVisible()
  await user.click(drawer.getByRole('button', { name: 'Close' }))
  expect(await screen.findByText('npm run build')).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Approve' }))
  expect(screen.getByRole('button', { name: 'Confirm approval' })).toBeDisabled()
  await user.selectOptions(screen.getByLabelText('Permission option'), 'allow-build')
  await user.click(screen.getByRole('button', { name: 'Confirm approval' }))
  expect(await screen.findByText('Request approved.')).toBeVisible()
  expect(request).toHaveBeenCalledWith('/api/approvals/permission/decide', expect.objectContaining({
    body: JSON.stringify({ decision: 'APPROVED', selectedOptionId: 'allow-build' }),
  }))
})

it('stops polling a missing approval and offers a manual refresh', async () => {
  vi.useFakeTimers()
  const requests = vi.mocked(fetch).mockImplementation(async () => Response.json([]))
  render(<RunApprovals token="fixture" companyId="company" runId="run" onDecision={() => {}} />)
  await act(async () => {})
  await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
  await act(async () => { await vi.advanceTimersByTimeAsync(3000) })
  await act(async () => { await vi.advanceTimersByTimeAsync(30000) })
  expect(requests).toHaveBeenCalledTimes(3)
  expect(screen.getByRole('button', { name: 'Refresh approvals' })).toBeVisible()
})

it('keeps each run’s activity separate across a run ID change', async () => {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const runId = String(input).split('/').at(-2)
    const event = `event: run.delta\ndata: ${JSON.stringify({ sequence: 1, text: `output for ${runId}\n` })}\n\n`
    return new Response(new ReadableStream({
      start(controller) { controller.enqueue(new TextEncoder().encode(event)) },
    }), { headers: { 'Content-Type': 'text/event-stream' } })
  })
  const run = { id: 'first', status: 'RUNNING' as const, outputText: null }
  const view = render(<RunLiveActivity token="fixture" companyId="company" run={run} />)
  expect(await screen.findByText('output for first')).toBeVisible()
  view.rerender(<RunLiveActivity token="fixture" companyId="company" run={{ ...run, id: 'second' }} />)
  expect(screen.queryByText('output for first')).toBeNull()
  expect(await screen.findByText('output for second')).toBeVisible()
})
