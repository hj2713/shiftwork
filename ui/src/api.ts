import type { DreamingRun, GitHubIntegration, GitHubPreferences, LearnedSkill, MemoryInput, MemoryRecord, MemoryTier, RunCheckpoint, RunMemoryCitation, SkillInput, WatchdogIntervention } from './phase5Types'
import type { Company, CompanyWorkspaceInfo, Profile, ProjectType, WorkStyle } from './types'
import { readEventStream, type ServerEvent } from './eventStream'
import type {
  RuntimeEngineDescriptor, RunSpillPage, RunVerificationSummary, Agent, AgentCostSummary, AgentInstructionFile, AgentOverviewSummary, AiConnection, ApprovalRequest, AuditEvent, BudgetPolicy, CostWindow, DocumentRevision,
  CompanyDocument, CompanyMember, ConnectionAuthKind, ConnectionCapabilities, ConnectionHealth, DocumentSummary, EffectiveConnectionResolution, LocalChatGptAttempt, LocalRunner,
  LocalSubscriptionAttempt, LocalSubscriptionProvider, PairingCodeResponse, ProviderKind, RunStatus, TaskActivityCategory, TaskActivityPage, TaskAssigneeType,
  TaskBlackboardFilter, TaskBlackboardPage, TaskClarification, TaskContractRevision, TaskDetail, TaskFieldSchema, TaskLabel, TaskMentionWakeupOutcome, TaskMissingField,
  TaskParticipant, TaskParticipantActorType, TaskParticipantRole, TaskPendingReviewer, TaskQueryFilters, TaskRadarCounts, TaskRelation, TaskRelationType,
  TaskReviewDecision, TaskReviewOutcome, TaskReviewPolicy, TaskRun, TaskStatus, TaskSummary, TaskTriageSuggestion, TaskType, TaskWakeupStatus, TaskWorkProduct,
  TaskWorkProductProvider, TaskWorkProductStatus, TaskWorkProductType, WorkProductDiff, RunPreviewSession, ApproveAndMergeResult,
  AgentToolGrant, AgentTraceSpan, CancelChatRunsResponse, ChatMessage, ChatStreamEvent, ChatThreadDetail, ChatThreadKind, ChatThreadSummary, ChatTriggeredRun, RunLogEntry,
  AgentMemoryEntry, AgentSecretSummary, CompanyPauseState, InstructionRevision, TaskPriority, ToolConnectionSummary,
  FeatureMilestoneProgress, ReferenceGraph, RouterDecision, SpeculativeSession, SteeringCommand, ThreadSubscription,
} from './types'

export class ApiError extends Error {
  readonly status: number
  readonly details?: string
  readonly data?: {
    code?: string
    activeRunId?: string
    currentVersion?: number
    blockingTaskKeys?: string[]
    missingFields?: TaskMissingField[]
    pendingReviewers?: TaskPendingReviewer[]
    reviewPolicy?: TaskReviewPolicy
  }

  constructor(status: number, message: string, details?: string, data?: ApiError['data']) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.details = details
    this.data = data
  }
}

function parseMissingFields(raw: unknown): TaskMissingField[] | undefined {
  if (!Array.isArray(raw)) return undefined
  const items: TaskMissingField[] = []
  for (const entry of raw) {
    if (!entry || typeof entry !== 'object') continue
    const obj = entry as Record<string, unknown>
    const fieldKey = typeof obj.fieldKey === 'string'
      ? obj.fieldKey
      : (typeof obj.key === 'string' ? obj.key : '')
    const label = typeof obj.label === 'string' ? obj.label : fieldKey
    if (!fieldKey && !label) continue
    items.push({
      fieldKey: fieldKey || label,
      ...(typeof obj.key === 'string' ? { key: obj.key } : {}),
      label,
      fieldSource: obj.fieldSource === 'CUSTOM' ? 'CUSTOM' : obj.fieldSource === 'CORE' ? 'CORE' : undefined,
      fieldType: typeof obj.fieldType === 'string' ? obj.fieldType as TaskMissingField['fieldType'] : undefined,
      options: Array.isArray(obj.options) ? obj.options.filter((v): v is string => typeof v === 'string') : undefined,
      reason: typeof obj.reason === 'string' ? obj.reason : undefined,
      requiredAt: typeof obj.requiredAt === 'string' ? obj.requiredAt as TaskMissingField['requiredAt'] : undefined,
    })
  }
  return items.length > 0 ? items : undefined
}

