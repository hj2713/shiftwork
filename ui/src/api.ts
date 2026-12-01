import type { Company, Profile, ProjectType, WorkStyle } from './types'
import { readEventStream, type ServerEvent } from './eventStream'
import type {
  Agent, AgentCostSummary, AgentInstructionFile, AgentOverviewSummary, AiConnection, ApprovalRequest, AuditEvent, BudgetPolicy, CostWindow, DocumentRevision,
  CompanyDocument, ConnectionAuthKind, ConnectionCapabilities, ConnectionHealth, DocumentSummary, EffectiveConnectionResolution, LocalChatGptAttempt, LocalRunner,
  LocalSubscriptionAttempt, LocalSubscriptionProvider, PairingCodeResponse, ProviderKind, RunStatus, TaskDetail, TaskRun, TaskStatus, TaskSummary,
  AgentToolGrant, AgentTraceSpan, CancelChatRunsResponse, ChatMessage, ChatStreamEvent, ChatThreadDetail, ChatThreadKind, ChatThreadSummary, ChatTriggeredRun, RunLogEntry,
  AgentMemoryEntry, AgentSecretSummary, CompanyPauseState, InstructionRevision, TaskPriority, ToolConnectionSummary,
} from './types'

export class ApiError extends Error {
  readonly status: number
  readonly details?: string
  readonly data?: { code?: string; activeRunId?: string }

  constructor(status: number, message: string, details?: string, data?: ApiError['data']) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.details = details
    this.data = data
  }
}

async function readErrorDetails(response: Response): Promise<{
  message?: string
  data?: ApiError['data']
}> {
  try {
    const contentType = response.headers.get('content-type') ?? ''
    if (!/\bapplication\/(?:[\w.-]+\+)?json\b/.test(contentType)) return {}
    const body = await response.json() as {
      message?: unknown; detail?: unknown; error?: unknown; code?: unknown
      details?: { activeRunId?: unknown }
    }
    const message = [body.detail, body.message, body.error].find(
      (value): value is string => typeof value === 'string' && Boolean(value.trim()),
    )
    return {
      message: message?.trim(),
      data: {
        code: typeof body.code === 'string' ? body.code : undefined,
        activeRunId: typeof body.details?.activeRunId === 'string' ? body.details.activeRunId : undefined,
      },
    }
  } catch {
    // Ignore unparseable error payloads and fall back to status-based messaging.
  }
  return {}
}

async function request(
  path: string,
  accessToken: string,
  init: RequestInit & { fallbackError: string },
): Promise<Response> {
  const { fallbackError, headers, ...rest } = init
  const response = await fetch(path, {
    cache: 'no-store',
    ...rest,
    headers: {
      Authorization: `Bearer ${accessToken}`,
      ...headers,
    },
  })

  if (!response.ok) {
    const { message, data } = await readErrorDetails(response)
    throw new ApiError(response.status, `${fallbackError} (HTTP ${response.status}).`, message, data)
  }

  return response
}

async function requestJson<T>(path: string, accessToken: string, init: RequestInit & { fallbackError: string }): Promise<T> {
  const response = await request(path, accessToken, init)
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}

export function fetchProfile(accessToken: string, signal?: AbortSignal): Promise<Profile> {
  return requestJson<Profile>('/api/me', accessToken, {
    signal,
    fallbackError: 'Could not load your Shiftwork profile',
  })
}

export function saveOnboardingProfile(
  accessToken: string,
  input: { displayName: string; projectType: ProjectType; workStyle: WorkStyle },
): Promise<Profile> {
  return requestJson<Profile>('/api/me/profile', accessToken, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
    fallbackError: 'Could not save your profile',
  })
}

export function fetchCompanies(accessToken: string, signal?: AbortSignal): Promise<Company[]> {
  return requestJson<Company[]>('/api/companies', accessToken, {
    signal,
    fallbackError: 'Could not load your companies',
  })
}

export function fetchCompany(accessToken: string, companyId: string, signal?: AbortSignal): Promise<Company> {
  return requestJson<Company>(`/api/companies/${encodeURIComponent(companyId)}`, accessToken, {
    signal,
    fallbackError: 'Could not load this company',
  })
}

