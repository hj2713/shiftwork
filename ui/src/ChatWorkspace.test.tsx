import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { AgentWorkspace } from './AgentWorkspace'
import { ChatWorkspace } from './ChatWorkspace'
import { useAppRoute } from './router'
import { TaskWorkspace } from './TaskWorkspace'
import { fixtureDate, makeAgent, makeCompany } from './test/fixtures'
import type { AgentTraceSpan, ChatMessage, ChatParticipantAgent, ChatThreadDetail, ToolCallTraceSummary } from './types'

const base = '/api/companies/company'
const company = makeCompany()
const scout = makeAgent()
const writer = makeAgent({ id: 'writer', name: 'Writer', jobTitle: 'Editor' })

const participants: ChatParticipantAgent[] = [scout, writer].map((agent) => ({
  id: agent.id, name: agent.name, slug: agent.name.toLowerCase(), jobTitle: agent.jobTitle, status: agent.status,
  avatarCharacterVersion: agent.characterVersion, avatarPaletteId: agent.paletteId,
}))

const channel: ChatThreadDetail = {
  id: 'channel', companyId: 'company', threadKind: 'COMPANY_CHANNEL', title: 'Field guide',
  primaryAgentId: null, taskId: null, participantAgents: participants, lastMessageSeq: 0, lastMessagePreview: null, updatedAt: fixtureDate,
}

function makeMessage(changes: Partial<ChatMessage> = {}): ChatMessage {
  return {
    id: 'message', threadId: 'channel', seq: 1, senderKind: 'HUMAN', senderUserId: 'owner', senderAgentId: null,
    senderDisplayName: 'Taylor', replyToMessageId: null, replyCount: 0, runId: null, hopDepth: 0, bodyText: 'Hello', contentParts: [],
    handoffTargetAgentId: null, linkedTaskId: null, createdAt: fixtureDate, ...changes,
  }
}

const toolCall: ToolCallTraceSummary = {
  toolKind: 'GMAIL_READONLY', action: 'SEARCH', accountLabel: 'owner@example.test', allowed: true, summary: '3 messages matched',
}

function makeSpan(changes: Partial<AgentTraceSpan> = {}): AgentTraceSpan {
  return {
    runId: 'root-run', parentRunId: null, traceId: 'trace', chatMessageId: 'message', agentId: scout.id, agentName: scout.name,
    provider: 'OPENAI', authKind: 'LOCAL_CHATGPT_SUBSCRIPTION', billingModel: 'SUBSCRIPTION_ALLOWANCE', status: 'SUCCEEDED',
    hopDepth: 0, cancelRequested: false, durationMs: 1400, inputTokens: 410, outputTokens: 195,
    toolCallsSummary: [toolCall], logAvailable: true, failureMessage: null, startedAt: fixtureDate, finishedAt: fixtureDate, ...changes,
  }
}

function streamingResponse() {
  const encoder = new TextEncoder()
  let stream!: ReadableStreamDefaultController<Uint8Array>
  const response = new Response(new ReadableStream<Uint8Array>({ start(controller) { stream = controller } }), {
    headers: { 'Content-Type': 'text/event-stream' },
  })
  return {
    response,
    emit(name: string, payload: object, seq?: number) {
      const id = seq === undefined ? '' : `id: ${seq}\r\n`
      stream.enqueue(encoder.encode(`${id}event: ${name}\r\ndata: ${JSON.stringify(payload)}\r\n\r\n`))
    },
    close() { stream.close() },
  }
}

it('sends during a running worker and displays the persisted routing decision on the correct message', async () => {
  const stream = streamingResponse()
  const initial = makeMessage({ id: 'original', bodyText: 'What is the current status?' })
  const directReply = makeMessage({ id: 'router-reply', seq: 2, senderKind: 'SYSTEM', senderDisplayName: 'Shiftwork',
    senderUserId: null, replyToMessageId: initial.id, bodyText: 'Router status: 2 active participants.' })
  const followUp = makeMessage({ id: 'followup', seq: 3, bodyText: 'Check the release notes.' })
  let posted = false
  const request = vi.mocked(fetch).mockImplementation(async (input, options) => {
    const path = new URL(String(input), 'http://localhost').pathname
    if (path.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (path.endsWith('/stream')) return stream.response
    if (path.endsWith('/traces')) return Response.json([makeSpan({ agentId: scout.id, status: 'RUNNING', finishedAt: null })])
    if (path.endsWith('/messages') && options?.method === 'POST') {
      posted = true
      return Response.json({ userMessage: followUp, triggeredRuns: [] })
    }
    if (path.endsWith('/messages')) return Response.json([initial])
    if (path.endsWith('/router/decisions')) return Response.json([
      { id: 'direct', threadId: channel.id, messageId: initial.id, action: 'ANSWER_DIRECTLY' },
      ...(posted ? [{ id: 'delegate', threadId: channel.id, messageId: followUp.id,
        action: 'DISPATCH_WORKER_RUN', taskId: 'task', targetAgentId: writer.id, triggeredRunId: 'worker-run' }] : []),
      { id: 'wrong-thread', threadId: 'other', messageId: initial.id, action: 'ANSWER_DIRECTLY' },
    ])
    return Response.json([])
  })
  const user = userEvent.setup()
  render(<ChatWorkspace token="fixture" companyId={company.id} threadId={channel.id} />)

  expect(await screen.findByText('Handled directly')).toBeVisible()
  await act(async () => stream.emit('chat.message', { message: directReply }, directReply.seq))
  expect(await screen.findByText(directReply.bodyText)).toBeVisible()
  await act(async () => stream.emit('chat.run.started', { runId: 'root-run', agentId: scout.id, agentName: scout.name,
    parentRunId: null, traceId: 'trace', hopDepth: 0, status: 'RUNNING', timestamp: fixtureDate, cancelRequested: false }))
  expect(await screen.findByRole('button', { name: 'Stop running agents' })).toBeEnabled()
  await user.type(screen.getByRole('textbox', { name: 'Message' }), followUp.bodyText)
  await user.click(screen.getByRole('button', { name: /^Send$/ }))
  expect(await screen.findByText(/Delegated to Writer/)).toBeVisible()
  expect(screen.getByRole('link', { name: 'linked task' })).toHaveAttribute('href', '/companies/company/tasks/task')
  expect(request).toHaveBeenCalledWith(`${base}/chat/threads/channel/messages`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ body: followUp.bodyText }),
  }))
})