function parsePendingReviewers(raw: unknown): TaskPendingReviewer[] | undefined {
  if (!Array.isArray(raw)) return undefined
  const items: TaskPendingReviewer[] = []
  for (const entry of raw) {
    if (!entry || typeof entry !== 'object') continue
    const obj = entry as Record<string, unknown>
    const name = typeof obj.name === 'string' ? obj.name : (typeof obj.displayName === 'string' ? obj.displayName : 'Reviewer')
    const reviewerType = obj.reviewerType === 'AGENT' ? 'AGENT' : 'USER'
    items.push({
      reviewerType,
      reviewerUserId: typeof obj.reviewerUserId === 'string' ? obj.reviewerUserId : null,
      reviewerAgentId: typeof obj.reviewerAgentId === 'string' ? obj.reviewerAgentId : null,
      name,
      status: typeof obj.status === 'string' ? obj.status : null,
      reason: typeof obj.reason === 'string' ? obj.reason : undefined,
    })
  }
  return items.length > 0 ? items : undefined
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
      currentVersion?: unknown; blockingTaskKeys?: unknown; missingFields?: unknown; pendingReviewers?: unknown; reviewPolicy?: unknown
      details?: {
        activeRunId?: unknown; currentVersion?: unknown; blockingTaskKeys?: unknown
        missingFields?: unknown; pendingReviewers?: unknown; reviewPolicy?: unknown
      }
    }
    const nestedError = body.error && typeof body.error === 'object'
      ? body.error as {
        message?: unknown; detail?: unknown; code?: unknown
        currentVersion?: unknown; blockingTaskKeys?: unknown; missingFields?: unknown; pendingReviewers?: unknown; reviewPolicy?: unknown
        details?: {
          activeRunId?: unknown; currentVersion?: unknown; blockingTaskKeys?: unknown
          missingFields?: unknown; pendingReviewers?: unknown; reviewPolicy?: unknown
        }
      }
      : undefined
    const root = nestedError ?? body
    const message = [body.detail, root.detail, root.message, body.message, typeof body.error === 'string' ? body.error : undefined].find(
      (value): value is string => typeof value === 'string' && Boolean(value.trim()),
    )
    const rawCurrentVersion = root.details?.currentVersion ?? root.currentVersion ?? body.details?.currentVersion ?? body.currentVersion
    const rawBlocking = root.details?.blockingTaskKeys ?? root.blockingTaskKeys ?? body.details?.blockingTaskKeys ?? body.blockingTaskKeys
    const blockingTaskKeys = Array.isArray(rawBlocking)
      ? rawBlocking.filter((item): item is string => typeof item === 'string' && Boolean(item.trim()))
      : undefined
    const missingFields = parseMissingFields(
      root.details?.missingFields ?? root.missingFields ?? body.details?.missingFields ?? body.missingFields,
    )
    const pendingReviewers = parsePendingReviewers(
      root.details?.pendingReviewers ?? root.pendingReviewers ?? body.details?.pendingReviewers ?? body.pendingReviewers,
    )
    const rawPolicy = root.details?.reviewPolicy ?? root.reviewPolicy ?? body.details?.reviewPolicy ?? body.reviewPolicy
    return {
      message: message?.trim(),
      data: {
        code: typeof root.code === 'string' ? root.code : (typeof body.code === 'string' ? body.code : undefined),
        activeRunId: typeof root.details?.activeRunId === 'string'
          ? root.details.activeRunId
          : (typeof body.details?.activeRunId === 'string' ? body.details.activeRunId : undefined),
        currentVersion: typeof rawCurrentVersion === 'number' && Number.isFinite(rawCurrentVersion) ? rawCurrentVersion : undefined,
        ...(blockingTaskKeys?.length ? { blockingTaskKeys } : {}),
        ...(missingFields ? { missingFields } : {}),
        ...(pendingReviewers ? { pendingReviewers } : {}),
        ...(typeof rawPolicy === 'string' ? { reviewPolicy: rawPolicy as TaskReviewPolicy } : {}),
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

export function fetchCompanyWorkspace(accessToken: string, companyId: string, signal?: AbortSignal) {
  return read<CompanyWorkspaceInfo>(companyApi(companyId, 'workspace'), accessToken, 'Could not load the Git workspace', signal)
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
  'connectionOverrideId' | 'useResponsibleUserDefault' | 'runnerId' | 'modelId' | 'engineId' |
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
  acceptanceCriteria?: string | null
  assigneeType?: TaskAssigneeType
  assigneeUserId?: string | null
  overrideConnectionId?: string | null
  dueAt?: string | null
  linkedDocIds?: string[]
  labelIds?: string[]
  parentTaskId?: string | null
  status?: TaskStatus
  taskTypeId?: string | null
  taskTypeKey?: string | null
  customFields?: Record<string, unknown> | null
  reviewPolicy?: TaskReviewPolicy | null
}
type TaskChanges = Partial<TaskInput> & { status?: TaskStatus; expectedVersion?: number }
type StartInput = { agentId?: string; overrideConnectionId?: string; allowManualFallback?: boolean }

function companyApi(companyId: string, resource: string, id?: string) {
  const path = `/api/companies/${encodeURIComponent(companyId)}/${resource}`
  return id === undefined ? path : `${path}/${encodeURIComponent(id)}`
}

function queryString(query: Record<string, string | number | boolean | undefined>) {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== '' && value !== false) params.set(key, String(value))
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

export function fetchChatMessageReplies(token: string, companyId: string, threadId: string, messageId: string,
  afterSeq?: number, signal?: AbortSignal) {
  return read<{ parent: ChatMessage; replies: ChatMessage[]; totalReplies: number; hasMore: boolean; nextAfterSeq: number | null }>(
    `${companyApi(companyId, 'chat/threads', threadId)}/messages/${encodeURIComponent(messageId)}/replies` +
    queryString({ afterSeq, limit: chatMessagePageSize }), token, 'Could not load replies', signal)
}

export function sendChatMessage(token: string, companyId: string, threadId: string, input: {
  body: string; targetAgentIds?: string[]; targetUserIds?: string[]; replyToMessageId?: string; clientRequestId?: string
}) {
  return write<{ userMessage: ChatMessage; triggeredRuns: ChatTriggeredRun[]; wakeupOutcomes?: TaskMentionWakeupOutcome[] }>(
    `${companyApi(companyId, 'chat/threads', threadId)}/messages`, token, 'Could not send the message', 'POST', input)
}

export function cancelChatRuns(token: string, companyId: string, threadId: string, input: { runIds?: string[]; cancelQueued?: boolean } = {}) {
  return write<CancelChatRunsResponse>(`${companyApi(companyId, 'chat/threads', threadId)}/cancel`,
    token, 'Could not stop agent runs', 'POST', input)
}

type DiscussionStreamHandlers = {
  lastEventId?: string
  onOpen: () => void
  onEvent: (event: ChatStreamEvent) => void
}

export function streamChatThread(token: string, companyId: string, threadId: string, afterSeq: number,
  handlers: DiscussionStreamHandlers, signal: AbortSignal) {
  return streamDiscussion(token, `${companyApi(companyId, 'chat/threads', threadId)}/stream`, afterSeq, handlers, signal)
}

export function streamTaskBlackboard(token: string, companyId: string, taskId: string, afterSeq: number,
  handlers: DiscussionStreamHandlers, signal: AbortSignal) {
  return streamDiscussion(token, `${companyApi(companyId, 'tasks', taskId)}/stream`, afterSeq, handlers, signal)
}

async function streamDiscussion(token: string, path: string, afterSeq: number, handlers: DiscussionStreamHandlers, signal: AbortSignal) {
  const headers: Record<string, string> = { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' }
  if (handlers.lastEventId) headers['Last-Event-ID'] = handlers.lastEventId
  const query = handlers.lastEventId ? '' : queryString({ afterSeq })
  const response = await fetch(`${path}${query}`,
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
  if (name === 'task.activity' || name === 'task.clarification') return { type: name, payload, id }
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
    case 'chat.run.part':
      if (typeof payload.partId === 'string' && Number.isSafeInteger(payload.order)
        && ['STREAMING', 'COMPLETE', 'FAILED'].includes(String(payload.state))
        && payload.part && typeof payload.part === 'object') return { ...payload, type: name } as ChatStreamEvent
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

export function fetchCompanyMembers(token: string, companyId: string, signal?: AbortSignal) {
  return read<CompanyMember[]>(companyApi(companyId, 'members'), token, 'Could not load company members', signal)
}

export function fetchTasks(token: string, companyId: string, query: TaskQueryFilters = {}, signal?: AbortSignal) {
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

export function markTaskRead(token: string, companyId: string, taskId: string, unread = false) {
  return write<void>(`${companyApi(companyId, 'tasks', taskId)}/read`, token,
    unread ? 'Could not mark task unread' : 'Could not mark task read',
    unread ? 'DELETE' : 'POST', unread ? undefined : {})
}

export function addTaskParticipant(token: string, companyId: string, taskId: string, input: {
  participantType: TaskParticipantActorType
  userId?: string
  agentId?: string
  role: TaskParticipantRole
}) {
  return write<TaskParticipant>(`${companyApi(companyId, 'tasks', taskId)}/participants`, token,
    'Could not add participant', 'POST', input)
}

export function removeTaskParticipant(token: string, companyId: string, taskId: string, participantId: string) {
  return write<void>(`${companyApi(companyId, 'tasks', taskId)}/participants/${encodeURIComponent(participantId)}`,
    token, 'Could not remove participant', 'DELETE')
}

export function fetchTaskActivity(token: string, companyId: string, taskId: string, query: {
  category?: TaskActivityCategory
  beforeSeq?: number
  limit?: number
} = {}, signal?: AbortSignal) {
  return read<TaskActivityPage>(`${companyApi(companyId, 'tasks', taskId)}/activity${queryString(query)}`,
    token, 'Could not load task activity', signal)
}

export function fetchTaskContractRevisions(token: string, companyId: string, taskId: string, signal?: AbortSignal) {
  return read<TaskContractRevision[]>(`${companyApi(companyId, 'tasks', taskId)}/contract-revisions`,
    token, 'Could not load contract history', signal)
}

export function fetchTaskLabels(token: string, companyId: string, signal?: AbortSignal) {
  return read<TaskLabel[]>(companyApi(companyId, 'task-labels'), token, 'Could not load labels', signal)
}

export function createTaskLabel(token: string, companyId: string, input: { name: string; color: string }) {
  return write<TaskLabel>(companyApi(companyId, 'task-labels'), token, 'Could not create label', 'POST', input)
}

export function deleteTaskLabel(token: string, companyId: string, labelId: string) {
  return write<void>(companyApi(companyId, 'task-labels', labelId), token, 'Could not delete label', 'DELETE')
}

export function fetchTaskBlackboard(token: string, companyId: string, taskId: string, query: {
  filter?: TaskBlackboardFilter
  beforeCursor?: string
  beforeSeq?: number
  limit?: number
} = {}, signal?: AbortSignal) {
  const apiFilter = query.filter === 'HISTORY' ? 'ACTIVITY' : query.filter
  return read<TaskBlackboardPage>(
    `${companyApi(companyId, 'tasks', taskId)}/timeline${queryString({ ...query, filter: apiFilter })}`,
    token, 'Could not load task timeline', signal)
}

export function fetchTaskThread(token: string, companyId: string, taskId: string, signal?: AbortSignal) {
  return read<ChatThreadSummary>(`${companyApi(companyId, 'tasks', taskId)}/thread`,
    token, 'Could not open task thread', signal)
}

export function postTaskComment(token: string, companyId: string, taskId: string, input: {
  body: string
  mentionAgentIds?: string[]
  mentionUserIds?: string[]
  replyToMessageId?: string
  clientRequestId?: string
}) {
  return write<{
    threadId: string
    message: ChatMessage
    mentionedAgentIds?: string[]
    mentionedUserIds?: string[]
    wakeups?: TaskMentionWakeupOutcome[]
    deduplicated?: boolean
  }>(`${companyApi(companyId, 'tasks', taskId)}/comments`, token, 'Could not post task comment', 'POST', input)
}

export function fetchTaskClarifications(token: string, companyId: string, taskId: string, signal?: AbortSignal) {
  return read<TaskClarification[]>(`${companyApi(companyId, 'tasks', taskId)}/clarifications`,
    token, 'Could not load clarifications', signal)
}

export async function answerTaskClarification(token: string, companyId: string, taskId: string, clarificationId: string, input: {
  selectedOption?: string; answerText?: string
}): Promise<TaskClarification> {
  const result = await write<TaskClarification | { clarification: TaskClarification; delivery?: { deliveryMode?: TaskClarification['deliveryMode']; runId?: string | null }; triggeredRunId?: string | null }>(
    `${companyApi(companyId, 'tasks', taskId)}/clarifications/${encodeURIComponent(clarificationId)}/answer`,
    token, 'Could not submit clarification answer', 'POST', input)
  if (result && typeof result === 'object' && 'clarification' in result && result.clarification) {
    return {
      ...result.clarification,
      deliveryMode: result.clarification.deliveryMode ?? result.delivery?.deliveryMode ?? null,
      resumedRunId: result.clarification.resumedRunId ?? result.delivery?.runId ?? result.triggeredRunId ?? null,
    }
  }
  return result as TaskClarification
}

export function dismissTaskClarification(token: string, companyId: string, taskId: string, clarificationId: string) {
  return write<TaskClarification>(
    `${companyApi(companyId, 'tasks', taskId)}/clarifications/${encodeURIComponent(clarificationId)}/dismiss`,
    token, 'Could not dismiss clarification', 'POST', {})
}

export async function wakeTaskNow(token: string, companyId: string, taskId: string) {
  try {
    const runOrWake = await write<TaskRun | { runId?: string; status?: RunStatus; wakeupStatus?: TaskWakeupStatus }>(
      `${companyApi(companyId, 'tasks', taskId)}/wake`,
      token, 'Could not wake agent', 'POST', {})
    if (runOrWake && 'id' in runOrWake && typeof runOrWake.id === 'string') {
      return { runId: runOrWake.id, status: runOrWake.status }
    }
    return runOrWake as { runId?: string; status?: RunStatus; wakeupStatus?: TaskWakeupStatus }
  } catch (error) {
    if (error instanceof ApiError && (error.status === 404 || error.status === 405)) {
      return write<{ runId?: string; status?: RunStatus; wakeupStatus?: TaskWakeupStatus }>(
        `${companyApi(companyId, 'tasks', taskId)}/wake-now`,
        token, 'Could not wake agent', 'POST', {})
    }
    throw error
  }
}

export async function fetchTaskRadarCounts(token: string, companyId: string, signal?: AbortSignal): Promise<TaskRadarCounts> {
  try {
    return await read<TaskRadarCounts>(`${companyApi(companyId, 'tasks')}/radar`,
      token, 'Could not load waiting-on counts', signal)
  } catch (error) {
    if (error instanceof ApiError && (error.status === 404 || error.status === 405)) {
      return read<TaskRadarCounts>(`${companyApi(companyId, 'tasks')}/radar-counts`,
        token, 'Could not load waiting-on counts', signal)
    }
    throw error
  }
}

export async function fetchTaskSubtasks(token: string, companyId: string, taskId: string, signal?: AbortSignal): Promise<TaskSummary[]> {
  const list = await read<TaskSummary[]>(`${companyApi(companyId, 'tasks', taskId)}/subtasks`,
    token, 'Could not load subtasks', signal)
  return Array.isArray(list)
    ? list.map((item) => ({
      ...item,
      issueKey: item.issueKey ?? item.taskKey ?? '',
    }))
    : []
}

type RawTaskRelation = Partial<TaskRelation> & {
  sourceIssueKey?: string
  sourceTitle?: string
  sourceStatus?: TaskStatus
  targetIssueKey?: string
  targetTitle?: string
  targetStatus?: TaskStatus
}

function normalizeTaskRelation(raw: RawTaskRelation): TaskRelation {
  return {
    id: String(raw.id ?? ''),
    companyId: String(raw.companyId ?? ''),
    sourceTaskId: String(raw.sourceTaskId ?? ''),
    sourceTaskKey: String(raw.sourceTaskKey ?? raw.sourceIssueKey ?? ''),
    sourceTaskTitle: String(raw.sourceTaskTitle ?? raw.sourceTitle ?? ''),
    sourceTaskStatus: (raw.sourceTaskStatus ?? raw.sourceStatus ?? 'TODO') as TaskStatus,
    targetTaskId: String(raw.targetTaskId ?? ''),
    targetTaskKey: String(raw.targetTaskKey ?? raw.targetIssueKey ?? ''),
    targetTaskTitle: String(raw.targetTaskTitle ?? raw.targetTitle ?? ''),
    targetTaskStatus: (raw.targetTaskStatus ?? raw.targetStatus ?? 'TODO') as TaskStatus,
    relationType: (raw.relationType ?? 'RELATES_TO') as TaskRelationType,
    createdByType: raw.createdByType,
    createdByLabel: raw.createdByLabel,
    createdAt: String(raw.createdAt ?? ''),
  }
}

export async function fetchTaskRelations(token: string, companyId: string, taskId: string, signal?: AbortSignal): Promise<TaskRelation[]> {
  const list = await read<RawTaskRelation[]>(`${companyApi(companyId, 'tasks', taskId)}/relations`,
    token, 'Could not load task dependencies', signal)
  return Array.isArray(list) ? list.map(normalizeTaskRelation) : []
}

export async function createTaskRelation(token: string, companyId: string, taskId: string, input: {
  sourceTaskId: string
  targetTaskId: string
  relationType: TaskRelationType
  direction?: 'OUTGOING' | 'INCOMING'
}): Promise<TaskRelation> {
  const created = await write<RawTaskRelation>(`${companyApi(companyId, 'tasks', taskId)}/relations`,
    token, 'Could not add task link', 'POST', input)
  return normalizeTaskRelation(created)
}

export function deleteTaskRelation(token: string, companyId: string, taskId: string, relationId: string) {
  return write<void>(`${companyApi(companyId, 'tasks', taskId)}/relations/${encodeURIComponent(relationId)}`,
    token, 'Could not remove task link', 'DELETE')
}

export function fetchTaskTypes(token: string, companyId: string, signal?: AbortSignal) {
  return read<TaskType[]>(companyApi(companyId, 'task-types'), token, 'Could not load task types', signal)
}

export type TaskTypeInput = {
  key: string
  name: string
  description?: string | null
  icon?: string | null
  fieldSchema: TaskFieldSchema[]
  reviewPolicy?: TaskReviewPolicy
  isDefault?: boolean
  archived?: boolean
}

export function createTaskType(token: string, companyId: string, input: TaskTypeInput) {
  return write<TaskType>(companyApi(companyId, 'task-types'), token, 'Could not create task type', 'POST', input)
}

export function updateTaskType(token: string, companyId: string, taskTypeId: string, input: Partial<TaskTypeInput>) {
  return write<TaskType>(companyApi(companyId, 'task-types', taskTypeId), token, 'Could not update task type', 'PATCH', input)
}

export function suggestTaskTriage(token: string, companyId: string, taskId: string) {
  return write<TaskTriageSuggestion>(`${companyApi(companyId, 'tasks', taskId)}/triage-suggest`,
    token, 'Could not draft task triage details', 'POST', {})
}

export function fetchTaskWorkProducts(token: string, companyId: string, taskId: string, signal?: AbortSignal) {
  return read<TaskWorkProduct[]>(`${companyApi(companyId, 'tasks', taskId)}/work-products`,
    token, 'Could not load deliverables and code links', signal)
}

export function fetchWorkProductDiff(token: string, companyId: string, taskId: string, productId: string, signal?: AbortSignal) {
  return read<WorkProductDiff>(`${companyApi(companyId, 'tasks', taskId)}/work-products/${encodeURIComponent(productId)}/diff`,
    token, 'Could not load branch changes', signal)
}

export function approveAndMerge(
  token: string, companyId: string, taskId: string,
  input: { workProductId: string; expectedHeadCommitSha: string; expectedContractVersion: number },
) {
  return write<ApproveAndMergeResult>(`${companyApi(companyId, 'tasks', taskId)}/approve-and-merge`,
    token, 'Could not approve and merge', 'POST', { ...input, markTaskDone: false })
}

export function requestDeliverableChanges(
  token: string, companyId: string, taskId: string,
  input: { workProductId: string; runId: string; note: string },
) {
  return write<TaskReviewDecision>(`${companyApi(companyId, 'tasks', taskId)}/request-changes`,
    token, 'Could not request changes', 'POST', input)
}

export type TaskWorkProductInput = {
  productType: TaskWorkProductType
  provider?: TaskWorkProductProvider
  title: string
  url?: string | null
  branchName?: string | null
  commitSha?: string | null
  status?: TaskWorkProductStatus
  isPrimary?: boolean
  runId?: string | null
}

export function createTaskWorkProduct(token: string, companyId: string, taskId: string, input: TaskWorkProductInput) {
  return write<TaskWorkProduct>(`${companyApi(companyId, 'tasks', taskId)}/work-products`,
    token, 'Could not attach deliverable', 'POST', input)
}

export function updateTaskWorkProduct(
  token: string,
  companyId: string,
  taskId: string,
  workProductId: string,
  input: Partial<Pick<TaskWorkProduct, 'title' | 'url' | 'status' | 'isPrimary'>>,
) {
  return write<TaskWorkProduct>(`${companyApi(companyId, 'tasks', taskId)}/work-products/${encodeURIComponent(workProductId)}`,
    token, 'Could not update deliverable', 'PATCH', input)
}

export async function fetchTaskReviews(token: string, companyId: string, taskId: string, signal?: AbortSignal): Promise<TaskReviewDecision[]> {
  try {
    return await read<TaskReviewDecision[]>(`${companyApi(companyId, 'tasks', taskId)}/reviews`,
      token, 'Could not load review decisions', signal)
  } catch (error) {
    if (error instanceof ApiError && (error.status === 404 || error.status === 405)) {
      return read<TaskReviewDecision[]>(`${companyApi(companyId, 'tasks', taskId)}/review-decisions`,
        token, 'Could not load review decisions', signal)
    }
    throw error
  }
}

export async function submitTaskReview(
  token: string,
  companyId: string,
  taskId: string,
  input: { outcome: TaskReviewOutcome; note?: string | null; runId?: string | null },
): Promise<{ decision?: TaskReviewDecision; task?: TaskDetail } & Partial<TaskReviewDecision>> {
  try {
    return await write<{ decision?: TaskReviewDecision; task?: TaskDetail } & Partial<TaskReviewDecision>>(
      `${companyApi(companyId, 'tasks', taskId)}/reviews`,
      token, 'Could not submit review decision', 'POST', input)
  } catch (error) {
    if (error instanceof ApiError && (error.status === 404 || error.status === 405)) {
      return write<{ decision?: TaskReviewDecision; task?: TaskDetail } & Partial<TaskReviewDecision>>(
        `${companyApi(companyId, 'tasks', taskId)}/review-decisions`,
        token, 'Could not submit review decision', 'POST', input)
    }
    throw error
  }
}

export function startTaskRun(token: string, companyId: string, taskId: string, input: StartInput = {}) {
  return write<TaskRun>(`${companyApi(companyId, 'tasks', taskId)}/runs`, token, 'Could not start run', 'POST', input)
}

export function fetchRun(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<TaskRun>(companyApi(companyId, 'runs', runId), token, 'Could not load run', signal)
}

export function fetchRunVerification(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<RunVerificationSummary>(`${companyApi(companyId, 'runs', runId)}/verification`, token,
    'Could not load verification evidence', signal)
}

export function createRunPreviewSession(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return requestJson<RunPreviewSession>(`${companyApi(companyId, 'runs', runId)}/preview-session`, token, {
    method: 'POST', signal, redirect: 'error', fallbackError: 'Could not open the live preview',
  })
}

export async function fetchVerificationScreenshot(
  token: string, companyId: string, runId: string, artifactId: string, signal?: AbortSignal,
) {
  const path = `${companyApi(companyId, 'runs', runId)}/verification/artifacts/${encodeURIComponent(artifactId)}`
  const response = await request(path, token, { signal, redirect: 'error', fallbackError: 'Could not load screenshot' })
  const maxBytes = 8 * 1024 * 1024
  const contentType = response.headers.get('content-type')
  if (contentType !== 'image/png' || Number(response.headers.get('content-length')) > maxBytes) {
    await response.body?.cancel()
    throw new ApiError(0, 'Invalid verification screenshot.')
  }
  const reader = response.body?.getReader()
  if (!reader) throw new ApiError(0, 'Verification screenshot is unavailable.')
  const chunks: Uint8Array<ArrayBuffer>[] = []
  let size = 0
  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      size += value.byteLength
      if (size > maxBytes) {
        await reader.cancel()
        throw new ApiError(0, 'Verification screenshot exceeds the display limit.')
      }
      chunks.push(new Uint8Array(value))
    }
  } finally {
    reader.releaseLock()
  }
  return new Blob(chunks, { type: contentType })
}

export function fetchRuntimeEngines(token: string, companyId: string, signal?: AbortSignal) {
  return read<RuntimeEngineDescriptor[]>(`${companyApi(companyId, 'runtime')}/engines`, token, 'Could not load runtime engines', signal)
}

export async function fetchRunSpillPage(token: string, companyId: string, runId: string, spillId: string,
  query: { cursor?: string; grep?: string; limit?: number; byteOffset?: number; maxBytes?: number }, signal?: AbortSignal) {
  const url = `${companyApi(companyId, 'runs', runId)}/spills/${encodeURIComponent(spillId)}`
  const response = await request(url + queryString(query), token, { fallbackError: 'Could not load log', signal })
  const reader = response.body?.getReader()
  if (!reader) throw new ApiError(502, 'The log response was empty.')
  const decoder = new TextDecoder()
  let size = 0
  let json = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      size += value.byteLength
      if (size > 512 * 1024) {
        await reader.cancel().catch(() => {})
        throw new ApiError(413, 'This log search returned too much text. Narrow your search or browse by page.')
      }
      json += decoder.decode(value, { stream: true })
    }
    return JSON.parse(json + decoder.decode()) as RunSpillPage
  } finally {
    reader.releaseLock()
  }
}

export function updateWorkspaceConcurrency(token: string, companyId: string, maxConcurrentRuns: number) {
  return write<CompanyWorkspaceInfo>(companyApi(companyId, 'workspace'), token, 'Could not save run limit', 'PATCH', { maxConcurrentRuns })
}

export function pruneCompanyWorkspace(token: string, companyId: string) {
  return write<{ prunedCount: number }>(`${companyApi(companyId, 'workspace')}/prune`, token, 'Could not clean up stale worktrees', 'POST', {})
}

export function cancelRun(token: string, companyId: string, runId: string) {
  return write<TaskRun>(`${companyApi(companyId, 'runs', runId)}/cancel`, token, 'Could not cancel run', 'POST', {})
}

export function fetchRouterDecisions(token: string, companyId: string, signal?: AbortSignal) {
  return read<RouterDecision[]>(`${companyApi(companyId, 'router/decisions')}?limit=200`, token, 'Could not load routing decisions', signal)
}

export function fetchReferenceGraph(token: string, companyId: string, rootType: 'TASK' | 'THREAD', rootId: string, signal?: AbortSignal) {
  return read<ReferenceGraph>(companyApi(companyId, 'reference-graph') + queryString({ rootType, rootId }),
    token, 'Could not load related context', signal)
}

export function fetchThreadSubscriptions(token: string, companyId: string, scope: 'tasks' | 'threads', id: string, signal?: AbortSignal) {
  return read<ThreadSubscription[]>(`${companyApi(companyId, scope, id)}/subscriptions`, token, 'Could not load thread subscriptions', signal)
}

export function fetchRunMilestones(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<FeatureMilestoneProgress>(`${companyApi(companyId, 'runs', runId)}/milestones`, token, 'Could not load milestones', signal)
}

export function fetchRunSpeculation(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<SpeculativeSession[]>(`${companyApi(companyId, 'runs', runId)}/speculative`, token, 'Could not load approval preparation', signal)
}

export function steerRun(token: string, companyId: string, runId: string, guidance: string) {
  return write<SteeringCommand>(`${companyApi(companyId, 'runs', runId)}/steer`, token, 'Could not send guidance', 'POST', { guidance })
}

export function stopRun(token: string, companyId: string, runId: string) {
  return write<TaskRun>(`${companyApi(companyId, 'runs', runId)}/stop`, token, 'Could not stop run', 'POST', { preserveWorktree: true })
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

export function fetchApprovals(token: string, companyId: string, signal?: AbortSignal, options: {
  agentId?: string; status?: ApprovalRequest['status']
} = {}) {
  const query = queryString({ status: options.status ?? 'PENDING', agentId: options.agentId })
  return read<ApprovalRequest[]>(`${companyApi(companyId, 'approvals')}${query}`, token, 'Could not load approvals', signal)
}

export function decideApproval(token: string, approvalId: string, decision: 'APPROVED' | 'REJECTED', selectedOptionId?: string) {
  return write<{ approvedTaskId?: string | null } | void>(`/api/approvals/${encodeURIComponent(approvalId)}/decide`, token, 'Could not record the decision', 'POST', { decision, selectedOptionId })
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

export function fetchCompanyMemory(token: string, companyId: string, tier: MemoryTier, includeArchived: boolean, signal?: AbortSignal) {
  return read<MemoryRecord[]>(companyApi(companyId, 'memory/records') + queryString({ tier, includeArchived }), token, 'Could not load company memory', signal)
}

export function saveCompanyMemory(token: string, companyId: string, input: MemoryInput) {
  return write<MemoryRecord>(companyApi(companyId, 'memory/records'), token, 'Could not save memory', 'PUT', input)
}

export function pinCompanyMemory(token: string, companyId: string, id: string, pinned: boolean) {
  return write<MemoryRecord>(companyApi(companyId, 'memory/records', id) + '/pin', token, 'Could not update pin', 'PATCH', { pinned })
}

export function deleteCompanyMemory(token: string, companyId: string, id: string) {
  return write<void>(companyApi(companyId, 'memory/records', id), token, 'Could not delete memory', 'DELETE')
}

export function fetchLearnedSkills(token: string, companyId: string, signal?: AbortSignal) {
  return read<LearnedSkill[]>(companyApi(companyId, 'memory/skills'), token, 'Could not load learned playbooks', signal)
}

export function saveLearnedSkill(token: string, companyId: string, input: SkillInput) {
  return write<LearnedSkill>(companyApi(companyId, 'memory/skills'), token, 'Could not save playbook', 'PUT', input)
}

export function updateLearnedSkillStatus(token: string, companyId: string, id: string, status: LearnedSkill['status']) {
  return write<LearnedSkill>(companyApi(companyId, 'memory/skills', id) + '/status', token, 'Could not update playbook status', 'PATCH', { status })
}

export function deleteLearnedSkill(token: string, companyId: string, id: string) {
  return write<void>(companyApi(companyId, 'memory/skills', id), token, 'Could not delete playbook', 'DELETE')
}

export function fetchRunMemoryCitations(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<RunMemoryCitation[]>(companyApi(companyId, 'memory/runs', runId) + '/citations', token, 'Could not load memory citations', signal)
}

export function fetchDreamingRuns(token: string, companyId: string, signal?: AbortSignal) {
  return read<DreamingRun[]>(companyApi(companyId, 'memory/dreaming'), token, 'Could not load Dreaming history', signal)
}

export function fetchRunWatchdog(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<WatchdogIntervention[]>(companyApi(companyId, 'runs', runId) + '/watchdog', token, 'Could not load Watchdog history', signal)
}

export function fetchRunCheckpoints(token: string, companyId: string, runId: string, signal?: AbortSignal) {
  return read<RunCheckpoint[]>(companyApi(companyId, 'runs', runId) + '/checkpoints', token, 'Could not load checkpoints', signal)
}

export function fetchGitHubIntegration(token: string, companyId: string, signal?: AbortSignal) {
  return read<GitHubIntegration>(companyApi(companyId, 'integrations/github'), token, 'Could not load the GitHub App connection', signal)
}

export function connectGitHubIntegration(token: string, companyId: string, input: GitHubPreferences & { installationId: number }) {
  return write<GitHubPreferences>(companyApi(companyId, 'integrations/github/connect'), token, 'Could not connect GitHub', 'POST', input)
}

export function updateGitHubPreferences(token: string, companyId: string, input: GitHubPreferences) {
  return write<GitHubPreferences>(companyApi(companyId, 'integrations/github'), token, 'Could not save GitHub preferences', 'PATCH', input)
}

export function disconnectGitHubIntegration(token: string, companyId: string) {
  return write<void>(companyApi(companyId, 'integrations/github'), token, 'Could not disconnect GitHub', 'DELETE')
}

export function fetchCloudEligibility(token: string, companyId: string, authKind: ConnectionAuthKind, signal?: AbortSignal) {
  return read<{ authKind: ConnectionAuthKind; cloudSandboxAllowed: boolean }>(
    companyApi(companyId, 'sandboxes/eligibility') + queryString({ authKind }), token, 'Could not check cloud eligibility', signal)
}
