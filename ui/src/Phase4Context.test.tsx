import { act, render, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { RouterAcknowledgment, ThreadSubscriptionPill } from './Phase4Context'

it('keeps a subscription through a temporary failure and slows idle polling', async () => {
  vi.useFakeTimers()
  const agents = [{ id: 'scout', name: 'Scout' }]
  const subscribers = [{ companyId: 'company', agentId: 'scout', mode: 'ACTIVE', ttlExpiresAt: null }]
  const request = vi.mocked(fetch)
    .mockResolvedValueOnce(Response.json(subscribers))
    .mockRejectedValueOnce(new TypeError('Disconnected'))
    .mockResolvedValueOnce(Response.json(subscribers))
    .mockResolvedValueOnce(Response.json([]))
  const pill = (live: boolean) => <ThreadSubscriptionPill token="fixture" companyId="company"
    scope="threads" id="thread" agents={agents} live={live} />
  const view = render(pill(false))
  await act(async () => {})
  expect(screen.getByText('Scout subscribed to thread')).toBeVisible()

  await act(async () => { await vi.advanceTimersByTimeAsync(5000) })
  expect(request).toHaveBeenCalledTimes(1)
  await act(async () => { await vi.advanceTimersByTimeAsync(25_000) })
  expect(request).toHaveBeenCalledTimes(2)
  expect(screen.getByText('Scout subscribed to thread')).toBeVisible()
  view.rerender(pill(true))
  await act(async () => {})
  expect(request).toHaveBeenCalledTimes(3)
  await act(async () => { await vi.advanceTimersByTimeAsync(5000) })
  expect(request).toHaveBeenCalledTimes(4)
  expect(screen.queryByText('Scout subscribed to thread')).toBeNull()
})

it('creates a routing live region only when there is a receipt to announce', () => {
  const base = { threadId: 'thread', messageId: 'message', taskId: null, targetAgentId: null, triggeredRunId: null }
  const view = render(<RouterAcknowledgment companyId="company" agents={[]} decisions={[
    { ...base, id: 'ignored', action: 'IGNORE' },
    { ...base, id: 'missing-run', action: 'DISPATCH_WORKER_RUN' },
  ]} />)
  expect(screen.queryByRole('status')).toBeNull()
  view.rerender(<RouterAcknowledgment companyId="company" agents={[]} decisions={[
    { ...base, id: 'handled', action: 'ANSWER_DIRECTLY' },
  ]} />)
  expect(screen.getByRole('status')).toHaveTextContent('Handled directly')
})