export function createCompany(
  accessToken: string,
  input: { name: string; goal: string | null },
): Promise<Company> {
  return requestJson<Company>('/api/companies', accessToken, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
    fallbackError: 'Could not create company',
  })
}

export function updateCompany(
  accessToken: string,
  companyId: string,
  input: { name: string; goal: string | null },
): Promise<Company> {
  return requestJson<Company>(`/api/companies/${encodeURIComponent(companyId)}`, accessToken, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
    fallbackError: 'Could not save company settings',
  })
}

export type AgentChanges = Partial<Pick<Agent,
  'name' | 'jobTitle' | 'roleType' | 'description' | 'provider' | 'preferredAuthKind' |
  'connectionOverrideId' | 'useResponsibleUserDefault' | 'runnerId' | 'modelId' |
  'thinkingEffort' | 'timeoutSec' | 'graceSec' | 'permissions' | 'heartbeat' |
  'status' | 'reportsToAgentId'
>> & { webSearchEnabled?: boolean }

type AgentInput = AgentChanges & Pick<Agent, 'name' | 'jobTitle'> & {
  characterVersion?: string
  paletteId?: string
  rootInstructions?: string
}
type InstructionInput = Pick<AgentInstructionFile, 'filename' | 'content'> & { isRoot?: boolean }
type ConnectionInput = {
  label: string
  provider: ProviderKind
  authKind: ConnectionAuthKind
  secretValue?: string
  runnerId?: string
  isDefault?: boolean
}
type ConnectionChanges = { label?: string; health?: ConnectionHealth; secretValue?: string; isDefault?: boolean }
type ConnectionVerification = {
  health: ConnectionHealth
  message: string
  availableModels: string[]
  latencyMs: number
  verifiedAt: string
}
type TaskInput = Pick<TaskSummary, 'title'> & Partial<Pick<TaskSummary, 'priority' | 'assignedAgentId'>> & {
  description?: string | null
  overrideConnectionId?: string | null
  dueAt?: string | null
  linkedDocIds?: string[]
}
type TaskChanges = Partial<TaskInput> & { status?: TaskStatus }
type StartInput = { agentId?: string; overrideConnectionId?: string; allowManualFallback?: boolean }

function companyApi(companyId: string, resource: string, id?: string) {
  const path = `/api/companies/${encodeURIComponent(companyId)}/${resource}`
  return id === undefined ? path : `${path}/${encodeURIComponent(id)}`
}

function queryString(query: Record<string, string | number | undefined>) {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== '') params.set(key, String(value))
  }
  return params.size ? `?${params}` : ''
}

function read<T>(path: string, token: string, fallbackError: string, signal?: AbortSignal) {
  return requestJson<T>(path, token, { fallbackError, signal })
}

function write<T>(path: string, token: string, fallbackError: string, method: 'POST' | 'PUT' | 'PATCH' | 'DELETE', input?: object) {
  return requestJson<T>(path, token, {
    fallbackError,
    method,
    headers: input === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: input === undefined ? undefined : JSON.stringify(input),
  })
}

type ChatThreadChanges = { title?: string; participantAgentIds?: string[] }
type CreateChatThreadInput = ChatThreadChanges & {
  threadKind: ChatThreadKind; primaryAgentId?: string; taskId?: string; reuseExisting?: boolean
}

export function fetchChatThreads(token: string, companyId: string, query: { kind?: ChatThreadKind; agentId?: string } = {}, signal?: AbortSignal) {
  return read<ChatThreadSummary[]>(companyApi(companyId, 'chat/threads') + queryString(query), token, 'Could not load conversations', signal)
}

export function createChatThread(token: string, companyId: string, input: CreateChatThreadInput) {
  return write<ChatThreadDetail>(companyApi(companyId, 'chat/threads'), token, 'Could not open the conversation', 'POST', input)
}

export function fetchChatThread(token: string, companyId: string, threadId: string, signal?: AbortSignal) {
  return read<ChatThreadDetail>(companyApi(companyId, 'chat/threads', threadId), token, 'Could not load the conversation', signal)
}