it('opens the original chat message from a saved task and focuses it on a direct reload', async () => {
  const user = userEvent.setup()
  const source = makeMessage({ id: 'source', bodyText: 'Original request.', linkedTaskId: 'task' })
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname === `${base}/tasks/task`) return Response.json({
      id: 'task', title: 'Saved task', issueKey: 'SW-1', status: 'TODO', priority: 'MEDIUM', linkedDocIds: [],
      sourceChat: { threadId: channel.id, messageId: source.id },
    })
    if (url.pathname === `${base}/chat/threads/channel`) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json(Number(url.searchParams.get('afterSeq')) < 2
      ? [source, makeMessage({ id: 'later', seq: 2, bodyText: 'Later message.' })] : [])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  function View() {
    const route = useAppRoute()
    if (route.kind !== 'company') return null
    return route.section === 'tasks' ? <TaskWorkspace token="fixture" company={company} taskId={route.taskId} />
      : <ChatWorkspace token="fixture" companyId={company.id} threadId={route.threadId} messageId={route.chatMessageId} />
  }
  window.history.replaceState(null, '', '/companies/company/tasks/task')
  const view = render(<View />)
  const link = await screen.findByRole('link', { name: 'Open source message' })
  expect(link).toHaveAttribute('href', '/companies/company/chat/channel#message-source')
  await user.click(link)
  const target = () => within(screen.getByRole('region', { name: 'Conversation messages' }))
    .getByText(source.bodyText).closest('.chat-bubble')
  await waitFor(() => expect(target()).toHaveFocus())
  expect(target()).toHaveAttribute('data-highlighted', 'true')

  view.unmount()
  render(<View />)
  await waitFor(() => expect(target()).toHaveFocus())
  expect(within(target() as HTMLElement).getByRole('link', { name: 'Open linked task' })).toHaveAttribute('href', '/companies/company/tasks/task')
})

it('opens an agent DM from the agent Chat button and reuses the owner’s thread', async () => {
  const user = userEvent.setup()
  window.history.replaceState(null, '', '/companies/company/agents/agent')
  const stream = streamingResponse()
  const dm: ChatThreadDetail = {
    ...channel, id: 'dm', threadKind: 'AGENT_DM', title: 'Chat with Scout', primaryAgentId: scout.id, participantAgents: participants.slice(0, 1),
  }
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = new URL(String(input), 'http://localhost').pathname
    if (path === `${base}/agents/agent`) return Response.json(scout)
    if (path === `${base}/agents/agent/overview`) return Response.json({ recentTasks: [], eventsThisWeek: 0, recentRunsTotal: 0, recentRunsFailed: 0 })
    if (path === `${base}/chat/threads`) return Response.json(dm)
    if (path === `${base}/chat/threads/dm/stream`) return stream.response
    return Response.json([])
  })
  function View() {
    const route = useAppRoute()
    return <AgentWorkspace token="fixture" company={company} agentId={scout.id} tab={route.kind === 'company' ? route.agentTab : undefined}
      onVisit={() => {}} onList={() => {}} onMissing={() => {}} />
  }
  render(<View />)
  await user.click(await screen.findByRole('button', { name: /^Chat$/ }))
  expect(await screen.findByRole('heading', { name: 'Chat with Scout' })).toBeVisible()
  expect(window.location.pathname).toBe('/companies/company/agents/agent/chat')
  expect(screen.queryByRole('navigation', { name: 'Chat threads' })).toBeNull()
  expect(request).toHaveBeenCalledWith(`${base}/chat/threads`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ threadKind: 'AGENT_DM', primaryAgentId: scout.id, reuseExisting: true }),
  }))
  expect(await screen.findByRole('heading', { name: 'Start a conversation with Scout' })).toBeVisible()
})

