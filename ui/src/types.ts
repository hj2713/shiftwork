export type ProjectType = 'SOFTWARE' | 'BUSINESS' | 'CREATIVE_PROJECT' | 'RESEARCH' | 'OTHER'

export type WorkStyle = 'STEP_BY_STEP' | 'PLAN_AHEAD' | 'FLEXIBLE'

export type Profile = {
  id: string
  email: string
  displayName: string | null
  projectType: ProjectType | null
  workStyle: WorkStyle | null
  onboardingCompleted: boolean
  activity: unknown
}

export type Company = {
  id: string
  name: string
  goal: string | null
  createdAt: string
}

export type AgentStatus = 'ACTIVE' | 'PAUSED' | 'ONBOARDING' | 'ARCHIVED'

export type ProviderKind =
  | 'OPENAI'
  | 'ANTHROPIC'
  | 'GEMINI'
  | 'CUSTOM_OPENAI_COMPATIBLE'
  | 'MANUAL'

export type ConnectionAuthKind =
  | 'LOCAL_CHATGPT_SUBSCRIPTION'
  | 'LOCAL_CLAUDE_SUBSCRIPTION'
  | 'LOCAL_ANTIGRAVITY_SUBSCRIPTION'
  | 'LOCAL_API_KEY'
  | 'SERVER_API_KEY'
  | 'CLOUD_SIWC_OAUTH'
  | 'MANUAL_HANDOFF'

export type ConnectionScope =
  | 'USER_PERSONAL'
  | 'COMPANY_SHARED_ORG_API'
  | 'DEPARTMENT_ORG_API'

export type ConnectionHealth =
  | 'HEALTHY'
  | 'NEEDS_REAUTH'
  | 'RATE_LIMITED'
  | 'OFFLINE'
  | 'DISABLED'
  | 'UNVERIFIED'

export type ThinkingEffort = 'AUTO' | 'LOW' | 'MEDIUM' | 'HIGH'

export type RunTrigger = 'ON_DEMAND' | 'SCHEDULED' | 'HANDOFF' | 'RETRY' | 'TEST' | 'CHAT'

export type RunStatus =
  | 'QUEUED'
  | 'QUEUED_NO_CONNECTION'
  | 'AWAITING_LOCAL_RUNNER'
  | 'AWAITING_MANUAL'
  | 'RUNNING'
  | 'AWAITING_APPROVAL'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'CANCELLED'
  | 'TIMED_OUT'

export type RunFailureKind =
  | 'AUTH_EXPIRED'
  | 'POLICY_OR_TIER_BLOCKED'
  | 'QUOTA_EXHAUSTED'
  | 'RATE_LIMITED_WINDOW'
  | 'RETRYABLE_TRANSIENT'
  | 'CAPABILITY_UNSUPPORTED'
  | 'RUNNER_OFFLINE'
  | 'BUDGET_EXCEEDED'
  | 'CONTEXT_TOO_LONG'
  | 'CONTENT_FILTERED'
  | 'CANCELLED'
  | 'UNKNOWN'

export type BillingModel =
  | 'API_METERED'
  | 'SUBSCRIPTION_ALLOWANCE'
  | 'LOCAL_BYO'
  | 'MANUAL_UNKNOWN'

export type WorkspaceSection =
  | 'overview'
  | 'tasks'
  | 'chat'
  | 'agents'
  | 'docs'
  | 'settings'
  | 'approvals'  // Phase 2
  | 'inbox'      // Phase 3
  | 'directory'  // Phase 3
  | 'org-chart'  // Phase 3

export type AgentTab =
  | 'overview'
  | 'chat'
  | 'identity'
  | 'runtime'
  | 'permissions'
  | 'activity'
  | 'runs'
  | 'secrets'    // Phase 2
  | 'memory'
  | 'costs'      // Phase 2
  | 'budgets'    // Phase 2
  | 'comms'      // Phase 3

export type SettingsSubSection = 'general' | 'connections' | 'runners' | 'team' | 'compliance'

