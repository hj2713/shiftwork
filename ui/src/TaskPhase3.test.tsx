import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { AgentWorkspace } from './AgentWorkspace'
import { ApprovalsWorkspace } from './CompanyGovernance'
import { TaskWorkspace } from './TaskWorkspace'
import type { Agent, ApprovalRequest, Company, CompanyMember, Profile, TaskDetail, TaskRelation, TaskSummary } from './types'

const company: Company = {
  id: 'comp-1',
  name: 'Northstar Ops',
  goal: 'Ship autonomous workflows safely',
  createdAt: '2026-12-01T00:00:00Z',
}

const profile: Profile = {
  id: 'user-1',
  email: 'alice@shiftwork.local',
  displayName: 'Alice',
  projectType: 'SOFTWARE',
  workStyle: 'PLAN_AHEAD',
  onboardingCompleted: true,
  activity: null,
}

const members: CompanyMember[] = [
  { userId: 'user-1', displayName: 'Alice', email: 'alice@shiftwork.local', role: 'OWNER' },
]

const agents: Agent[] = [
  {
    id: 'agent-1',
    companyId: company.id,
    name: 'Scout',
    jobTitle: 'Researcher',
    roleType: 'RESEARCHER',
    description: 'Investigates incidents',
    status: 'ACTIVE',
    isLead: false,
    characterVersion: 'v1',
    paletteId: 'amber',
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
      taskCreationMode: 'PROPOSE_APPROVAL',
      canAssignToAgents: true,
      canAssignToHumans: false,
      maxTasksPerRun: 5,
      maxTasksPerHour: 20,
      maxAgentHierarchyDepth: 2,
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

afterEach(() => {
  window.localStorage.clear()
})

describe('Shiftwork Tasks Phase 3', () => {
  it('configures agent task-creation allowances and surfaces pending proposal banner', async () => {
    const user = userEvent.setup()
    let currentAgent = agents[0]
    let savedPermissions: unknown = null

    const approvals: ApprovalRequest[] = [
      {
        id: 'apr-1',
        companyId: company.id,
        agentId: 'agent-1',
        agentName: 'Scout',
        taskId: null,
        runId: 'run-9',
        actionKind: 'CREATE_TASK',
        summary: 'Propose follow-up audit task',
        payloadDiffJson: { title: 'Audit webhook retries', priority: 'HIGH' },
        riskTier: 'LOW',
        status: 'PENDING',
        requestedAt: '2026-12-01T09:00:00Z',
        decidedByLabel: null,
        decidedAt: null,
      },
    ]

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/agents/agent-1') && options?.method === 'PATCH') {
        const body = JSON.parse(String(options.body)) as { permissions: Agent['permissions'] }
        savedPermissions = body.permissions
        currentAgent = { ...currentAgent, permissions: body.permissions, updatedAt: '2026-12-01T10:00:00Z' }
        return Response.json(currentAgent)
      }
      if (url.endsWith('/agents/agent-1')) return Response.json(currentAgent)
      if (url.includes('/approvals')) return Response.json(approvals)
      if (url.includes('/tool-grants')) return Response.json([])
      if (url.includes('/tools/connections')) return Response.json([])
      return Response.json([])
    })

    render(
      <AgentWorkspace
        token="fixture"
        company={company}
        agentId="agent-1"
        tab="permissions"
        onVisit={() => {}}
        onList={() => {}}
        onMissing={() => {}}
      />,
    )

    const reviewLink = await screen.findByRole('link', { name: 'Review proposals' })
    expect(reviewLink.closest('[role="status"]')).toHaveTextContent('Scout has 1 pending task proposal awaiting approval.')

    await user.click(screen.getByRole('radio', { name: /Create directly/i }))
    await user.click(screen.getByRole('checkbox', { name: 'Can assign tasks to humans' }))
    const perRunInput = screen.getByLabelText('Max tasks per run')
    await user.clear(perRunInput)
    await user.type(perRunInput, '8')
    const perHourInput = screen.getByLabelText('Max tasks per hour')
    await user.clear(perHourInput)
    await user.type(perHourInput, '30')

    await user.click(screen.getByRole('button', { name: 'Save permissions' }))
    await waitFor(() => expect(savedPermissions).toMatchObject({
      taskCreationMode: 'DIRECT',
      canCreateTasks: true,
      canAssignToAgents: true,
      canAssignTasksWithinCompany: true,
      canAssignToHumans: true,
      maxTasksPerRun: 8,
      maxTasksPerHour: 30,
    }))
  })

  it('renders rich CREATE_TASK proposals in Approvals Inbox and supports Approve & create', async () => {
    const user = userEvent.setup()
    let decided = ''

    const proposal: ApprovalRequest = {
      id: 'apr-task-1',
      companyId: company.id,
      agentId: 'agent-1',
      agentName: 'Scout',
      taskId: null,
      runId: 'run-42',
      actionKind: 'CREATE_TASK',
      summary: 'Create subtask for Redis connection pool fix',
      payloadDiffJson: {
        title: 'Tune Redis idle timeout',
        description: 'Avoid stale socket errors during overnight heartbeats.',
        priority: 'HIGH',
        parentTaskId: 'task-root',
        parentIssueKey: 'SW-10',
        assignedAgentName: 'Scout',
        acceptanceCriteria: 'No idle socket timeout in 24h canary run',
      },
      riskTier: 'LOW',
      status: 'PENDING',
      requestedAt: '2026-12-01T09:15:00Z',
      decidedByLabel: null,
      decidedAt: null,
    }

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/approvals/apr-task-1/decide') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as { decision: string }
        decided = body.decision
        return Response.json({})
      }
      if (url.includes('/approvals')) return Response.json(decided ? [] : [proposal])
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<ApprovalsWorkspace token="fixture" companyId={company.id} />)

    expect(await screen.findByText('Tune Redis idle timeout')).toBeVisible()
    expect(screen.getByText('Parent: SW-10')).toBeVisible()
    expect(screen.getByText('Assignee: Scout (Agent)')).toBeVisible()

    await user.click(screen.getByRole('button', { name: 'Approve & create' }))
    await user.click(screen.getByRole('button', { name: 'Confirm & create' }))

    await waitFor(() => expect(decided).toBe('APPROVED'))
    expect(await screen.findByText('Request approved.')).toBeVisible()
  })

  it('renders parent breadcrumbs, subtasks progress, dependency links, and disables Start run when blocked', async () => {
    const user = userEvent.setup()
    const createdPayloads: unknown[] = []
    const relationPayloads: unknown[] = []

    const taskDetail: TaskDetail = {
      id: 'task-14',
      companyId: company.id,
      issueKey: 'SW-14',
      title: 'Deploy v2 router rules',
      status: 'IN_REVIEW',
      priority: 'HIGH',
      assigneeType: 'AGENT',
      assignedAgentId: 'agent-1',
      assignedAgentName: 'Scout',
      activeRunId: null,
      activeRunStatus: null,
      createdByType: 'AGENT',
      createdByAgentId: 'agent-1',
      createdByRunId: 'run-77',
      createdByLabel: 'Scout',
      parentTaskId: 'task-10',
      parentIssueKey: 'SW-10',
      parentTitle: 'Platform Rollout',
      hierarchyDepth: 1,
      subtaskCount: 2,
      completedSubtaskCount: 1,
      blockingTaskKeys: ['SW-11'],
      unfinishedBlockerCount: 1,
      description: 'Apply updated canary routes.',
      acceptanceCriteria: '- [ ] Canary healthy',
      goalSnapshot: null,
      linkedDocIds: [],
      latestReportText: 'Verification complete.',
      latestReportRunId: null,
      latestReportSource: 'CONNECTED_RUN',
      contractVersion: 1,
      version: 2,
      createdAt: '2026-12-01T08:00:00Z',
      updatedAt: '2026-12-01T09:00:00Z',
    }

    const subtasks: TaskSummary[] = [
      {
        id: 'task-14a',
        companyId: company.id,
        issueKey: 'SW-14a',
        title: 'Validate schema',
        status: 'DONE',
        priority: 'MEDIUM',
        assignedAgentId: 'agent-1',
        assignedAgentName: 'Scout',
        activeRunId: null,
        activeRunStatus: null,
        updatedAt: '2026-12-01T08:20:00Z',
      },
      {
        id: 'task-14b',
        companyId: company.id,
        issueKey: 'SW-14b',
        title: 'Run smoke tests',
        status: 'TODO',
        priority: 'HIGH',
        assignedAgentId: null,
        assignedAgentName: null,
        activeRunId: null,
        activeRunStatus: null,
        updatedAt: '2026-12-01T08:30:00Z',
      },
    ]

    let relations: TaskRelation[] = [
      {
        id: 'rel-1',
        companyId: company.id,
        sourceTaskId: 'task-11',
        sourceTaskKey: 'SW-11',
        sourceTaskTitle: 'Provision edge certs',
        sourceTaskStatus: 'IN_PROGRESS',
        targetTaskId: 'task-14',
        targetTaskKey: 'SW-14',
        targetTaskTitle: 'Deploy v2 router rules',
        targetTaskStatus: 'IN_REVIEW',
        relationType: 'BLOCKS',
        createdAt: '2026-12-01T08:05:00Z',
      },
      {
        id: 'rel-2',
        companyId: company.id,
        sourceTaskId: 'task-14',
        sourceTaskKey: 'SW-14',
        sourceTaskTitle: 'Deploy v2 router rules',
        sourceTaskStatus: 'IN_REVIEW',
        targetTaskId: 'task-16',
        targetTaskKey: 'SW-16',
        targetTaskTitle: 'Enable public traffic',
        targetTaskStatus: 'TODO',
        relationType: 'BLOCKS',
        createdAt: '2026-12-01T08:06:00Z',
      },
    ]

    const companyTasks: TaskSummary[] = [
      taskDetail,
      ...subtasks,
      {
        id: 'task-15',
        companyId: company.id,
        issueKey: 'SW-15',
        title: 'Related observability dash',
        status: 'TODO',
        priority: 'LOW',
        assignedAgentId: null,
        assignedAgentName: null,
        activeRunId: null,
        activeRunStatus: null,
        updatedAt: '2026-12-01T08:00:00Z',
      },
    ]

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/tasks/task-14') && options?.method === 'PATCH') {
        const body = JSON.parse(String(options.body)) as { status?: string }
        if (body.status === 'DONE') {
          return Response.json({
            ...taskDetail,
            status: 'DONE',
            unblockedTasks: [{ id: 'task-16', issueKey: 'SW-16', title: 'Enable public traffic' }],
          })
        }
        return Response.json(taskDetail)
      }
      if (url.endsWith('/tasks/task-14')) return Response.json(taskDetail)
      if (url.endsWith('/tasks/task-14/subtasks')) return Response.json(subtasks)
      if (url.endsWith('/tasks/task-14/relations') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as { sourceTaskId: string; targetTaskId: string; relationType: TaskRelation['relationType'] }
        relationPayloads.push(body)
        const created: TaskRelation = {
          id: 'rel-3',
          companyId: company.id,
          sourceTaskId: body.sourceTaskId,
          sourceTaskKey: 'SW-14',
          sourceTaskTitle: 'Deploy v2 router rules',
          sourceTaskStatus: 'IN_REVIEW',
          targetTaskId: body.targetTaskId,
          targetTaskKey: 'SW-15',
          targetTaskTitle: 'Related observability dash',
          targetTaskStatus: 'TODO',
          relationType: body.relationType,
          createdAt: '2026-12-01T09:10:00Z',
        }
        relations = [...relations, created]
        return Response.json(created, { status: 201 })
      }
      if (url.endsWith('/tasks/task-14/relations')) return Response.json(relations)
      if (url.endsWith('/tasks/task-14/clarifications')) return Response.json([])
      if (url.includes('/tasks/task-14/timeline')) return Response.json({ threadId: null, items: [], hasMore: false, nextBeforeSeq: null })
      if (url.endsWith('/tasks') && options?.method === 'POST') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        createdPayloads.push(body)
        return Response.json({ ...taskDetail, id: 'task-new', issueKey: 'SW-17', ...body }, { status: 201 })
      }
      if (url.endsWith('/tasks')) return Response.json(companyTasks)
      if (url.endsWith('/agents/agent-1')) return Response.json(agents[0])
      if (url.endsWith('/agents')) return Response.json(agents)
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/docs')) return Response.json([])
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-14" />)

    // Hierarchy breadcrumb and agent run attribution
    const breadcrumbs = await screen.findByRole('navigation', { name: 'Task hierarchy' })
    expect(within(breadcrumbs).getByText('SW-10 Platform Rollout')).toBeVisible()
    expect(screen.getByRole('link', { name: 'Run #run-77' })).toBeVisible()

    // Start run disabled due to unresolved SW-11 blocker
    expect(screen.getByRole('button', { name: 'Start run' })).toBeDisabled()
    expect(screen.getByText(/Finish blocking tasks before starting a run/)).toBeVisible()

    // Subtasks progress
    const subtasksRegion = screen.getByRole('region', { name: 'Subtasks' })
    expect(within(subtasksRegion).getByText('1/2 done')).toBeVisible()
    expect(within(subtasksRegion).getByText('Validate schema')).toBeVisible()

    // Create subtask carries parentTaskId
    await user.click(within(subtasksRegion).getByRole('button', { name: '+ Add subtask' }))
    const dialog = await screen.findByRole('dialog', { name: 'New subtask under SW-14' })
    await user.type(within(dialog).getByLabelText('Title'), 'Verify canary rollback')
    await user.click(within(dialog).getByRole('button', { name: 'Create task' }))
    await waitFor(() => expect(createdPayloads).toHaveLength(1))
    expect(createdPayloads[0]).toMatchObject({
      title: 'Verify canary rollback',
      parentTaskId: 'task-14',
    })

    // Add dependency link
    const depsRegion = screen.getByRole('region', { name: 'Dependencies & links' })
    await user.click(within(depsRegion).getByRole('button', { name: '+ Add link' }))
    await user.selectOptions(within(depsRegion).getByLabelText('Relationship'), 'RELATES_TO')
    await user.selectOptions(within(depsRegion).getByLabelText('Task'), 'task-15')
    await user.click(within(depsRegion).getByRole('button', { name: 'Save link' }))
    await waitFor(() => expect(relationPayloads).toHaveLength(1))
    expect(relationPayloads[0]).toEqual({
      sourceTaskId: 'task-14',
      targetTaskId: 'task-15',
      relationType: 'RELATES_TO',
      direction: 'OUTGOING',
    })

    // Accept result -> announces downstream unblocked task SW-16
    await user.click(screen.getByRole('button', { name: 'Accept result' }))
    expect(await screen.findByText('Completing SW-14 unblocked SW-16.')).toBeVisible()
  })

  it('splits Ready Queue into Ready & Unassigned, Ready & Assigned, and Blocked, and guards Board IN_PROGRESS moves', async () => {
    const user = userEvent.setup()
    let patchCalls = 0

    let tasksList: TaskSummary[] = [
      {
        id: 't-unassigned',
        companyId: company.id,
        issueKey: 'SW-20',
        title: 'Investigate queue spike',
        status: 'TODO',
        priority: 'URGENT',
        assignedAgentId: null,
        assignedAgentName: null,
        activeRunId: null,
        activeRunStatus: null,
        isReady: true,
        updatedAt: '2026-12-01T09:00:00Z',
      },
      {
        id: 't-assigned',
        companyId: company.id,
        issueKey: 'SW-21',
        title: 'Write release summary',
        status: 'TODO',
        priority: 'MEDIUM',
        assigneeType: 'AGENT',
        assignedAgentId: 'agent-1',
        assignedAgentName: 'Scout',
        activeRunId: null,
        activeRunStatus: null,
        isReady: true,
        updatedAt: '2026-12-01T09:00:00Z',
      },
      {
        id: 't-blocked-dep',
        companyId: company.id,
        issueKey: 'SW-22',
        title: 'Roll out gateway upgrade',
        status: 'TODO',
        priority: 'HIGH',
        assigneeType: 'AGENT',
        assignedAgentId: 'agent-1',
        assignedAgentName: 'Scout',
        activeRunId: null,
        activeRunStatus: null,
        unresolvedBlockerCount: 1,
        blockingTaskKeys: ['SW-10'],
        readyToWork: false,
        updatedAt: '2026-12-01T09:00:00Z',
      },
      {
        id: 't-server-guarded',
        companyId: company.id,
        issueKey: 'SW-23',
        title: 'Server-guarded downstream rollout',
        status: 'TODO',
        priority: 'HIGH',
        assigneeType: 'AGENT',
        assignedAgentId: 'agent-1',
        assignedAgentName: 'Scout',
        activeRunId: null,
        activeRunStatus: null,
        readyToWork: false,
        updatedAt: '2026-12-01T09:00:00Z',
      },
    ]

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/agents')) return Response.json(agents)
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/tasks/radar')) {
        return Response.json({ needsInputCount: 0, assignedToMeCount: 0, readyCount: 2 })
      }
      if (url.endsWith('/tasks/t-server-guarded') && options?.method === 'PATCH') {
        return Response.json({
          error: {
            code: 'BLOCKED_BY_DEPENDENCIES',
            message: 'Blocked by prerequisites',
            details: { blockingTaskKeys: ['SW-10'] },
          },
        }, { status: 422 })
      }
      if (url.endsWith('/tasks/t-unassigned') && options?.method === 'PATCH') {
        patchCalls += 1
        const body = JSON.parse(String(options.body)) as { assignedAgentId?: string }
        const updated: TaskSummary = {
          ...tasksList[0],
          assigneeType: 'AGENT',
          assignedAgentId: body.assignedAgentId ?? 'agent-1',
          assignedAgentName: 'Scout',
        }
        tasksList = [updated, ...tasksList.slice(1)]
        return Response.json(updated)
      }
      if (url.includes('/tasks')) return Response.json(tasksList)
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<TaskWorkspace token="fixture" company={company} profile={profile} />)

    await user.click(await screen.findByRole('button', { name: /Ready/ }))

    const unassignedSection = await screen.findByRole('region', { name: 'Ready & Unassigned' })
    expect(within(unassignedSection).getByText('Investigate queue spike')).toBeVisible()

    const assignedSection = screen.getByRole('region', { name: 'Ready & Assigned' })
    expect(within(assignedSection).getByText('Write release summary')).toBeVisible()

    const blockedSection = screen.getByRole('region', { name: 'Blocked by Dependencies' })
    expect(within(blockedSection).getByText('Roll out gateway upgrade')).toBeVisible()
    expect(within(blockedSection).getByText('SW-10')).toBeVisible()

    // Assign directly from Ready & Unassigned -> moves task into Ready & Assigned
    await user.selectOptions(within(unassignedSection).getByLabelText('Assign SW-20'), 'AGENT:agent-1')
    await waitFor(() => expect(patchCalls).toBe(1))
    expect(within(assignedSection).getByText('Investigate queue spike')).toBeVisible()

    // Switch to Board view and attempt to move SW-22 (client-guarded) and SW-23 (422 server-guarded) to In Progress
    await user.click(screen.getByRole('button', { name: 'Board' }))
    await user.selectOptions(await screen.findByLabelText('Status for SW-22'), 'IN_PROGRESS')
    expect(await screen.findByRole('alert')).toHaveTextContent('Cannot move SW-22 to In Progress until SW-10 is Done.')

    await user.selectOptions(screen.getByLabelText('Status for SW-23'), 'IN_PROGRESS')
    expect(await screen.findByRole('alert')).toHaveTextContent('Cannot move SW-23 to In Progress until SW-10 finish.')
  })

  it('surfaces unresolvedBlockerCount without blockingTaskKeys and opens TaskGateModal on Ready assign 422', async () => {
    const user = userEvent.setup()
    let gatePatched = false
    let taskRow: TaskSummary = {
      id: 't-count-only',
      companyId: company.id,
      issueKey: 'SW-31',
      title: 'Deploy analytics collector',
      status: 'BACKLOG',
      priority: 'HIGH',
      assigneeType: 'NONE',
      assignedAgentId: null,
      assignedAgentName: null,
      activeRunId: null,
      activeRunStatus: null,
      unresolvedBlockerCount: 2,
      readyToWork: false,
      version: 1,
      updatedAt: '2026-12-01T09:00:00Z',
    }
    const readyRow: TaskSummary = {
      id: 't-assign-gate',
      companyId: company.id,
      issueKey: 'SW-32',
      title: 'Prepare customer demo',
      status: 'TODO',
      priority: 'MEDIUM',
      assigneeType: 'NONE',
      assignedAgentId: null,
      assignedAgentName: null,
      activeRunId: null,
      activeRunStatus: null,
      readyToWork: true,
      version: 1,
      updatedAt: '2026-12-01T09:00:00Z',
    }

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/agents')) return Response.json(agents)
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/task-types')) return Response.json([])
      if (url.endsWith('/tasks/radar')) return Response.json({ needsInputCount: 0, assignedToMeCount: 0, readyCount: 1 })
      if (url.endsWith('/tasks/t-assign-gate') && (!options?.method || options.method === 'GET')) {
        return Response.json({
          ...readyRow, description: null, goalSnapshot: null, linkedDocIds: [],
          latestReportText: null, latestReportRunId: null, latestReportSource: null,
          createdByLabel: 'Alice', createdAt: '2026-12-01T09:00:00Z',
        })
      }
      if (url.endsWith('/tasks/t-assign-gate/triage-suggest')) {
        return new Response(null, { status: 404 })
      }
      if (url.endsWith('/tasks/t-assign-gate') && options?.method === 'PATCH') {
        const body = JSON.parse(String(options.body)) as Record<string, unknown>
        if (!body.acceptanceCriteria) {
          return Response.json({
            error: {
              code: 'MISSING_REQUIRED_FIELDS',
              message: 'Missing fields',
              details: { missingFields: [{ fieldKey: 'acceptanceCriteria', label: 'Acceptance criteria', fieldType: 'MARKDOWN' }] },
            },
          }, { status: 422 })
        }
        gatePatched = true
        return Response.json({
          ...readyRow,
          assigneeType: 'AGENT',
          assignedAgentId: 'agent-1',
          assignedAgentName: 'Scout',
          acceptanceCriteria: body.acceptanceCriteria,
          version: 2,
          description: null,
          goalSnapshot: null,
          linkedDocIds: [],
          latestReportText: null,
          latestReportRunId: null,
          latestReportSource: null,
          createdByLabel: 'Alice',
          createdAt: '2026-12-01T09:00:00Z',
        })
      }
      if (url.includes('/tasks')) return Response.json([taskRow, readyRow])
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<TaskWorkspace token="fixture" company={company} profile={profile} />)
    expect(await screen.findByText('Blocked by 2 blockers')).toBeVisible()

    await user.click(screen.getByRole('button', { name: 'Board' }))
    const board = await screen.findByRole('region', { name: 'Task status board' })
    expect(within(board).getByText('Blocked (2)')).toBeVisible()

    await user.click(screen.getByRole('button', { name: /Ready/ }))
    await user.selectOptions(await screen.findByLabelText('Assign SW-32'), 'AGENT:agent-1')

    const gate = await screen.findByRole('dialog', { name: 'Complete required fields' })
    await user.type(within(gate).getByLabelText(/Acceptance criteria/), 'Demo dry-run verified')
    await user.click(within(gate).getByRole('button', { name: 'Save & proceed' }))
    await waitFor(() => expect(gatePatched).toBe(true))
  })

  it('prevents moving a blocked task directly to DONE when unresolved blockers remain (MR-D06)', async () => {
    const user = userEvent.setup()
    let patchCalls = 0
    const blockedTask: TaskSummary = {
      id: 't-blocked-done',
      companyId: 'company',
      issueKey: 'SW-61',
      title: 'Publish changelog',
      status: 'IN_PROGRESS',
      priority: 'MEDIUM',
      assigneeType: 'AGENT',
      assignedAgentId: 'agent-1',
      assignedAgentName: 'Scout',
      activeRunId: null,
      activeRunStatus: null,
      unfinishedBlockerCount: 1,
      blockingTaskKeys: ['SW-60'],
      updatedAt: '2026-12-01T09:00:00Z',
    }
    const serverGuardedTask: TaskSummary = {
      id: 't-server-done',
      companyId: 'company',
      issueKey: 'SW-62',
      title: 'Archive release tag',
      status: 'IN_PROGRESS',
      priority: 'LOW',
      assigneeType: 'AGENT',
      assignedAgentId: 'agent-1',
      assignedAgentName: 'Scout',
      activeRunId: null,
      activeRunStatus: null,
      updatedAt: '2026-12-01T09:00:00Z',
    }

    vi.mocked(fetch).mockImplementation(async (input, options) => {
      const url = String(input)
      if (url.endsWith('/agents')) return Response.json(agents)
      if (url.endsWith('/members')) return Response.json(members)
      if (url.endsWith('/task-labels')) return Response.json([])
      if (url.endsWith('/tasks/radar')) return Response.json({ needsInputCount: 0, assignedToMeCount: 0, readyCount: 0 })
      if (url.endsWith('/tasks/t-server-done') && options?.method === 'PATCH') {
        return Response.json({
          error: {
            code: 'BLOCKED_BY_DEPENDENCIES',
            message: 'Blocked by prerequisites',
            details: { blockingTaskKeys: ['SW-60'] },
          },
        }, { status: 422 })
      }
      if (url.endsWith('/tasks/t-blocked-done') && options?.method === 'PATCH') {
        patchCalls += 1
        return Response.json(blockedTask)
      }
      if (url.includes('/tasks')) return Response.json([blockedTask, serverGuardedTask])
      throw new Error(`Unhandled URL: ${url}`)
    })

    render(<TaskWorkspace token="fixture" company={company} profile={profile} />)
    await user.click(await screen.findByRole('button', { name: 'Board' }))
    await user.selectOptions(await screen.findByLabelText('Status for SW-61'), 'DONE')
    expect(await screen.findByText('Cannot move SW-61 to Done until SW-60 is Done.')).toBeVisible()
    expect(patchCalls).toBe(0)

    await user.selectOptions(screen.getByLabelText('Status for SW-62'), 'DONE')
    expect(await screen.findByText('Cannot move SW-62 to Done until SW-60 finish.')).toBeVisible()
  })
})