it('creates a channel, targets a mention, and converts a message into a linked task', async () => {
  const user = userEvent.setup()
  const stream = streamingResponse()
  const request = vi.mocked(fetch).mockImplementation(async (input, options) => {
    const path = new URL(String(input), 'http://localhost').pathname
    if (path === `${base}/agents`) return Response.json([scout, writer, makeAgent({ id: 'inactive', name: 'Inactive', status: 'PAUSED' })])
    if (path === `${base}/chat/threads`) return Response.json(options?.method === 'POST' ? channel : [])
    if (path === `${base}/chat/threads/channel`) return Response.json(channel)
    if (path === `${base}/chat/threads/channel/stream`) return stream.response
    if (path === `${base}/chat/threads/channel/messages` && options?.method === 'POST') {
      return Response.json({ userMessage: makeMessage({ bodyText: '@scout Gather sources' }), triggeredRuns: [
        { runId: 'root-run', agentId: 'agent', agentName: 'Scout', status: 'QUEUED', hopDepth: 0, traceId: 'trace' },
      ] })
    }
    if (path === `${base}/chat/messages/message/turn-into-task`) return Response.json({ id: 'task' }, { status: 201 })
    return Response.json([])
  })
  function View() {
    const route = useAppRoute()
    return <ChatWorkspace token="fixture" companyId="company" threadId={route.kind === 'company' ? route.threadId : undefined} />
  }
  window.history.replaceState(null, '', '/companies/company/chat')
  render(<View />)
  await user.click(screen.getByRole('button', { name: 'New channel' }))
  const dialog = within(screen.getByRole('dialog'))
  await user.type(dialog.getByLabelText('Channel name'), channel.title)
  await user.click(await dialog.findByRole('checkbox', { name: /Scout/ }))
  await user.click(dialog.getByRole('checkbox', { name: /Writer/ }))
  expect(dialog.queryByRole('checkbox', { name: /Inactive/ })).toBeNull()
  await user.click(dialog.getByRole('button', { name: 'Create channel' }))
  expect(request).toHaveBeenCalledWith(`${base}/chat/threads`, expect.objectContaining({
    method: 'POST',
    body: JSON.stringify({ threadKind: 'COMPANY_CHANNEL', title: 'Field guide', participantAgentIds: ['agent', 'writer'] }),
  }))
  const input = await screen.findByRole('textbox', { name: 'Message' })
  await user.type(input, '@sc')
  await user.click(await screen.findByRole('option', { name: /Scout @scout/ }))
  await user.type(input, 'Gather sources')
  expect(input).toHaveValue('@scout Gather sources')
  expect(screen.getByLabelText('Agents who will respond')).toHaveTextContent('Scout')
  await user.click(screen.getByRole('button', { name: 'Send' }))
  expect(await screen.findByRole('button', { name: 'Turn into task' })).toBeVisible()
  const mention = screen.getByLabelText('Mentioned agent Scout')
  expect(mention).toHaveTextContent('@Scout')
  expect(mention.querySelector('svg.agent-avatar')).not.toBeNull()
  expect(screen.getByText('Queued')).toBeVisible()
  expect(request).toHaveBeenCalledWith(`${base}/chat/threads/channel/messages`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ body: '@scout Gather sources', targetAgentIds: ['agent'] }),
  }))
  await user.click(screen.getByRole('button', { name: 'Turn into task' }))
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Create task' }))
  expect(await screen.findByRole('link', { name: 'Open linked task' })).toHaveAttribute('href', '/companies/company/tasks/task')
  expect(request).toHaveBeenCalledWith(`${base}/chat/messages/message/turn-into-task`, expect.objectContaining({ method: 'POST', body: '{}' }))
})

