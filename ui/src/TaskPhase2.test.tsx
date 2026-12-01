import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'
import { ChatMarkdownLink } from './ChatMarkdown'
import { TaskClarificationCard } from './TaskClarificationCard'
import { TaskWorkspace } from './TaskWorkspace'
import { WorkspaceShell } from './WorkspaceShell'
import type {
  Agent, Company, CompanyMember, Profile, TaskBlackboardPage,
  TaskClarification, TaskDetail, TaskSummary,
} from './types'

const company: Company = { id: 'comp-1', name: 'Field Notes', goal: 'Ship Phase 2', createdAt: '2026-12-01T00:00:00Z' }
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
  {
    id: 'agent-2', companyId: company.id, name: 'Builder', jobTitle: 'Engineer', roleType: 'ENGINEER',
    description: null, status: 'PAUSED', isLead: false, characterVersion: '2', paletteId: 'p2',
    responsibleUserId: 'user-1', responsibleUserLabel: 'Alice', reportsToAgentId: null, reportsToAgentName: null,
    provider: 'ANTHROPIC', preferredAuthKind: null, connectionOverrideId: null, useResponsibleUserDefault: true,
    runnerId: null, modelId: null, thinkingEffort: 'AUTO', timeoutSec: 300, graceSec: 15,
    enabledCapabilities: [], permissions: {
      canPublishDocs: false, canEditDocs: true, canCreateTasks: false, canAssignTasksWithinCompany: false,
      canWebSearch: false, requireApprovalForExternalSend: false, requireApprovalForDocPublish: false, allowedEgressDomains: [],
    },
    heartbeat: {
      enabled: false, intervalSec: 300, cooldownSec: 60, wakeOnDemand: true, maxConcurrentRuns: 1,
      skipWhenNoActionableWork: true, timezone: null, shiftStartLocal: null, shiftEndLocal: null,
    },
    createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
  },
]

beforeEach(() => {
  window.localStorage.clear()
  window.history.replaceState(null, '', '/companies/comp-1/tasks')
})

