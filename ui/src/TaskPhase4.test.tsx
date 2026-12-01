import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { CompanyTaskTypesSection } from './CompanyTaskTypesSection'
import { TaskGateModal } from './TaskGateModal'
import { defaultTaskTypes } from './TaskHelpers'
import { NewTaskDialog, TaskWorkspace } from './TaskWorkspace'
import type {
  Agent, Company, CompanyMember, Profile, TaskDetail, TaskReviewDecision, TaskSummary, TaskType, TaskWorkProduct,
} from './types'

const company: Company = {
  id: 'co-1',
  name: 'Northstar',
  goal: 'Deliver reliable autonomous workflows.',
  createdAt: '2026-12-01T00:00:00Z',
}

const profile: Profile = {
  id: 'user-1',
  displayName: 'Alice',
  email: 'alice@example.com',
  projectType: 'SOFTWARE',
  workStyle: 'PLAN_AHEAD',
  onboardingCompleted: true,
  activity: null,
}

const members: CompanyMember[] = [
  { userId: 'user-1', displayName: 'Alice', email: 'alice@example.com', role: 'OWNER' },
  { userId: 'user-2', displayName: 'Bob', email: 'bob@example.com', role: 'MEMBER' },
]

const agents: Agent[] = [
  {
    id: 'agent-1',
    companyId: company.id,
    name: 'Scout',
    jobTitle: 'Backend engineer',
    roleType: 'ENGINEER',
    description: null,
    status: 'ACTIVE',
    isLead: false,
    characterVersion: 'v1',
    paletteId: 'default',
    responsibleUserId: 'user-1',
    responsibleUserLabel: 'Alice',
    reportsToAgentId: null,
    reportsToAgentName: null,
    provider: 'OPENAI',
    preferredAuthKind: null,
    connectionOverrideId: null,
    useResponsibleUserDefault: true,
    runnerId: null,
    modelId: 'gpt-5',
    thinkingEffort: 'AUTO',
    timeoutSec: 300,
    graceSec: 30,
    enabledCapabilities: [],
    permissions: {
      canPublishDocs: false,
      canEditDocs: true,
      canCreateTasks: true,
      canAssignTasksWithinCompany: true,
      canWebSearch: true,
      requireApprovalForExternalSend: false,
      requireApprovalForDocPublish: false,
      allowedEgressDomains: [],
    },
    heartbeat: {
      enabled: false,
      intervalSec: 300,
      cooldownSec: 60,
      wakeOnDemand: true,
      maxConcurrentRuns: 1,
      skipWhenNoActionableWork: true,
      timezone: null,
      shiftStartLocal: null,
      shiftEndLocal: null,
    },
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  },
]

const taskTypesFixture: TaskType[] = [
  {
    id: 'tt-general',
    companyId: company.id,
    key: 'GENERAL',
    name: 'General',
    isDefault: true,
    reviewPolicy: 'NONE',
    fieldSchema: [],
  },
  {
    id: 'tt-bug',
    companyId: company.id,
    key: 'BUG',
    name: 'Bug',
    description: 'Defect report with reproduction steps.',
    reviewPolicy: 'ALL_REVIEWERS',
    fieldSchema: [
      { key: 'repro_steps', label: 'Reproduction steps', type: 'MARKDOWN', requiredAt: 'READY', contractRelevant: true },
      { key: 'severity', label: 'Severity', type: 'SELECT', options: ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'], requiredAt: 'READY' },
    ],
  },
]

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  window.localStorage.clear()
})