export function updateChatThread(token: string, companyId: string, threadId: string, input: ChatThreadChanges) {
  return write<ChatThreadDetail>(companyApi(companyId, 'chat/threads', threadId), token, 'Could not update the conversation', 'PATCH', input)
}

export const chatMessagePageSize = 200

export function fetchChatMessages(token: string, companyId: string, threadId: string, afterSeq?: number, signal?: AbortSignal) {
  return read<ChatMessage[]>(`${companyApi(companyId, 'chat/threads', threadId)}/messages` +
    queryString({ afterSeq, limit: chatMessagePageSize }), token, 'Could not load messages', signal)
}

export function sendChatMessage(token: string, companyId: string, threadId: string, input: {
  body: string; targetAgentIds?: string[]; replyToMessageId?: string
}) {
  return write<{ userMessage: ChatMessage; triggeredRuns: ChatTriggeredRun[] }>(
    `${companyApi(companyId, 'chat/threads', threadId)}/messages`, token, 'Could not send the message', 'POST', input)
}

export function cancelChatRuns(token: string, companyId: string, threadId: string, input: { runIds?: string[]; cancelQueued?: boolean } = {}) {
  return write<CancelChatRunsResponse>(`${companyApi(companyId, 'chat/threads', threadId)}/cancel`,
    token, 'Could not stop agent runs', 'POST', input)
}