it('renders unified blackboard, answers escalated clarifications, and triggers manual wake-now override', async () => {
  const user = userEvent.setup()
  const answerBodies: Record<string, unknown>[] = []
  const messageBodies: Record<string, unknown>[] = []
  let wakeNowCalls = 0

  let clarification: TaskClarification = {
    id: 'clar-1',
    taskId: 'task-2',
    requestedByType: 'AGENT',
    requestedByAgentId: 'agent-1',
    requestedByLabel: 'Scout',
    addresseeType: 'USER',
    addresseeUserId: 'user-1',
    addresseeLabel: 'Alice',
    resolverPolicy: 'HUMAN_ONLY',
    questionPayload: {
      prompt: 'Should we keep OAuth tokens scoped to workspace?',
      options: [{ label: 'Yes, workspace-scoped' }, { label: 'No, user-scoped' }],
      allowFreeText: true,
    },
    status: 'PENDING',
    escalatedFromAgentId: 'agent-2',
    escalatedFromAgentName: 'Builder',
    createdAt: '2026-12-01T08:30:00Z',
  }

  let taskDetail: TaskDetail = {
    id: 'task-2',
    companyId: company.id,
    issueKey: 'SW-20',
    title: 'Configure OAuth scope',
    status: 'BLOCKED',
    priority: 'HIGH',
    assigneeType: 'AGENT',
    assignedAgentId: 'agent-1',
    assignedAgentName: 'Scout',
    activeRunId: null,
    activeRunStatus: null,
    createdByType: 'USER',
    createdByLabel: 'Alice',
    threadId: 'thread-20',
    description: 'Clarify token boundary.',
    goalSnapshot: company.goal,
    linkedDocIds: [],
    latestReportText: null,
    latestReportRunId: null,
    latestReportSource: null,
    unblockDescriptor: {
      waitingOnType: 'USER',
      waitingOnUserId: 'user-1',
      waitingOnLabel: 'Alice',
      reasonCode: 'NEEDS_CLARIFICATION',
      nextAction: 'Confirm token scope to resume Scout.',
      escalatedFromAgentId: 'agent-2',
      escalatedFromAgentName: 'Builder',
    },
    createdAt: '2026-12-01T08:00:00Z',
    updatedAt: '2026-12-01T08:35:00Z',
  }

  const timelinePage: TaskBlackboardPage = {
    threadId: 'thread-20',
    wakeupStatus: { agentId: 'agent-1', agentName: 'Scout', noProgressStreak: 2, throttled: true,
      throttledUntil: new Date(Date.now() + 120_000).toISOString() },
    hasMore: false,
    nextBeforeSeq: null,
    items: [
      {
        id: 'act-1',
        kind: 'ACTIVITY',
        createdAt: '2026-12-01T08:05:00Z',
        activity: {
          id: 'a1', seq: 1, actorType: 'USER', actorUserId: 'user-1', actorAgentId: null, actorDisplayName: 'Alice',
          runId: null, actionCode: 'task.updated', summary: 'changed priority',
          changes: [{ field: 'priority', fromLabel: 'Medium', toLabel: 'High' }],
          createdAt: '2026-12-01T08:05:00Z',
        },
      },
      {
        id: 'msg-1',
        kind: 'MESSAGE',
        createdAt: '2026-12-01T08:15:00Z',
        message: {
          id: 'm1', threadId: 'thread-20', seq: 1, senderKind: 'AGENT', senderUserId: null, senderAgentId: 'agent-1',
          senderDisplayName: 'Scout', replyToMessageId: null, replyCount: 0, runId: 'run-1', hopDepth: 0,
          bodyText: 'Checked docs, need @Alice to confirm.', contentParts: [], handoffTargetAgentId: null, linkedTaskId: null,
          createdAt: '2026-12-01T08:15:00Z',
        },
      },
      {
        id: 'clar-1',
        kind: 'CLARIFICATION',
        createdAt: '2026-12-01T08:30:00Z',
        clarification,
      },
    ],
  }

  vi.mocked(fetch).mockImplementation(async (input, options) => {
    const url = String(input)
    if (url.endsWith('/tasks/task-2')) return Response.json(taskDetail)
    if (url.endsWith('/agents/agent-1')) return Response.json(agents[0])
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json([])
    if (url.endsWith('/tasks/task-2/clarifications')) return Response.json([clarification])
    if (url.endsWith('/tasks/task-2/subtasks')) return Response.json({ message: 'Not implemented' }, { status: 404 })
    if (url.endsWith('/tasks/task-2/relations')) return Response.json({ message: 'Not implemented' }, { status: 404 })
    if (url.endsWith('/tasks') || url.includes('/tasks?')) return Response.json([taskDetail])
    if (url.includes('/tasks/task-2/timeline')) return Response.json(timelinePage)
    if (url.includes('/tasks/task-2/stream')) {
      return new Response('event: chat.heartbeat\ndata: {"timestamp":"2026-12-01T08:36:00Z"}\n\n', {
        status: 200,
        headers: { 'Content-Type': 'text/event-stream' },
      })
    }
    if (url.endsWith('/tasks/task-2/clarifications/clar-1/answer') && options?.method === 'POST') {
      const body = JSON.parse(String(options.body)) as Record<string, unknown>
      answerBodies.push(body)
      clarification = {
        ...clarification,
        status: 'ANSWERED',
        answerPayload: { selectedOption: String(body.selectedOption ?? ''), answerText: String(body.answerText ?? '') },
        resolvedByType: 'USER',
        resolvedByLabel: 'Alice',
        deliveryMode: 'STEERED',
        resolvedAt: '2026-12-01T08:40:00Z',
      }
      taskDetail = { ...taskDetail, status: 'IN_PROGRESS', unblockDescriptor: null }
      return Response.json({ clarification, delivery: { deliveryMode: 'STEERED', runId: 'run-1' }, taskUnblocked: true })
    }
    if ((url.endsWith('/tasks/task-2/wake') || url.endsWith('/tasks/task-2/wake-now')) && options?.method === 'POST') {
      wakeNowCalls += 1
      return Response.json({ runId: 'run-woken', status: 'QUEUED' })
    }
    if ((url.endsWith('/tasks/task-2/comments') || url.endsWith('/chat/threads/thread-20/messages')) && options?.method === 'POST') {
      const body = JSON.parse(String(options.body)) as Record<string, unknown>
      messageBodies.push(body)
      if (messageBodies.length === 1) return Response.json({ detail: 'Could not post the comment. Try again.' }, { status: 503 })
      const msg = {
        id: 'm2', threadId: 'thread-20', seq: 2, senderKind: 'HUMAN', senderUserId: 'user-1', senderAgentId: null,
        senderDisplayName: 'Alice', replyToMessageId: body.replyToMessageId ?? null, replyCount: 0, runId: null,
        hopDepth: 0, bodyText: String(body.body), contentParts: [], handoffTargetAgentId: null, linkedTaskId: null,
        createdAt: '2026-12-01T08:42:00Z',
      }
      return Response.json(
        url.endsWith('/tasks/task-2/comments')
          ? { threadId: 'thread-20', message: msg, wakeups: [{ agentId: 'agent-2', agentName: 'Builder', status: 'PAUSED' }] }
          : { userMessage: msg, triggeredRuns: [], wakeupOutcomes: [{ agentId: 'agent-2', agentName: 'Builder', status: 'PAUSED' }] },
        { status: 201 },
      )
    }
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-2" />)

  // Pinned clarification banner + escalation context + wakeup throttle banner
  const waitingBanner = await screen.findByRole('region', { name: 'Waiting for clarification' })
  expect(within(waitingBanner).getByText('Waiting on Alice')).toBeVisible()
  expect(within(waitingBanner).getByText('Human decision required')).toBeVisible()
  expect(within(waitingBanner).getByText('Escalated from Builder (paused or unavailable)')).toBeVisible()
  expect(await screen.findByText(/Automatic wake paused after 2 runs with no progress/)).toBeVisible()

  // Trigger manual Run now override
  await user.click(screen.getByRole('button', { name: 'Run now' }))
  await waitFor(() => expect(wakeNowCalls).toBe(1))

  // Answer clarification via quick option + submit
  await user.click(within(waitingBanner).getByRole('button', { name: 'Yes, workspace-scoped' }))
  await user.click(within(waitingBanner).getByRole('button', { name: 'Submit answer & resume' }))
  await waitFor(() => expect(answerBodies).toHaveLength(1))
  expect(answerBodies[0]).toEqual({ selectedOption: 'Yes, workspace-scoped' })
  expect(await screen.findByText(/Answered by Alice · Steered into active run/)).toBeVisible()

  // Blackboard filters & @mentioning paused agent + person
  const blackboard = screen.getByRole('region', { name: 'Task blackboard' })
  await user.click(within(blackboard).getByRole('button', { name: 'Discussion' }))
  expect(within(blackboard).queryByText('changed priority')).toBeNull()
  await user.click(within(blackboard).getByRole('button', { name: 'All' }))
  expect(within(blackboard).getByText('changed priority')).toBeVisible()

  await user.click(within(blackboard).getByRole('button', { name: 'Reply' }))
  expect(within(blackboard).getByText('Replying to Scout')).toBeVisible()
  await user.type(within(blackboard).getByLabelText('Add comment'), 'Checking @builder and @bob')
  await user.click(within(blackboard).getByRole('button', { name: 'Post comment' }))

  await waitFor(() => expect(messageBodies).toHaveLength(1))
  expect(messageBodies[0]).toMatchObject({
    body: 'Checking @builder and @bob',
    mentionAgentIds: ['agent-2'],
    mentionUserIds: ['user-2'],
    replyToMessageId: 'm1',
    clientRequestId: expect.any(String),
  })
  expect(await within(blackboard).findByText('Could not post the comment. Try again.')).toBeVisible()
  await user.click(within(blackboard).getByRole('button', { name: 'Post comment' }))
  expect(await within(blackboard).findByText('Builder is paused and will not auto-reply.')).toBeVisible()
  expect(messageBodies[1]).toEqual(messageBodies[0])
})

it('filters Waiting-On Radar via Needs your input and displays sidebar badge count', async () => {
  const user = userEvent.setup()
  const taskList: TaskSummary[] = [
    {
      id: 't-wait', companyId: company.id, issueKey: 'SW-30', title: 'Approve API rate limit',
      status: 'BLOCKED', priority: 'URGENT', assigneeType: 'AGENT', assignedAgentId: 'agent-1', assignedAgentName: 'Scout',
      activeRunId: null, activeRunStatus: null, waitingOnType: 'USER', waitingOnUserId: 'user-1',
      waitingOnLabel: 'Alice', blockedReason: 'NEEDS_CLARIFICATION', pendingClarificationCount: 1,
      hasEscalatedClarification: true, updatedAt: '2026-12-01T09:00:00Z',
    },
    {
      id: 't-other', companyId: company.id, issueKey: 'SW-31', title: 'Background cleanup',
      status: 'TODO', priority: 'LOW', assigneeType: 'NONE', assignedAgentId: null, assignedAgentName: null,
      activeRunId: null, activeRunStatus: null, updatedAt: '2026-12-01T08:00:00Z',
    },
  ]
  const anotherAddressedClarification: TaskSummary = {
    ...taskList[0], id: 't-additional', issueKey: 'SW-32', title: 'Confirm publication window',
    waitingOnType: 'AGENT', waitingOnUserId: null, waitingOnLabel: 'Scout',
  }
  const seenUrls: string[] = []

  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input)
    seenUrls.push(url)
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json([])
    if (url.endsWith('/tasks/radar') || url.endsWith('/tasks/radar-counts')) {
      return Response.json({ needsInputCount: 2, waitingOnUserCount: 2, assignedToMeCount: 0, pendingClarificationsCount: 2, blockedCount: 2 })
    }
    if (url.includes('waitingOnMe=true')) return Response.json([taskList[0], anotherAddressedClarification])
    if (url.includes('/tasks')) return Response.json(taskList)
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(
    <WorkspaceShell
      companies={[company]}
      activeCompany={company}
      tasksBadgeCount={1}
      section="tasks"
      profile={profile}
      onSelectCompany={() => {}}
      onSelectSection={() => {}}
      onNewCompany={() => {}}
      onSignOut={() => {}}
      signingOut={false}
      signOutError=""
    >
      <TaskWorkspace token="fixture" company={company} profile={profile} />
    </WorkspaceShell>,
  )

  expect(screen.getByLabelText('1 tasks need your input')).toHaveTextContent('1')
  expect(await screen.findByText('Approve API rate limit')).toBeVisible()
  expect(screen.getByText('Waiting on Alice')).toBeVisible()
  expect(screen.getByText('Escalated')).toBeVisible()

  await user.click(screen.getByRole('button', { name: /Needs your input/ }))
  await waitFor(() => expect(seenUrls.some((u) => u.includes('waitingOnMe=true'))).toBe(true))
  expect(await screen.findByText('Confirm publication window')).toBeVisible()
  expect(screen.queryByText('Background cleanup')).toBeNull()
})

it('streams live TASK_THREAD agent replies and renders rich contentParts in Task Blackboard', async () => {
  const sseChunks = [
    'event: task.activity\ndata: {"activity":{"id":"activity-live","seq":42,"actorType":"USER","actorDisplayName":"Alice","summary":"Changed the deadline","changes":[],"createdAt":"2026-12-01T09:00:01Z"}}\n\n',
    'event: chat.run.started\ndata: {"runId":"r-live","agentId":"agent-1","agentName":"Scout","status":"RUNNING","cancelRequested":false,"hopDepth":0,"traceId":"tr-1","parentRunId":null,"timestamp":"2026-12-01T09:00:00Z"}\n\n',
    'event: chat.run.token\ndata: {"runId":"r-live","agentId":"agent-1","agentName":"Scout","sequence":1,"text":"Checking telemetry…"}\n\n',
    'event: chat.run.completed\ndata: {"runId":"r-live","agentId":"agent-1","agentName":"Scout","status":"SUCCEEDED","failureMessage":null,"message":{"id":"m-live","threadId":"thread-99","seq":5,"senderKind":"AGENT","senderUserId":null,"senderAgentId":"agent-1","senderDisplayName":"Scout","replyToMessageId":null,"replyCount":0,"runId":"r-live","hopDepth":0,"bodyText":"Summary attached.","contentParts":[{"id":"p1","version":1,"type":"metric_cards","title":"Latency","data":{"cards":[{"label":"P95","value":"120ms"}]},"provenance":null}],"handoffTargetAgentId":null,"linkedTaskId":null,"createdAt":"2026-12-01T09:00:05Z"}}\n\n',
  ]
  const task99: TaskDetail = {
    id: 'task-99', companyId: company.id, issueKey: 'SW-99', title: 'Inspect latency', status: 'IN_PROGRESS',
    priority: 'MEDIUM', assigneeType: 'AGENT', assignedAgentId: 'agent-1', assignedAgentName: 'Scout',
    activeRunId: null, activeRunStatus: null, createdByType: 'USER', createdByLabel: 'Alice',
    description: 'Check telemetry.', goalSnapshot: null, linkedDocIds: [],
    latestReportText: null, latestReportRunId: null, latestReportSource: null,
    createdAt: '2026-12-01T08:50:00Z', updatedAt: '2026-12-01T09:00:00Z',
  }

  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith('/tasks/task-99')) return Response.json(task99)
    if (url.endsWith('/agents/agent-1')) return Response.json(agents[0])
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json([])
    if (url.endsWith('/tasks/task-99/clarifications')) return Response.json([])
    if (url.includes('/tasks/task-99/timeline')) return Response.json({ threadId: null, items: [] })
    if (url.includes('/tasks/task-99/stream')) {
      const encoder = new TextEncoder()
      const stream = new ReadableStream({
        start(controller) {
          for (const chunk of sseChunks) controller.enqueue(encoder.encode(chunk))
          controller.close()
        },
      })
      return new Response(stream, { status: 200, headers: { 'Content-Type': 'text/event-stream' } })
    }
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-99" />)
  const blackboard = await screen.findByRole('region', { name: 'Task blackboard' })
  expect(await within(blackboard).findByText('120ms')).toBeVisible()
  expect(within(blackboard).getByText('Changed the deadline')).toBeVisible()
  expect(within(blackboard).getByText('Latency')).toBeVisible()
})

