# Shiftwork Frontend Architecture, Contracts & Execution Specification

> **Audience**: Dedicated Frontend Coding Agent implementing Shiftwork's browser control plane (`ui/`).
> **Authority**: This document is the canonical frontend contract matching `tracker/agents/backend.md` 1:1. All TypeScript types, API functions, routes, component boundaries, UI guardrails, edge-case behaviors, and test requirements defined here are mandatory.
> **Source Anchors**:
> - Feature inventory & feasibility: [all-the-features.md](all-the-features.md), [can-implement-features.md](can-implement-features.md)
> - Existing UI codebase: [ui/package.json](../../ui/package.json), [ui/src/types.ts](../../ui/src/types.ts), [ui/src/api.ts](../../ui/src/api.ts), [ui/src/router.ts](../../ui/src/router.ts), [ui/src/CompanyViews.tsx](../../ui/src/CompanyViews.tsx), [ui/src/WorkspaceShell.tsx](../../ui/src/WorkspaceShell.tsx), [ui/src/WorkspaceFlow.tsx](../../ui/src/WorkspaceFlow.tsx), [ui/src/styles.css](../../ui/src/styles.css)
> - Design & verification rules: [GEMINI.md](../../GEMINI.md), [design-taste-frontend/SKILL.md](../../.agents/skills/design-taste-frontend/SKILL.md), [ui/README.md](../../ui/README.md)

---

## 1. Strategic Execution Model & Phase Roadmap

Shiftwork is a **cloud-canonical workspace with flexible execution transports**. The browser app always reads and writes canonical company, agent, task, run, document, and audit state on Shiftwork's Spring Boot server while allowing execution to happen either **on-device** (via the user's paired local runner) or **in the cloud** (via BYOK API keys, official OpenAI SIWC OAuth, or Manual Handoff).

### Phase Overview

| Phase | Theme | Key Capabilities Delivered in `ui/` | Feature & Req IDs |
| --- | --- | --- | --- |
| **Phase 1** | **On-Device Execution + Server-Stored Workspace** | Two-tier Agent Workspace (`Overview`, `Identity`, `Runtime`, `Permissions`, `Activity`, `Runs`), procedural SVG character avatars, **Pair Local Runner** modal (pairing code + CLI command + live heartbeat status) supporting **Local ChatGPT Subscription** and **Local / Server BYOK API Keys**, **Effective Connection Inspector**, `Run test` smoke check, **Tasks & Manual Handoff** (`Shiftwork Packet` copy/submit drawer), **Company Settings: Connections & Runners**, Vitest unit test suite + responsive verification (`1440×900` & `390×844`). | `ORG-01`, `ORG-02`, `ORG-04`, `ORG-05`, `ORG-09`, `RUN-01`–`RUN-04`, `RUN-08`, `RUN-09`, `RUN-12`, `AF-001`–`AF-011`, `AF-014`, `AF-016`, `AF-018`, `AF-022`–`AF-031`, `AF-033`, `AF-034`, `AF-040`, `AF-042`, `AF-047`, `AF-050`, `AF-051`, `AF-053`–`AF-058`, `AF-067`, `AF-069`, `AF-072` (P1 pairing), `AF-074`, `AF-076`, `AF-077`, `AF-079`–`AF-083`, `AF-089`, `AF-095`, `AF-124`, `AF-142` |
| **Phase 2** | **Cloud SIWC, Dual-Mode Metering, Live Streams & Collaboration** | Official Cloud ChatGPT SIWC (`Connect ChatGPT` OAuth PKCE flow), Agent tabs `+ secrets \| costs \| budgets` (`api` vs `subscription` split, `Unknown` cost display—never fake `$0.00`), **Live Run SSE Stream + Mid-Flight Cancel**, **Agent Chat** (`ORG-07` + "Turn into task"), **`Reports to`** org manager picker with cycle error display (`ORG-03`), **Approvals Inbox** (`ORG-06`, `ORG-08`, `RUN-07`), **Company Docs** with co-authoring attribution & version history (`RUN-06`, `EXT-05`), Working Hours/Timezone (`RUN-03`), Prompt Revision History & Rollback, Global Kill Switch ("Pause All Agents"). | `ORG-03`, `ORG-06`–`ORG-08`, `RUN-06`, `RUN-07`, `RUN-10`, `RUN-11`, `EXT-05`, `AF-012`, `AF-013`, `AF-015`, `AF-037`, `AF-052`, `AF-059`–`AF-066`, `AF-068`, `AF-078`, `AF-085`–`AF-088`, `AF-096`, `AF-099`, `AF-102`, `AF-105`, `AF-107`–`AF-112`, `AF-114`, `AF-115`, `AF-117`–`AF-119`, `AF-125`–`AF-127`, `AF-129`, `AF-132`, `AF-133`, `AF-136`, `AF-138`, `AF-139`, `AF-149`–`AF-151` |
| **Phase 3** | **Teamwork RBAC, Employee Comms & Repo Binding** | Multi-user **Team Invitations & Member RBAC** (`OWNER \| ADMIN \| MEMBER \| VIEWER`), **Offboarding Ownership Transfer** wizard, strict UI guardrails preventing personal subscriptions in **Company Shared / Department Pools**, Agent **`comms` tab** (dedicated agent email, aliases, AI disclosure signature, Slack binding, OOO coverage delegation, SLA targets), **Mixed Human + AI Employee Directory & Interactive Org Chart**, **Shared Triage Inbox**, **Local Repo / Workspace Binding** & Runner Env Var / JIT Proxy bindings (`AF-032`, `AF-035`, `AF-038`). | `ORG-09` (team), `RUN-05`, `EXT-01`, `AF-032`, `AF-035`, `AF-038`, `AF-041`, `AF-084`, `AF-090`–`AF-094`, `AF-097`, `AF-098`, `AF-100`, `AF-101`, `AF-103`, `AF-104`, `AF-106`, `AF-120`, `AF-122`, `AF-134`, `AF-135`, `AF-137`, `AF-140`, `AF-141`, `AF-148`, `AF-152`, `AF-154` |
| **Phase 4** | **Enterprise Gateways, CRM Portals, Coaching & Compliance** | Enterprise Gateways (OpenRouter, Bedrock, Vertex, Azure) & Custom OpenAI-Compatible VPC Endpoints, **Client CRM Linkage & Guest Portals**, **Agent Performance Scorecards & Coaching Diff Proposals** (`AGENTS.md` 1-click diff approval), **Shadow / Dry-Run Mode**, **Portable Org Blueprint Export/Import** (`EXT-06`), **SIEM Export & Hash-Chained Audit Log**. | `EXT-06`, `AF-070`, `AF-071`, `AF-113`, `AF-116`, `AF-121`, `AF-123`, `AF-128`, `AF-131`, `AF-143`–`AF-147`, `AF-153` |