export async function streamChatThread(token: string, companyId: string, threadId: string, afterSeq: number, handlers: {
  lastEventId?: string
  onOpen: () => void
  onEvent: (event: ChatStreamEvent) => void
}, signal: AbortSignal) {
  const headers: Record<string, string> = { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' }
  if (handlers.lastEventId) headers['Last-Event-ID'] = handlers.lastEventId
  const query = handlers.lastEventId ? '' : queryString({ afterSeq })
  const response = await fetch(`${companyApi(companyId, 'chat/threads', threadId)}/stream${query}`,
    { headers, cache: 'no-store', signal })
  if (!response.ok || !response.body || !response.headers.get('content-type')?.includes('text/event-stream')) {
    await response.body?.cancel()
    throw new ApiError(response.status, 'Live chat updates are unavailable.')
  }
  handlers.onOpen()
  await readEventStream(response.body, signal, (frame) => {
    const event = parseChatEvent(frame)
    if (event) handlers.onEvent(event)
  })
}

function parseChatEvent({ name, data, id }: ServerEvent): ChatStreamEvent | undefined {
  if (!data) return
  let payload: Record<string, unknown>
  try { payload = JSON.parse(data) }
  catch { return }
  if (!payload || typeof payload !== 'object') return

  if (name === 'chat.message') {
    // The current Java controller wraps the row. The documented event sends it directly.
    const message = (payload.message ?? payload) as ChatMessage
    if (typeof message.id === 'string' && Number.isSafeInteger(message.seq)) return { type: name, message, id }
    return
  }
  if (name === 'chat.heartbeat' && typeof payload.timestamp === 'string') return { type: name, timestamp: payload.timestamp }
  if (typeof payload.runId !== 'string' || typeof payload.agentId !== 'string' || typeof payload.agentName !== 'string') return
  switch (name) {
    case 'chat.run.started':
    case 'chat.run.status':
    case 'chat.run.completed':
      if (typeof payload.status === 'string' && (name === 'chat.run.completed' || typeof payload.cancelRequested === 'boolean'))
        return { ...payload, type: name } as ChatStreamEvent
      break
    case 'chat.run.token':
      if (typeof payload.text === 'string' && Number.isSafeInteger(payload.sequence)) return { ...payload, type: name } as ChatStreamEvent
      break
    case 'chat.run.tool':
      if (payload.toolKind === 'GMAIL_READONLY' && typeof payload.allowed === 'boolean') return { ...payload, type: name } as ChatStreamEvent
      break
  }
}

export function turnMessageIntoTask(token: string, companyId: string, messageId: string, input: {
  title?: string; assignedAgentId?: string; priority?: TaskPriority
} = {}) {
  return write<TaskSummary>(`${companyApi(companyId, 'chat/messages', messageId)}/turn-into-task`, token, 'Could not create a task from this message', 'POST', input)
}

export function fetchThreadTraces(token: string, companyId: string, threadId: string, signal?: AbortSignal) {
  return read<AgentTraceSpan[]>(`${companyApi(companyId, 'chat/threads', threadId)}/traces`, token, 'Could not load agent traces', signal)
}

export function fetchRunExecutionLog(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<{ runId: string; storageAvailable: boolean; entries: RunLogEntry[] }>(
    `${companyApi(companyId, 'runs', runId)}/log`, token, 'Could not load the execution log', signal)
}

export function fetchGmailAvailable(token: string, companyId: string, signal?: AbortSignal) {
  return read<{ configured: boolean }>(companyApi(companyId, 'tools/gmail/available'), token, 'Could not check Gmail availability', signal)
}

export function startGmailOAuth(token: string, companyId: string, returnOrigin: string) {
  return write<{ authorizeUrl: string }>(companyApi(companyId, 'tools/gmail/start'), token, 'Could not start Gmail sign-in', 'POST', { returnOrigin })
}

export function fetchMyToolConnections(token: string, companyId: string, signal?: AbortSignal) {
  return read<ToolConnectionSummary[]>(companyApi(companyId, 'tools/connections'), token, 'Could not load personal tools', signal)
}

export function deleteToolConnection(token: string, companyId: string, toolConnectionId: string) {
  return write<void>(companyApi(companyId, 'tools/connections', toolConnectionId), token, 'Could not disconnect Gmail', 'DELETE')
}

export function fetchAgentToolGrants(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<AgentToolGrant[]>(`${companyApi(companyId, 'agents', agentId)}/tool-grants`, token, 'Could not load tool access', signal)
}

export function upsertAgentToolGrant(token: string, companyId: string, agentId: string, input: {
  toolConnectionId: string; capabilityMask: number
}) {
  return write<AgentToolGrant>(`${companyApi(companyId, 'agents', agentId)}/tool-grants`, token, 'Could not save tool access', 'PUT', input)
}

export function deleteAgentToolGrant(token: string, companyId: string, agentId: string, grantId: string) {
  return write<void>(`${companyApi(companyId, 'agents', agentId)}/tool-grants/${encodeURIComponent(grantId)}`, token, 'Could not revoke tool access', 'DELETE')
}

export function fetchAgents(token: string, companyId: string, signal?: AbortSignal) {
  return read<Agent[]>(companyApi(companyId, 'agents'), token, 'Could not load agents', signal)
}

export function fetchAgent(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<Agent>(companyApi(companyId, 'agents', agentId), token, 'Could not load agent', signal)
}

export function createAgent(token: string, companyId: string, input: AgentInput) {
  return write<Agent>(companyApi(companyId, 'agents'), token, 'Could not create agent', 'POST', input)
}

export function updateAgent(token: string, companyId: string, agentId: string, input: AgentChanges) {
  return write<Agent>(companyApi(companyId, 'agents', agentId), token, 'Could not save agent', 'PATCH', input)
}

export function setAgentPaused(token: string, companyId: string, agentId: string, paused: boolean) {
  const action = paused ? 'pause' : 'resume'
  return write<Agent>(`${companyApi(companyId, 'agents', agentId)}/${action}`, token, `Could not ${action} agent`, 'POST', {})
}

export function fetchAgentOverview(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<AgentOverviewSummary>(`${companyApi(companyId, 'agents', agentId)}/overview`, token, 'Could not load agent overview', signal)
}

export function fetchAgentInstructions(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<AgentInstructionFile[]>(`${companyApi(companyId, 'agents', agentId)}/instructions`, token, 'Could not load instruction files', signal)
}

export function createAgentInstruction(token: string, companyId: string, agentId: string, input: InstructionInput) {
  return write<AgentInstructionFile>(`${companyApi(companyId, 'agents', agentId)}/instructions`, token, 'Could not add instruction file', 'POST', input)
}

export function updateAgentInstruction(token: string, companyId: string, agentId: string, fileId: string, input: Partial<InstructionInput>) {
  return write<AgentInstructionFile>(`${companyApi(companyId, 'agents', agentId)}/instructions/${encodeURIComponent(fileId)}`, token, 'Could not save instruction file', 'PATCH', input)
}

export function deleteAgentInstruction(token: string, companyId: string, agentId: string, fileId: string) {
  return write<void>(`${companyApi(companyId, 'agents', agentId)}/instructions/${encodeURIComponent(fileId)}`, token, 'Could not delete instruction file', 'DELETE')
}

export function resolveAgentConnection(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<EffectiveConnectionResolution>(`${companyApi(companyId, 'agents', agentId)}/effective-connection`, token, 'Could not inspect connection', signal)
}

export function runAgentTest(token: string, companyId: string, agentId: string) {
  return write<TaskRun>(`${companyApi(companyId, 'agents', agentId)}/test`, token, 'Could not start agent test', 'POST', {})
}

export function fetchAgentActivity(token: string, companyId: string, agentId: string, query: {
  action?: string; entityType?: AuditEvent['entityType']; from?: string; to?: string
}, signal?: AbortSignal) {
  return read<AuditEvent[]>(`${companyApi(companyId, 'agents', agentId)}/activity${queryString(query)}`, token, 'Could not load activity', signal)
}

export function fetchAgentRuns(token: string, companyId: string, agentId: string, query: { status?: RunStatus; limit?: number }, signal?: AbortSignal) {
  return read<TaskRun[]>(`${companyApi(companyId, 'agents', agentId)}/runs${queryString({ limit: 200, ...query })}`, token, 'Could not load runs', signal)
}

export function fetchMyConnections(token: string, signal?: AbortSignal) {
  return read<AiConnection[]>('/api/me/connections', token, 'Could not load personal connections', signal)
}

export function fetchConnectionCapabilities(token: string, signal?: AbortSignal) {
  return read<ConnectionCapabilities>('/api/me/connections/capabilities', token, 'Could not load connection options', signal)
}

export function startLocalChatGptLogin(token: string) {
  return write<LocalChatGptAttempt>('/api/me/connections/local-chatgpt/start', token, 'Could not start ChatGPT sign-in', 'POST', {})
}

export function fetchLocalChatGptAttempt(token: string, attemptId: string, signal?: AbortSignal) {
  return read<LocalChatGptAttempt>(`/api/me/connections/local-chatgpt/attempts/${encodeURIComponent(attemptId)}`, token, 'Could not check ChatGPT sign-in', signal)
}

export function completeLocalChatGptLogin(token: string, attemptId: string, input: { label?: string; isDefault?: boolean }) {
  return write<AiConnection>(`/api/me/connections/local-chatgpt/attempts/${encodeURIComponent(attemptId)}/complete`, token, 'Could not save ChatGPT connection', 'POST', input)
}

export function cancelLocalChatGptAttempt(token: string, attemptId: string) {
  return write<void>(`/api/me/connections/local-chatgpt/attempts/${encodeURIComponent(attemptId)}`, token, 'Could not cancel ChatGPT sign-in', 'DELETE')
}

export function startLocalSubscriptionLogin(token: string, provider: LocalSubscriptionProvider) {
  return write<LocalSubscriptionAttempt>(`/api/me/connections/local-subscriptions/${provider}/start`, token, 'Could not start subscription sign-in', 'POST', {})
}

export function submitLocalSubscriptionCode(token: string, provider: LocalSubscriptionProvider, attemptId: string, code: string) {
  return write<LocalSubscriptionAttempt>(
    `/api/me/connections/local-subscriptions/${provider}/attempts/${encodeURIComponent(attemptId)}/code`,
    token, 'Could not verify authorization code', 'POST', { code },
  )
}

export function fetchLocalSubscriptionAttempt(token: string, provider: LocalSubscriptionProvider, attemptId: string, signal?: AbortSignal) {
  return read<LocalSubscriptionAttempt>(
    `/api/me/connections/local-subscriptions/${provider}/attempts/${encodeURIComponent(attemptId)}`,
    token, 'Could not check subscription sign-in', signal,
  )
}

export function completeLocalSubscriptionLogin(token: string, provider: LocalSubscriptionProvider, attemptId: string, input: { label?: string; isDefault?: boolean }) {
  return write<AiConnection>(
    `/api/me/connections/local-subscriptions/${provider}/attempts/${encodeURIComponent(attemptId)}/complete`,
    token, 'Could not save subscription connection', 'POST', input,
  )
}

export function cancelLocalSubscriptionAttempt(token: string, provider: LocalSubscriptionProvider, attemptId: string) {
  return write<void>(
    `/api/me/connections/local-subscriptions/${provider}/attempts/${encodeURIComponent(attemptId)}`,
    token, 'Could not cancel subscription sign-in', 'DELETE',
  )
}

export function startSiwcOAuth(token: string, input: { companyId?: string; label?: string; isDefault?: boolean; returnOrigin?: string }) {
  return write<{ authorizeUrl: string }>('/api/me/connections/siwc/start', token, 'Could not start ChatGPT sign-in', 'POST', input)
}

export function createMyConnection(token: string, input: ConnectionInput) {
  return write<AiConnection>('/api/me/connections', token, 'Could not add personal connection', 'POST', input)
}

export function fetchCompanyConnections(token: string, companyId: string, signal?: AbortSignal) {
  return read<AiConnection[]>(companyApi(companyId, 'connections'), token, 'Could not load company connections', signal)
}

export function createCompanyConnection(token: string, companyId: string, input: ConnectionInput & { authKind: 'SERVER_API_KEY'; secretValue: string }) {
  return write<AiConnection>(companyApi(companyId, 'connections'), token, 'Could not add company connection', 'POST', {
    ...input,
    scope: 'COMPANY_SHARED_ORG_API',
  })
}

export function updateConnection(token: string, connectionId: string, input: ConnectionChanges) {
  return write<AiConnection>(`/api/connections/${encodeURIComponent(connectionId)}`, token, 'Could not save connection', 'PATCH', input)
}

export function verifyConnection(token: string, connectionId: string) {
  return write<ConnectionVerification>(`/api/connections/${encodeURIComponent(connectionId)}/verify`, token, 'Could not verify connection', 'POST', {})
}

export function deleteConnection(token: string, connectionId: string) {
  return write<void>(`/api/connections/${encodeURIComponent(connectionId)}`, token, 'Could not remove connection', 'DELETE')
}

export function createRunnerPairingCode(token: string, input: { runnerLabel: string; companyId?: string }) {
  return write<PairingCodeResponse>('/api/runners/pairing-codes', token, 'Could not create pairing code', 'POST', input)
}

export type RunnerPairingStatus =
  | { status: 'PENDING' | 'EXPIRED' }
  | { status: 'PAIRED'; runner: LocalRunner }

export function fetchRunnerPairingStatus(token: string, pairingCodeId: string, signal?: AbortSignal) {
  return read<RunnerPairingStatus>(`/api/runners/pairing-codes/${encodeURIComponent(pairingCodeId)}`, token, 'Could not check pairing status', signal)
}

export function fetchRunners(token: string, companyId?: string, signal?: AbortSignal) {
  return read<LocalRunner[]>(`/api/runners${queryString({ companyId })}`, token, 'Could not load runners', signal)
}

export function deleteRunner(token: string, runnerId: string) {
  return write<void>(`/api/runners/${encodeURIComponent(runnerId)}`, token, 'Could not unpair runner', 'DELETE')
}

export function fetchTasks(token: string, companyId: string, query: { status?: TaskStatus; agentId?: string } = {}, signal?: AbortSignal) {
  return read<TaskSummary[]>(`${companyApi(companyId, 'tasks')}${queryString(query)}`, token, 'Could not load tasks', signal)
}

export function fetchTask(token: string, companyId: string, taskId: string, signal?: AbortSignal) {
  return read<TaskDetail>(companyApi(companyId, 'tasks', taskId), token, 'Could not load task', signal)
}

export function createTask(token: string, companyId: string, input: TaskInput) {
  return write<TaskDetail>(companyApi(companyId, 'tasks'), token, 'Could not create task', 'POST', input)
}

export function updateTask(token: string, companyId: string, taskId: string, input: TaskChanges) {
  return write<TaskDetail>(companyApi(companyId, 'tasks', taskId), token, 'Could not save task', 'PATCH', input)
}

export function startTaskRun(token: string, companyId: string, taskId: string, input: StartInput = {}) {
  return write<TaskRun>(`${companyApi(companyId, 'tasks', taskId)}/runs`, token, 'Could not start run', 'POST', input)
}

export function fetchRun(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<TaskRun>(companyApi(companyId, 'runs', runId), token, 'Could not load run', signal)
}

export function cancelRun(token: string, companyId: string, runId: string) {
  return write<TaskRun>(`${companyApi(companyId, 'runs', runId)}/cancel`, token, 'Could not cancel run', 'POST', {})
}

export function generateManualHandoff(token: string, companyId: string, taskId: string) {
  return write<TaskRun>(`${companyApi(companyId, 'tasks', taskId)}/manual-handoff`, token, 'Could not prepare manual handoff', 'POST', { action: 'GENERATE_PACKET' })
}

export function submitManualHandoff(token: string, companyId: string, runId: string, input: { resultText: string; markTaskDone: boolean }) {
  return write<TaskRun>(`${companyApi(companyId, 'runs', runId)}/manual-handoff`, token, 'Could not save manual result', 'POST', { action: 'SUBMIT_RESULT', ...input })
}

export { streamRunEvents } from './runStream'

export function fetchDocs(token: string, companyId: string, signal?: AbortSignal) {
  return read<DocumentSummary[]>(companyApi(companyId, 'docs'), token, 'Could not load documents', signal)
}

export function fetchDoc(token: string, companyId: string, docId: string, signal?: AbortSignal) {
  return read<CompanyDocument>(companyApi(companyId, 'docs', docId), token, 'Could not load document', signal)
}

export function createDoc(token: string, companyId: string, input: { title: string; content: string }) {
  return write<CompanyDocument>(companyApi(companyId, 'docs'), token, 'Could not create document', 'POST', input)
}

export function updateDoc(token: string, companyId: string, docId: string, input: { title: string; content: string }) {
  return write<CompanyDocument>(companyApi(companyId, 'docs', docId), token, 'Could not save document', 'PATCH', input)
}

export function fetchAgentCosts(token: string, agentId: string, window: CostWindow, range?: { from: string; to: string }, signal?: AbortSignal) {
  return read<AgentCostSummary>(`/api/agents/${encodeURIComponent(agentId)}/costs${queryString({ window, ...range })}`, token, 'Could not load agent costs', signal)
}

export function fetchAgentBudget(token: string, agentId: string, signal?: AbortSignal) {
  return read<BudgetPolicy>(`/api/agents/${encodeURIComponent(agentId)}/budgets`, token, 'Could not load the agent budget', signal)
}

export function upsertAgentBudget(token: string, agentId: string, input: Pick<BudgetPolicy, 'monthlyLimitUsd' | 'warnPct' | 'hardPausePct'>) {
  return write<BudgetPolicy>(`/api/agents/${encodeURIComponent(agentId)}/budgets`, token, 'Could not save the agent budget', 'PUT', input)
}

export function fetchApprovals(token: string, companyId: string, signal?: AbortSignal) {
  return read<ApprovalRequest[]>(`${companyApi(companyId, 'approvals')}?status=PENDING`, token, 'Could not load approvals', signal)
}

export function decideApproval(token: string, approvalId: string, decision: 'APPROVED' | 'REJECTED') {
  return write<void>(`/api/approvals/${encodeURIComponent(approvalId)}/decide`, token, 'Could not record the decision', 'POST', { decision })
}

export function fetchCompanyPause(token: string, companyId: string, signal?: AbortSignal) {
  return read<CompanyPauseState>(companyApi(companyId, 'kill-switch'), token, 'Could not load company pause status', signal)
}

export function setCompanyPause(token: string, companyId: string, paused: boolean, reason?: string) {
  return write<CompanyPauseState>(companyApi(companyId, 'kill-switch'), token, 'Could not change company pause status', 'POST', { paused, reason: reason || undefined })
}

export function fetchDocRevisions(token: string, companyId: string, docId: string, signal?: AbortSignal) {
  return read<DocumentRevision[]>(`${companyApi(companyId, 'docs', docId)}/revisions`, token, 'Could not load document history', signal)
}

export function restoreDocRevision(token: string, companyId: string, docId: string, revisionId: string) {
  return write<CompanyDocument>(`${companyApi(companyId, 'docs', docId)}/restore/${encodeURIComponent(revisionId)}`, token, 'Could not restore the revision', 'POST', {})
}

export function reconnectSiwcOAuth(token: string, connectionId: string, input: { companyId: string; returnOrigin: string }) {
  return write<{ authorizeUrl: string }>(`/api/me/connections/${encodeURIComponent(connectionId)}/siwc/reconnect`, token, 'Could not reconnect ChatGPT', 'POST', input)
}

export function fetchInstructionRevisions(token: string, companyId: string, agentId: string, fileId: string, signal?: AbortSignal) {
  return read<InstructionRevision[]>(`${companyApi(companyId, 'agents', agentId)}/instructions/${encodeURIComponent(fileId)}/revisions`, token, 'Could not load instruction history', signal)
}

export function restoreInstructionRevision(token: string, companyId: string, agentId: string, fileId: string, revisionId: string) {
  return write<AgentInstructionFile>(`${companyApi(companyId, 'agents', agentId)}/instructions/${encodeURIComponent(fileId)}/restore/${encodeURIComponent(revisionId)}`, token, 'Could not restore instructions', 'POST', {})
}

export function fetchAgentSecrets(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<AgentSecretSummary[]>(`${companyApi(companyId, 'agents', agentId)}/secrets`, token, 'Could not load secret bindings', signal)
}

export function bindAgentSecret(token: string, companyId: string, agentId: string, input: { alias: string; value: string }) {
  return write<AgentSecretSummary>(`${companyApi(companyId, 'agents', agentId)}/secrets`, token, 'Could not save secret binding', 'PUT', input)
}

export function deleteAgentSecret(token: string, companyId: string, agentId: string, secretId: string) {
  return write<void>(`${companyApi(companyId, 'agents', agentId)}/secrets/${encodeURIComponent(secretId)}`, token, 'Could not remove secret binding', 'DELETE')
}

export function fetchAgentMemory(token: string, companyId: string, agentId: string, signal?: AbortSignal) {
  return read<AgentMemoryEntry[]>(`${companyApi(companyId, 'agents', agentId)}/memory`, token, 'Could not load working memory', signal)
}

export function saveAgentMemory(token: string, companyId: string, agentId: string, input: { memoryKey: string; content: string }) {
  return write<AgentMemoryEntry>(`${companyApi(companyId, 'agents', agentId)}/memory`, token, 'Could not save memory entry', 'PUT', input)
}

export function deleteAgentMemory(token: string, companyId: string, agentId: string, memoryKey: string) {
  return write<void>(`${companyApi(companyId, 'agents', agentId)}/memory/${encodeURIComponent(memoryKey)}`, token, 'Could not remove memory entry', 'DELETE')
}

export async function fetchAgentActivityCsv(token: string, companyId: string, agentId: string, query: Parameters<typeof fetchAgentActivity>[3]) {
  const response = await request(`${companyApi(companyId, 'agents', agentId)}/activity${queryString({ ...query, export: 'csv' })}`, token, {
    headers: { Accept: 'text/csv' }, fallbackError: 'Could not export activity',
  })
  if (!response.headers.get('content-type')?.toLowerCase().startsWith('text/csv')) {
    throw new ApiError(response.status, 'Activity export did not return CSV.')
  }
  return response.blob()
}