it('streams a run and tool, replaces the draft with the stored reply, and loads a child run log on request', async () => {
  const user = userEvent.setup()
  const stream = streamingResponse()
  const message = makeMessage()
  const stored = makeMessage({ id: 'reply', seq: 2, senderKind: 'AGENT', senderUserId: null, senderAgentId: 'agent',
    senderDisplayName: 'Scout', runId: 'root-run', bodyText: 'The confirmed reply.', handoffTargetAgentId: 'writer' })
  const limit = makeMessage({ id: 'limit', seq: 3, senderKind: 'SYSTEM', bodyText: 'Agent handoff limit reached (3 hops). Reply to continue.' })
  const actor = { runId: 'root-run', agentId: 'agent', agentName: 'Scout' }
  let persisted = [message]
  let spans: AgentTraceSpan[] = []
  const request = vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname === `${base}/chat/threads`) return Response.json([channel])
    if (url.pathname === `${base}/chat/threads/channel`) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json(persisted.filter((item) => item.seq > Number(url.searchParams.get('afterSeq'))))
    if (url.pathname.endsWith('/traces')) return Response.json(spans)
    if (url.pathname.endsWith('/stream')) {
      expect(init?.headers).toMatchObject({ Authorization: 'Bearer fixture', Accept: 'text/event-stream' })
      expect(url.searchParams.get('afterSeq')).toBe('1')
      return stream.response
    }
    if (url.pathname === `${base}/runs/child-run/log`) return Response.json({
      runId: 'child-run', storageAvailable: true, entries: [{ timestamp: fixtureDate, eventType: 'text', message: 'Stored execution output.' }],
    })
    throw new Error(`Unexpected path: ${url.pathname}`)
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  await waitFor(() => expect(request.mock.calls.some(([path]) => String(path).includes('/stream?'))).toBe(true))
  await act(async () => {
    stream.emit('chat.run.started', { ...actor, parentRunId: null, traceId: 'trace', hopDepth: 0, status: 'RUNNING', timestamp: fixtureDate })
    stream.emit('chat.run.token', { ...actor, sequence: 2, text: 'draft' })
    stream.emit('chat.run.token', { ...actor, sequence: 1, text: 'Live ' })
    stream.emit('chat.run.token', { ...actor, sequence: 2, text: 'draft' })
    stream.emit('chat.run.tool', { ...actor, ...toolCall })
  })
  expect(await screen.findByText('Live draft')).toBeVisible()
  expect(screen.getByText('Gmail · owner@example.test · 3 messages matched')).toBeVisible()
  expect(screen.getByRole('textbox', { name: 'Message' })).toBeEnabled()

  persisted = [message, stored, limit]
  spans = [makeSpan({ runId: 'child-run', parentRunId: 'root-run', agentId: 'writer', agentName: 'Writer', hopDepth: 1, toolCallsSummary: [] }), makeSpan()]
  await act(async () => {
    stream.emit('chat.run.completed', { ...actor, status: 'SUCCEEDED', message: stored, failureMessage: null })
    stream.emit('chat.message', stored, 2)
    stream.emit('chat.message', { message: limit }, 3)
  })
  expect(await screen.findByText(stored.bodyText)).toBeVisible()
  expect(screen.queryByText('Live draft')).toBeNull()
  expect(within(screen.getByRole('region', { name: 'Conversation messages' })).getByText(limit.bodyText)).toHaveAttribute('role', 'status')
  const trace = within(screen.getByRole('complementary', { name: 'Agent traces' }))
  const hop = await trace.findByText('Hop 1/3')
  const child = hop.closest('li')
  expect(child?.parentElement?.closest('li')?.firstElementChild).toHaveTextContent('Scout')
  const handoff = within(screen.getByRole('region', { name: 'Conversation messages' })).getByText('Scout → Writer').closest('.chat-handoff')
  expect(handoff).toHaveTextContent('Succeeded')
  await user.click(within(handoff as HTMLElement).getByRole('button', { name: 'View trace' }))
  expect(within(screen.getByRole('complementary', { name: 'Agent traces' })).getByText('Hop 1/3').closest('article')).toHaveFocus()
  expect(request.mock.calls.some(([path]) => String(path).endsWith('/log'))).toBe(false)
  await user.click(within(child!).getByRole('button', { name: 'View execution log' }))
  expect(await within(screen.getByRole('region', { name: 'Execution log · Writer' })).findByText('Stored execution output.')).toBeVisible()
})

it('upserts streamed rich parts and replaces them with the canonical persisted message', async () => {
  const stream = streamingResponse()
  const actor = { runId: 'rich-run', agentId: scout.id, agentName: 'Scout' }
  const part = { id: 'metric-1', version: 1, type: 'metric_cards', title: 'Quarterly totals',
    data: { cards: [{ label: 'Revenue', value: 24000, formattedValue: '$24,000' }] }, provenance: null }
  const canonical = makeMessage({ id: 'rich-reply', seq: 2, senderKind: 'AGENT', senderUserId: null,
    senderAgentId: scout.id, senderDisplayName: 'Scout', runId: actor.runId, bodyText: 'Revenue: $24,000', contentParts: [part] })
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json([makeMessage()])
    if (url.pathname.endsWith('/stream')) return stream.response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  await screen.findByText('Hello')
  await act(async () => {
    stream.emit('chat.run.started', { ...actor, parentRunId: null, traceId: actor.runId, hopDepth: 0,
      status: 'RUNNING', cancelRequested: false, timestamp: fixtureDate })
    stream.emit('chat.run.token', { ...actor, sequence: 1, text: 'Before chart. ' })
    stream.emit('chat.run.part', { ...actor, messageId: null, partId: part.id, order: 0, state: 'COMPLETE', part })
    stream.emit('chat.run.part', { ...actor, messageId: null, partId: part.id, order: 0, state: 'COMPLETE', part })
    stream.emit('chat.run.token', { ...actor, sequence: 2, text: 'After chart.' })
  })
  expect(screen.getAllByText('$24,000')).toHaveLength(1)
  const liveBubble = screen.getByText('$24,000').closest('.chat-bubble') as HTMLElement
  const renderedParts = liveBubble.querySelectorAll('.work-prose > *')
  expect(renderedParts).toHaveLength(3)
  expect(renderedParts[0]).toHaveTextContent('Before chart.')
  expect(renderedParts[1]).toHaveTextContent('$24,000')
  expect(renderedParts[2]).toHaveClass('chat-markdown')
  await act(async () => stream.emit('chat.run.completed', { ...actor, status: 'SUCCEEDED', message: canonical, failureMessage: null }))
  expect(screen.getAllByText('$24,000')).toHaveLength(1)
})