export type AppRoute =
  | { kind: 'root' }
  | { kind: 'new-company' }
  | {
      kind: 'company'
      companyId: string
      section: WorkspaceSection
      agentId?: string
      agentTab?: AgentTab
      settingsSub?: SettingsSubSection
      taskId?: string
      docId?: string
      threadId?: string
      chatMessageId?: string
    }
  | { kind: 'unknown' }

// ── Agents & Identity (Phase 1+) ─────────────────────────────────────────────

export type AgentRoleType = 'GENERAL' | 'LEAD' | 'RESEARCHER' | 'ENGINEER' | 'WRITER' | 'OPS' | 'CUSTOM'

export type AgentPermissions = {
  canPublishDocs: boolean
  canEditDocs: boolean
  canCreateTasks: boolean
  canAssignTasksWithinCompany: boolean
  canWebSearch: boolean
  requireApprovalForExternalSend: boolean   // Phase 2+
  requireApprovalForDocPublish: boolean     // Phase 2+
  allowedEgressDomains: string[]            // Phase 3
}

export type HeartbeatConfig = {
  enabled: boolean
  intervalSec: number
  cooldownSec: number
  wakeOnDemand: boolean
  maxConcurrentRuns: number
  skipWhenNoActionableWork: boolean
  timezone: string | null                   // Phase 2
  shiftStartLocal: string | null            // HH:mm, Phase 2
  shiftEndLocal: string | null              // HH:mm, Phase 2
}

export type Agent = {
  id: string
  companyId: string
  name: string
  jobTitle: string
  roleType: AgentRoleType
  description: string | null
  status: AgentStatus
  isLead: boolean
  characterVersion: string
  paletteId: string
  responsibleUserId: string
  responsibleUserLabel: string
  reportsToAgentId: string | null           // Phase 2
  reportsToAgentName: string | null         // Phase 2
  provider: ProviderKind
  preferredAuthKind: ConnectionAuthKind | null
  connectionOverrideId: string | null
  useResponsibleUserDefault: boolean
  runnerId: string | null                   // Optional pinned runner
  modelId: string | null
  thinkingEffort: ThinkingEffort
  timeoutSec: number
  graceSec: number
  enabledCapabilities: string[]
  permissions: AgentPermissions
  heartbeat: HeartbeatConfig
  createdAt: string
  updatedAt: string
}

export type AgentOverviewSummary = {
  eventsThisWeek: number
  recentRunsTotal: number
  recentRunsFailed: number
  monthToDateCostUsd: number | null         // null => Unknown / Subscription
  monthToDateBillingModel: BillingModel
  monthlyBudgetLimitUsd: number | null
  monthlyBudgetUsedUsd: number | null
  recentTasks: TaskSummary[]
}

export type AgentInstructionFile = {
  id: string
  agentId: string
  filename: string
  isRoot: boolean
  content: string
  managedBy: 'SHIFTWORK_CLOUD'
  version: number
  updatedAt: string
  updatedByLabel: string
}

// ── Connections & Runners (Phase 1+) ─────────────────────────────────────────

export type RuntimeCapabilities = {
  supportsStreaming: boolean
  supportsToolUse: boolean
  supportsVision: boolean
  supportsThinkingEffort: boolean
  supportsCancel: boolean
  supportsResumeSession: boolean
  supportsWebSearch: boolean
  supportsCostReporting: boolean
  requiresLocalRunner: boolean
  requiresStoreFalse: boolean
  supportsFileUpload: boolean
}

export type AiConnection = {
  id: string
  companyId: string | null                  // null for USER_PERSONAL
  ownerUserId: string
  ownerDisplayName: string
  label: string
  provider: ProviderKind
  authKind: ConnectionAuthKind
  scope: ConnectionScope
  health: ConnectionHealth
  maskedKeyLast4: string | null             // e.g. "4a9f"; NEVER full secret (AF-034)
  baseUrl: string | null                    // Phase 4 CUSTOM_OPENAI_COMPATIBLE
  runnerId: string | null                   // Set for LOCAL_* connections
  runnerName: string | null
  rateLimitResetAt: string | null
  lastVerifiedAt: string | null
  lastErrorKind: RunFailureKind | null
  lastErrorMessage: string | null
  capabilities: RuntimeCapabilities
  createdAt: string
  updatedAt: string
}