it('pages older timeline items via nextBeforeCursor and shows persisted resumedRunId on clarifications', async () => {
  const user = userEvent.setup()
  const timelineUrls: string[] = []
  const settledClarification: TaskClarification = {
    id: 'clar-settled',
    taskId: 'task-pag',
    requestedByType: 'AGENT',
    requestedByAgentId: 'agent-1',
    requestedByLabel: 'Scout',
    addresseeType: 'USER',
    addresseeUserId: 'user-1',
    addresseeLabel: 'Alice',
    resolverPolicy: 'HUMAN_ONLY',
    questionPayload: { question: 'Which environment?', options: ['Staging', 'Prod'], allowFreeText: false },
    status: 'ANSWERED',
    answerPayload: { selectedOption: 'Staging' },
    resolvedByType: 'USER',
    resolvedByLabel: 'Alice',
    resolvedAt: '2026-12-01T08:10:00Z',
    deliveryMode: 'WAKE_FALLBACK',
    resumedRunId: 'run-resumed-1234',
    createdAt: '2026-12-01T08:00:00Z',
  }
  const taskPag: TaskDetail = {
    id: 'task-pag', companyId: company.id, issueKey: 'SW-100', title: 'Long thread task', status: 'IN_PROGRESS',
    priority: 'MEDIUM', assigneeType: 'AGENT', assignedAgentId: 'agent-1', assignedAgentName: 'Scout',
    activeRunId: null, activeRunStatus: null, createdByType: 'USER', createdByLabel: 'Alice',
    description: 'Check older messages.', goalSnapshot: null, linkedDocIds: [],
    latestReportText: null, latestReportRunId: null, latestReportSource: null,
    createdAt: '2026-12-01T07:00:00Z', updatedAt: '2026-12-01T09:00:00Z',
  }

  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith('/tasks/task-pag')) return Response.json(taskPag)
    if (url.endsWith('/agents/agent-1')) return Response.json(agents[0])
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json([])
    if (url.endsWith('/tasks/task-pag/clarifications')) return Response.json([settledClarification])
    if (url.includes('/tasks/task-pag/timeline')) {
      timelineUrls.push(url)
      if (url.includes('beforeCursor=')) {
        return Response.json({
          threadId: 'thread-pag',
          hasMore: false,
          nextBeforeCursor: null,
          nextBeforeSeq: null,
          items: [
            {
              id: 'msg-old',
              kind: 'MESSAGE',
              createdAt: '2026-12-01T07:05:00Z',
              message: {
                id: 'm-old', threadId: 'thread-pag', seq: 1, senderKind: 'HUMAN', senderUserId: 'user-1',
                senderAgentId: null, senderDisplayName: 'Alice', replyToMessageId: null, replyCount: 0,
                runId: null, hopDepth: 0, bodyText: 'First message in thread #1', contentParts: [],
                handoffTargetAgentId: null, linkedTaskId: null, createdAt: '2026-12-01T07:05:00Z',
              },
            },
          ],
        })
      }
      return Response.json({
        threadId: 'thread-pag',
        hasMore: true,
        nextBeforeCursor: '2026-12-01T08:00:00Z|clar-settled',
        nextBeforeSeq: null,
        items: [{ id: 'clar-settled', kind: 'CLARIFICATION', createdAt: '2026-12-01T08:00:00Z', clarification: settledClarification }],
      })
    }
    if (url.includes('/tasks/task-pag/stream')) {
      return new Response('event: chat.heartbeat\ndata: {"timestamp":"2026-12-01T09:00:00Z"}\n\n', {
        status: 200,
        headers: { 'Content-Type': 'text/event-stream' },
      })
    }
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-pag" />)
  const blackboard = await screen.findByRole('region', { name: 'Task blackboard' })
  expect(await within(blackboard).findByText(/Answered by Alice · Resumed run/)).toBeVisible()
  expect(within(blackboard).getByText('#run-resu')).toBeInTheDocument()

  await user.click(within(blackboard).getByRole('button', { name: 'Load older activity' }))
  expect(await within(blackboard).findByText('First message in thread #1')).toBeVisible()
  expect(timelineUrls.some((u) => u.includes('beforeCursor=2026-12-01T08%3A00%3A00Z%7Cclar-settled'))).toBe(true)
})

