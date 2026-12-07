import { fireEvent, render, screen, within } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { DeliverableReview } from './DeliverableReview'
import type { TaskWorkProduct } from './types'

const branch: TaskWorkProduct = {
  id: 'branch', companyId: 'company', taskId: 'task', runId: 'run',
  productType: 'BRANCH', provider: 'SHIFTWORK_GIT', title: 'Portfolio',
  branchName: 'shiftwork/run/run', commitSha: '123456789abcdef0', status: 'READY_FOR_REVIEW', isPrimary: true,
  createdAt: '2026-12-01T00:00:00Z',
}
const root = '/api/companies/company/tasks/task'
const diff = {
  diffStat: { filesChanged: 1, files: [{ path: 'src/index.html', insertions: 10, deletions: 2 }] },
  patchText: 'diff --git a/src/index.html b/src/index.html\n+<script>alert(1)</script>',
  truncated: true,
}

function json(value: unknown, status = 200) {
  return new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json' } })
}

function review(product = branch) {
  const changed = vi.fn()
  render(<DeliverableReview token="token" companyId="company" taskId="task" product={product} onChanged={changed} />)
  return changed
}

it('renders the bounded patch as text and sends a change request scoped to the branch and run', async () => {
  const fetcher = vi.mocked(fetch).mockImplementation(async (url) =>
    String(url).endsWith('/diff') ? json(diff) : json({ outcome: 'CHANGES_REQUESTED' }))
  const changed = review()
  expect(await screen.findByText('src/index.html')).toBeInTheDocument()
  expect(screen.getByLabelText('Unified diff')).toHaveTextContent('<script>alert(1)</script>')
  expect(screen.getByLabelText('Unified diff').querySelector('script')).toBeNull()
  expect(screen.getByText(/server’s display limit/)).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Approve & Merge' })).toBeInTheDocument()

  fireEvent.click(screen.getByRole('button', { name: 'Request changes' }))
  fireEvent.change(screen.getByRole('textbox', { name: 'What needs to change?' }), { target: { value: ' Fix the navigation. ' } })
  fireEvent.click(screen.getByRole('button', { name: 'Send change request' }))
  expect(await screen.findByText(/branch is available for revision/)).toBeInTheDocument()
  expect(fetcher).toHaveBeenCalledWith(`${root}/request-changes`, expect.objectContaining({
    method: 'POST',
    body: JSON.stringify({ note: 'Fix the navigation.', runId: 'run', workProductId: 'branch' }),
  }))
  expect(changed).toHaveBeenCalledOnce()
})

it('shows a safe merge conflict and reports the resulting commit after a successful retry', async () => {
  let merges = 0
  const fetcher = vi.mocked(fetch).mockImplementation(async (url) => {
    if (String(url).endsWith('/diff')) return json(diff)
    if (String(url).endsWith('/runs/run')) return json({ taskId: 'task', taskContractVersion: 4 })
    if (++merges === 1) return json({ code: 'MERGE_CONFLICT', detail: '/private/worktree/path' }, 409)
    return json({ merge: { targetBranch: 'main', mergeCommitSha: '12345678901234567890', workProduct: { ...branch, status: 'MERGED' } } })
  })
  const changed = review()
  fireEvent.click(screen.getByRole('button', { name: 'Approve & Merge' }))
  fireEvent.click(screen.getByRole('button', { name: 'Confirm merge' }))
  const conflict = await screen.findByRole('alert')
  expect(conflict).toHaveTextContent('Merge conflict')
  expect(conflict).not.toHaveTextContent('/private/')
  expect(changed).not.toHaveBeenCalled()

  fireEvent.click(screen.getByRole('button', { name: 'Confirm merge' }))
  const sha = await screen.findByText('123456789012')
  expect(sha.closest('[role=status]')).toHaveTextContent('Merged into main as 123456789012.')
  expect(changed).toHaveBeenCalledOnce()
  expect(screen.queryByRole('button', { name: 'Confirm merge' })).toBeNull()
  expect(fetcher).toHaveBeenCalledWith(`${root}/approve-and-merge`, expect.objectContaining({
    method: 'POST',
    body: JSON.stringify({ workProductId: 'branch', expectedHeadCommitSha: branch.commitSha, expectedContractVersion: 4, markTaskDone: false }),
  }))
})

it('isolates the iframe, renews its URL on reload, and rejects URLs outside the scoped preview route', async () => {
  let requests = 0
  vi.mocked(fetch).mockImplementation(async (url) => String(url).endsWith('/preview-session')
    ? json({
      status: 'READY', expiresAt: new Date(Date.now() + 900000).toISOString(),
      entryUrl: ++requests === 1 ? 'https://preview.example.test/api/preview/runs/run/t/capability/index.html' : window.location.href,
    })
    : json(diff))
  review()
  fireEvent.click(screen.getByRole('button', { name: 'Live preview' }))
  const iframe = await screen.findByTitle('Live deliverable preview')
  expect(iframe).toHaveAttribute('sandbox', 'allow-scripts')
  expect(iframe).toHaveAttribute('referrerpolicy', 'no-referrer')
  fireEvent.click(screen.getByRole('button', { name: /^Mobile$/ }))
  expect(iframe).toHaveClass('review-preview-mobile')
  fireEvent.click(screen.getByRole('button', { name: 'Reload preview' }))
  expect(await screen.findByRole('alert')).toHaveTextContent('The preview URL is invalid.')
  expect(screen.queryByTitle('Live deliverable preview')).toBeNull()
  expect(requests).toBe(2)
})

it('shows verdicts and frozen criteria with detailed round findings collapsed', async () => {
  const verification = {
    verificationStatus: 'FAILED', evaluationStatus: 'FAILED', verifiedInBrowser: false,
    latestVerification: { status: 'FAILED', consoleErrorCount: 2, pageErrorCount: 1, failedAssetCount: 1, brokenImageCount: 1, checks: [] },
    frozenContract: { contractVersion: 2, criteria: [{ id: 'nav', title: 'Navigate on mobile', required: true }] },
    evaluationRounds: [{ roundNumber: 1, status: 'FAILED', summary: 'The menu clipped on mobile.', criteriaResults: [
      { criterionId: 'nav', status: 'FAIL', notes: 'Tap the menu at 390 px.' },
    ], findings: [] }],
  }
  const fetcher = vi.mocked(fetch).mockImplementation(async (url) => json(String(url).endsWith('/verification') ? verification : diff))
  review()
  expect(fetcher).not.toHaveBeenCalledWith(expect.stringContaining('/verification'), expect.anything())
  fireEvent.click(screen.getByRole('button', { name: 'Evidence' }))
  expect(await screen.findByText('Failed verification')).toBeInTheDocument()
  expect(screen.getByRole('heading', { name: /frozen acceptance checklist/i })).toBeInTheDocument()
  expect(screen.getByText('The menu clipped on mobile.')).toBeVisible()
  const details = screen.getByText('View evaluation details').closest('details')!
  expect(details).not.toHaveAttribute('open')
  expect(within(details).getByText('Tap the menu at 390 px.')).toBeInTheDocument()
})