export type ConnectionResolutionStep = {
  tier:
    | 'TASK_OVERRIDE'
    | 'AGENT_OVERRIDE'
    | 'DEPARTMENT_POOL'
    | 'RESPONSIBLE_USER_DEFAULT'
    | 'COMPANY_SHARED_POOL'
    | 'MANUAL_FALLBACK'
  matched: boolean
  connectionId: string | null
  connectionLabel: string | null
  reason: string
}

export type EffectiveConnectionResolution = {
  resolvedConnection: AiConnection | null
  winningTier: ConnectionResolutionStep['tier']
  credentialOwnerLabel: string
  billingModel: BillingModel
  blockedReason: string | null
  trace: ConnectionResolutionStep[]
}

export type RunnerStatus = 'ONLINE' | 'OFFLINE' | 'STALE'

export type LocalRunner = {
  id: string
  companyId: string | null
  ownerUserId: string
  name: string
  hostname: string
  osLabel: string
  cliVersion: string
  status: RunnerStatus
  detectedProviders: ProviderKind[]
  supportedAuthKinds: ConnectionAuthKind[]
  lastHeartbeatAt: string | null
  createdAt: string
}

export type PairingCodeResponse = {
  pairingCodeId: string
  pairingCode: string
  cliCommand: string
  expiresAt: string
}

export type ConnectionCapabilities = {
  localChatGptLoginAvailable: boolean
  localCodexCliAvailable: boolean
  cloudChatGptOAuthAvailable: boolean
  localClaudeLoginAvailable: boolean
  localClaudeCliAvailable: boolean
  localAntigravityLoginAvailable: boolean
  localAntigravityCliAvailable: boolean
}

export type LocalChatGptAttempt = {
  attemptId: string
  status: 'STARTING' | 'SIGN_IN_REQUIRED' | 'READY' | 'FAILED' | 'EXPIRED'
  verificationUrl: string | null
  userCode: string | null
  expiresAt: string
  errorMessage: string | null
}

export type LocalSubscriptionProvider = 'claude' | 'antigravity'

export type LocalSubscriptionAttempt = {
  attemptId: string
  status: 'STARTING' | 'SIGN_IN_REQUIRED' | 'READY' | 'FAILED' | 'EXPIRED'
  authorizeUrl: string | null
  awaitingCode: boolean
  expiresAt: string
  errorMessage: string | null
}

// ── Tasks, Runs, Manual Handoff & Activity (Phase 1+) ────────────────────────

export type TaskStatus =
  | 'TODO'
  | 'IN_PROGRESS'
  | 'IN_REVIEW'
  | 'BLOCKED'
  | 'DONE'

export type TaskPriority = 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT'

export type TaskSummary = {
  id: string
  companyId: string
  issueKey: string                          // e.g. "SW-12"
  title: string
  status: TaskStatus
  priority: TaskPriority
  assignedAgentId: string | null
  assignedAgentName: string | null
  activeRunId: string | null
  activeRunStatus: RunStatus | null
  updatedAt: string
}

export type TaskDetail = TaskSummary & {
  sourceChat?: { threadId: string; messageId: string } | null
  description: string | null
  goalSnapshot: string | null
  linkedDocIds: string[]
  dueAt?: string | null
  latestReportText: string | null         // RUN-08: agent report separate from task status
  latestReportRunId: string | null
  latestReportSource: 'CONNECTED_RUN' | 'MANUAL_HANDOFF' | null
  createdByLabel: string
  createdAt: string
}

export type ManualHandoffPacket = {
  runId: string
  taskId: string
  issueKey: string
  agentName: string
  packetMarkdown: string
  contextDocTitles: string[]
  acceptanceChecklist: string[]
  createdAt: string
}

export type UsageRecord = {
  billingModel: BillingModel
  inputTokens: number | null
  cachedInputTokens: number | null
  outputTokens: number | null
  estimatedCostUsd: number | null           // STRICT: null => render "Unknown" or "Subscription", NEVER "$0.00"
  modelId: string | null
  provider: ProviderKind | null
}