it('renders agent Markdown and sends a restored draft as a reply', async () => {
  const user = userEvent.setup()
  const clipboard = vi.spyOn(navigator.clipboard, 'writeText')
  const agentReply = makeMessage({ id: 'agent-reply', seq: 2, senderKind: 'AGENT', senderUserId: null,
    senderAgentId: 'agent', senderDisplayName: 'Scout', bodyText: '## Findings\n\n| Item | Value |\n| --- | --- |\n| A | 1 |\n\n```js\nconst count = 1\n```\n\n[Source](https://example.com)' })
  const request = vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname === `${base}/chat/threads/channel`) return Response.json(channel)
    if (url.pathname.endsWith('/messages') && init?.method === 'POST') return Response.json({
      userMessage: makeMessage({ id: 'follow-up', seq: 3, bodyText: 'Follow up' }), triggeredRuns: [],
    })
    if (url.pathname.endsWith('/messages')) return Response.json(Number(url.searchParams.get('afterSeq')) < 2
      ? [makeMessage(), agentReply] : [])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  const view = render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  const bubble = (await screen.findByRole('heading', { name: 'Findings' })).closest('.chat-bubble') as HTMLElement
  expect(within(bubble).getByRole('table')).toBeVisible()
  expect(within(bubble).getByRole('link', { name: 'Source' })).toHaveAttribute('href', 'https://example.com')
  await user.click(within(bubble).getByRole('button', { name: 'Copy code' }))
  expect(clipboard).toHaveBeenCalledWith('const count = 1')
  await user.click(within(bubble).getByRole('button', { name: 'Copy link' }))
  expect(clipboard).toHaveBeenCalledWith(expect.stringContaining('/companies/company/chat/channel#message-agent-reply'))

  const input = screen.getByRole('textbox', { name: 'Message' })
  await user.type(input, 'Follow up')
  await waitFor(() => expect(window.localStorage.getItem('shiftwork:chat-draft:company:channel')).toBe('Follow up'))
  view.unmount()
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  const restored = await screen.findByRole('textbox', { name: 'Message' })
  await waitFor(() => expect(restored).toHaveValue('Follow up'))
  const restoredBubble = (await screen.findByRole('heading', { name: 'Findings' })).closest('.chat-bubble') as HTMLElement
  await user.click(within(restoredBubble).getByRole('button', { name: 'Reply' }))
  expect(screen.getByText('Replying to Scout')).toBeVisible()
  await user.type(restored, '{Control>}{Enter}{/Control}')
  await waitFor(() => expect(request).toHaveBeenCalledWith(`${base}/chat/threads/channel/messages`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ body: 'Follow up', replyToMessageId: 'agent-reply' }),
  })))
})

it('opens nested replies in a thread pane and targets the selected reply', async () => {
  const user = userEvent.setup()
  const parent = makeMessage({ id: 'parent', bodyText: 'Review the report' })
  const reply = makeMessage({ id: 'reply', seq: 2, senderKind: 'AGENT', senderDisplayName: 'Scout',
    senderUserId: null, senderAgentId: scout.id, replyToMessageId: parent.id, bodyText: 'I found the data.' })
  const nested = makeMessage({ id: 'nested', seq: 3, senderKind: 'AGENT', senderDisplayName: 'Writer',
    senderUserId: null, senderAgentId: writer.id, replyToMessageId: reply.id, bodyText: 'I will draft it.' })
  const request = vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages') && init?.method === 'POST') return Response.json({
      userMessage: makeMessage({ id: 'thread-follow-up', seq: 4, replyToMessageId: reply.id, bodyText: 'Thanks, Scout.' }),
      triggeredRuns: [],
    })
    if (url.pathname.endsWith('/messages')) return Response.json([parent, reply, nested])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  const parentBubble = (await screen.findByText('Review the report')).closest('.chat-bubble') as HTMLElement
  expect(screen.getAllByText('I found the data.')).toHaveLength(1)
  expect(screen.getAllByText('I will draft it.')).toHaveLength(1)
  await user.click(within(parentBubble).getByRole('button', { name: '2 replies · Open thread' }))
  const pane = screen.getByRole('complementary', { name: 'Replies to Taylor' })
  expect(within(pane).getByText('I found the data.')).toBeVisible()
  expect(within(pane).getByText('I will draft it.')).toBeVisible()
  expect(screen.getAllByText('I found the data.')).toHaveLength(1)
  await user.click(within(pane).getAllByRole('button', { name: 'Reply' })[1])
  expect(within(pane).getByText('Replying to Scout')).toBeVisible()
  await user.type(within(pane).getByRole('textbox', { name: 'Thread reply' }), 'Thanks, Scout.')
  await user.click(within(pane).getByRole('button', { name: 'Send reply' }))
  await waitFor(() => expect(request).toHaveBeenCalledWith(`${base}/chat/threads/channel/messages`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ body: 'Thanks, Scout.', replyToMessageId: reply.id }),
  })))
  expect(within(pane).getByText('I found the data.')).toBeVisible()
})

