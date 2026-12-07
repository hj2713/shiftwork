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

export type WorkspaceMode = 'SHIFTWORK_MANAGED' | 'EXTERNAL_GITHUB'

export type CompanyWorkspaceInfo = {
  companyId: string
  mode: WorkspaceMode
  readiness: 'PENDING' | 'READY' | 'ERROR'
  defaultBranch: string | null
  commitCount: number
  maxConcurrentRuns: number
  activeRunCount: number
  waitingSlotCount: number
}

export type RunWorkspace = {
  state: 'PENDING' | 'WAITING_SLOT' | 'PROVISIONING' | 'READY' | 'COMPLETED_UNMERGED' | 'MERGED' | 'PRUNED' | 'FAILED'
  mode: WorkspaceMode
  baseBranch: string | null
  baseCommitSha: string | null
  runBranch: string | null
  headCommitSha: string | null
  slotAcquiredAt: string | null
  cleanedAt: string | null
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
  | 'WATCHDOG_HALTED'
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

export type SettingsSubSection = 'general' | 'connections' | 'runners' | 'memory' | 'github' | 'team' | 'compliance'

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
export type AgentTaskCreationMode = 'DISABLED' | 'PROPOSE_APPROVAL' | 'DIRECT'

export type AgentPermissions = {
  canPublishDocs: boolean
  canEditDocs: boolean
  canCreateTasks: boolean
  canAssignTasksWithinCompany: boolean
  canWebSearch: boolean
  requireApprovalForExternalSend: boolean   // Phase 2+
  requireApprovalForDocPublish: boolean     // Phase 2+
  allowedEgressDomains: string[]            // Phase 3
  taskCreationMode?: AgentTaskCreationMode
  canAssignToAgents?: boolean
  canAssignToHumans?: boolean
  maxTasksPerRun?: number | null
  maxTasksPerHour?: number | null
  maxAgentHierarchyDepth?: number | null
  allowedAssigneeAgentIds?: string[]
  allowedTaskTypes?: string[]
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
  engineId?: string | null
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

export type RuntimeEngineDescriptor = {
  engineId: string
  displayName: string
  provider: ProviderKind
  supportedAuthKinds: ConnectionAuthKind[]
  availableOnServer: boolean
  requiresLocalRunner: boolean
  supportsSessionResume: boolean
  experimental: boolean
}

export type ConnectionCapabilities = {
  engines?: RuntimeEngineDescriptor[]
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
  | 'BACKLOG'
  | 'TODO'
  | 'IN_PROGRESS'
  | 'IN_REVIEW'
  | 'BLOCKED'
  | 'DONE'
  | 'CANCELLED'

export type TaskPriority = 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT'

export type TaskAssigneeType = 'NONE' | 'USER' | 'AGENT'
export type TaskCreatorType = 'USER' | 'AGENT' | 'SYSTEM'
export type TaskParticipantRole = 'COLLABORATOR' | 'REVIEWER' | 'WATCHER'
export type TaskParticipantActorType = 'USER' | 'AGENT'
export type TaskActivityActorType = 'USER' | 'AGENT' | 'RUNNER' | 'SYSTEM'
export type TaskActivityCategory = 'ALL' | 'CHANGES' | 'RUNS'

export type CompanyMember = {
  userId: string
  displayName: string
  email: string
  role: 'OWNER' | 'MEMBER'
}

export type TaskLabel = {
  id: string
  companyId: string
  name: string
  slug: string
  color: string
  createdAt?: string
}

export type TaskParticipant = {
  id: string
  participantType: TaskParticipantActorType
  userId: string | null
  agentId: string | null
  displayName: string
  role: TaskParticipantRole
  avatarCharacterVersion?: string | null
  avatarPaletteId?: string | null
  createdAt?: string
}

export type TaskActivityChange = {
  field: string
  from?: unknown
  to?: unknown
  fromLabel: string | null
  toLabel: string | null
}

export type TaskActivityItem = {
  id: string
  seq: number
  actorType: TaskActivityActorType
  actorUserId: string | null
  actorAgentId: string | null
  actorDisplayName: string
  actorAvatarCharacterVersion?: string | null
  actorAvatarPaletteId?: string | null
  runId: string | null
  actionCode: string
  summary: string
  changes: TaskActivityChange[]
  metadata?: Record<string, unknown> | null
  createdAt: string
}

export type TaskActivityPage = {
  items: TaskActivityItem[]
  hasMore: boolean
  nextBeforeSeq: number | null
}

export type TaskContractRevision = {
  id: string
  version: number
  title: string
  description: string | null
  acceptanceCriteria: string | null
  linkedDocIds: string[]
  customFields?: Record<string, unknown> | null
  authorType: TaskCreatorType
  authorLabel: string
  createdAt: string
}

export type TaskQueryFilters = {
  status?: TaskStatus
  priority?: TaskPriority
  labelId?: string
  assigneeType?: TaskAssigneeType
  assigneeUserId?: string
  assignedAgentId?: string
  agentId?: string
  unassigned?: boolean
  createdByType?: TaskCreatorType
  q?: string
  unreadOnly?: boolean
  involvingMe?: boolean
  participantRole?: TaskParticipantRole
  waitingOnMe?: boolean
  blocked?: boolean
  needsClarification?: boolean
  readyOnly?: boolean
  unblockedOnly?: boolean
  parentTaskId?: string
}

export type TaskRelationType = 'BLOCKS' | 'DISCOVERED_FROM' | 'RELATES_TO'

export type TaskRelation = {
  id: string
  companyId: string
  sourceTaskId: string
  sourceTaskKey: string
  sourceTaskTitle: string
  sourceTaskStatus: TaskStatus
  targetTaskId: string
  targetTaskKey: string
  targetTaskTitle: string
  targetTaskStatus: TaskStatus
  relationType: TaskRelationType
  createdByType?: TaskCreatorType
  createdByLabel?: string | null
  createdAt: string
}

export type TaskUnblockedNotice = {
  id: string
  issueKey?: string
  taskKey?: string
  title: string
  wakeupQueued?: boolean
}

export type TaskWaitingOnType = 'USER' | 'AGENT' | 'EXTERNAL'
export type TaskBlockedReason = 'NEEDS_CLARIFICATION' | 'WAITING_ON_DEPENDENCY' | 'WAITING_ON_APPROVAL' | 'EXTERNAL'

export type TaskUnblockDescriptor = {
  waitingOnType: TaskWaitingOnType
  waitingOnUserId?: string | null
  waitingOnUserName?: string | null
  waitingOnAgentId?: string | null
  waitingOnAgentName?: string | null
  waitingOnLabel?: string | null
  reasonCode: TaskBlockedReason
  nextAction?: string | null
  clarificationId?: string | null
  blockedTransitionAt?: string | null
  blockedOwnerNotifiedAt?: string | null
  escalatedFromAgentId?: string | null
  escalatedFromAgentName?: string | null
}

export type ClarificationResolverPolicy = 'HUMAN_ONLY' | 'NOT_CREATOR' | 'ANYONE'
export type ClarificationStatus = 'PENDING' | 'ANSWERED' | 'CANCELLED' | 'EXPIRED'
export type ClarificationDeliveryMode = 'STEERED' | 'COALESCED' | 'WAKE_FALLBACK'
export type TaskClarificationOption = string | { id?: string; label: string; value?: string }

export type TaskClarification = {
  id: string
  taskId: string
  chatMessageId?: string | null
  requestedByType: TaskCreatorType
  requestedByAgentId?: string | null
  requestedByUserId?: string | null
  requestedByLabel: string
  addresseeType: 'USER' | 'AGENT' | 'ANY_HUMAN'
  addresseeUserId?: string | null
  addresseeUserName?: string | null
  addresseeAgentId?: string | null
  addresseeAgentName?: string | null
  addresseeLabel?: string
  resolverPolicy: ClarificationResolverPolicy
  questionPayload: {
    prompt?: string
    question?: string
    options?: TaskClarificationOption[]
    allowFreeText?: boolean
  }
  status: ClarificationStatus
  answerPayload?: { text?: string | null; answerText?: string | null; selectedOption?: string | null; extra?: string | null } | null
  resolvedByType?: 'USER' | 'AGENT' | null
  resolvedByLabel?: string | null
  resolvedAt?: string | null
  deliveryMode?: ClarificationDeliveryMode | null
  resumedRunId?: string | null
  escalatedFromAgentId?: string | null
  escalatedFromAgentName?: string | null
  escalationReason?: string | null
  escalatedAt?: string | null
  createdAt: string
  updatedAt?: string
}

export type TaskWakeupState = 'IDLE' | 'PENDING' | 'COALESCED' | 'THROTTLED' | 'PAUSED_AGENT' | 'CYCLE_BLOCKED'

export type TaskWakeupStatus = {
  state?: TaskWakeupState
  taskId?: string
  agentId?: string | null
  agentName?: string | null
  wakeReason?: 'MENTION' | 'COMMENT' | 'CLARIFICATION_ANSWERED' | 'ASSIGNED' | 'BLOCKERS_RESOLVED' | 'CHANGES_REQUESTED' | null
  noProgressStreak?: number
  throttled?: boolean
  throttledUntil?: string | null
  suppressionReason?: string | null
  eligibleAt?: string | null
  cooldownRemainingSec?: number | null
  message?: string | null
  activeWakeup?: {
    status: string
    coalescedCount?: number
    eligibleAt?: string | null
    runId?: string | null
    contextNotes?: string[] | null
  } | null
}

export type TaskMentionWakeupOutcome = {
  agentId: string
  agentName: string
  status: 'TRIGGERED' | 'DISPATCHED' | 'PENDING' | 'COALESCED' | 'THROTTLED' | 'PAUSED' | 'CANCELLED' | 'CYCLE_BLOCKED' | 'SELF_SUPPRESSED' | 'TERMINAL_TASK'
  eligibleAt?: string | null
  reason?: string | null
  suppressionReason?: string | null
  coalesced?: boolean
  runId?: string | null
}

export type TaskBlackboardFilter = 'ALL' | 'DISCUSSION' | 'CLARIFICATIONS' | 'HISTORY'

export type TaskBlackboardItem =
  | { id: string; kind: 'MESSAGE'; createdAt: string; seq?: number; message: ChatMessage }
  | { id: string; kind: 'ACTIVITY'; createdAt: string; seq?: number; activity: TaskActivityItem }
  | { id: string; kind: 'CLARIFICATION'; createdAt: string; seq?: number; clarification: TaskClarification }

export type TaskBlackboardPage = {
  threadId: string | null
  items: TaskBlackboardItem[]
  pendingClarifications?: TaskClarification[]
  wakeupStatus?: TaskWakeupStatus | null
  hasMore?: boolean
  nextBeforeCursor?: string | null
  nextBeforeSeq?: number | null
}

export type TaskRadarCounts = {
  needsInputCount: number
  waitingOnMeCount?: number
  waitingOnUserCount?: number
  assignedToMeCount: number
  unreadCount?: number
  pendingClarificationsCount?: number
  blockedCount?: number
  readyCount?: number
  blockedByDependenciesCount?: number
}

export type TaskFieldType = 'TEXT' | 'MARKDOWN' | 'SELECT' | 'MULTI_SELECT' | 'BOOLEAN' | 'URL' | 'NUMBER'
export type TaskFieldRequiredAt = 'NEVER' | 'CREATE' | 'READY' | 'IN_PROGRESS'
export type TaskReviewPolicy = 'NONE' | 'ANY_REVIEWER' | 'ALL_REVIEWERS' | 'HUMAN_REQUIRED'

export type TaskFieldSchema = {
  key: string
  label: string
  type: TaskFieldType
  description?: string | null
  options?: string[] | null
  defaultValue?: unknown
  requiredAt: TaskFieldRequiredAt
  contractRelevant?: boolean
}

export type TaskType = {
  id: string
  companyId: string
  key: string
  name: string
  description?: string | null
  icon?: string | null
  fieldSchema: TaskFieldSchema[]
  coreFieldRules?: Record<string, unknown> | null
  reviewPolicy?: TaskReviewPolicy
  isDefault?: boolean
  archivedAt?: string | null
  createdAt?: string
  updatedAt?: string
}

export type TaskMissingField = {
  fieldKey: string
  key?: string
  label: string
  fieldSource?: 'CORE' | 'CUSTOM'
  fieldType?: TaskFieldType
  options?: string[] | null
  reason?: string | null
  requiredAt?: TaskFieldRequiredAt
}

export type TaskTriageSuggestion = {
  taskTypeKey?: string | null
  taskTypeId?: string | null
  acceptanceCriteria?: string | null
  description?: string | null
  priority?: TaskPriority | null
  assigneeType?: TaskAssigneeType | null
  assignedAgentId?: string | null
  assignedAgentName?: string | null
  assigneeUserId?: string | null
  assigneeUserName?: string | null
  linkedDocIds?: string[]
  customFields?: Record<string, unknown>
  rationale?: string | null
}

export type TaskWorkProductType =
  | 'BRANCH'
  | 'COMMIT'
  | 'PULL_REQUEST'
  | 'PREVIEW_URL'
  | 'DOCUMENT'
  | 'ARTIFACT'
  | 'RUNTIME_SERVICE'

export type TaskWorkProductProvider = 'SHIFTWORK_GIT' | 'GITHUB' | 'LOCAL_PREVIEW' | 'SHIFTWORK_DOC' | 'CUSTOM'

export type TaskWorkProductStatus =
  | 'ACTIVE'
  | 'READY_FOR_REVIEW'
  | 'APPROVED'
  | 'CHANGES_REQUESTED'
  | 'MERGED'
  | 'CLOSED'
  | 'DRAFT'

export type TaskWorkProductDiffFile = {
  path: string
  insertions?: number
  deletions?: number
  status?: string
}

export type TaskWorkProductDiffStat = {
  filesChanged?: number
  insertions?: number
  deletions?: number
  truncated?: boolean
  files?: TaskWorkProductDiffFile[]
}

export type TaskWorkProduct = {
  id: string
  companyId: string
  taskId: string
  runId?: string | null
  productType: TaskWorkProductType
  provider: TaskWorkProductProvider
  externalId?: string | null
  externalObjectId?: string | null
  title: string
  url?: string | null
  branchName?: string | null
  commitSha?: string | null
  baseCommitSha?: string | null
  diffStat?: TaskWorkProductDiffStat | null
  diffStatJson?: TaskWorkProductDiffStat | null
  status: TaskWorkProductStatus
  isPrimary: boolean
  metadata?: Record<string, unknown> | null
  metadataJson?: Record<string, unknown> | null
  createdByType?: TaskCreatorType
  createdByAgentId?: string | null
  createdAt: string
  updatedAt?: string
}

export type TaskWorkProductSummary = {
  totalCount?: number
  commitCount?: number
  branchCount?: number
  prCount?: number
  previewCount?: number
  docCount?: number
  artifactCount?: number
}

export type WorkProductDiff = {
  workProductId: string
  branchName: string | null
  baseCommitSha: string | null
  commitSha: string | null
  diffStat: TaskWorkProductDiffStat | null
  patchText: string
  truncated: boolean
}

export type WorkProductMerge = {
  workProduct: TaskWorkProduct
  targetBranch: string
  mergeCommitSha: string | null
  fastForward: boolean
}

export type RunPreviewSession = {
  status: 'READY' | 'NO_ENTRY_FOUND'
  entryUrl: string
  expiresAt: string
}

export type ApproveAndMergeResult = {
  merge: WorkProductMerge
  reviewDecision: TaskReviewDecision | null
  taskStatus: TaskStatus
}

export type VerificationStatus = 'NONE' | 'PENDING' | 'RUNNING' | 'PASSED' | 'FAILED'

export type RunVerificationSummary = {
  verificationStatus: VerificationStatus
  evaluationStatus: VerificationStatus
  verifiedInBrowser: boolean
  latestVerification: {
    status: VerificationStatus
    consoleErrorCount: number
    pageErrorCount: number
    failedAssetCount: number
    brokenImageCount: number
    checks: Array<{
      route: string
      viewport: string
      width: number
      height: number
      httpStatus: number
      passed: boolean
      consoleErrorCount: number
      pageErrorCount: number
      failedAssetCount: number
      brokenImageCount: number
      horizontalOverflow: boolean
      screenshotArtifactId: string | null
    }>
  } | null
  frozenContract: {
    contractVersion: number
    criteria: Array<{ id: string; title: string; description: string; required: boolean }>
  } | null
  evaluationRounds: Array<{
    roundNumber: number
    status: VerificationStatus
    summary: string
    criteriaResults: Array<{ criterionId: string; status: string; evidence: string; notes: string }>
    findings: Array<{ severity: string; route: string; viewport: string; title: string; reproductionSteps: string }>
  }>
}

export type TaskReviewOutcome = 'APPROVED' | 'CHANGES_REQUESTED'

export type TaskReviewDecision = {
  id: string
  companyId?: string
  taskId: string
  runId?: string | null
  workProductId?: string | null
  contractVersion: number
  reviewerType: 'USER' | 'AGENT'
  reviewerUserId?: string | null
  reviewerAgentId?: string | null
  reviewerLabel?: string | null
  reviewerName?: string | null
  outcome: TaskReviewOutcome
  note?: string | null
  stale?: boolean
  createdAt: string
}

export type TaskPendingReviewer = {
  reviewerType: 'USER' | 'AGENT'
  reviewerUserId?: string | null
  reviewerAgentId?: string | null
  name: string
  status?: string | null
  reason?: string | null
}

export type TaskReviewSummary = {
  policy: TaskReviewPolicy
  canMarkDone?: boolean
  staleCount?: number
  decisions: TaskReviewDecision[]
  pendingReviewers?: TaskPendingReviewer[]
}

export type TaskSummary = {
  id: string
  companyId: string
  issueKey: string                          // e.g. "SW-12"
  taskKey?: string
  title: string
  status: TaskStatus
  priority: TaskPriority
  taskTypeId?: string | null
  taskTypeKey?: string | null
  taskTypeName?: string | null
  customFields?: Record<string, unknown> | null
  reviewPolicy?: TaskReviewPolicy | null
  workProductSummary?: TaskWorkProductSummary | null
  commitCount?: number
  branchCount?: number
  prCount?: number
  previewCount?: number
  dueAt?: string | null
  assigneeType?: TaskAssigneeType
  assigneeUserId?: string | null
  assigneeUserName?: string | null
  assigneeDisplayName?: string | null
  assignedAgentId: string | null
  assignedAgentName: string | null
  activeRunId: string | null
  activeRunStatus: RunStatus | null
  createdByType?: TaskCreatorType
  createdByUserId?: string | null
  createdByAgentId?: string | null
  createdByRunId?: string | null
  createdByLabel?: string
  hasUnreadUpdates?: boolean
  labels?: TaskLabel[]
  contractVersion?: number
  version?: number
  participants?: TaskParticipant[]
  waitingOnType?: TaskWaitingOnType | null
  waitingOnUserId?: string | null
  waitingOnAgentId?: string | null
  waitingOnLabel?: string | null
  blockedReason?: TaskBlockedReason | null
  blockedDescriptor?: TaskUnblockDescriptor | null
  pendingClarificationCount?: number
  hasEscalatedClarification?: boolean
  parentTaskId?: string | null
  parentIssueKey?: string | null
  parentTaskKey?: string | null
  parentTitle?: string | null
  hierarchyDepth?: number
  subtaskCount?: number
  completedSubtaskCount?: number
  unfinishedBlockerCount?: number
  unresolvedBlockerCount?: number
  blockingTaskKeys?: string[]
  isReady?: boolean
  readyToWork?: boolean
  createdAt?: string
  updatedAt: string
}

export type TaskDetail = TaskSummary & {
  sourceChat?: { threadId: string; messageId: string } | null
  threadId?: string | null
  description: string | null
  acceptanceCriteria?: string | null
  goalSnapshot: string | null
  linkedDocIds: string[]
  dueAt?: string | null
  latestReportText: string | null         // RUN-08: agent report separate from task status
  latestReportRunId: string | null
  latestReportSource: 'CONNECTED_RUN' | 'MANUAL_HANDOFF' | null
  createdByLabel: string
  contractVersion?: number
  contractUpdatedAt?: string | null
  latestRunContractVersion?: number | null
  isContractStale?: boolean
  participants?: TaskParticipant[]
  unblockDescriptor?: TaskUnblockDescriptor | null
  blockedDescriptor?: TaskUnblockDescriptor | null
  wakeupStatus?: TaskWakeupStatus | null
  unblockedTasks?: TaskUnblockedNotice[]
  reviewDecisions?: TaskReviewDecision[]
  reviewSummary?: TaskReviewSummary | null
  lastReadAt?: string | null
  startedAt?: string | null
  completedAt?: string | null
  cancelledAt?: string | null
  version?: number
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
  workspace?: RunWorkspace | null
  authKind?: ConnectionAuthKind | null
  taskContractVersion?: number | null
  acpEngineId?: string | null
  acpSessionId?: string | null
  runtimePhase?: RuntimePhase | null
  pendingApprovalId?: string | null
}

export type RuntimePhase = 'CONNECTING' | 'THINKING' | 'PLANNING' | 'EDITING' | 'RUNNING_COMMAND'
  | 'CALLING_TOOL' | 'AWAITING_APPROVAL' | 'RESUMING' | 'COMPLETED'

export type RunSpillSummary = {
  spillId: string
  runId: string
  companyId: string
  streamKind: string
  byteSize: number
  lineCount: number
  sha256: string
  previewText: string
  stepId: string | null
  toolName: string | null
  createdAt: string
  expiresAt: string | null
}

export type RunSpillPage = Pick<RunSpillSummary, 'spillId' | 'runId' | 'companyId' | 'streamKind' | 'byteSize' | 'lineCount' | 'sha256'> & {
  encoding: 'utf-8'
  startOffset: number
  endOffset: number
  nextCursor: string | null
  hasMore: boolean
  content: string
  matches: string[]
}

type RunLifecycle = { runId: string; status: RunStatus; runtimePhase?: RuntimePhase; engineId?: string }

export type RunStreamEvent =
  | ({ type: 'run.started'; timestamp: string } & RunLifecycle)
  | { type: 'run.delta'; runId: string; sequence: number; text: string }
  | { type: 'run.tool_call'; runId: string; sequence: number; toolName: string; summary: string
      stepId?: string; category?: string; stepStatus?: 'PENDING' | 'IN_PROGRESS' | 'COMPLETED' | 'FAILED' | 'AWAITING_APPROVAL'
      spillId?: string; spillByteSize?: number; spillLineCount?: number; streamKind?: string; preview?: string }
  | ({ type: 'run.status'; sequence?: number; stepId?: string; approvalId?: string; summary?: string; failureKind?: RunFailureKind | null; message?: string | null } & RunLifecycle)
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

export type ChatContentProvenance = {
  sourceType: 'TOOL_CALL' | 'RUN_OUTPUT' | 'MANUAL'
  runId: string | null
  traceId: string | null
  toolKind: 'GMAIL_READONLY' | null
  accountLabel: string | null
  label: string | null
  capturedAt: string
  verified: boolean
}

export type ChatContentPart = {
  id: string
  version: number
  type: string
  title: string | null
  data: Record<string, unknown>
  provenance: ChatContentProvenance | null
}

export type ChatMessage = {
  id: string
  threadId: string
  seq: number
  senderKind: ChatSenderKind
  senderUserId: string | null
  senderAgentId: string | null
  senderDisplayName: string
  replyToMessageId: string | null
  replyCount: number
  runId: string | null
  hopDepth: number
  bodyText: string
  contentParts: ChatContentPart[]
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

export type RouterDecision = {
  id: string
  threadId: string
  messageId: string | null
  taskId: string | null
  action: 'IGNORE' | 'ANSWER_DIRECTLY' | 'ROUTE_TO_SUBSCRIBER' | 'DISPATCH_WORKER_RUN'
  targetAgentId: string | null
  triggeredRunId: string | null
}

export type ReferenceEntityType = 'TASK' | 'RUN' | 'THREAD' | 'MESSAGE' | 'COMMIT' | 'ARTIFACT' | 'DOCUMENT'
export type ReferenceGraph = {
  rootType: ReferenceEntityType
  rootId: string
  links: {
    companyId: string
    sourceType: ReferenceEntityType
    sourceId: string
    targetType: ReferenceEntityType
    targetId: string
  }[]
}

export type ThreadSubscription = {
  companyId: string
  agentId: string
  mode: 'ACTIVE' | 'PAUSED' | 'MUTED'
  ttlExpiresAt: string | null
}

export type FeatureMilestoneProgress = {
  runId: string | null
  taskId: string | null
  items: {
    id: string
    description: string
    steps: string[] | null
    passes: boolean
    verifiedCommitSha: string | null
  }[]
}

export type SteeringCommand = {
  runId: string
  status: 'PENDING' | 'DELIVERED' | 'APPLIED' | 'CANCELLED'
}

export type SpeculativeSession = {
  parentRunId: string
  approvalId: string | null
  status: 'RUNNING' | 'COMPLETED' | 'BLOCKED_MUTATION' | 'CANCELLED' | 'CONSUMED'
  readOnlyEnforced: boolean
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
  | ({ type: 'chat.run.part'; messageId: string | null; partId: string; order: number; state: 'STREAMING' | 'COMPLETE' | 'FAILED'; part: ChatContentPart } & ChatRunActor)
  | ({ type: 'chat.run.tool' } & ChatRunActor & ToolCallTraceSummary)
  | ({ type: 'chat.run.completed'; status: RunStatus; message: ChatMessage | null; failureMessage: string | null } & ChatRunActor)
  | { type: 'chat.heartbeat'; timestamp: string }
  | { type: 'task.activity'; payload: Record<string, unknown>; id?: string }
  | { type: 'task.clarification'; payload: Record<string, unknown>; id?: string }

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

export type ProposedTaskDraft = {
  title: string
  description?: string | null
  priority?: TaskPriority
  parentTaskId?: string | null
  parentIssueKey?: string | null
  assignedAgentId?: string | null
  assignedAgentName?: string | null
  assigneeType?: TaskAssigneeType
  assigneeUserId?: string | null
  assigneeUserName?: string | null
  acceptanceCriteria?: string | null
  reason?: string | null
}

export type ApprovalRequest = {
  id: string
  companyId: string
  agentId: string
  agentName: string
  taskId: string | null
  runId: string | null
  actionKind: 'ACTIVATE_AGENT' | 'EXTERNAL_SEND' | 'PUBLISH_DOC' | 'EXECUTE_PLAN' | 'SPEND_OVERRIDE' | 'CREATE_TASK' | 'CREATE_SUBTASKS' | 'TOOL_PERMISSION'
  acpSelectedOptionId?: string | null
  summary: string
  payloadDiffJson: unknown
  riskTier: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED'
  requestedAt: string
  decidedByLabel: string | null
  decidedAt: string | null
  approvedTaskId?: string | null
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