export type TaskRun = {
  id: string
  shortId: string                           // 8-char display hash
  companyId: string
  taskId: string | null
  taskIssueKey: string | null
  agentId: string
  agentName: string
  trigger: RunTrigger
  status: RunStatus
  cancelRequested: boolean
  failureKind: RunFailureKind | null
  failureMessage: string | null
  connectionLabel: string | null
  credentialOwnerLabel: string | null
  runnerName: string | null
  durationMs: number | null
  usage: UsageRecord | null
  outputText: string | null
  manualHandoffPacket: ManualHandoffPacket | null
  startedAt: string | null
  finishedAt: string | null
  createdAt: string
}

export type RunStreamEvent =
  | { type: 'run.started'; runId: string; status: RunStatus; timestamp: string }
  | { type: 'run.delta'; runId: string; sequence: number; text: string }
  | { type: 'run.tool_call'; runId: string; sequence: number; toolName: string; summary: string }
  | { type: 'run.status'; runId: string; status: RunStatus; failureKind?: RunFailureKind | null; message?: string | null }
  | { type: 'run.completed'; runId: string; status: RunStatus; usage: UsageRecord | null; outputText: string | null }
  | { type: 'run.heartbeat'; timestamp: string }

export type ChatThreadKind = 'AGENT_DM' | 'COMPANY_CHANNEL' | 'TASK_THREAD'
export type ChatSenderKind = 'HUMAN' | 'AGENT' | 'SYSTEM'

export type ChatParticipantAgent = {
  id: string
  name: string
  slug: string
  jobTitle: string
  status: AgentStatus
  avatarCharacterVersion: string
  avatarPaletteId: string
}

export type ChatThreadSummary = {
  id: string
  companyId: string
  threadKind: ChatThreadKind
  title: string
  primaryAgentId: string | null
  taskId: string | null
  participantAgents: ChatParticipantAgent[]
  lastMessageSeq: number
  lastMessagePreview: string | null
  updatedAt: string
}

export type ChatThreadDetail = ChatThreadSummary

export type ChatMessage = {
  id: string
  threadId: string
  seq: number
  senderKind: ChatSenderKind
  senderUserId: string | null
  senderAgentId: string | null
  senderDisplayName: string
  replyToMessageId: string | null
  runId: string | null
  hopDepth: number
  bodyText: string
  handoffTargetAgentId: string | null
  linkedTaskId: string | null
  createdAt: string
}

export type ChatTriggeredRun = {
  runId: string
  agentId: string
  agentName: string
  status: RunStatus
  hopDepth: number
  traceId: string
}

export type CancelChatRunsResponse = {
  threadId: string
  cancelQueued: boolean
  stoppingRuns: AgentTraceSpan[]
  cancelledRuns: AgentTraceSpan[]
  remainingQueuedRuns: AgentTraceSpan[]
  systemMessage: ChatMessage | null
}

type ChatRunActor = Pick<ChatTriggeredRun, 'runId' | 'agentId' | 'agentName'>

export type ChatStreamEvent =
  | { type: 'chat.message'; message: ChatMessage; id?: string }
  | ({ type: 'chat.run.started'; parentRunId: string | null; timestamp: string; cancelRequested: boolean } & ChatTriggeredRun)
  | ({ type: 'chat.run.status'; parentRunId: string | null; timestamp: string; cancelRequested: boolean; status: RunStatus } & ChatRunActor)
  | ({ type: 'chat.run.token'; sequence: number; text: string } & ChatRunActor)
  | ({ type: 'chat.run.tool' } & ChatRunActor & ToolCallTraceSummary)
  | ({ type: 'chat.run.completed'; status: RunStatus; message: ChatMessage | null; failureMessage: string | null } & ChatRunActor)
  | { type: 'chat.heartbeat'; timestamp: string }

export type ToolCallTraceSummary = {
  toolKind: 'GMAIL_READONLY'
  action: string
  accountLabel: string
  allowed: boolean
  summary: string
}