it('preserves paginated blackboard history across live SSE refreshes and neutralizes unsafe links / free-text edge cases', async () => {
  const user = userEvent.setup()
  const streamUrls: string[] = []
  let timelineRequests = 0
  const emitStreamRef: { current: ((chunk: string) => void) | null } = { current: null }

  const taskPag: TaskDetail = {
    id: 'task-sse-pag', companyId: company.id, issueKey: 'SW-88', title: 'Audit stream paging',
    status: 'IN_PROGRESS', priority: 'MEDIUM', assigneeType: 'AGENT', assignedAgentId: 'agent-1',
    assignedAgentName: 'Scout', activeRunId: null, activeRunStatus: null, createdByType: 'USER',
    createdByLabel: 'Alice', description: null, goalSnapshot: null, linkedDocIds: [],
    latestReportText: null, latestReportRunId: null, latestReportSource: null,
    createdAt: '2026-12-01T07:00:00Z', updatedAt: '2026-12-01T09:00:00Z',
  }

  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith('/tasks/task-sse-pag')) return Response.json(taskPag)
    if (url.endsWith('/agents/agent-1')) return Response.json(agents[0])
    if (url.endsWith('/agents')) return Response.json(agents)
    if (url.endsWith('/members')) return Response.json(members)
    if (url.endsWith('/task-labels')) return Response.json([])
    if (url.endsWith('/tasks/task-sse-pag/clarifications')) return Response.json([])
    if (url.includes('/tasks/task-sse-pag/timeline')) {
      timelineRequests += 1
      if (url.includes('beforeCursor=')) {
        return Response.json({
          threadId: 'thread-88',
          hasMore: false,
          nextBeforeCursor: null,
          items: [
            {
              id: 'msg-older-1',
              kind: 'MESSAGE',
              createdAt: '2026-12-01T07:10:00Z',
              message: {
                id: 'm-older-1', threadId: 'thread-88', seq: 2, senderKind: 'HUMAN', senderUserId: 'user-1',
                senderAgentId: null, senderDisplayName: 'Alice', replyToMessageId: null, replyCount: 0,
                runId: null, hopDepth: 0, bodyText: 'Older paged entry preserved', contentParts: [],
                handoffTargetAgentId: null, linkedTaskId: null, createdAt: '2026-12-01T07:10:00Z',
              },
            },
          ],
        })
      }
      return Response.json({
        threadId: 'thread-88',
        hasMore: true,
        nextBeforeCursor: '2026-12-01T08:00:00Z|m-head',
        items: [
          {
            id: 'msg-head',
            kind: 'MESSAGE',
            createdAt: '2026-12-01T08:30:00Z',
            message: {
              id: 'm-head', threadId: 'thread-88', seq: 15, senderKind: 'AGENT', senderUserId: null,
              senderAgentId: 'agent-1', senderDisplayName: 'Scout', replyToMessageId: null, replyCount: 0,
              runId: null, hopDepth: 0, bodyText: 'Latest checkpoint message', contentParts: [],
              handoffTargetAgentId: null, linkedTaskId: null, createdAt: '2026-12-01T08:30:00Z',
            },
          },
        ],
      })
    }
    if (url.includes('/tasks/task-sse-pag/stream')) {
      streamUrls.push(url)
      const encoder = new TextEncoder()
      const stream = new ReadableStream({
        start(controller) {
          controller.enqueue(encoder.encode('event: chat.heartbeat\ndata: {"timestamp":"2026-12-01T09:00:00Z"}\n\n'))
          emitStreamRef.current = (chunk: string) => controller.enqueue(encoder.encode(chunk))
        },
      })
      return new Response(stream, { status: 200, headers: { 'Content-Type': 'text/event-stream' } })
    }
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-sse-pag" />)
  const blackboard = await screen.findByRole('region', { name: 'Task blackboard' })
  expect(await within(blackboard).findByText('Latest checkpoint message')).toBeVisible()
  expect(within(blackboard).getByRole('combobox', { name: 'Add comment' })).toBeInTheDocument()
  await waitFor(() => expect(streamUrls.length).toBeGreaterThanOrEqual(1))
  expect(streamUrls[0]).toContain('afterSeq=15')

  await user.click(within(blackboard).getByRole('button', { name: 'Load older activity' }))
  expect(await within(blackboard).findByText('Older paged entry preserved')).toBeVisible()

  emitStreamRef.current?.('event: task.activity\ndata: {"activity":{"id":"act-live-2","seq":16,"actorType":"USER","actorDisplayName":"Alice","summary":"Edited priority","changes":[],"createdAt":"2026-12-01T09:05:00Z"}}\n\n')
  expect(await within(blackboard).findByText('Edited priority')).toBeVisible()
  expect(within(blackboard).getByText('Older paged entry preserved')).toBeVisible()

  const { unmount } = render(
    <div>
      <ChatMarkdownLink href="//evil.example/phish">Blocked Link</ChatMarkdownLink>
      <TaskClarificationCard
        token="fixture"
        companyId={company.id}
        taskId="task-1"
        clarification={{
          id: 'clar-empty',
          taskId: 'task-1',
          requestedByType: 'AGENT',
          requestedByLabel: 'Scout',
          addresseeType: 'USER',
          addresseeLabel: 'Alice',
          resolverPolicy: 'HUMAN_ONLY',
          questionPayload: { question: 'Need input', options: [], allowFreeText: false },
          status: 'PENDING',
          createdAt: '2026-12-01T09:00:00Z',
        }}
        onResolved={() => {}}
      />
    </div>,
  )
  expect(screen.queryByRole('link', { name: 'Blocked Link' })).toBeNull()
  expect(screen.getByText('Blocked Link')).toBeVisible()
  expect(screen.getByLabelText('Your answer')).toBeVisible()
  unmount()
})