it('opens a linked reply in its thread instead of duplicating it in the timeline', async () => {
  const parent = makeMessage({ id: 'parent', bodyText: 'Original request' })
  const reply = makeMessage({ id: 'reply', seq: 2, senderKind: 'AGENT', senderDisplayName: 'Scout',
    senderUserId: null, senderAgentId: scout.id, replyToMessageId: parent.id, bodyText: 'Agent reply' })
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json([parent, reply])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" messageId="reply" />)
  const pane = await screen.findByRole('complementary', { name: 'Replies to Taylor' })
  expect(within(pane).getByText('Agent reply')).toBeVisible()
  expect(screen.getAllByText('Agent reply')).toHaveLength(1)
  expect(document.getElementById('message-reply')).toHaveAttribute('data-highlighted', 'true')
})

it('previews three replies and reveals the rest in the side pane', async () => {
  const user = userEvent.setup()
  const root = makeMessage({ id: 'root', bodyText: 'Plan the launch' })
  const replies = Array.from({ length: 5 }, (_, index) => makeMessage({
    id: `reply-${index}`, seq: index + 2, replyToMessageId: index === 0 ? root.id : `reply-${index - 1}`,
    senderKind: 'AGENT', senderDisplayName: 'Scout', senderUserId: null, senderAgentId: scout.id,
    bodyText: `Thread answer ${index + 1}`,
  }))
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json([root, ...replies])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  const bubble = (await screen.findByText('Plan the launch')).closest('.chat-bubble') as HTMLElement
  expect(within(bubble).getByText('Thread answer 3')).toBeVisible()
  expect(within(bubble).queryByText('Thread answer 4')).not.toBeInTheDocument()
  await user.click(within(bubble).getByRole('button', { name: 'View all 5 replies' }))
  const pane = screen.getByRole('complementary', { name: 'Replies to Taylor' })
  expect(within(pane).getByText('Thread answer 5')).toBeVisible()
  expect(screen.getAllByText('Thread answer 1')).toHaveLength(1)
})

it('loads missing direct replies from the backend when the thread opens', async () => {
  const user = userEvent.setup()
  const parent = makeMessage({ id: 'parent', bodyText: 'Review the report', replyCount: 2 })
  const first = makeMessage({ id: 'first', seq: 2, replyToMessageId: parent.id, bodyText: 'First reply' })
  const second = makeMessage({ id: 'second', seq: 3, replyToMessageId: parent.id, bodyText: 'Second reply' })
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages/parent/replies')) return Response.json({
      parent, replies: [first, second], totalReplies: 2, hasMore: false, nextAfterSeq: null,
    })
    if (url.pathname.endsWith('/messages')) return Response.json([parent, first])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  const parentBubble = (await screen.findByText('Review the report')).closest('.chat-bubble') as HTMLElement
  await user.click(within(parentBubble).getByRole('button', { name: '2 replies · Open thread' }))
  expect(await within(screen.getByRole('complementary', { name: 'Replies to Taylor' })).findByText('Second reply')).toBeVisible()
  expect(request.mock.calls.some(([input]) => String(input).includes('/messages/parent/replies?limit=200'))).toBe(true)
})

it('filters the mention picker by agent role and shows the recipient before send', async () => {
  const user = userEvent.setup()
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json([])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  await user.click(await screen.findByRole('button', { name: 'Mention agent' }))
  await user.type(screen.getByRole('textbox', { name: 'Search agents to mention' }), 'Editor')
  const options = screen.getByRole('listbox', { name: 'Agents to mention' })
  expect(within(options).queryByRole('option', { name: /Scout/ })).not.toBeInTheDocument()
  await user.click(within(options).getByRole('option', { name: /Writer @writer/ }))
  expect(screen.getByRole('textbox', { name: 'Message' })).toHaveValue('@writer ')
  expect(screen.getByLabelText('Agents who will respond')).toHaveTextContent('Writer')
})

it('renders structured chart and table parts through assistant-ui data UI', async () => {
  const rich = makeMessage({ id: 'rich', senderKind: 'AGENT', senderDisplayName: 'Scout', senderUserId: null,
    senderAgentId: scout.id, bodyText: 'Quarterly summary', contentParts: [
      { id: 'intro', version: 1, type: 'text', title: null, data: { format: 'markdown', text: 'Quarterly summary' }, provenance: null },
      { id: 'chart', version: 1, type: 'chart', title: 'Revenue by quarter', provenance: null,
        data: { chartKind: 'bar', xKey: 'quarter', series: [{ key: 'revenue', label: 'Revenue' }],
          points: [{ quarter: 'Q1', revenue: 18 }, { quarter: 'Q2', revenue: 24 }] } },
      { id: 'table', version: 1, type: 'table', title: 'Q4 summary', provenance: null,
        data: { columns: [{ key: 'metric', label: 'Metric' }, { key: 'value', label: 'Value' }],
          rows: [{ metric: 'Revenue', value: '24M' }] } },
      { id: 'media', version: 1, type: 'image', title: 'Preview', provenance: null,
        data: { mediaId: 'media-id', url: '/api/companies/company/chat/media/media-id', mimeType: 'image/png', alt: 'A preview' } },
    ] })
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json([rich])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  expect(await screen.findByRole('img', { name: /Revenue by quarter: Revenue 18, 24/ })).toBeVisible()
  expect(within(screen.getByRole('heading', { name: 'Q4 summary' }).closest('.chat-visual-widget') as HTMLElement)
    .getByRole('table')).toHaveTextContent('Revenue24M')
  expect(screen.getByText(/Image preview available when media storage is enabled/)).toBeVisible()
  expect(screen.queryByRole('img', { name: 'A preview' })).not.toBeInTheDocument()
})