export type AgentTraceSpan = {
  runId: string
  parentRunId: string | null
  traceId: string
  chatMessageId: string | null
  agentId: string
  agentName: string
  provider: ProviderKind
  authKind: ConnectionAuthKind
  billingModel: BillingModel
  status: RunStatus
  cancelRequested: boolean
  hopDepth: number
  durationMs: number | null
  inputTokens: number | null
  outputTokens: number | null
  toolCallsSummary: ToolCallTraceSummary[]
  logAvailable: boolean
  failureMessage: string | null
  startedAt: string | null
  finishedAt: string | null
}

export type RunLogEntry = { timestamp: string; eventType: string; message: string }

export type ToolConnectionSummary = {
  id: string
  companyId: string
  toolKind: 'GMAIL_READONLY'
  accountLabel: string
  status: 'CONNECTED' | 'NEEDS_REAUTH' | 'REVOKED'
  createdAt: string
}

export type AgentToolGrant = {
  id: string
  agentId: string
  toolConnectionId: string
  toolKind: 'GMAIL_READONLY'
  accountLabel: string
  capabilityMask: number
  updatedAt: string
}

export type AuditEvent = {
  id: string
  companyId: string
  agentId: string | null
  runId: string | null
  taskId: string | null
  eventCode: string                         // e.g. "run.started", "connection.rotated"
  summary: string
  actorUserId: string | null
  actorLabel: string                        // e.g. "Priya (Owner)"
  entityType: 'AGENT' | 'TASK' | 'RUN' | 'CONNECTION' | 'RUNNER' | 'DOC' | 'BUDGET' | 'COMPANY'
  entityId: string
  createdAt: string
}

// ── Phase 2+ Contracts (Costs, Budgets, Approvals, Chat, Docs) ───────────────

export type CostWindow = 'MTD' | '7D' | '30D' | 'YTD' | 'ALL' | 'CUSTOM'

export type AgentCostSummary = {
  window: CostWindow
  totalUsdSpend: number | null
  ledgerEventCount: number
  tokenBreakdown: { input: number; cached: number; output: number }
  runSplit: { apiRuns: number; subscriptionRuns: number; localByoRuns: number; manualRuns: number }
  byModel: Array<{
    provider: ProviderKind | null
    modelId: string | null
    billingModel: BillingModel
    runsCount: number
    totalTokens: number
    estimatedCostUsd: number | null
    sharePercent: number | null
  }>
}

export type BudgetPolicy = {
  id: string
  scope: 'COMPANY' | 'USER' | 'AGENT' | 'DEPARTMENT'
  scopeId: string
  monthlyLimitUsd: number | null
  warnPct: number                   // e.g. 80
  hardPausePct: number
  currentSpendUsd: number | null
}

export type CompanyPauseState = { companyId: string; paused: boolean; reason: string | null; pausedAt: string | null; cancelledRuns: number }
export type AgentSecretSummary = { id: string; agentId: string; alias: string; maskedLast4: string | null; createdAt: string; updatedAt: string }
export type AgentMemoryEntry = { id: string; agentId: string; memoryKey: string; content: string; updatedAt: string }
export type InstructionRevision = { id: string; fileId: string; version: number; filename: string; content: string; authorLabel: string | null; createdAt: string }

export type ApprovalRequest = {
  id: string
  companyId: string
  agentId: string
  agentName: string
  taskId: string | null
  runId: string | null
  actionKind: 'ACTIVATE_AGENT' | 'EXTERNAL_SEND' | 'PUBLISH_DOC' | 'EXECUTE_PLAN' | 'SPEND_OVERRIDE'
  summary: string
  payloadDiffJson: unknown
  riskTier: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED'
  requestedAt: string
  decidedByLabel: string | null
  decidedAt: string | null
}

export type DocumentSummary = {
  id: string
  companyId: string
  title: string
  slug: string
  version: number
  updatedAt: string
}

type DocumentAttribution = { authorLabel: string | null; authorAgentId: string | null; sourceRunId: string | null }

export type CompanyDocument = DocumentSummary & DocumentAttribution & { content: string; createdAt: string }

export type DocumentRevision = DocumentAttribution & {
  id: string
  version: number
  title: string
  content: string
  createdAt: string
}