### Permanently Excluded / Deferred UI Surfaces (Never Build)
Per [can-implement-features.md](can-implement-features.md), the Frontend Agent **MUST NOT** build:
- `AF-017` External `Explore skills` marketplace links (`EXT-04` excluded).
- `AF-019`, `AF-020`, `AF-021` Local-disk `Root path` / `Root file` / `Load profile` prompt management (prompts live canonically on Shiftwork's server; Phase 3 repo code access uses `AF-154`).
- `AF-036`, `AF-039` `PAPERCLIP_*` env var branding or `GET /agents/me/secrets` raw-secret UI.
- `AF-043`–`AF-046`, `AF-048`, `AF-049` Kubernetes-style YAML manifest tab (`Advanced` YAML editor is deferred; Shiftwork uses structured forms + Phase 4 blueprints).
- `AF-075` Browser-extension DOM scraping relay.
- Claude Pro/Max or Gemini Advanced consumer OAuth flows in cloud (only BYOK API keys or user-operated local runner CLIs).

---

## 2. Mandatory Shared Contracts (1:1 Parity with `backend.md`)

### 2.1 Canonical Enums (`ui/src/types.ts`)

Copy these union types verbatim into `ui/src/types.ts`. Never invent ad-hoc lowercase variants or alias strings.

```ts
export type AgentStatus = 'ACTIVE' | 'PAUSED' | 'ONBOARDING' | 'ARCHIVED'

export type ProviderKind =
  | 'OPENAI'
  | 'ANTHROPIC'
  | 'GEMINI'
  | 'CUSTOM_OPENAI_COMPATIBLE'
  | 'MANUAL'

export type ConnectionAuthKind =
  | 'LOCAL_CHATGPT_SUBSCRIPTION'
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

export type RunTrigger = 'ON_DEMAND' | 'SCHEDULED' | 'HANDOFF' | 'RETRY' | 'TEST'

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
```

### 2.2 Complete TypeScript Domain Contracts (`ui/src/types.ts`)

Preserve all existing types (`ProjectType`, `WorkStyle`, `Profile`, `Company`) and extend `ui/src/types.ts` with the contracts below:

```ts
export type WorkspaceSection =
  | 'overview'
  | 'tasks'
  | 'agents'
  | 'docs'
  | 'settings'
  | 'approvals'  // Phase 2
  | 'inbox'      // Phase 3
  | 'directory'  // Phase 3
  | 'org-chart'  // Phase 3

export type AgentTab =
  | 'overview'
  | 'identity'
  | 'runtime'
  | 'permissions'
  | 'activity'
  | 'runs'
  | 'secrets'    // Phase 2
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

export type PairingStatusResponse = {
  pairingCodeId: string
  status: 'PENDING' | 'PAIRED' | 'EXPIRED'
  runner: LocalRunner | null
  runnerId: string | null
  expiresAt: string
}

export type PairingCodeResponse = {
  pairingCodeId: string
  pairingCode: string
  cliCommand: string
  expiresAt: string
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
  description: string | null
  goalSnapshot: string | null
  linkedDocIds: string[]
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
  totalApiSpendUsd: number | null           // null when no metered events & unknown exists
  ledgerEventCount: number
  inputTokens: number
  cachedInputTokens: number
  outputTokens: number
  apiRunsCount: number
  subscriptionRunsCount: number
  localByoRunsCount: number
  manualUnknownRunsCount: number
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
  monthlyCapUsd: number | null
  softWarnPercent: number                   // e.g. 80
  hardPauseOnCap: boolean
  currentSpendUsd: number | null
}

export type ApprovalRequest = {
  id: string
  companyId: string
  agentId: string
  agentName: string
  taskId: string | null
  runId: string | null
  actionKind: 'ACTIVATE_AGENT' | 'EXTERNAL_SEND' | 'PUBLISH_DOC' | 'EXECUTE_PLAN' | 'SPEND_OVERRIDE'
  summary: string
  diffPreview: string | null
  status: 'PENDING' | 'APPROVED' | 'REJECTED'
  requestedAt: string
  decidedByLabel: string | null
  decidedAt: string | null
}
```

### 2.3 URL Routing Contract (`ui/src/router.ts`)

Extend `ui/src/router.ts` cleanly while keeping backward compatibility with all existing `/`, `/auth/callback`, `/companies/new`, and `/companies/:companyId/:section` links:

| URL Pattern | Parsed `AppRoute` | Notes |
| --- | --- | --- |
| `/` or `/auth/callback` | `{ kind: 'root' }` | Existing auth / auto-company redirect |
| `/companies/new` | `{ kind: 'new-company' }` | Existing company creation |
| `/companies/:companyId` | `{ kind: 'company', companyId, section: 'overview' }` | Existing default |
| `/companies/:companyId/tasks` | `{ kind: 'company', companyId, section: 'tasks' }` | Task list |
| `/companies/:companyId/tasks/:taskId` | `{ kind: 'company', companyId, section: 'tasks', taskId }` | Task detail + Run/Handoff drawer |
| `/companies/:companyId/docs` | `{ kind: 'company', companyId, section: 'docs' }` | P2 Docs list |
| `/companies/:companyId/docs/:docId` | `{ kind: 'company', companyId, section: 'docs', docId }` | P2 Doc editor/history |
| `/companies/:companyId/agents` | `{ kind: 'company', companyId, section: 'agents' }` | Agent directory & quick-launch |
| `/companies/:companyId/agents/:agentId` | `{ kind: 'company', companyId, section: 'agents', agentId, agentTab: 'overview' }` | Canonical default tab (`overview`) |
| `/companies/:companyId/agents/:agentId/:tab` | `{ kind: 'company', companyId, section: 'agents', agentId, agentTab }` | Valid tabs: P1 `overview \| identity \| runtime \| permissions \| activity \| runs`; P2 `+ secrets \| costs \| budgets`; P3 `+ comms`. Unknown tab -> `{ kind: 'unknown' }` |
| `/companies/:companyId/settings` | `{ kind: 'company', companyId, section: 'settings', settingsSub: 'general' }` | Existing general settings |
| `/companies/:companyId/settings/connections` | `{ kind: 'company', companyId, section: 'settings', settingsSub: 'connections' }` | Personal + Company Shared Connections |
| `/companies/:companyId/settings/runners` | `{ kind: 'company', companyId, section: 'settings', settingsSub: 'runners' }` | Local Runner pairing & heartbeats |
| `/companies/:companyId/settings/team` | `{ kind: 'company', companyId, section: 'settings', settingsSub: 'team' }` | P3 Team invitations, RBAC, offboarding |
| `/companies/:companyId/settings/compliance` | `{ kind: 'company', companyId, section: 'settings', settingsSub: 'compliance' }` | P4 SIEM & hash-chained audit |
| `/companies/:companyId/approvals` | `{ kind: 'company', companyId, section: 'approvals' }` | P2 Approvals Inbox |
| `/companies/:companyId/inbox` | `{ kind: 'company', companyId, section: 'inbox' }` | P3 Shared Triage Inbox |
| `/companies/:companyId/directory` | `{ kind: 'company', companyId, section: 'directory' }` | P3 Mixed Human+AI Directory |
| `/companies/:companyId/org-chart` | `{ kind: 'company', companyId, section: 'org-chart' }` | P3 Mixed Human+AI Org Chart |

Provide helper functions in `ui/src/router.ts`:
- `companyPath(companyId, section?)` (preserve signature)
- `agentPath(companyId, agentId, tab: AgentTab = 'overview'): string`
- `settingsPath(companyId, sub: SettingsSubSection = 'general'): string`
- `taskPath(companyId, taskId?: string): string`

### 2.4 API Client & SSE Streaming Contract (`ui/src/api.ts`)

Every helper in `ui/src/api.ts` **must** use the existing `requestJson<T>` pattern (`cache: 'no-store'`, `Authorization: Bearer ${accessToken}`, `AbortSignal` support, throwing `ApiError(status, message, details)`).

#### Phase 1 Endpoints & Functions

| Function Signature | HTTP Method & Path | Purpose |
| --- | --- | --- |
| `fetchAgents(token, companyId, signal?)` | `GET /api/companies/{companyId}/agents` | List all company agents |
| `fetchAgent(token, companyId, agentId, signal?)` | `GET /api/companies/{companyId}/agents/{agentId}` | Load single agent detail |
| `createAgent(token, companyId, input)` | `POST /api/companies/{companyId}/agents` | Create agent |
| `updateAgent(token, companyId, agentId, input)` | `PATCH /api/companies/{companyId}/agents/{agentId}` | Update identity/runtime/permissions/heartbeat/status |
| `fetchAgentOverview(token, companyId, agentId, signal?)` | `GET /api/companies/{companyId}/agents/{agentId}/overview` | KPI cards & recent tasks |
| `fetchAgentInstructions(token, companyId, agentId, signal?)` | `GET /api/companies/{companyId}/agents/{agentId}/instructions` | List `agent_instruction_files` |
| `createAgentInstruction(token, companyId, agentId, input)` | `POST /api/companies/{companyId}/agents/{agentId}/instructions` | Create instruction file |
| `updateAgentInstruction(token, companyId, agentId, fileId, input)` | `PATCH /api/companies/{companyId}/agents/{agentId}/instructions/{fileId}` | Edit instruction content/name |
| `deleteAgentInstruction(token, companyId, agentId, fileId)` | `DELETE /api/companies/{companyId}/agents/{agentId}/instructions/{fileId}` | Delete non-root file |
| `resolveAgentConnection(token, companyId, agentId, signal?)` | `GET /api/companies/{companyId}/agents/{agentId}/effective-connection` | Dry-run `EffectiveConnectionResolution` |
| `runAgentTest(token, companyId, agentId)` | `POST /api/companies/{companyId}/agents/{agentId}/test` | `AF-031` smoke check (`TaskRun`) |
| `fetchAgentActivity(token, companyId, agentId, query, signal?)` | `GET /api/companies/{companyId}/agents/{agentId}/activity?...` | Filtered `AuditEvent[]` (`action`, `entityType`, `from`, `to`) |
| `fetchAgentRuns(token, companyId, agentId, query, signal?)` | `GET /api/companies/{companyId}/agents/{agentId}/runs?...` | `TaskRun[]` newest first (`status`, `limit=200`) |
| `fetchMyConnections(token, signal?)` | `GET /api/me/connections` | List caller's personal connections |
| `createMyConnection(token, input)` | `POST /api/me/connections` | Create `USER_PERSONAL` connection (write-only secret) |
| `fetchCompanyConnections(token, companyId, signal?)` | `GET /api/companies/{companyId}/connections` | List company shared pools |
| `createCompanyConnection(token, companyId, input)` | `POST /api/companies/{companyId}/connections` | Create `COMPANY_SHARED_ORG_API` (API key only) |
| `updateConnection(token, connectionId, input)` | `PATCH /api/connections/{connectionId}` | Rotate secret (`secretValue`), rename, disable |
| `verifyConnection(token, connectionId)` | `POST /api/connections/{connectionId}/verify` | Live health probe |
| `deleteConnection(token, connectionId)` | `DELETE /api/connections/{connectionId}` | Revoke/remove connection |
| `getRunnerPairingStatus(token, pairingCodeId)` | `GET /api/runners/pairing-codes/{pairingCodeId}` | Owner-only pairing status and exact runnerId on success. |
| `createRunnerPairingCode(token, input)` | `POST /api/runners/pairing-codes` | Returns a one-time swp_ code, pairingCodeId, CLI command and expiry |
| `fetchRunners(token, companyId?, signal?)` | `GET /api/runners?companyId={companyId}` | List paired runners & heartbeat status |
| `deleteRunner(token, runnerId)` | `DELETE /api/runners/{runnerId}` | Unpair runner |
| `fetchTasks(token, companyId, query?, signal?)` | `GET /api/companies/{companyId}/tasks` | List company tasks |
| `fetchTask(token, companyId, taskId, signal?)` | `GET /api/companies/{companyId}/tasks/{taskId}` | Task detail + linked docs |
| `createTask(token, companyId, input)` | `POST /api/companies/{companyId}/tasks` | Create task |
| `updateTask(token, companyId, taskId, input)` | `PATCH /api/companies/{companyId}/tasks/{taskId}` | Edit, assign, review/accept status |
| `startTaskRun(token, companyId, taskId, input?)` | `POST /api/companies/{companyId}/tasks/{taskId}/runs` | Atomic checkout (`409` if run active) |
| `fetchRun(token, companyId, runId, signal?)` | `GET /api/companies/{companyId}/runs/{runId}` | Load single run detail |
| `cancelRun(token, companyId, runId)` | `POST /api/companies/{companyId}/runs/{runId}/cancel` | Cooperative run cancel |
| `submitManualHandoff(token, companyId, runId, input)` | `POST /api/companies/{companyId}/runs/{runId}/manual-handoff` | Submit manual AI output (`{ resultText, markTaskDone }`) |

#### Phase 2–4 Endpoints & Functions
- **Phase 2**:
  - `startSiwcOAuth(token, input)`: `POST /api/me/connections/siwc/start` with `{ companyId, label, isDefault, returnOrigin }` → `{ authorizeUrl }`.
  - `fetchAgentCosts(token, agentId, window, range?, signal?)`: `GET /api/agents/{agentId}/costs`.
  - `fetchAgentBudget(token, agentId, signal?)` / `upsertAgentBudget(...)`: `GET/PUT /api/agents/{agentId}/budgets`.
  - Agent secret references and bindings are planned. Confirm the endpoints before wiring writes.
  - Use the [agent communication backend contract](../agent%20communication/backend.md#41-chat-threads-messages-handoffs--traces) for thread history, message send, streaming, and task conversion under `/api/companies/{companyId}/chat`.
  - `fetchApprovals` / `decideApproval`: `GET /api/companies/{companyId}/approvals`, `POST /api/approvals/{id}/decide`.
  - `fetchDocs` / `createDoc` / `updateDoc` / `fetchDocRevisions` / `restoreDocRevision`: `/api/companies/{companyId}/docs...`
  - Emergency pause uses `POST /api/companies/{companyId}/kill-switch`.
- **Phase 3**:
  - `fetchCompanyMembers` / `inviteCompanyMember` / `updateMemberRole` / `offboardMemberAndRebind`: `/api/companies/{companyId}/members...`, `/api/companies/{companyId}/invitations...`
  - `fetchAgentComms` / `updateAgentComms`: `GET/PUT /api/companies/{companyId}/agents/{agentId}/comms`
  - `fetchTriageInbox` / `claimTriageItem`: `/api/companies/{companyId}/inbox...`
  - `fetchOrgChart` / `fetchDirectory`: `/api/companies/{companyId}/directory`, `/api/companies/{companyId}/org-chart`
- **Phase 4**:
  - `fetchAgentScorecard` / `fetchCoachingProposals` / `applyCoachingProposal`: `/api/companies/{companyId}/agents/{agentId}/scorecard`, `/coaching...`
  - `exportCompanyBlueprint` / `importCompanyBlueprint`: `/api/companies/{companyId}/blueprint`
  - `fetchSiemSettings` / `updateSiemSettings`: `/api/companies/{companyId}/settings/siem`

#### SSE Streaming Helper (`streamRunEvents` in `ui/src/api.ts`)

> **CRITICAL IMPLEMENTATION DETAIL**: Native browser `EventSource` **cannot** send the required `Authorization: Bearer <token>` header. You **must** implement `streamRunEvents` using `fetch()` + `response.body.getReader()` + `TextDecoder`, NOT `new EventSource(...)`.

Required contract in `ui/src/api.ts`:
```ts
export function streamRunEvents(
  accessToken: string,
  companyId: string,
  runId: string,
  handlers: {
    onEvent: (event: RunStreamEvent) => void
    onError?: (error: Error) => void
    onClose?: () => void
  },
  options?: { signal?: AbortSignal; maxReconnects?: number },
): () => void
```
Behavior requirements:
1. Opens `GET /api/companies/${encodeURIComponent(companyId)}/runs/${encodeURIComponent(runId)}/stream` with headers `Authorization: Bearer ${accessToken}`, `Accept: text/event-stream`, and `Last-Event-ID` on reconnect.
2. Parses standard SSE frames (`event:`, `data:`, `id:`) separated by `\n\n` (handling chunk boundaries safely across reads).
3. Ignores `run.heartbeat` for content state, updates live connection indicator.
4. Stops reconnecting immediately if `signal.aborted`, HTTP `401`/`403`/`404` is received, or a terminal `run.completed` / terminal `run.status` (`SUCCEEDED | FAILED | CANCELLED | TIMED_OUT`) arrives.
5. Reconnects on transient network drop up to `maxReconnects` (default `3`) with exponential backoff (`500ms`, `1500ms`, `3000ms`), and cleans up all timers/readers on returned `unsubscribe()` call.

---

## 3. Design System, Layout & Taste Rules

Follow [GEMINI.md](../../GEMINI.md) and [design-taste-frontend/SKILL.md](../../.agents/skills/design-taste-frontend/SKILL.md) alongside Shiftwork's existing CSS token system in [ui/src/styles.css](../../ui/src/styles.css).

### 3.1 Existing Visual Tokens (Preserve & Extend)
Do **not** replace Shiftwork's established app palette in `ui/src/styles.css`:
- Grounds & Surfaces: `--bg: #f8f6f3`, `--surface: #ffffff`, `--surface-subtle: #f3efe9`
- Typography: `'Plus Jakarta Sans Variable'` (UI/headings), `'Google Sans Variable'`, `ui-monospace` (`.mono` for IDs, pairing codes, CLI commands, event codes)
- Ink & Borders: `--ink: #211a2c`, `--ink-secondary: #554b5f`, `--ink-muted: #756c7d`, `--border: #dfd8e4`, `--border-strong: #8a7a98`
- Actions & Status: `--plum: #322343`, `--plum-hover: #46315f`, `--accent: #6845a8`, `--danger: #8a303f`, `--success: #245c43` (add semantic `--warning: #8a5a14` and `--warning-bg: #fdf5e6` for `RATE_LIMITED`, `NEEDS_REAUTH`, `OFFLINE` badges).

### 3.2 Mandatory Taste, Accessibility & Responsive Rules
1. **Equal edges & zero overflow**: Every card, table, and panel must sit cleanly inside `.workspace-content` (max width expanded cleanly to `min(100%, 72rem)` for the 2-column Agent workspace) with zero horizontal overflow at `1440×900`, `1024×768`, `820×1180`, `768×1024`, `390×844`, and `320px`.
2. **44px minimum tap targets**: Every button, tab, sidebar link, dropdown trigger, and close button must satisfy `min-height: 44px` (`min-width: 44px` for icon-only buttons).
3. **Plain, direct copy**:
   - Headings name things (`Connections`, `Local runners`, `Execution history`).
   - Buttons use **verb + object** (`Pair local runner`, `Start run`, `Copy Shiftwork Packet`, `Rotate key`, `Run test`).
   - Never use placeholder hype, invented metrics, or fake `$0.00` estimates.
4. **Two-tier Agent Sidebar & Mobile Collapse (`AF-001`, `AF-009`)**:
   - **Desktop (`> 860px`)**: Left `WorkspaceShell` rail (`276px`) holds Company switcher, primary nav (`Overview`, `Tasks`, `Agents`, `Docs`, `Settings`, plus `RECENTS` list of up to 5 recently visited agents & operator footer). Inside `/companies/:companyId/agents/:agentId/:tab`, render the **pinned Agent Header** (procedural SVG avatar `AF-006`, name, job title, crown badge if `isLead`, status pill, `New task`, P2 `Chat`, `...` Pause/Resume/Archive overflow) above a 2-column grid: a `210px` sticky `AGENT` / `AUDIT` sub-nav rail on the left and the tab panel on the right.
   - **Mobile (`<= 860px`, tested at `390×844`)**: The global sidebar collapses behind the sticky `.mobile-header` hamburger drawer. The Agent sub-nav rail **MUST collapse** into a full-width horizontal scrollable tab bar (with `role="tablist"` and visible active underline/pill, `44px` min height) or compact section selector directly below the Agent Header—**never** keep a side-by-side `210px` rail at `390px`.
5. **Motion & Focus**:
   - Visible `:focus-visible` outline (`2px solid var(--accent)`), `skip-link` to `#main-content`.
   - Modals (`Pair Local Runner`, `Manual Handoff`, `Create Agent`, `New Task`) must use `role="dialog"`, `aria-modal="true"`, `Escape` to close, backdrop click to close, and restore focus to the trigger button.
   - Respect `@media (prefers-reduced-motion: reduce)`.

---

## 4. Phase-by-Phase Component Architecture & User Flows

### Phase 1: On-Device Execution + Server-Stored Workspace

#### 4.1 Workspace Navigation & Settings Sub-Pages
- Update `WorkspaceShell.tsx`:
  - Add `RECENTS` agent quick-jump section (`AF-003`) in the sidebar (stored in `localStorage` keyed by `shiftwork.recentAgents.${companyId}`, pruned against loaded agents).
  - Add Settings sub-navigation (`General`, `Connections`, `Runners`) reachable from Company Settings tabs and direct links (`/companies/:companyId/settings/connections`, `/companies/:companyId/settings/runners`).
- Add `AgentAvatar.tsx` (`AF-006`):
  - Deterministic SVG generator seeded by `(characterVersion, paletteId, agentId)`—never uses external avatar image URLs or blank grey circles.

#### 4.2 Agents Directory & Creation (`/companies/:companyId/agents`)
- Shows company agents with avatar, name, job title, status badge (`ACTIVE | PAUSED | ONBOARDING | ARCHIVED`), effective connection badge (e.g., `Local ChatGPT Sub · MacBook-Pro`, `Server OpenAI Key`, `Manual Handoff`, or `No connection`), and `Open` / `Start task` actions.
- `Create Agent` modal/drawer: Name, Job Title, Role Type, Description, initial connection choice (`Use my default`, `Pin specific connection`, or `Manual Handoff`).

#### 4.3 Agent Detail Workspace (`/companies/:companyId/agents/:agentId/:tab`)
- **Pinned Agent Header (`AF-005`, `AF-007`, `AF-008`, `AF-009`)**:
  - Breadcrumb: `Agents > {agent.name} > {TabLabel}` synced to `document.title` (`Shiftwork · {Company} · {Agent} · {Tab}`).
  - Actions: `Chat` (disabled with `"Available in Phase 2"` tooltip in P1, active in P2), `New task` (opens New Task modal pre-assigned to this agent; **shows warning if `agent.status === 'PAUSED'` that auto-start is blocked**), and `...` overflow menu (`Pause agent` / `Resume agent`, `Archive agent`).
- **Tab 1 — `overview` (`AF-010`, `AF-011`, `AF-014`, `AF-016`, `AF-018`)**:
  - KPI strip: `Events this week` (links to `activity`), `Recent runs` + failure summary (`"{N} failed recently"` linking to `runs`), and in P2 `+ Costs MTD` & `Budget used`.
  - Profile card: Created date, Responsible human owner (`responsibleUserLabel`), P2 `Reports to`, Status.
  - Capabilities & Instruction Files chips (`AF-016`): e.g., `Publish docs`, `Assign tasks`, `Web search`, plus file chips (`AGENTS.md` etc.). **No `Explore skills` link.**
  - Recent tasks feed (`AF-018`) with `See all tasks` link.
- **Tab 2 — `identity` (`AF-022`–`AF-025`, `AF-095`)**:
  - Core employee fields: Display Name, Job Title, Role Type, Bio/Description.
  - Instruction Files sidebar/list (`AF-022`): `AGENTS.md` marked with `ROOT` badge and `Managed by Shiftwork Cloud` badge (`AF-023`). `+ Add file`, `Duplicate`, `Delete` (disabled for `isRoot` file).
  - Markdown/text persona editor (`AF-025`) with dirty-state indicator and `Save instruction file`.
- **Tab 3 — `runtime` (`AF-026`–`AF-031`, `AF-033`, `AF-047`, `AF-080`, `AF-081`)**:
  - **Execution & Connection Form**:
    - Provider / Harness selector (`OPENAI`, `ANTHROPIC`, `GEMINI`, `MANUAL`).
    - Connection mode (`Responsible user's default`, `Pin specific connection`, `Manual Handoff`).
    - Model selector (filtered dynamically by resolved adapter/capabilities) + `Thinking effort` (`AUTO | LOW | MEDIUM | HIGH`).
    - Execution flags: `timeoutSec`, `graceSec`, capability-gated `Web search` toggle (`disabled` with reason when `capabilities.supportsWebSearch === false`).
  - **Effective Connection Inspector (`AF-081`)**:
    - Prominent live card calling `GET .../effective-connection` showing:
      - Winning tier (`Task Override` / `Agent Override` / `Responsible User Default` / `Company Shared Pool` / `Manual Fallback`).
      - Active credential label & **Credential Owner** (`"Uses your personal Local ChatGPT Subscription via MacBook-Pro"` or `"Uses Company Shared OpenAI Key (API metered)"`).
      - **Billing Model** badge (`LOCAL_BYO`, `SUBSCRIPTION_ALLOWANCE`, `API_METERED`, `MANUAL_UNKNOWN`).
      - Expandable `Resolution trace` showing every tier checked and why higher tiers matched or fell through.
      - Clear status callout if `resolvedConnection === null` (`"No active connection—tasks will queue or offer Manual Handoff"`) or if runner is `OFFLINE` / connection is `NEEDS_REAUTH`.
  - **`Test your agent` (`AF-031`)**:
    - `Run test` button calling `POST .../test` (`RunTrigger = 'TEST'`). Displays pass/fail result, latency, failure taxonomy (`RunFailureKind`) if failed, and plain-English remediation (e.g., `"Your local runner is offline. Open Pair Local Runner or start shiftwork-runner."`).
  - **Schedule / Heartbeat Settings (`AF-047`)**:
    - Native UI form (NOT YAML): `Enabled` toggle, `Interval (sec)`, `Cooldown (sec)`, `Max concurrent runs`, `Wake on demand`, `Skip timer when no actionable work`.
- **Tab 4 — `permissions` (`AF-040`, `AF-042`)**:
  - Shiftwork-native permission toggles: `Can publish docs`, `Can edit docs`, `Can create tasks`, `Can assign tasks within company`, `Can use web search`.
  - Operator accountability callout (`AF-042`): shows the `Responsible human owner` on whose behalf actions are audited.
- **Tab 5 — `activity` (`AF-050`, `AF-051`, `AF-053`, `AF-054`)**:
  - Filter bar: `Action`, `Entity type`, `From date`, `To date`.
  - Reverse-chronological timeline showing summary, canonical `eventCode` badge (`.mono`), `actorLabel` attribution pill, timestamp, and `View run` deep link when `runId !== null`.
- **Tab 6 — `runs` (`AF-055`–`AF-058`)**:
  - `Status` filter dropdown covering all `RunStatus` values.
  - Reverse-chronological list (`Showing up to 200 most recent runs`): short ID (`38e020da`), `RunStatus` badge, `RunTrigger` label, duration (`8s`), connection/runner label, relative timestamp, and `failureMessage` / `RunFailureKind` remediation line. Clicking a run opens the **Run Detail Drawer** (output, metadata, cancel button if active, or Manual Handoff packet if `AWAITING_MANUAL`).

#### 4.4 Connections & On-Device Runner Pairing Flows (`/settings/connections` & `/settings/runners`)
- **Connections Settings (`/companies/:companyId/settings/connections`)**:
  - Split cleanly into two sections:
    1. **Your Personal Connections (`USER_PERSONAL`)**: Supports `LOCAL_CHATGPT_SUBSCRIPTION` (via paired runner), `LOCAL_API_KEY` (via paired runner), and `SERVER_API_KEY` (encrypted on Shiftwork server).
    2. **Company Shared Pool (`COMPANY_SHARED_ORG_API`)**: **STRICTLY Org API Keys (`SERVER_API_KEY` / Org-billed API) ONLY.** Personal subscriptions (`LOCAL_CHATGPT_SUBSCRIPTION`, `CLOUD_SIWC_OAUTH`) are disabled/excluded with an inline explanation (`"Personal ChatGPT subscriptions cannot be shared in Company Pools. Use an Organization API key instead."`).
  - **Add / Edit Connection Modal**:
    - Selecting `LOCAL_CHATGPT_SUBSCRIPTION` or `LOCAL_API_KEY` checks `runners`: if no runner is `ONLINE`, shows an inline CTA **`Pair local runner`** right inside the flow!
    - Secret input (`SERVER_API_KEY`) is **write-only** (`type="password"`, cleared on submit). Edit mode displays `Key ending in ••••4a9f` + `Rotate key` button (`AF-034`).
    - Each connection card renders `ConnectionHealth` pill (`HEALTHY`, `NEEDS_REAUTH`, `RATE_LIMITED`, `OFFLINE`, `DISABLED`, `UNVERIFIED`), `Verify connection` button, and `RuntimeCapabilities` chips.
- **On-Device Runners & Pairing Modal (`/companies/:companyId/settings/runners`)**:
  - **Pair Local Runner Modal**:
    1. Calls `POST /api/runners/pairing-codes` to receive `{ pairingCodeId, pairingCode, cliCommand, expiresAt }`.
    2. Displays the pairing code and macOS helper instructions, with the developer command under a disclosure + countdown to `expiresAt` with `Generate new code` button.
    3. Polls `GET /api/runners/pairing-codes/{pairingCodeId}` every three seconds while pending. On `PAIRED`, use the returned `runner` for device details and refresh the list. Stop on expiry or modal close.
  - **Runners List**: Shows hostname, OS, CLI version, live heartbeat status (`ONLINE`, `STALE`, `OFFLINE`), `lastHeartbeatAt`, detected local capabilities, and `Unpair runner` action (with confirmation).

#### 4.5 Tasks & Manual Handoff (`/companies/:companyId/tasks` & `/tasks/:taskId`)
- Task list with status filters (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `BLOCKED`, `DONE`), priority badge, assigned agent, and active run pill.
- Task detail view:
  - Displays `Company goal` banner (`ORG-04`), task description, linked company docs, **Agent Report** panel separate from **Task Status** (`RUN-08`), and **Review Controls** (`Accept result` -> `DONE`, `Request changes` -> `IN_PROGRESS` / `BLOCKED` per `RUN-09`).
  - **`Start run` button**: Disabled with `"Agent is paused"` if assigned agent is `PAUSED`; disabled while `starting === true` (double-click guard). Handles `409 Conflict` by reloading the active run and displaying `"A run is already in progress for this task."`.
  - **Manual Handoff Drawer (`AF-074`)**: Triggered automatically when a run enters `AWAITING_MANUAL` or when user clicks `Run manually / Copy brief`:
    - Displays the server-generated `ManualHandoffPacket` (`packetMarkdown`, context docs, acceptance checklist).
    - `Copy Shiftwork Packet` button (copies markdown + shows `"Copied"` confirmation; includes fallback selectable textarea if `navigator.clipboard` is unavailable).
    - Submission form: Result textarea (validates non-empty trimmed text before submit) + checkbox `"Mark task done after saving"` -> calls `submitManualHandoff(...)`.

---

### Phase 2: Cloud SIWC OAuth, Costs & Budgets, Live SSE, Agent Chat & Docs

1. **Official Cloud ChatGPT SIWC (`Connect ChatGPT`)**:
   - In `/settings/connections`, add `Connect ChatGPT (Cloud OAuth)` button under **Your Personal Connections** (`USER_PERSONAL` only—blocked in Company Shared Pools).
   - Calls `startSiwcOAuth`, navigates to `authorizeUrl`, handles `/companies/:companyId/settings/connections?siwc=connected|error` return banner, displays `CLOUD_SIWC_OAUTH` capability constraints (`requiresStoreFalse`, no file upload) and `Reconnect` CTA when `health === 'NEEDS_REAUTH'`.
2. **Agent Tabs `+ secrets | costs | budgets`**:
   - **`costs` (`AF-059`–`AF-064`)**: Time-window selector (`MTD | 7D | 30D | YTD | ALL | CUSTOM`), Spend summary card, Token breakdown (`in X (Y cached) • out Z`), **Execution split (`X api • Y subscription • Z local • W manual`)**, and `By model` table including `unknown / unknown`. **Strict Rule (`RUN-11`)**: whenever `estimatedCostUsd === null`, display `Subscription (allowance)`, `Local BYO`, or `Unknown`—**never `$0.00`**.
   - **`budgets` (`AF-065`, `AF-111`, `AF-112`)**: Monthly cap input, soft warn %, hard auto-pause toggle, and live utilization bar.
   - **`secrets` (`AF-034`, `AF-037`)**: Bind company secret references by alias to the agent; values are write-only and never displayed.
   - **Overview KPI expansion (`AF-012`, `AF-013`)**: Activate `Costs MTD` and `Budget used` cards.
3. **Live Run SSE Stream & Cancel (`AF-126`, `RUN-10`)**:
   - In Run Detail Drawer & Task Detail active run panel, subscribe via `streamRunEvents(...)`.
   - Render streaming `run.delta` text, `run.tool_call` step pills, live connection status (`Streaming`, `Reconnecting…`, `Completed`), and `Cancel run` button (calls `cancelRun`, updates status cleanly, informs user if provider cancellation is best-effort).
4. **Agent Chat (`ORG-07`)**:
   - The header **Chat** action (`AF-008`) opens the agent’s conversation at `/companies/:companyId/agents/:agentId/chat`. Use the [agent communication UI tracker](../agent%20communication/ui.md) for persisted turns and **Turn into task**.
5. **Hierarchy, Approvals, Company Docs & Kill Switch**:
   - **`Reports to`** dropdown on Agent Overview/Identity (`ORG-03`); display server `400`/`409` cycle-detection error inline if a circular chain is attempted.
   - **Approvals Inbox (`/companies/:companyId/approvals`, `ORG-06`, `ORG-08`, `RUN-07`)**: List pending `ApprovalRequest` cards with `diffPreview`, `Approve` / `Reject` buttons, and deep links to the originating agent/task/run.
   - **Company Docs (`/companies/:companyId/docs`, `RUN-06`, `EXT-05`)**: CRUD editor, task linking, co-authoring attribution (`Human` vs `Agent`), and revision history diff/restore.
   - **Global Kill Switch (`AF-133`)**: `Pause all agents` emergency action in Company Settings with confirmation modal.

---

### Phase 3: Multi-User Teamwork, Employee Comms & Local Repo Binding

1. **Team Invitations, RBAC & Offboarding (`/settings/team`, `ORG-09`)**:
   - Member roster (`OWNER | ADMIN | MEMBER | VIEWER`), invite by email, role selector, remove member.
   - **Offboarding Re-binding Wizard (`AF-090`)**: When removing/offboarding a member who owns `responsibleUserId` on >= 1 agent, force admin to pick a new responsible human owner before completing removal.
   - **Strict Layered Auth Guardrail UX**: Hide/disable other team members' `USER_PERSONAL` connections; disable attaching any `LOCAL_CHATGPT_SUBSCRIPTION` or `CLOUD_SIWC_OAUTH` connection to `COMPANY_SHARED_ORG_API` or `DEPARTMENT_ORG_API`.
2. **Agent `comms` Tab (`AF-091`–`AF-094`, `AF-097`, `AF-098`, `AF-100`, `AF-101`)**:
   - Dedicated agent email address & aliases (`agent@company.shiftwork`), customizable email/message signature, mandatory **AI disclosure** & `Require approval before external send` toggle, Slack channel binding, and Out-of-Office (OOO) pause + fallback coverage agent selector.
3. **Mixed Human + AI Directory & Org Chart (`/directory`, `/org-chart`, `AF-134`, `AF-135`)**:
   - Filterable People + AI directory showing live availability (`Available`, `In a run`, `Paused`, `Rate-limited`, `Off shift`).
   - Interactive Org Chart showing human owners + AI reporting hierarchy (`reportsToAgentId`).
4. **Shared Triage Inbox (`/inbox`, `AF-141`)**:
   - Unified inbound queue (email, Slack, webhooks) with `Claim`, `Assign to agent`, and `Convert to task` actions.
5. **Local Repo Binding & Runner Env Vars (`AF-032`, `AF-035`, `AF-038`, `AF-154`)**:
   - Project/Task repository & branch binding selector paired with `LocalRunner`, plus write-only Runner env var bindings (`AF-035`) and backend-proxied `API ACCESS (NO ENV VAR)` (`AF-038`).

---

### Phase 4: Enterprise Gateways, Client Portals, Scorecards & Blueprints

1. **Enterprise Connections (`AF-070`, `AF-071`)**: Support `CUSTOM_OPENAI_COMPATIBLE` (base URL + custom headers + TLS verification notice) and enterprise gateway providers (OpenRouter, Bedrock, Vertex, Azure) in `/settings/connections`.
2. **Client CRM & Guest Portals (`AF-143`, `AF-144`)**: Client account tags on agents/tasks and sandboxed guest portal view route.
3. **Scorecards & Coaching Diff Proposals (`AF-146`, `AF-147`)**: Agent quality/SLA scorecard panel + side-by-side `AGENTS.md` diff proposal card with `Apply coaching diff` / `Dismiss`.
4. **Shadow / Dry-Run Mode (`AF-131`)**: Toggle on Agent Runtime with unmistakable `SHADOW MODE (Read-only)` banner on run outputs.
5. **Blueprints & SIEM (`/settings/compliance`, `AF-128`, `AF-153`, `EXT-06`)**: JSON/YAML org blueprint export/import conflict preview + SIEM webhook/schedule configuration.

---

## 5. Explicit Edge Cases & UX Guardrails (Per Phase)

Every item below **must** be implemented in components and covered by unit tests.

### Phase 1 Edge Cases
1. **Write-Only Secrets (`AF-034`)**:
   - API key inputs must never pre-populate an existing secret on edit, never store raw secrets in URL/localStorage/React state after save succeeds, and render only `••••${maskedKeyLast4}` + `Rotate key` button.
2. **Layered Auth Guardrail & Connection Banners (`AF-080`–`AF-083`)**:
   - Attempting to select or create a personal subscription (`LOCAL_CHATGPT_SUBSCRIPTION` or `CLOUD_SIWC_OAUTH`) inside `Company Shared Pool` (`COMPANY_SHARED_ORG_API`) must be disabled with clear copy: *"Personal subscriptions can only be used by their owner. Add a company API key for shared agent pools."*
   - `Effective Connection Inspector` must clearly display **whose** allowance/billing applies (`credentialOwnerLabel` + `billingModel`).
   - Run statuses `QUEUED_NO_CONNECTION`, `AWAITING_LOCAL_RUNNER`, and connection health `NEEDS_REAUTH` / `OFFLINE` must render actionable remediation banners with direct links to `/settings/connections` or `/settings/runners`.
3. **Paused Agent Guardrail (`ORG-02`, `RUN-03`)**:
   - When `agent.status === 'PAUSED'`, `Start run` is disabled with plain-English explanation, and `New task` warns that auto-execution is blocked until the agent is resumed.
4. **Double-Click & `409 Conflict` on `Start Run` (`RUN-02`, `AF-142`)**:
   - Immediately disable `Start run` while the `POST .../runs` request is in flight.
   - If the server returns `409 Conflict`, do not show a generic crash banner; fetch the task's active run and focus/open it with `"A run is already active for this task."`.
5. **Manual Handoff Copy Safety & Validation (`AF-074`)**:
   - `Submit manual result` blocks empty/whitespace-only submissions with an inline `role="alert"` field error.
   - `Copy Shiftwork Packet` handles `navigator.clipboard.writeText` rejection gracefully by focusing a read-only fallback `<textarea>` and instructing `Cmd/Ctrl+C`.
6. **Fast Company / Agent Switching (`AbortController`)**:
   - Every data-loading `useEffect` passes an `AbortSignal` to `api.ts`, ignores `AbortError` on abort, and clears or keys previous entity state (`key={`${companyId}:${agentId}`}`) so stale data from Agent A never flashes when switching rapidly to Agent B.
7. **Missing / Unauthorized Agent or Company (`404` / `403`)**:
   - `/companies/:badId/...` renders `CompanyNotFound` (existing).
   - `/companies/:companyId/agents/:badAgentId/...` renders `AgentNotFound` with `Back to Agents` and `Create an agent` actions—never an infinite loading spinner.
8. **Runner Pairing TTL & Offline Handling**:
   - If a pairing code expires before the runner checks in, stop polling, show `"Pairing code expired"`, and offer `Generate new code`.
9. **Mobile Drawer Collapse (`390×844`)**:
   - At `<= 860px`, the global `.workspace-sidebar` drawer and the agent sub-nav tab bar must never overlap, clip text, or push `.workspace-content` wider than `100vw`.

### Phase 2 Edge Cases
1. **Subscription vs. API Cost Clarity (`RUN-11`)**:
   - Whenever `estimatedCostUsd === null` (for `SUBSCRIPTION_ALLOWANCE`, `LOCAL_BYO`, or `MANUAL_UNKNOWN`), render `Subscription (allowance)`, `Local BYO`, or `Unknown`—**never** format `null` as `$0.00`.
2. **SSE Stream Resilience (`AF-126`)**:
   - Unmounting the run drawer or navigating away aborts the `fetch` stream reader immediately; terminal `run.completed` / `CANCELLED` / `FAILED` / `TIMED_OUT` stops reconnect loops.
   - If `cancelRun` fails or remote abort is unconfirmed (`RUN-10`), display server details cleanly without falsely claiming the remote call stopped.
3. **`Reports to` Cycle Error (`ORG-03`)**:
   - Prevent selecting self in the `Reports to` dropdown client-side, and display server `400`/`409` cycle rejection messages inline under the field.
4. **SIWC `403 / disabled_by_admin` & Token Expiry**:
   - Surface `POLICY_OR_TIER_BLOCKED` / `AUTH_EXPIRED` with a `Reconnect ChatGPT` button instead of a generic `HTTP 403` error.

### Phase 3 Edge Cases
1. **Cross-User Subscription Isolation**:
   - In multi-user workspaces, User B's agent selector must never list User A's `USER_PERSONAL` connections; `Responsible user's default` clearly shows if the assigned owner has not connected an account yet.
2. **Member Offboarding Block (`AF-090`)**:
   - Removing a member who is `responsibleUserId` for active/paused agents opens the reassignment modal rather than leaving orphaned agents.
3. **External Send Disclosure Lock (`AF-094`)**:
   - Toggling off `requireApprovalForExternalSend` requires an explicit confirmation prompt warning that outbound emails/Slack posts will send without human review.

### Phase 4 Edge Cases
1. **Custom Endpoint URL Validation (`AF-071`)**:
   - Reject non-`https://` (except explicit local loopback if permitted by server) and clear plain-English error messages when server SSRF validation rejects a URL (`HTTP 400`/`422`).
2. **Shadow Mode Distinction (`AF-131`)**:
   - Runs executed in `SHADOW` mode must display a persistent `Shadow dry-run · No external writes performed` badge on both the run row and proposed artifacts.

---

## 6. Testing, Build & Viewport Verification Requirements (MANDATORY)

### 6.1 Unit & Component Testing Stack (`ui/package.json`)
`ui/` currently has **no test runner** (`ui/package.json` only defines `dev`, `build`, `preview`). Before implementing Phase 1 UI components, the Frontend Coding Agent **must** add:
- **DevDependencies**: `vitest`, `@testing-library/react`, `@testing-library/user-event`, `@testing-library/jest-dom`, `jsdom`
- **Scripts in `ui/package.json`**:
  - `"test": "vitest run"`
  - `"test:watch": "vitest"`
- **Vitest config** (`ui/vitest.config.ts` or `test` block in `vite.config.ts` with `environment: 'jsdom'`, `setupFiles: ['./src/test/setup.ts']`, and `globals: false` or explicit imports).

### 6.2 Strict Isolation Rule (NO Real DB / NO Live Backend)
- Unit and component tests **MUST NEVER** call a live Spring Boot backend, real Postgres database, or real Supabase project.
- Create shared test helpers under `ui/src/test/`:
  1. `ui/src/test/setup.ts` — imports `@testing-library/jest-dom/vitest`, mocks `window.matchMedia`, `ResizeObserver`, and `navigator.clipboard` cleanly, resets DOM/storage between tests.
  2. `ui/src/test/fixtures.ts` — deterministic factory builders (`makeProfile`, `makeCompany`, `makeAgent`, `makeInstructionFile`, `makeConnection`, `makeEffectiveResolution`, `makeRunner`, `makePairingCode`, `makeTask`, `makeTaskRun`, `makeAuditEvent`, `makeCostSummary`, `makeApproval`).
  3. `ui/src/test/mockApi.ts` — typed `vi.spyOn(globalThis, 'fetch')` / mocked `api.ts` module helper + an SSE `ReadableStream` mock emitter (`createSseResponse(events)`) for testing `streamRunEvents`.
  4. `ui/src/test/mockAuth.ts` — mocked Supabase `Session` & `SupabaseClient` (`getSession`, `onAuthStateChange`, `signOut`) so `WorkspaceFlow` and `SignIn` tests run offline with zero env vars.

### 6.3 Required Test Coverage Matrix

| Area | Mandatory Test Cases |
| --- | --- |
| **Router (`router.test.ts`)** | Parses all Phase 1–4 paths (`/agents`, `/agents/:id/:tab`, `/settings/connections`, `/settings/runners`, `/tasks/:taskId`, unknown tabs -> `unknown`), preserves URL encoding, generates canonical paths. |
| **API & SSE (`api.test.ts`)** | Sends `Bearer` token & `cache: 'no-store'`; throws `ApiError` with parsed `detail`; `streamRunEvents` parses chunked SSE frames, stops on `run.completed`, aborts reader on `unsubscribe()`, and retries transient errors up to `maxReconnects`. |
| **Connections & Guardrails (`ConnectionsSettings.test.tsx`)** | Write-only secret input never renders secret value after save (`••••4a9f` + `Rotate key` only); personal subscription (`LOCAL_CHATGPT_SUBSCRIPTION` / `CLOUD_SIWC_OAUTH`) is blocked in Company Shared Pool with plain-English message; `Pair local runner` modal polls until `ONLINE` and handles expired pairing code. |
| **Agent Runtime & Inspector (`AgentRuntimeTab.test.tsx`)** | `Effective Connection Inspector` renders winning tier, credential owner, and `QUEUED_NO_CONNECTION` / `RUNNER_OFFLINE` banners; `Run test` displays success & `RunFailureKind` remediation; paused agent disables `Start run`. |
| **Tasks, Runs & Manual Handoff (`TaskExecution.test.tsx`)** | Double-clicking `Start run` sends one request; `409 Conflict` surfaces existing active run; `Manual Handoff` drawer copies packet (including clipboard fallback) and rejects empty result submission. |
| **Costs & Streaming (`AgentCostsAndStream.test.tsx`, P2)** | `estimatedCostUsd === null` renders `Subscription (allowance)` / `Unknown`, **never** `$0.00`; live SSE deltas append cleanly and `Cancel run` calls `/cancel`. |
| **Navigation & Switching (`WorkspaceNavigation.test.tsx`)** | Rapidly switching between two companies/agents aborts in-flight requests and prevents stale render; missing agent (`404`) renders `AgentNotFound`. |

### 6.4 Verification Gates (Required Before Any Phase Is Marked Done)
After every phase (or material UI edit), run and verify all three gates:
1. **Unit tests**: `npm --prefix ui test` -> **100% passing, 0 skipped**.
2. **Type-check & production build**: `npm --prefix ui run build` (`tsc --noEmit && vite build`) -> **0 errors**.
3. **Headless browser viewport verification (`1440×900` Desktop & `390×844` Mobile)** per [GEMINI.md](../../GEMINI.md) and [design-taste-frontend/SKILL.md](../../.agents/skills/design-taste-frontend/SKILL.md):
   - Serve built `ui/dist` over local `127.0.0.1` HTTP with stubbed auth & `/api` responses (never against production).
   - Verify Desktop (`1440×900`) and Mobile (`390×844`):
     - Zero `console.error` / uncaught page errors.
     - Zero horizontal overflow (`document.documentElement.scrollWidth <= window.innerWidth`).
     - Mobile (`390×844`): global sidebar collapses behind menu toggle, Agent sub-nav collapses cleanly into horizontal tabs, modals (`Pair Local Runner`, `Manual Handoff`) fit within viewport with `>= 44px` tap targets.
     - Capture screenshots and inspect visually before reporting completion.

---

## 7. Implementation handoff

### Current state

Phase 1 screens are connected to the authenticated workspace and verified against local fixtures. The browser uses the company-scoped JSON APIs for saved state. The app stores up to five recent agents per company for navigation.

| Area | Work present in the checkout |
| --- | --- |
| Contracts | `ui/src/types.ts` contains the handoff domain types. `router.ts` parses agent, task, doc, and settings detail URLs and rejects invalid encoding. `api.ts` handles bearer authentication, abortable reads, problem JSON, 204 responses, and structured run conflicts. |
| Agent workspace | `AgentWorkspace.tsx`, `AgentRuntimeTab.tsx`, and `AgentAvatar.tsx` provide the directory, create flow, six tabs, lifecycle actions, instruction editor, permissions, effective connection inspector, heartbeat form, and run history. Runtime web search uses the backend-supported `permissions.canWebSearch` patch. Model discovery uses connection verification. |
| Connections and runners | `ConnectionSettings.tsx` provides personal connections, company API keys, masked secrets and rotation, verification, runner management, and pairing with expiry and clipboard fallback. |
| Tasks and runs | `TaskWorkspace.tsx` provides filters, task create/edit and review, protected starts, run conflict recovery, run details, active run polling, cancellation, and manual handoff. |
| Company docs | `DocsWorkspace.tsx` provides list, create, read, and edit using the Phase 1 document endpoints in the backend handoff. Phase 2 adds the history view and restore action. |
| Workspace integration | `WorkspaceFlow.tsx` loads the new route screens on demand. `WorkspaceShell.tsx` displays company recents. The agent has a desktop rail and a mobile section selector. `WorkspaceControls.tsx` and `workspaceData.ts` own shared dialog, action, request and clipboard behavior. |
| Live streaming client | `runStream.ts` implements authenticated SSE parsing, bounded reconnects with event-ID replay, cleanup, and terminal-event handling. It is exported from `api.ts`. Phase 2 now uses the client in the drawer and task detail. The drawer also polls for authoritative snapshots. |
| Isolated tests | Vitest/jsdom and Testing Library. Seven suites cover routes, API transport, stream parsing and cleanup, connection key and pool guardrails, pairing and expiry, runtime remediation, stale navigation, and task conflict and clipboard handling. |

### Confirmed contract choices

- Use [the backend handoff](backend.md#63-phase-2-3--4-endpoints-contract-summary) when Phase 2–4 paths or response shapes differ. Known differences include OAuth initiation, costs, emergency pause, blueprint import/export, and SIEM.
- Pairing uses authenticated `GET /api/runners/pairing-codes/{pairingCodeId}`, as confirmed by the user. The backend checkout now includes the route and returns the code status plus its associated runner, when paired. The UI confirms completion only when the returned runner is online.

### Phase 1 frontend verification

- `npm --prefix ui test` passed 50 tests in seven suites. npm reported a Vitest 5 engine warning for the local Node 25 release. The runner executed successfully on this machine.
- `npm --prefix ui run build` passed TypeScript and Vite compilation.
- Headless Chrome loaded the built app with offline auth and API fixtures at 1440×900, 390×844, and 320×800. It checked agent overview and runtime navigation, the mobile drawer and recents, the manual handoff dialog, pairing code screen, and document detail. The sampled screens had zero page errors and no horizontal overflow. Screenshots were inspected at desktop and mobile.
- Live Java API, device pairing and hosted Google checks remain pending. The desktop and mobile smoke run is not a substitute for the complete section 6 acceptance matrix.

### Next implementation

1. Synchronize with the backend checkout. Verify agent overview, test, activity, runner pairing, task/run, and document contracts with the real controllers before marking Phase 1 delivered. The frontend has clients for agent overview, activity and smoke tests. The inspected backend snapshot did not expose those routes yet.
2. Finish the remaining Phase 1 acceptance checks, including successful smoke-test progression, assigning and reviewing a task against stored state, pairing a real device, and persistence after reload. Verify additional tablet viewport sizes and complete the accessibility and focus checks in sections 3 and 6.
3. Complete the remaining Phase 2 work and verify the new screens with the backend once the routes below are available.
4. Implement Phase 3 and 4 UI as their backend contracts and permissions become available. Phase 2–4 route parsing does not imply the corresponding screens are delivered.

### Phase 1 backend verification checklist

Ask the backend agent to run `cd backend && ./gradlew test` against the Phase 1 branch and report each scenario as passed, failed, or missing. Reuse the evidence in the [backend acceptance matrix](backend.md#8-explicit-edge-cases--acceptance-matrix-per-phase). Concurrent task starts already have PostgreSQL test evidence. Use signed test users and Testcontainers PostgreSQL for integration tests. Stub provider calls.

- **Ownership and persistence.** Create companies as two users and verify foreign company, agent, instruction, connection, task, run, and doc IDs cannot be read or changed. Check persistence after re-fetch and rollback on incomplete writes.
- **Agents.** Create an agent with root instructions, edit identity, permissions and runtime, pause/resume/archive, and prove paused/archived agents cannot start runs. Verify overview, activity, and smoke-test routes if shipped. Confirm scope and actor attribution in audit events.
- **Connections.** Create and rotate a test API key. Verify its raw value is absent from DTOs, errors and logs. Check personal/subscription isolation, reject personal authorization in the shared pool, and verify resolution tier, owner, billing model and offline fallback.
- **Runners.** Issue, consume and expire single-use pairing codes. Verify `GET /api/runners/pairing-codes/{id}` reports only the attempt's runner and is private to the issuer. Test the first heartbeat, offline/stale transitions, unpairing and token revocation. Check that runner tokens work only on runner endpoints.
- **Tasks and runs.** Start the same task concurrently and verify a single active run and a `409` conflict with the active run ID. Exercise queued/no-connection, runner claim and completion, cancel, and manual packet/result submission. Verify terminal runs release the active slot and a report remains separate from task acceptance. Check that retrying a runner event sequence is idempotent.
- **Docs.** Create, edit and reread a company doc. Verify revision number, linked-document visibility, and foreign-company denial.

Browser checks use the same development Supabase project for Vite and Java, following [the browser app guide](../../ui/README.md). Sign in through Google, reload a saved agent and task, pair an actual device with the command shown under Settings → Runners, and confirm Online. Start a test task, then try manual handoff and reload to verify the result remains saved. Sign out and confirm a different Google account cannot open the original company URL. Use a disposable test company and avoid sharing tokens, pairing codes, or keys in the test report.

<details>
<summary>Phase 1 cross-stack checkpoint · Source runner and task editor</summary>

The browser pairing command now points to the runner source in this repo. The local integration used signed test Auth, built browser assets, real Spring and PostgreSQL, and the actual runner CLI with provider HTTP stubbed. It covered exact device pairing, connected start, live output and saved result, and mobile manual handoff with document context after reload. This verifies the browser-to-backend and runner protocol wiring. Live hosted Google and a real provider request are separate pending checks.

The task editor sends `dueAt` as an absolute instant after the owner chooses a local date and time. It accepts ordered company document links. Saving an unrelated edit omits both fields so the saved schedule and links retain their original values. An empty document selection clears links. The frontend suite passed 56 tests. The live browser workflow also verified editing a schedule and preserving a linked document on mobile. Only active assigned agents can start a manual or connected run.

</details>

<details>
<summary>Local ChatGPT setup entry point</summary>

Add personal connection → Local ChatGPT subscription now shows Set up ChatGPT. The dialog guides the user to the source macOS helper and waits for the paired device to advertise ChatGPT authentication before Continue. The ChatGPT path contains no developer command. The generic runner settings retain developer pairing.

</details>

### Phase 2 frontend progress

<details>
<summary>Cloud ChatGPT, run streaming, and task document links · November 29</summary>

- **Cloud ChatGPT.** The browser starts OAuth with `POST /api/me/connections/siwc/start` using the signed-in session, opens the returned authorization URL, and handles `siwc=connected` or `siwc=error`. The connection card explains the response-storage and file-upload limits reported by the backend. The return banner consumes the OAuth parameters and preserves other URL and browser history state. Reconnecting an expired pinned connection requires a backend flow that preserves the connection ID. The current callback creates a new ID.
- **Live runs (`RUN-10`).** The drawer and task detail resume with the stored SSE cursor. Heartbeats and new event IDs restore the retry allowance when Spring rotates a healthy stream. Consecutive early closes remain bounded. **Reconnect live stream** lets the user recover after an outage. The drawer also polls for cancellation and terminal state.
- **Task document links (`RUN-06`).** Task creation and editing already save ordered company document links, and run inputs retain the linked excerpts. Current document attribution and revision history remain pending.
- **Evidence.** The production build and 62 frontend tests passed. Chrome at 1440×900 and 390×844 checked OAuth redirect and return, the connection capabilities, and recovery after four fixture SSE closes. Both viewports passed with no page errors or horizontal overflow. All 44 backend tests passed with Docker-backed PostgreSQL, including durable stream replay and the Cloud ChatGPT flow against a stub provider. Live hosted Google sign-in and a real Cloud ChatGPT run remain open.

</details>

<details>
<summary>Phase 2 backend follow-up · Saved questions and acceptance checks</summary>

- **Agent Chat (`ORG-07`).** The backend agent confirmed the [thread contract](../agent%20communication/backend.md#41-chat-threads-messages-handoffs--traces). Java controllers and persistence are planned. The frontend work is tracked in the [agent communication UI spec](../agent%20communication/ui.md). When ready, verify that a DM is reused after reload, a message is persisted and streamed, and **Turn into task** sets the canonical message-to-task link. A repeat conversion should preserve the original task.
- **Agent secrets.** Java support is planned. Request list and bind payloads, alias validation, and permission rules when implementation is ready. Verify that values are excluded from reads and audit output.
- **Document and prompt revisions (`EXT-05`).** The document history fixture expects `id`, `version`, `title`, `content`, `authorLabel`, and `createdAt` and currently compares snapshots. Confirm document and instruction revision endpoints, author attribution, and restore response shapes. Verify restore creates a new version and preserves history.
- **Costs and budgets (`RUN-11`).** Fixtures cover metered spend, unpriced runs, execution modes, and budget editing. Confirm the per-model fields and budget DTO (`monthlyLimitUsd`, `warnPct`, `hardPausePct`, `currentSpendUsd`). Verify totals after replay and enforcement at the budget boundary.
- **Approvals and emergency pause (`ORG-06`, `ORG-08`, `RUN-07`).** Confirm approval list and decision DTOs, the effect of each decision on the run, and the read model for company pause after reload. The UI currently uses `{ decision: "APPROVED" | "REJECTED" }` and `{ paused: true, reason? }` in fixtures.
- **Manager and hours (`ORG-03`, `RUN-03`).** The frontend forms are present. The current Java service rejects non-empty working hours, and `reportsToAgentId` is absent from the agent patch model. Verify the same-company manager write, cycle rejection and unlink, then timezone and shift persistence and schedule enforcement when the backend supports them.
- **Cloud ChatGPT reconnect.** Confirm the endpoint that replaces credentials on the existing personal connection and keeps agent pinning intact.

</details>

<details>
<summary>Live browser check · Cloud ChatGPT</summary>

Use a test company on an environment configured by the backend agent for official Cloud ChatGPT sign-in. Sign in to Shiftwork, then open **Settings → Connections → Connect ChatGPT**. Complete the provider sign-in, confirm the personal card appears, and reload the page. Pin that connection on an agent, run a short test task, and confirm the streamed output and saved report. In a separate sign-in attempt, cancel at the provider and confirm Shiftwork displays the failure banner. Report the environment, outcome, and any HTTP status or user-visible error. Keep provider credentials and OAuth parameters out of the report.

</details>

<details>
<summary>Company chat and personal tools · November 29, 2026</summary>

**Implementation.** Company Chat lists channels and DMs. Agent pages can open or reuse a direct thread. The chat composer targets mentions, shows queued and live runs, and links messages to tasks. The trace panel shows parent and child runs and fetches execution logs when opened. Connections and agent permissions support personal Gmail OAuth, disconnect, and read-only grants.

**Evidence.** The browser checks used a built UI with fixture Auth, REST, SSE, and a mock Gmail redirect. They covered company and direct chat, channel creation, mentions, the trace tree, lazy log loading, Gmail callback, and per-agent access at 1440×900, 390×844, and 320×800. The frontend tests also cover message conversion, streaming completion, and grant revocation.

**Remaining work.** Verify the browser against the deployed backend and official Gmail OAuth. The frontend reconnect test covers the confirmed cursor contract. The PostgreSQL integration suite covers execution, logs, and Gmail agent isolation with a stub provider. [Sprint tracker](../agent%20communication/ui.md#implementation-checkpoint)

</details>

<details>
<summary>ORG-07 task-to-chat source link · November 29</summary>

**Implementation.** Tasks created from chat show **Open source message** using the persisted `sourceChat` returned by task detail. The thread URL restores scroll and focus on the exact message after reload. Tasks with no source omit the action.

**Evidence.** The production build and 75 frontend tests passed. Chrome verified both link directions and source-message focus after reload at 1440×900, 390×844, and 320×800 using fixtures. The PostgreSQL chat integration suite passed both tests, including source links on converted tasks and atomic reuse when the same DM is opened concurrently.

**Remaining work.** Verify the signed-in local browser against Spring Boot and complete a live Gmail OAuth check with a configured client.

</details>

<details>
<summary>Checkpoint before the Phase 2 controllers landed</summary>

The Java chat controller and cancellation API are now available. The [chat checkpoint](../agent%20communication/ui.md#cancel--durable-run-state-contract-november-29-2026) covers the UI wiring and the remaining signed-in browser check.

The current Cloud ChatGPT callback creates a new connection ID. Wire the reconnect action when the backend exposes a way to authorize and replace credentials against the existing personal connection ID.

Replace fixture-backed controls once Java exposes costs and budgets, approval decisions, persisted company pause state, reporting hierarchy and working hours, and document revisions and attribution. For new screens, verify the API contracts for write-only agent secret bindings, instruction rollback, working-memory permissions and limits, and authenticated audit CSV export.

</details>

<details>
<summary>November 30 implementation and PostgreSQL verification</summary>

- Chat thread and per-run cancellation, including remaining queued work, are already wired and covered in the frontend suite.
- Expired personal Cloud ChatGPT cards start `POST /api/me/connections/{connectionId}/siwc/reconnect` with the existing ID. The callback reuses the normal Connections return route. The browser reloads the personal connection list after redirect.
- Costs, budgets, pending approvals, manager, working hours and document history use the Java API contracts. Company Settings reads the saved pause state and supports confirmed pause and resume. Documents show attribution and link to the source agent run when both IDs are present.
- Agent Secrets uses write-only password inputs. Persisted entries show aliases. Working Memory supports create, update and delete. Instruction History previews and restores a version. Activity downloads authenticated CSV using the applied filters.
- Signed-in Chrome with real Spring Boot and disposable PostgreSQL passed at 1440×900 and 390×844 with seeded records, a signed test Auth issuer and a stub OpenAI provider. It verified reconnect restored the original connection to healthy and retained the agent pin, manager assignment, costs and budget persistence, approval decisions, document attribution and history reads, instruction history reads, secret submission, working-memory add and remove, and CSV download. The browser also read company pause and rendered the working-hours form. Pause writes, working-hours saves, and revision restores remain open behind the backend issues below.
- The production build and 81 Vitest tests passed. The latest full Docker PostgreSQL integration run had 17 failures out of 26. Agent and document creation encounter SQL failures inserting revision snapshots. PostgreSQL also rejects `SELECT DISTINCT … FOR UPDATE` in server lease recovery and the company cancellation query. These are backend release blockers. See [agent revision insert](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresAgentRepository.java#L150), [document revision insert](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresDocumentRepository.java#L122), and [run locks](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java#L386).
- The working-hours form calls the agent PATCH endpoint. The real backend returned HTTP 422 because the binding authorization policy still rejects configured hours and time zones. See [agent authorization policy](../../backend/control-plane/src/main/java/com/shiftwork/auth/agent/DefaultAgentAuthorizationPolicy.java#L42).
- New working-memory keys exclude URL path separators and percent signs because deletion addresses keys by path. Supporting all API-created keys in the UI requires a delete route by entry ID or another way to pass the key.

</details>