it('explains when a BLOCKED task has an active clarification run by a peer agent before resume (MR-D03)', async () => {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith('/agents')) {
      return Response.json([
        { id: 'agent-1', companyId: 'company', name: 'Scout', role: 'ENGINEER', status: 'ACTIVE', modelId: 'gpt-5', systemPrompt: '', workspaceDir: '', createdAt: '' },
        { id: 'agent-2', companyId: 'company', name: 'ReviewerBot', role: 'REVIEWER', status: 'ACTIVE', modelId: 'gpt-5', systemPrompt: '', workspaceDir: '', createdAt: '' },
      ])
    }
    if (url.endsWith('/members')) return Response.json([])
    if (url.endsWith('/task-labels')) return Response.json([])
    if (url.endsWith('/task-types')) return Response.json([])
    if (url.endsWith('/docs')) return Response.json([])
    if (url.endsWith('/tasks/task-peer-run/clarifications')) {
      return Response.json([
        {
          id: 'clar-peer',
          taskId: 'task-peer-run',
          requestedByType: 'AGENT',
          requestedByAgentId: 'agent-1',
          requestedByLabel: 'Scout',
          addresseeType: 'AGENT',
          addresseeAgentId: 'agent-2',
          addresseeAgentName: 'ReviewerBot',
          addresseeLabel: 'ReviewerBot',
          resolverPolicy: 'NOT_CREATOR',
          questionPayload: { question: 'Which environment should we target?', options: ['Staging', 'Production'], allowFreeText: true },
          status: 'PENDING',
          createdAt: '2026-12-01T09:00:00Z',
        },
      ])
    }
    if (url.endsWith('/tasks/task-peer-run/subtasks') || url.endsWith('/tasks/task-peer-run/relations')
      || url.endsWith('/tasks/task-peer-run/work-products') || url.endsWith('/tasks/task-peer-run/reviews')) {
      return Response.json([])
    }
    if (url.endsWith('/tasks/task-peer-run/timeline?limit=50')) {
      return Response.json({ items: [], hasMore: false, nextBeforeSeq: null, threadId: null })
    }
    if (url.endsWith('/tasks/task-peer-run')) {
      return Response.json({
        id: 'task-peer-run',
        companyId: 'company',
        issueKey: 'SW-55',
        title: 'Deploy auth service',
        description: null,
        status: 'BLOCKED',
        priority: 'MEDIUM',
        assigneeType: 'AGENT',
        assignedAgentId: 'agent-1',
        assignedAgentName: 'Scout',
        activeRunId: 'run-peer-1',
        activeRunStatus: 'RUNNING',
        waitingOnType: 'AGENT',
        waitingOnAgentId: 'agent-2',
        waitingOnAgentName: 'ReviewerBot',
        waitingOnLabel: 'ReviewerBot',
        blockedReason: 'NEEDS_CLARIFICATION',
        goalSnapshot: null,
        linkedDocIds: [],
        latestReportText: null,
        latestReportRunId: null,
        latestReportSource: null,
        createdByType: 'USER',
        createdByLabel: 'Alice',
        createdAt: '2026-12-01T08:00:00Z',
        updatedAt: '2026-12-01T09:00:00Z',
      })
    }
    if (url.endsWith('/runs/run-peer-1')) {
      return Response.json({
        id: 'run-peer-1',
        companyId: 'company',
        agentId: 'agent-2',
        agentName: 'ReviewerBot',
        taskId: 'task-peer-run',
        status: 'RUNNING',
        mode: 'SERVER',
        createdAt: '2026-12-01T09:01:00Z',
      })
    }
    if (url.endsWith('/runs/run-peer-1/stream') || url.endsWith('/tasks/task-peer-run/stream')) {
      return new Response(new ReadableStream(), { status: 200, headers: { 'Content-Type': 'text/event-stream' } })
    }
    if (url.includes('/tasks')) return Response.json([])
    throw new Error(`Unhandled URL: ${url}`)
  })

  render(<TaskWorkspace token="fixture" company={company} profile={profile} taskId="task-peer-run" />)
  const banner = await screen.findByRole('region', { name: 'Waiting for clarification' })
  expect(within(banner).getByText('Active run in progress: ReviewerBot is replying to this clarification before Scout resumes.')).toBeVisible()
})