it('renders dashboard children and falls back for an unsupported content version', async () => {
  const dashboard = makeMessage({ id: 'dashboard', senderKind: 'AGENT', senderUserId: null, senderAgentId: scout.id,
    bodyText: 'Dashboard summary', contentParts: [{ id: 'dash', version: 1, type: 'dashboard', title: 'Quarterly dashboard',
      provenance: null, data: { columns: 2, gap: 'md', children: [
        { id: 'metrics', version: 1, type: 'metric_cards', title: 'Totals', provenance: null,
          data: { cards: [{ label: 'Revenue', value: 24000, formattedValue: '$24,000' }] } },
        { id: 'trend', version: 1, type: 'chart', title: 'Trend', provenance: null,
          data: { chartKind: 'line', xKey: 'quarter', series: [{ key: 'sales', label: 'Sales' }, { key: 'cost', label: 'Cost' }],
            points: [{ quarter: 'Q1', sales: 18, cost: 10 }, { quarter: 'Q2', sales: 24, cost: 12 }] } },
      ] } }] })
  const future = makeMessage({ id: 'future', seq: 2, senderKind: 'AGENT', senderUserId: null, senderAgentId: scout.id,
    bodyText: 'Readable fallback', contentParts: [{ id: 'future-part', version: 2, type: 'chart', title: 'Future chart',
      data: {}, provenance: null }] })
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (url.pathname.endsWith('/messages')) return Response.json([dashboard, future])
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  expect(await screen.findByRole('region', { name: 'Quarterly dashboard' })).toHaveTextContent('$24,000')
  expect(screen.getByRole('img', { name: /Trend: Sales 18, 24; Cost 10, 12/ })).toBeVisible()
  expect(screen.getByText('Readable fallback')).toBeVisible()
  expect(screen.queryByText('Future chart')).not.toBeInTheDocument()
})

it('keeps a failed run visible and links its trace after streaming ends', async () => {
  const user = userEvent.setup()
  const stream = streamingResponse()
  const failed = makeSpan({ status: 'FAILED', failureMessage: 'Provider unavailable', chatMessageId: null,
    toolCallsSummary: [], logAvailable: false })
  vi.mocked(fetch).mockImplementation(async (input) => {
    const path = new URL(String(input), 'http://localhost').pathname
    if (path.endsWith('/chat/threads/channel')) return Response.json(channel)
    if (path.endsWith('/messages')) return Response.json([makeMessage()])
    if (path.endsWith('/traces')) return Response.json([failed])
    if (path.endsWith('/stream')) return stream.response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  const warning = (await screen.findByText('Scout · Failed · Provider unavailable')).closest('.chat-run-failure') as HTMLElement
  await user.click(within(warning).getByRole('button', { name: 'View trace' }))
  expect(screen.getByText('Provider unavailable', { selector: '.trace-span .work-warning' }).closest('article')).toHaveFocus()
})

it('reconnects from the last persisted message and deduplicates replay against REST catch-up', async () => {
  const first = streamingResponse()
  const replay = streamingResponse()
  const gap = makeMessage({ id: 'gap', seq: 3, bodyText: 'Saved during the interruption.' })
  let persisted = [makeMessage()]
  const request = vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname.endsWith('/stream')) {
      const headers = new Headers(init?.headers)
      return headers.has('Last-Event-ID') ? replay.response : first.response
    }
    if (url.pathname.endsWith('/messages')) {
      return Response.json(persisted.filter((message) => message.seq > Number(url.searchParams.get('afterSeq'))))
    }
    if (url.pathname.endsWith('/chat/threads/channel')) return Response.json(channel)
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  await waitFor(() => expect(request).toHaveBeenCalledWith(
    `${base}/chat/threads/channel/stream?afterSeq=1`, expect.anything(),
  ))
  await act(async () => {
    const second = makeMessage({ id: 'second', seq: 2, bodyText: 'Last live message.' })
    first.emit('chat.message', second, 2)
    first.emit('chat.heartbeat', { timestamp: fixtureDate })
    persisted = [...persisted, second, gap]
    first.close()
  })
  await waitFor(() => expect(request).toHaveBeenCalledWith(
    `${base}/chat/threads/channel/stream`, expect.objectContaining({ headers: expect.objectContaining({ 'Last-Event-ID': '2' }) }),
  ))
  await act(async () => { replay.emit('chat.message', gap, 3) })
  const conversation = within(screen.getByRole('region', { name: 'Conversation messages' }))
  expect(conversation.getAllByText(gap.bodyText)).toHaveLength(1)
})

it('stops running chat work, keeps queued work visible, and cancels a selected queued run', async () => {
  const user = userEvent.setup()
  const stream = streamingResponse()
  const running = makeSpan({ status: 'RUNNING', finishedAt: null })
  const queued = makeSpan({ runId: 'queued', agentId: writer.id, agentName: writer.name,
    status: 'QUEUED_NO_CONNECTION', startedAt: null, finishedAt: null })
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = new URL(String(input), 'http://localhost').pathname
    if (path === `${base}/chat/threads/channel`) return Response.json(channel)
    if (path.endsWith('/stream')) return stream.response
    if (path.endsWith('/channel/cancel')) return Response.json({
      threadId: 'channel', cancelQueued: false, stoppingRuns: [{ ...running, cancelRequested: true }],
      cancelledRuns: [], remainingQueuedRuns: [queued], systemMessage: null,
    })
    if (path.endsWith('/runs/queued/cancel')) return Response.json({ id: 'queued', status: 'CANCELLED', cancelRequested: false })
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  await waitFor(() => expect(request.mock.calls.some(([path]) => String(path).includes('/stream'))).toBe(true))
  await act(async () => {
    stream.emit('chat.run.started', running)
    stream.emit('chat.run.started', queued)
  })
  await user.click(await screen.findByRole('button', { name: 'Stop running agents' }))
  expect(request).toHaveBeenCalledWith(`${base}/chat/threads/channel/cancel`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ cancelQueued: false }),
  }))
  expect(await screen.findByText('Stopping Scout…')).toBeVisible()
  expect(screen.getByText('1 queued run')).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Cancel Writer queued run' }))
  expect(request).toHaveBeenCalledWith(`${base}/runs/queued/cancel`, expect.objectContaining({ method: 'POST' }))
  await waitFor(() => expect(screen.queryByText('1 queued run')).toBeNull())
  expect(screen.getByText('Stopping Scout…')).toBeVisible()
  expect(request.mock.calls.filter(([path]) => String(path).includes('/stream'))).toHaveLength(1)
})

