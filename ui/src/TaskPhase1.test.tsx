import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'
import { computeContractFieldDiffs } from './TaskHelpers'
import { NewTaskDialog, TaskWorkspace } from './TaskWorkspace'
import type { Agent, Company, CompanyMember, Profile, TaskActivityItem, TaskContractRevision, TaskDetail, TaskLabel, TaskSummary } from './types'

const company: Company = { id: 'comp-1', name: 'Field Notes', goal: 'Ship Phase 1', createdAt: '2026-12-01T00:00:00Z' }
const profile: Profile = {
  id: 'user-1', email: 'alice@example.com', displayName: 'Alice',
  projectType: 'SOFTWARE', workStyle: 'PLAN_AHEAD', onboardingCompleted: true, activity: null,
}
const members: CompanyMember[] = [
  { userId: 'user-1', displayName: 'Alice', email: 'alice@example.com', role: 'OWNER' },
  { userId: 'user-2', displayName: 'Bob', email: 'bob@example.com', role: 'MEMBER' },
]
const agents: Agent[] = [
  {
    id: 'agent-1', companyId: company.id, name: 'Scout', jobTitle: 'Researcher', roleType: 'RESEARCHER',
    description: null, status: 'ACTIVE', isLead: false, characterVersion: '1', paletteId: 'p1',
    responsibleUserId: 'user-1', responsibleUserLabel: 'Alice', reportsToAgentId: null, reportsToAgentName: null,
    provider: 'OPENAI', preferredAuthKind: null, connectionOverrideId: null, useResponsibleUserDefault: true,
    runnerId: null, modelId: null, thinkingEffort: 'AUTO', timeoutSec: 300, graceSec: 15,
    enabledCapabilities: [], permissions: {
      canPublishDocs: false, canEditDocs: true, canCreateTasks: false, canAssignTasksWithinCompany: false,
      canWebSearch: true, requireApprovalForExternalSend: false, requireApprovalForDocPublish: false, allowedEgressDomains: [],
    },
    heartbeat: {
      enabled: false, intervalSec: 300, cooldownSec: 60, wakeOnDemand: true, maxConcurrentRuns: 1,
      skipWhenNoActionableWork: true, timezone: null, shiftStartLocal: null, shiftEndLocal: null,
    },
    createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
  },
]
const labels: TaskLabel[] = [
  { id: 'lbl-1', companyId: company.id, name: 'frontend', slug: 'frontend', color: '#1d5d7a' },
  { id: 'lbl-2', companyId: company.id, name: 'urgent', slug: 'urgent', color: '#9b3f2b' },
]

beforeEach(() => {
  window.localStorage.clear()
  window.history.replaceState(null, '', '/companies/comp-1/tasks')
})