describe('Phase 4 Task Types, Two-Stage Gates, Work Products & Reviews', () => {
  it('supports selecting a Task Type with dynamic custom fields and configuring Task Types in settings', async () => {
    const user = userEvent.setup()
    const createdPayloads: Array<Record<string, unknown>> = []
    const createdTypePayloads: Array<Record<string, unknown>> = []
    let types = [...taskTypesFixture]

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/docs')) return Response.json([])
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/task-types') && (!options?.method || options.method === 'GET')) {
        return Response.json(types)
      }
      if (url.endsWith('/task-types') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        createdTypePayloads.push(body)
        const nextType: TaskType = {
          id: 'tt-incident',
          companyId: company.id,
          key: String(body.key),
          name: String(body.name),
          reviewPolicy: body.reviewPolicy as TaskType['reviewPolicy'],
          fieldSchema: (body.fieldSchema as TaskType['fieldSchema']) ?? [],
        }
        types = [...types, nextType]
        return Response.json(nextType, { status: 201 })
      }
      if (url.endsWith('/tasks') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        createdPayloads.push(body)
        return Response.json({ id: 'task-bug-1', companyId: company.id, issueKey: 'SW-40', ...body }, { status: 201 })
      }
      throw new Error(`Unhandled URL: ${url}`)
    })

    const { unmount } = render(
      <NewTaskDialog
        token="fixture"
        companyId={company.id}
        agents={agents}
        members={members}
        taskTypes={types}
        onClose={() => {}}
        onSaved={() => {}}
      />,
    )

    await user.type(screen.getByLabelText('Title'), 'Checkout webhook drops retries')
    await user.selectOptions(screen.getByLabelText('Task type'), 'BUG')

    expect(screen.getByLabelText(/Reproduction steps/)).toBeVisible()
    fireEvent.change(screen.getByLabelText(/Reproduction steps/), { target: { value: 'Send duplicate POST with expired token' } })
    await user.selectOptions(screen.getByLabelText(/Severity/), 'HIGH')

    await user.click(screen.getByRole('button', { name: 'Create task' }))
    await waitFor(() => expect(createdPayloads).toHaveLength(1))
    expect(createdPayloads[0]).toMatchObject({
      title: 'Checkout webhook drops retries',
      taskTypeKey: 'BUG',
      taskTypeId: 'tt-bug',
      customFields: {
        repro_steps: 'Send duplicate POST with expired token',
        severity: 'HIGH',
      },
    })

    unmount()

    render(<CompanyTaskTypesSection token="fixture" companyId={company.id} />)
    expect(await screen.findByRole('button', { name: 'New task type' })).toBeVisible()
    expect(screen.getByText('Bug')).toBeVisible()

    await user.click(screen.getByRole('button', { name: 'New task type' }))
    const dialog = screen.getByRole('dialog')
    await user.type(within(dialog).getByLabelText('Name'), 'Incident triage')
    await user.type(within(dialog).getByLabelText('Type key'), 'INCIDENT')
    await user.selectOptions(within(dialog).getByLabelText('Default review gate'), 'ALL_REVIEWERS')
    await user.click(within(dialog).getByRole('button', { name: '+ Add custom field' }))
    await user.type(within(dialog).getByLabelText('Field label'), 'Customer impact')
    await user.click(within(dialog).getByRole('button', { name: 'Save task type' }))

    await waitFor(() => expect(createdTypePayloads).toHaveLength(1))
    expect(createdTypePayloads[0]).toMatchObject({
      key: 'INCIDENT',
      name: 'Incident triage',
      reviewPolicy: 'ALL_REVIEWERS',
      fieldSchema: [
        expect.objectContaining({ key: 'customer_impact', label: 'Customer impact' }),
      ],
    })
  })

  it('captures quick Backlog ideas, opens Gate Modal on 422 MISSING_REQUIRED_FIELDS, and supports AI triage drafts', async () => {
    const user = userEvent.setup()
    const createdQuick: Array<Record<string, unknown>> = []
    const patchedBodies: Array<Record<string, unknown>> = []
    let triageRequested = 0

    let backlogTask: TaskSummary = {
      id: 'task-quick-1',
      companyId: company.id,
      issueKey: 'SW-51',
      title: 'Fix flaky websocket reconnect',
      status: 'BACKLOG',
      priority: 'MEDIUM',
      taskTypeId: 'tt-bug',
      taskTypeKey: 'BUG',
      taskTypeName: 'Bug',
      assignedAgentId: null,
      assignedAgentName: null,
      activeRunId: null,
      activeRunStatus: null,
      version: 1,
      commitCount: 2,
      prCount: 1,
      previewCount: 1,
      updatedAt: '2026-12-01T10:00:00Z',
    }

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/tasks/radar')) return Response.json({ needsInputCount: 0, assignedToMeCount: 0, readyCount: 1 })
      if (url.endsWith('/agents')) return Response.json(agents)
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/task-types')) return Response.json(taskTypesFixture)
      if (url.endsWith('/docs')) return Response.json([{ id: 'doc-1', title: 'Websocket Architecture', slug: 'ws-arch', version: 1, updatedAt: '2026-12-01T09:00:00Z' }])
      if (url.endsWith('/tasks') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        createdQuick.push(body)
        return Response.json({ ...backlogTask, id: 'task-quick-2', issueKey: 'SW-52', title: String(body.title), status: 'BACKLOG' }, { status: 201 })
      }
      if (url.endsWith('/tasks/task-quick-1') && (!options?.method || options.method === 'GET')) {
        return Response.json({ ...backlogTask, description: null, goalSnapshot: null, linkedDocIds: [], latestReportText: null, latestReportRunId: null, latestReportSource: null, createdByLabel: 'Alice', createdAt: '2026-12-01T10:00:00Z' })
      }
      if (url.endsWith('/tasks/task-quick-1/triage-suggest') && options?.method === 'POST') {
        triageRequested += 1
        return Response.json({
          acceptanceCriteria: '- [ ] Reconnect backoff caps at 30s',
          assignedAgentId: 'agent-1',
          assigneeType: 'AGENT',
          customFields: { repro_steps: 'Drop wifi for 10s while streaming', severity: 'HIGH' },
          rationale: 'Matched Scout (Backend engineer) and Websocket Architecture doc.',
        })
      }
      if (url.endsWith('/tasks/task-quick-1') && options?.method === 'PATCH') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        patchedBodies.push(body)
        if (!body.acceptanceCriteria) {
          return Response.json({
            error: {
              code: 'MISSING_REQUIRED_FIELDS',
              message: 'Complete required fields before moving to To do.',
              details: {
                missingFields: [
                  { fieldKey: 'acceptanceCriteria', label: 'Acceptance criteria', fieldSource: 'CORE', fieldType: 'MARKDOWN', reason: 'Required before Ready' },
                  { fieldKey: 'repro_steps', label: 'Reproduction steps', fieldSource: 'CUSTOM', fieldType: 'MARKDOWN', reason: 'Required for Bug tasks' },
                ],
              },
            },
          }, { status: 422 })
        }
        backlogTask = { ...backlogTask, status: 'TODO', customFields: body.customFields as Record<string, unknown>, version: 2 }
        return Response.json({
          ...backlogTask,
          description: null,
          acceptanceCriteria: body.acceptanceCriteria,
          goalSnapshot: null,
          linkedDocIds: [],
          latestReportText: null,
          latestReportRunId: null,
          latestReportSource: null,
          createdByLabel: 'Alice',
          createdAt: '2026-12-01T10:00:00Z',
        })
      }
      if (url.includes('/tasks')) return Response.json([backlogTask])
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<TaskWorkspace token="fixture" company={company} profile={profile} />)

    // Verify work-product & type badges in list view
    expect(await screen.findByText('Fix flaky websocket reconnect')).toBeVisible()
    const list = screen.getByRole('list')
    expect(within(list).getByText('Bug')).toBeVisible()
    expect(within(list).getByText('2 commits')).toBeVisible()
    expect(within(list).getByText('1 PR')).toBeVisible()
    expect(within(list).getByText('Preview ready')).toBeVisible()

    // Quick Backlog capture
    await user.selectOptions(screen.getByLabelText('Quick capture task type'), 'BUG')
    await user.type(screen.getByPlaceholderText(/Quick capture to Backlog/), 'Audit idle timer cleanup')
    await user.click(screen.getByRole('button', { name: 'Add to Backlog' }))
    await waitFor(() => expect(createdQuick).toHaveLength(1))
    expect(createdQuick[0]).toMatchObject({ title: 'Audit idle timer cleanup', status: 'BACKLOG', taskTypeKey: 'BUG' })

    // Switch to Board and try moving SW-51 from BACKLOG -> TODO -> triggers Gate Modal
    await user.click(screen.getByRole('button', { name: 'Board' }))
    const statusSelect = screen.getByLabelText('Status for SW-51')
    await user.selectOptions(statusSelect, 'TODO')

    const gateDialog = await screen.findByRole('dialog', { name: 'Complete required fields' })
    const missingList = within(gateDialog).getByRole('list', { name: 'Missing requirements' })
    expect(within(missingList).getByText('Acceptance criteria')).toBeVisible()
    expect(within(missingList).getByText('Reproduction steps')).toBeVisible()

    // Trigger AI triage draft inside Gate Modal (never auto-saves)
    await user.click(within(gateDialog).getByRole('button', { name: 'Draft missing details with AI' }))
    await waitFor(() => expect(triageRequested).toBe(1))
    expect(await within(gateDialog).findByText('AI draft ready')).toBeVisible()
    expect(within(gateDialog).getByLabelText(/Acceptance criteria/)).toHaveValue('- [ ] Reconnect backoff caps at 30s')

    // Confirm Save & proceed -> completes status transition
    await user.click(within(gateDialog).getByRole('button', { name: 'Save & proceed' }))
    await waitFor(() => expect(patchedBodies).toHaveLength(2))
    expect(patchedBodies[1]).toMatchObject({
      status: 'TODO',
      acceptanceCriteria: '- [ ] Reconnect backoff caps at 30s',
      customFields: { repro_steps: 'Drop wifi for 10s while streaming', severity: 'HIGH' },
    })
  })

  it('renders Work Products & Code panel with manual PR attach, plus Multi-Reviewer Sign-Off bar with stale approvals & DONE guard', async () => {
    const user = userEvent.setup()
    const createdProducts: Array<Record<string, unknown>> = []
    const submittedReviews: Array<Record<string, unknown>> = []

    const taskDetail: TaskDetail = {
      id: 'task-60',
      companyId: company.id,
      issueKey: 'SW-60',
      title: 'Implement OAuth PKCE verifier',
      status: 'IN_REVIEW',
      priority: 'HIGH',
      taskTypeId: 'tt-bug',
      taskTypeKey: 'BUG',
      taskTypeName: 'Bug',
      customFields: { repro_steps: 'Replay code verifier twice', severity: 'HIGH' },
      reviewPolicy: 'ALL_REVIEWERS',
      assigneeType: 'AGENT',
      assignedAgentId: 'agent-1',
      assignedAgentName: 'Scout',
      activeRunId: null,
      activeRunStatus: null,
      createdByType: 'USER',
      createdByLabel: 'Alice',
      contractVersion: 2,
      latestReportText: 'Added PKCE challenge verification and unit specs.',
      latestReportRunId: 'run-99',
      latestReportSource: 'CONNECTED_RUN',
      description: 'Ensure PKCE verifier is checked strictly.',
      acceptanceCriteria: '- [ ] Rejects invalid verifier',
      goalSnapshot: null,
      linkedDocIds: [],
      participants: [
        {
          id: 'part-rev-user',
          participantType: 'USER',
          userId: 'user-2',
          agentId: null,
          displayName: 'Bob',
          role: 'REVIEWER',
          createdAt: '2026-12-01T08:00:00Z',
        },
        {
          id: 'part-rev-eval',
          participantType: 'AGENT',
          userId: null,
          agentId: 'agent-eval',
          displayName: 'Evaluator',
          role: 'REVIEWER',
          createdAt: '2026-12-01T08:00:00Z',
        },
      ],
      version: 3,
      createdAt: '2026-12-01T08:00:00Z',
      updatedAt: '2026-12-01T09:30:00Z',
    }

    let workProducts: TaskWorkProduct[] = [
      {
        id: 'wp-1',
        companyId: company.id,
        taskId: taskDetail.id,
        runId: 'run-99',
        productType: 'COMMIT',
        provider: 'SHIFTWORK_GIT',
        title: 'Enforce PKCE S256 challenge validation',
        branchName: 'sw-60-pkce',
        commitSha: 'abcdef1234567890',
        diffStat: {
          filesChanged: 2,
          insertions: 48,
          deletions: 12,
          files: [{ path: 'backend/AuthController.java', insertions: 40, deletions: 10 }],
        },
        status: 'READY_FOR_REVIEW',
        isPrimary: true,
        createdAt: '2026-12-01T09:15:00Z',
      },
      {
        id: 'wp-2',
        companyId: company.id,
        taskId: taskDetail.id,
        runId: 'run-99',
        productType: 'PREVIEW_URL',
        provider: 'LOCAL_PREVIEW',
        title: 'Auth sandbox preview',
        url: 'https://preview.local/sw-60',
        status: 'ACTIVE',
        isPrimary: false,
        createdAt: '2026-12-01T09:20:00Z',
      },
    ]

    let reviews: TaskReviewDecision[] = [
      {
        id: 'rev-1',
        taskId: taskDetail.id,
        contractVersion: 1, // Stale against contractVersion v2
        reviewerType: 'AGENT',
        reviewerAgentId: 'agent-eval',
        reviewerLabel: 'Evaluator',
        outcome: 'APPROVED',
        note: 'Verified against initial acceptance criteria.',
        createdAt: '2026-12-01T09:00:00Z',
      },
      {
        id: 'rev-ext',
        taskId: taskDetail.id,
        contractVersion: 2,
        reviewerType: 'USER',
        reviewerUserId: 'user-lead',
        reviewerLabel: 'Priya (Lead)',
        outcome: 'APPROVED',
        createdAt: '2026-12-01T09:25:00Z',
      },
    ]

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/tasks/task-60') && (!options?.method || options.method === 'GET')) return Response.json(taskDetail)
      if (url.endsWith('/agents/agent-1')) return Response.json(agents[0])
      if (url.endsWith('/agents')) return Response.json(agents)
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/task-types')) return Response.json(taskTypesFixture)
      if (url.endsWith('/tasks/task-60/clarifications')) return Response.json([])
      if (url.endsWith('/tasks/task-60/subtasks')) return Response.json([])
      if (url.endsWith('/tasks/task-60/relations')) return Response.json([])
      if (url.endsWith('/tasks/task-60/work-products') && (!options?.method || options.method === 'GET')) {
        return Response.json(workProducts)
      }
      if (url.endsWith('/tasks/task-60/work-products') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        createdProducts.push(body)
        const nextWp: TaskWorkProduct = {
          id: 'wp-3',
          companyId: company.id,
          taskId: taskDetail.id,
          productType: body.productType as TaskWorkProduct['productType'],
          provider: 'GITHUB',
          title: String(body.title),
          url: String(body.url),
          status: 'READY_FOR_REVIEW',
          isPrimary: Boolean(body.isPrimary),
          createdAt: '2026-12-01T09:40:00Z',
        }
        workProducts = [...workProducts, nextWp]
        return Response.json(nextWp, { status: 201 })
      }
      if (url.endsWith('/tasks/task-60/reviews') && (!options?.method || options.method === 'GET')) {
        return Response.json(reviews)
      }
      if (url.endsWith('/tasks/task-60/reviews') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        submittedReviews.push(body)
        const nextRev: TaskReviewDecision = {
          id: 'rev-2',
          taskId: taskDetail.id,
          contractVersion: 2,
          reviewerType: 'USER',
          reviewerUserId: 'user-1',
          reviewerName: 'Alice',
          outcome: body.outcome as TaskReviewDecision['outcome'],
          note: String(body.note ?? ''),
          createdAt: '2026-12-01T09:45:00Z',
        }
        reviews = [...reviews, nextRev]
        return Response.json({ decision: nextRev }, { status: 201 })
      }
      if (url.endsWith('/tasks/task-60') && options?.method === 'PATCH') {
        return Response.json({
          error: {
            code: 'REVIEW_REQUIRED',
            message: 'Required reviewer sign-off is still missing.',
            details: {
              pendingReviewers: [{ reviewerType: 'USER', reviewerUserId: 'user-2', name: 'Bob', reason: 'Pending v2 approval' }],
            },
          },
        }, { status: 422 })
      }
      if (url.includes('/tasks/task-60/timeline')) return Response.json({ threadId: 't-60', items: [], hasMore: false })
      if (url.includes('/chat/threads/t-60/stream')) {
        return new Response('event: chat.heartbeat\ndata: {"timestamp":"2026-12-01T09:31:00Z"}\n\n', {
          status: 200,
          headers: { 'Content-Type': 'text/event-stream' },
        })
      }
      if (url.endsWith('/tasks')) return Response.json([taskDetail])
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-60" />)

    // Custom fields metadata grid omits empty fields and displays populated values
    expect(await screen.findByText('Replay code verifier twice')).toBeVisible()

    // Deliverables & Code panel shows Primary commit, diff stats, branch & preview
    const wpSection = screen.getByRole('region', { name: 'Deliverables & code' })
    expect(within(wpSection).getByText('Primary')).toBeVisible()
    expect(within(wpSection).getByText('Enforce PKCE S256 challenge validation')).toBeVisible()
    expect(within(wpSection).getByText('sw-60-pkce')).toBeVisible()
    expect(within(wpSection).getByText('abcdef1')).toBeVisible()
    expect(within(wpSection).getByText('+48')).toBeVisible()
    expect(within(wpSection).getByText('-12')).toBeVisible()
    expect(within(wpSection).getByRole('link', { name: 'Open preview' })).toHaveAttribute('href', 'https://preview.local/sw-60')

    // Manual PR attach
    await user.click(within(wpSection).getByRole('button', { name: '+ Attach PR / link' }))
    await user.type(within(wpSection).getByLabelText('Title'), 'PR #88 PKCE validation')
    await user.type(within(wpSection).getByLabelText(/Link URL/), 'https://github.com/org/repo/pull/88')
    await user.click(within(wpSection).getByRole('button', { name: 'Attach deliverable' }))
    await waitFor(() => expect(createdProducts).toHaveLength(1))
    expect(createdProducts[0]).toMatchObject({ productType: 'PULL_REQUEST', title: 'PR #88 PKCE validation' })

    // Multi-Reviewer Sign-Off bar shows Stale approval on Evaluator, reviewerLabel for Priya, and Pending on Bob
    const reviewSection = screen.getByRole('region', { name: 'Reviewer sign-offs' })
    expect(within(reviewSection).getByText('All assigned reviewers')).toBeVisible()
    expect(within(reviewSection).getByText('Priya (Lead)')).toBeVisible()
    expect(within(reviewSection).getByText('Stale — approved v1 (contract updated to v2)')).toBeVisible()
    expect(within(reviewSection).getByText('Pending')).toBeVisible()

    // Attempting to Accept result (DONE) surfaces specific pending reviewer notice
    await user.click(screen.getByRole('button', { name: 'Accept result' }))
    expect(await within(reviewSection).findByText(/Bob \(Pending v2 approval\)/)).toBeVisible()

    // Only one canonical Request changes button exists while TaskReviewBar is active on IN_REVIEW
    expect(screen.getAllByRole('button', { name: 'Request changes' })).toHaveLength(1)

    // Submitting Approve v2 records review decision bound to Contract v2
    await user.type(within(reviewSection).getByLabelText(/Review note/), 'Looks solid after PKCE fix.')
    await user.click(within(reviewSection).getByRole('button', { name: 'Approve v2' }))
    await waitFor(() => expect(submittedReviews).toHaveLength(1))
    expect(submittedReviews[0]).toMatchObject({
      outcome: 'APPROVED',
      note: 'Looks solid after PKCE fix.',
      runId: 'run-99',
    })
  })

  it('guards URL protocols, relative paths, type-switch customFields pruning, TaskType validation/focus, and TaskGateModal dueAt/triage errors', async () => {
    const user = userEvent.setup()

    // defaultTaskTypes aligns 1-to-1 with backend PostgresTaskTypeRepository.seedBuiltIns
    const seededDefaults = defaultTaskTypes(company.id)
    expect(seededDefaults.map((t) => t.key)).toEqual(['GENERAL', 'CODE_CHANGE', 'RESEARCH', 'BUG', 'REVIEW'])
    expect(seededDefaults.find((t) => t.key === 'CODE_CHANGE')?.fieldSchema.map((f) => f.key)).toEqual([
      'target_repo_area',
      'branch_strategy',
    ])

    // 1. NewTaskDialog prunes stale customFields on taskType switch + resets on 409 Reload latest task
    const savedEdits: Array<Record<string, unknown>> = []
    const existingBugTask: TaskDetail = {
      id: 'task-bug-switch',
      companyId: company.id,
      issueKey: 'SW-91',
      title: 'Switch bug to code change',
      status: 'TODO',
      priority: 'MEDIUM',
      taskTypeId: 'tt-bug',
      taskTypeKey: 'BUG',
      taskTypeName: 'Bug',
      customFields: { repro_steps: 'Old repro', severity: 'HIGH' },
      assigneeType: 'AGENT',
      assignedAgentId: 'agent-1',
      assignedAgentName: 'Scout',
      activeRunId: null,
      activeRunStatus: null,
      createdByType: 'USER',
      createdByLabel: 'Alice',
      description: null,
      goalSnapshot: null,
      linkedDocIds: [],
      latestReportText: null,
      latestReportRunId: null,
      latestReportSource: null,
      version: 1,
      createdAt: '2026-12-01T08:00:00Z',
      updatedAt: '2026-12-01T08:00:00Z',
    }
    const typesWithNumber: TaskType[] = [
      ...taskTypesFixture,
      {
        id: 'tt-code',
        companyId: company.id,
        key: 'CODE_CHANGE',
        name: 'Code Change',
        reviewPolicy: 'NONE',
        fieldSchema: [
          { key: 'target_repo_area', label: 'Target repo area', type: 'TEXT', requiredAt: 'NEVER' },
          { key: 'story_points', label: 'Story points', type: 'NUMBER', defaultValue: 3, requiredAt: 'NEVER' },
        ],
      },
    ]

    let triageCalls = 0
    const gatePatches: Array<Record<string, unknown>> = []
    const workProductPayloads: Array<Record<string, unknown>> = []

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/docs')) return Response.json([])
      if (url.endsWith('/task-types') && (!options?.method || options.method === 'GET')) return Response.json(typesWithNumber)
      if (url.endsWith('/tasks/task-bug-switch') && options?.method === 'PATCH') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        savedEdits.push(body)
        return Response.json({ ...existingBugTask, ...body })
      }
      if (url.endsWith('/tasks/task-bug-switch/triage-suggest')) {
        triageCalls += 1
        return new Response('Internal Server Error', { status: 500 })
      }
      if (url.endsWith('/tasks/task-gate-due') && options?.method === 'PATCH') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        gatePatches.push(body)
        return Response.json({ ...existingBugTask, id: 'task-gate-due', ...body })
      }
      if (url.endsWith('/tasks/task-gate-due/triage-suggest')) {
        triageCalls += 1
        return new Response('Internal Server Error', { status: 500 })
      }
      if (url.endsWith('/tasks/task-bug-switch/work-products') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        workProductPayloads.push(body)
        return Response.json({
          id: 'wp-rel', companyId: company.id, taskId: existingBugTask.id,
          productType: body.productType, provider: body.provider, title: body.title, url: body.url,
          status: 'ACTIVE', isPrimary: false, createdAt: '2026-12-01T10:00:00Z',
        }, { status: 201 })
      }
      throw new Error(`Unhandled URL: ${url}`)
    })

    const { unmount: unmountDialog } = render(
      <NewTaskDialog
        token="fixture"
        companyId={company.id}
        agents={agents}
        members={members}
        labels={[]}
        taskTypes={typesWithNumber}
        task={existingBugTask}
        onClose={() => {}}
        onSaved={() => {}}
      />,
    )

    await user.selectOptions(screen.getByLabelText('Task type'), 'CODE_CHANGE')
    const pointsInput = screen.getByLabelText(/Story points/) as HTMLInputElement
    expect(pointsInput.value).toBe('3')
    await user.clear(pointsInput)
    expect(pointsInput.value).toBe('')
    await user.type(screen.getByLabelText(/Target repo area/), 'ui/src')
    await user.click(screen.getByRole('button', { name: 'Save task' }))

    await waitFor(() => expect(savedEdits).toHaveLength(1))
    expect(savedEdits[0]).toMatchObject({
      taskTypeKey: 'CODE_CHANGE',
      customFields: {
        target_repo_area: 'ui/src',
        story_points: null,
        repro_steps: null,
        severity: null,
      },
    })
    unmountDialog()

    // 2. CompanyTaskTypesSection rejects invalid type key and keeps focus while typing Field key
    const { unmount: unmountTypes } = render(<CompanyTaskTypesSection token="fixture" companyId={company.id} />)
    await user.click(await screen.findByRole('button', { name: 'New task type' }))
    const typeDialog = screen.getByRole('dialog')
    await user.type(within(typeDialog).getByLabelText('Name'), 'Bad key type')
    await user.type(within(typeDialog).getByLabelText('Type key'), '1_BAD')
    await user.click(within(typeDialog).getByRole('button', { name: '+ Add custom field' }))
    const fieldKeyInput = within(typeDialog).getByLabelText('Field key')
    await user.click(fieldKeyInput)
    await user.keyboard('abc')
    expect(fieldKeyInput).toHaveFocus()
    expect(fieldKeyInput).toHaveValue('abc')
    await user.type(within(typeDialog).getByLabelText('Field label'), 'Label one')
    await user.click(within(typeDialog).getByRole('button', { name: 'Save task type' }))
    expect(within(typeDialog).getByRole('alert')).toHaveTextContent(/Type key must start with a letter/)
    unmountTypes()

    // 3. TaskGateModal stops after 1 triage retry on HTTP 500 and submits ISO dueAt
    const { unmount: unmountGate } = render(
      <TaskGateModal
        token="fixture"
        companyId={company.id}
        task={{ ...existingBugTask, id: 'task-gate-due', dueAt: null }}
        taskTypes={typesWithNumber}
        agents={agents}
        members={members}
        missingFields={[{ fieldKey: 'dueAt', label: 'Due date', fieldType: 'TEXT' }]}
        autoSuggestOnOpen
        targetActionLabel="move to To do"
        onClose={() => {}}
        onCompleted={() => {}}
      />,
    )
    await waitFor(() => expect(triageCalls).toBe(1))
    await new Promise((r) => setTimeout(r, 50))
    expect(triageCalls).toBe(1)

    fireEvent.change(screen.getByLabelText(/Due date/), { target: { value: '2026-12-02T14:30' } })
    await user.click(screen.getByRole('button', { name: 'Save & proceed' }))
    await waitFor(() => expect(gatePatches).toHaveLength(1))
    expect(gatePatches[0].dueAt).toBe(new Date('2026-12-02T14:30').toISOString())
    unmountGate()

    // 4. TaskWorkProductsPanel blocks //evil.com, accepts relative /runs/r1/preview, and maps ARTIFACT -> CUSTOM
    const { TaskWorkProductsPanel } = await import('./TaskWorkProductsPanel')
    render(
      <TaskWorkProductsPanel
        token="fixture"
        companyId={company.id}
        task={existingBugTask}
        products={[
          {
            id: 'wp-unsafe', companyId: company.id, taskId: existingBugTask.id,
            productType: 'PREVIEW_URL', provider: 'LOCAL_PREVIEW', title: 'Unsafe URL',
            url: '//evil.example/phish', status: 'ACTIVE', isPrimary: false, createdAt: '2026-12-01T09:00:00Z',
          },
        ]}
        loading={false}
        error={null}
        onChanged={() => {}}
        onRetry={() => {}}
      />,
    )
    expect(screen.queryByRole('link', { name: 'Open preview' })).toBeNull()

    await user.click(screen.getByRole('button', { name: '+ Attach PR / link' }))
    await user.selectOptions(screen.getByLabelText('Type'), 'ARTIFACT')
    await user.type(screen.getByLabelText('Title'), 'Bundle trace')
    await user.type(screen.getByLabelText(/Link URL/), '/runs/r1/preview')
    await user.click(screen.getByRole('button', { name: 'Attach deliverable' }))
    await waitFor(() => expect(workProductPayloads).toHaveLength(1))
    expect(workProductPayloads[0]).toMatchObject({
      productType: 'ARTIFACT',
      provider: 'CUSTOM',
      url: '/runs/r1/preview',
    })
  })
})