it('allows a queued-only conversation to cancel its queued runs', async () => {
  const user = userEvent.setup()
  const stream = streamingResponse()
  const queued = makeSpan({ status: 'AWAITING_LOCAL_RUNNER', startedAt: null, finishedAt: null })
  const request = vi.mocked(fetch).mockImplementation(async (input) => {
    const path = new URL(String(input), 'http://localhost').pathname
    if (path === `${base}/chat/threads/channel`) return Response.json(channel)
    if (path.endsWith('/stream')) return stream.response
    if (path.endsWith('/channel/cancel')) return Response.json({
      threadId: 'channel', cancelQueued: true, stoppingRuns: [], remainingQueuedRuns: [],
      cancelledRuns: [{ ...queued, status: 'CANCELLED' }], systemMessage: null,
    })
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" threadId="channel" />)
  await waitFor(() => expect(request.mock.calls.some(([path]) => String(path).includes('/stream'))).toBe(true))
  await act(async () => { stream.emit('chat.run.started', queued) })
  await user.click(await screen.findByRole('button', { name: 'Cancel queued runs' }))
  expect(request).toHaveBeenCalledWith(`${base}/chat/threads/channel/cancel`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ cancelQueued: true, runIds: [queued.runId] }),
  }))
  await waitFor(() => expect(screen.queryByRole('button', { name: 'Cancel queued runs' })).toBeNull())
})

it('toggles light/dark theme, filters threads, populates starter prompts, and switches inspector tabs', async () => {
  const user = userEvent.setup()
  const second = { ...channel, id: 'second', title: 'Release checklist' }
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    if (url.pathname === `${base}/chat/threads`) return Response.json([channel, second])
    if (url.pathname === `${base}/chat/threads/channel`) return Response.json(channel)
    if (url.pathname.endsWith('/stream')) return streamingResponse().response
    return Response.json([])
  })
  render(<ChatWorkspace token="fixture" companyId="company" companyName="Shiftwork" threadId="channel" />)

  const chatApp = screen.getByRole('region', { name: 'Chat workspace' })
  expect(chatApp).toHaveAttribute('data-chat-theme', 'dark')
  await user.click(within(screen.getByRole('navigation', { name: 'Chat threads' })).getByRole('button', { name: 'Switch to light mode' }))
  expect(chatApp).toHaveAttribute('data-chat-theme', 'light')
  expect(window.localStorage.getItem('shiftwork:chat-theme')).toBe('light')

  const threadNav = within(screen.getByRole('navigation', { name: 'Chat threads' }))
  await threadNav.findByText('Release checklist')
  await user.type(screen.getByRole('searchbox', { name: 'Search threads' }), 'Release')
  expect(threadNav.queryByText('Field guide')).toBeNull()
  expect(threadNav.getByText('Release checklist')).toBeVisible()

  await user.click(await screen.findByRole('button', { name: 'Plan next steps' }))
  expect(screen.getByRole('textbox', { name: 'Message' })).toHaveValue('@scout Outline the next 3 concrete steps for this channel.')

  await user.click(screen.getByRole('tab', { name: 'Thread' }))
  expect(screen.getByText(/Select.*on any message to view nested replies here\./)).toBeVisible()
})