it('creates a human-assigned task with acceptance criteria and a newly created label', async () => {
  const user = userEvent.setup()
  const postedBodies: Record<string, unknown>[] = []
  vi.mocked(fetch).mockImplementation(async (input, options) => {
    const url = String(input)
    if (url.endsWith('/docs')) return Response.json([])
    if (url.endsWith('/task-labels') && options?.method === 'POST') {
      return Response.json({ id: 'lbl-new', companyId: company.id, name: 'security', slug: 'security', color: '#245c43' }, { status: 201 })
    }
    if (url.endsWith('/tasks') && options?.method === 'POST') {
      const body = JSON.parse(String(options.body)) as Record<string, unknown>
      postedBodies.push(body)
      return Response.json({ id: 'task-new', companyId: company.id, issueKey: 'SW-9', ...body }, { status: 201 })
    }
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(
    <NewTaskDialog
      token="fixture"
      companyId={company.id}
      agents={agents}
      members={members}
      labels={labels}
      profile={profile}
      onClose={() => {}}
      onSaved={() => {}}
    />,
  )

  await user.type(screen.getByLabelText('Title'), 'Review security policy')
  fireEvent.change(screen.getByLabelText(/Acceptance criteria/), { target: { value: '- [ ] Verify role checks\n- [ ] Check audit log' } })
  await user.selectOptions(screen.getByLabelText('Assignee'), 'USER:user-1')
  expect(screen.getByText(/Assigned to a person/)).toBeVisible()

  await user.click(screen.getByRole('button', { name: '+ New label' }))
  await user.type(screen.getByLabelText('Label name'), 'security')
  await user.click(screen.getByRole('button', { name: 'Save label' }))
  expect(await screen.findByText('security')).toBeVisible()

  await user.click(screen.getByRole('button', { name: 'Create task' }))
  await waitFor(() => expect(postedBodies).toHaveLength(1))
  expect(postedBodies[0]).toMatchObject({
    title: 'Review security policy',
    assigneeType: 'USER',
    assigneeUserId: 'user-1',
    assignedAgentId: null,
    acceptanceCriteria: '- [ ] Verify role checks\n- [ ] Check audit log',
    labelIds: ['lbl-new'],
  })
})

it('shows human-assignment run guard, manages participants, marks read, and renders stale contract + activity timeline', async () => {
  const user = userEvent.setup()
  let readCalls = 0
  let unreadToggleCalls = 0
  let currentTask: TaskDetail = {
    id: 'task-1',
    companyId: company.id,
    issueKey: 'SW-12',
    title: 'Audit onboarding copy',
    status: 'IN_REVIEW',
    priority: 'HIGH',
    assigneeType: 'USER',
    assigneeUserId: 'user-1',
    assigneeUserName: 'Alice',
    assignedAgentId: null,
    assignedAgentName: null,
    activeRunId: null,
    activeRunStatus: null,
    createdByType: 'AGENT',
    createdByAgentId: 'agent-1',
    createdByLabel: 'Scout',
    hasUnreadUpdates: true,
    labels: [labels[0]],
    contractVersion: 3,
    latestRunContractVersion: 2,
    isContractStale: true,
    version: 5,
    description: 'Check every CTA.',
    acceptanceCriteria: '- [ ] Plain copy only\n- [x] Verify mobile sizing',
    goalSnapshot: 'Ship Phase 1',
    linkedDocIds: [],
    latestReportText: 'Drafted review notes.',
    latestReportRunId: 'run-9',
    latestReportSource: 'CONNECTED_RUN',
    participants: [
      { id: 'part-1', participantType: 'AGENT', userId: null, agentId: 'agent-1', displayName: 'Scout', role: 'COLLABORATOR' },
    ],
    createdAt: '2026-12-01T08:00:00Z',
    updatedAt: '2026-12-01T09:00:00Z',
  }

  const activityItems: TaskActivityItem[] = [
    {
      id: 'act-2', seq: 2, actorType: 'USER', actorUserId: 'user-1', actorAgentId: null, actorDisplayName: 'Alice',
      runId: null, actionCode: 'task.updated', summary: 'updated fields',
      changes: [{ field: 'status', from: 'TODO', to: 'IN_REVIEW', fromLabel: 'Todo', toLabel: 'In review' }],
      createdAt: '2026-12-01T08:30:00Z',
    },
  ]
  const olderItems: TaskActivityItem[] = [
    {
      id: 'act-1', seq: 1, actorType: 'AGENT', actorUserId: null, actorAgentId: 'agent-1', actorDisplayName: 'Scout',
      runId: null, actionCode: 'task.created', summary: 'created SW-12',
      changes: [],
      createdAt: '2026-12-01T08:00:00Z',
    },
  ]
  const revisions: TaskContractRevision[] = [
    { id: 'rev-1', version: 1, title: 'Audit onboarding copy', description: 'Check CTA.', acceptanceCriteria: '- [ ] Plain copy only', linkedDocIds: [], authorType: 'AGENT', authorLabel: 'Scout', createdAt: '2026-12-01T08:00:00Z' },
    { id: 'rev-2', version: 2, title: 'Audit onboarding copy', description: 'Check every CTA.', acceptanceCriteria: '- [ ] Plain copy only\n- [x] Verify mobile sizing', linkedDocIds: [], authorType: 'USER', authorLabel: 'Alice', createdAt: '2026-12-01T08:20:00Z' },
  ]

  vi.mocked(fetch).mockImplementation(async (input, options) => {
    const url = String(input)
    if (url.endsWith('/tasks/task-1') && !options?.method) return Response.json(currentTask)
    if (url.endsWith('/tasks/task-1') && options?.method === 'PATCH') {
      const body = JSON.parse(String(options.body)) as { status?: TaskDetail['status'] }
      currentTask = { ...currentTask, status: body.status ?? currentTask.status, version: (currentTask.version ?? 5) + 1 }
      return Response.json(currentTask)
    }
    if (url.endsWith('/tasks/task-1/read') && options?.method === 'POST') {
      readCalls += 1
      return new Response(null, { status: 204 })
    }
    if (url.endsWith('/tasks/task-1/read') && options?.method === 'DELETE') {
      unreadToggleCalls += 1
      return new Response(null, { status: 204 })
    }
    if (url.endsWith('/tasks/task-1/participants') && options?.method === 'POST') {
      const next = { id: 'part-2', participantType: 'USER' as const, userId: 'user-2', agentId: null, displayName: 'Bob', role: 'REVIEWER' as const }
      currentTask = { ...currentTask, participants: [...(currentTask.participants ?? []), next] }
      return Response.json(next, { status: 201 })
    }
    if (url.endsWith('/tasks/task-1/participants/part-1') && options?.method === 'DELETE') {
      currentTask = { ...currentTask, participants: (currentTask.participants ?? []).filter((p) => p.id !== 'part-1') }
      return new Response(null, { status: 204 })
    }
    if (url.includes('/tasks/task-1/timeline')) return new Response(null, { status: 404 })
    if (url.includes('/tasks/task-1/clarifications')) return new Response(null, { status: 404 })
    if (url.includes('/tasks/task-1/activity')) {
      if (url.includes('beforeSeq=2')) return Response.json({ items: olderItems, hasMore: false, nextBeforeSeq: null })
      return Response.json({ items: activityItems, hasMore: true, nextBeforeSeq: 2 })
    }
    if (url.endsWith('/tasks/task-1/contract-revisions')) return Response.json(revisions)
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json(labels)
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-1" />)

  expect(await screen.findByRole('heading', { name: 'Audit onboarding copy' })).toBeVisible()
  expect(screen.getByText(/Created by Scout \(Agent\)/)).toBeVisible()
  expect(screen.getByText('Assigned to Alice. Reassign to an active agent to run automatically.')).toBeVisible()
  expect(screen.getByRole('button', { name: 'Start run' })).toBeDisabled()
  expect(screen.getByText(/Task requirements were updated to v3 after the latest run started on v2/)).toBeVisible()
  expect(screen.getByText('Plain copy only')).toBeVisible()

  await waitFor(() => expect(readCalls).toBe(1))
  await user.click(screen.getByRole('button', { name: 'Mark unread' }))
  await waitFor(() => expect(unreadToggleCalls).toBe(1))

  // Inspect contract history modal
  await user.click(screen.getByRole('button', { name: 'Contract v3' }))
  const dialog = await screen.findByRole('dialog', { name: 'Acceptance contract history' })
  expect(within(dialog).getByText('Contract v2')).toBeVisible()
  expect(within(dialog).getByText('Check every CTA.')).toBeVisible()
  await user.click(within(dialog).getByRole('button', { name: 'Close' }))

  // Activity timeline + pagination inside Task blackboard
  const activitySection = screen.getByRole('region', { name: 'Task blackboard' })
  expect(within(activitySection).getByText('Todo')).toBeVisible()
  expect(within(activitySection).getByText('In review')).toBeVisible()
  await user.click(within(activitySection).getByRole('button', { name: 'Load older activity' }))
  expect(await within(activitySection).findByText('created SW-12')).toBeVisible()

  // Participants add & remove
  const sidebar = screen.getByRole('complementary', { name: 'People and agents' })
  await user.selectOptions(within(sidebar).getByLabelText('Role'), 'REVIEWER')
  await user.selectOptions(within(sidebar).getByLabelText('Person or agent'), 'USER:user-2')
  await user.click(within(sidebar).getByRole('button', { name: 'Add participant' }))
  expect(await within(sidebar).findByRole('button', { name: 'Remove Bob from Reviewers' })).toBeVisible()

  await user.click(within(sidebar).getByRole('button', { name: 'Remove Scout from Collaborators' }))
  await waitFor(() => expect(within(sidebar).queryByText('Remove Scout from Collaborators')).toBeNull())
})

it('filters tasks, switches between List and Board views, and surfaces 409 optimistic concurrency reload', async () => {
  const user = userEvent.setup()
  const taskList: TaskSummary[] = [
    {
      id: 't-1', companyId: company.id, issueKey: 'SW-1', title: 'Fix header wrap', status: 'TODO', priority: 'HIGH',
      assigneeType: 'AGENT', assignedAgentId: 'agent-1', assignedAgentName: 'Scout',
      activeRunId: null, activeRunStatus: null, createdByType: 'USER', createdByLabel: 'Alice',
      hasUnreadUpdates: true, labels: [labels[0]], contractVersion: 2, version: 3, updatedAt: '2026-12-01T08:00:00Z',
    },
    {
      id: 't-2', companyId: company.id, issueKey: 'SW-2', title: 'Write release notes', status: 'BACKLOG', priority: 'LOW',
      assigneeType: 'NONE', assignedAgentId: null, assignedAgentName: null,
      activeRunId: null, activeRunStatus: null, createdByType: 'AGENT', createdByLabel: 'Scout',
      hasUnreadUpdates: false, labels: [labels[1]], contractVersion: 1, version: 1, updatedAt: '2026-12-01T07:00:00Z',
    },
  ]
  const seenUrls: string[] = []
  let patchAttempt = 0

  vi.mocked(fetch).mockImplementation(async (input, options) => {
    const url = String(input)
    seenUrls.push(url)
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json(labels)
    if (url.includes('/tasks/t-1') && options?.method === 'PATCH') {
      patchAttempt += 1
      if (patchAttempt === 1) {
        return Response.json({ code: 'VERSION_CONFLICT', message: 'Stale version' }, { status: 409 })
      }
      const body = JSON.parse(String(options.body)) as { status: TaskSummary['status'] }
      return Response.json({ ...taskList[0], status: body.status, version: 4 })
    }
    if (url.includes('/tasks')) return Response.json(taskList)
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} />)

  expect(await screen.findByText('Fix header wrap')).toBeVisible()
  expect(screen.getByLabelText('Unread updates')).toBeVisible()
  expect(within(screen.getAllByRole('list', { name: 'Task labels' })[0]).getByText('frontend')).toBeVisible()

  // Filter by Unread
  await user.click(screen.getByRole('button', { name: 'Unread' }))
  await waitFor(() => expect(seenUrls.some((u) => u.includes('unreadOnly=true'))).toBe(true))
  expect(screen.queryByText('Write release notes')).toBeNull()

  // Clear filters and switch to Board view
  await user.click(screen.getByRole('button', { name: 'Clear filters' }))
  expect(await screen.findByText('Write release notes')).toBeVisible()

  await user.click(screen.getByRole('button', { name: 'Board' }))
  const board = await screen.findByRole('region', { name: 'Task status board' })
  expect(within(board).getByRole('heading', { name: 'Backlog' })).toBeVisible()
  expect(within(board).getByRole('heading', { name: 'In review' })).toBeVisible()

  // Trigger 409 version conflict on status change
  await user.selectOptions(within(board).getByLabelText('Status for SW-1'), 'IN_PROGRESS')
  expect(await screen.findByText(/SW-1 was updated in another session/)).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Reload tasks' }))
})

it('prompts to reload the latest task when editing hits a 409 version conflict', async () => {
  const user = userEvent.setup()
  const baseTask: TaskDetail = {
    id: 't-edit', companyId: company.id, issueKey: 'SW-5', title: 'Initial title', status: 'TODO', priority: 'MEDIUM',
    assigneeType: 'AGENT', assignedAgentId: 'agent-1', assignedAgentName: 'Scout', activeRunId: null, activeRunStatus: null,
    createdByType: 'USER', createdByLabel: 'Alice', description: 'Original', acceptanceCriteria: '', goalSnapshot: null,
    linkedDocIds: [], latestReportText: null, latestReportRunId: null, latestReportSource: null, version: 2,
    createdAt: '2026-12-01T08:00:00Z', updatedAt: '2026-12-01T08:00:00Z',
  }
  const latestTask: TaskDetail = { ...baseTask, title: 'Updated externally', version: 3 }
  const patchPayloads: Record<string, unknown>[] = []

  vi.mocked(fetch).mockImplementation(async (input, options) => {
    const url = String(input)
    if (url.endsWith('/docs')) return Response.json([])
    if (url.endsWith('/tasks/t-edit') && options?.method === 'PATCH') {
      patchPayloads.push(JSON.parse(String(options.body)) as Record<string, unknown>)
      return Response.json({ code: 'VERSION_CONFLICT', message: 'Task changed', details: { currentVersion: 3 } }, { status: 409 })
    }
    if (url.endsWith('/tasks/t-edit')) return Response.json(latestTask)
    throw new Error(`Unhandled URL: ${url}`)
  })

  const onReloadTask = vi.fn()
  render(
    <NewTaskDialog
      token="fixture"
      companyId={company.id}
      agents={agents}
      members={members}
      labels={labels}
      profile={profile}
      task={baseTask}
      onReloadTask={onReloadTask}
      onClose={() => {}}
      onSaved={() => {}}
    />,
  )

  await user.click(screen.getByRole('button', { name: 'Save task' }))
  await waitFor(() => expect(patchPayloads).toHaveLength(1))
  expect(patchPayloads[0]).toMatchObject({ expectedVersion: 2 })
  expect(await screen.findByText(/updated elsewhere while you were editing/i)).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Reload latest task' }))
  await waitFor(() => expect(onReloadTask).toHaveBeenCalledWith(latestTask))
})

it('preserves backend ?q= matches on description and diffs customFields in contract revisions', async () => {
  const user = userEvent.setup()
  const tasksMatchingDescription: TaskSummary[] = [
    {
      id: 't-desc', companyId: company.id, issueKey: 'SW-77', title: 'Rotate signing keys', status: 'TODO',
      priority: 'MEDIUM', assigneeType: 'NONE', assignedAgentId: null, assignedAgentName: null,
      activeRunId: null, activeRunStatus: null, createdByType: 'USER', createdByLabel: 'Alice',
      contractVersion: 2, version: 1, updatedAt: '2026-12-01T08:00:00Z',
    },
  ]
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json(labels)
    if (url.endsWith('/task-types')) return Response.json([])
    if (url.endsWith('/tasks/radar')) return Response.json({ needsInputCount: 0, assignedToMeCount: 0 })
    if (url.includes('/tasks')) return Response.json(tasksMatchingDescription)
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} />)
  expect(await screen.findByText('Rotate signing keys')).toBeVisible()

  await user.type(screen.getByRole('searchbox', { name: 'Search' }), 'jwks')
  expect(await screen.findByText('Rotate signing keys')).toBeVisible()

  const prevRev: TaskContractRevision = {
    id: 'r1', version: 1, title: 'Rotate', description: null, acceptanceCriteria: null,
    linkedDocIds: [], customFields: { severity: 'LOW' }, authorType: 'USER', authorLabel: 'Alice', createdAt: '2026-12-01T08:00:00Z',
  }
  const nextRev: TaskContractRevision = {
    ...prevRev, id: 'r2', version: 2, customFields: { severity: 'HIGH' }, createdAt: '2026-12-01T09:00:00Z',
  }
  expect(computeContractFieldDiffs(prevRev, nextRev)).toEqual([
    { field: 'Custom field · Severity', before: 'LOW', after: 'HIGH' },
  ])
})
