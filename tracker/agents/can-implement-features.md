# Shiftwork Agents — Feasibility, Architecture & Phased Implementation Roadmap (`AF-001` – `AF-155`)

> **Scope**: Evaluates every capability in [all-the-features.md](all-the-features.md) (`AF-001` through `AF-155`) against Shiftwork's cloud-first architecture ([DECISIONS.md](../../docs/planning/DECISIONS.md) `D-103`–`D-124`), active PRDs ([PRD-001](../../docs/prds/PRD-001-company-agent-control.md), [PRD-002](../../docs/prds/PRD-002-task-execution-governance.md), [PRD-003](../../docs/prds/PRD-003-collaboration-ecosystem.md)), current codebase ([backend/README.md](../../backend/README.md), [ui/README.md](../../ui/README.md), [STATUS.md](../../docs/planning/STATUS.md)), and verified provider/legal constraints ([AI-CONNECTIONS.md](../../docs/guides/AI-CONNECTIONS.md)).
> **Rule**: All 155 IDs (`AF-001` – `AF-155`) are explicitly mapped across **Phases 1–4**, **Deferred**, or **Excluded** with zero silent omissions.

---

## 1. Executive Architecture & Tradeoff Analysis

### 1.1 Adapter Abstraction: Splitting Credential Ownership from Execution Transport

The existing placeholder in `backend/runtime-adapter/src/main/java/com/shiftwork/runtime/AgentRuntimeAdapter.java` exposes only `String adapterKey()` (and `:runtime-adapter` is not even included in `backend/settings.gradle.kts`, which currently builds `:control-plane`, `:database`, and `:domain`). Extending a single flat `AgentRuntimeAdapter` interface to handle OAuth tokens, API keys, model calls, and billing would conflate **credential ownership & lifecycle** with **execution transport**.

Shiftwork should implement a **five-part split** across `:domain` (interfaces & value types), `:control-plane` (orchestration, HTTP/SSE clients, token refresh), and `:database` (jOOQ/PostgreSQL persistence & encrypted credential vault):

1. **`ProviderConnectionResolver`** *(Credential Ownership, Resolution & Refresh)*
   - Resolves **who is paying / whose allowance is used** at run start via deterministic layered precedence (`Run/Task Override` → `Agent Override` → `Responsible User Default` → `Company Shared Default [Org API Key ONLY]` → `Queued / Manual Handoff`).
   - Enforces **zero-trust isolation**: decrypted secrets never reach UI responses, run logs, or prompt contexts, and User B's agent can never fall back onto User A's personal subscription.
   - Owns **OAuth token lifecycle & serialized refresh**: for rotating ~30-day OpenAI SIWC refresh tokens, acquires a Postgres row lock (`SELECT ... FOR UPDATE` on `ai_connections`) before calling the token endpoint so concurrent runs never invalidate a rotated refresh token.
2. **`AgentRuntimeAdapter`** *(Execution Transport)*
   - Pure transport contract receiving a resolved, run-scoped `ResolvedCredential` + `RunRequest` (compiled instructions, task context, allowed tools, normalized `ThinkingEffort`, timeout/cancel handle) and returning streaming events + final `RunOutcome`.
   - Implementations: `OpenAiResponsesApiAdapter`, `AnthropicMessagesApiAdapter`, `GeminiApiAdapter`, `ManualHandoffAdapter` (Phase 1); `OpenAiSiwcAdapter` (Phase 2); `LocalBridgeRunnerAdapter` (Phase 3); `OpenAiCompatibleAdapter` / `CloudGatewayAdapter` (Phase 4).
3. **`RuntimeCapabilities`** *(Declarative Feature & Constraint Contract)*
   - Returned per `(adapterKey, authMode)` pair so the UI and scheduler never assume uniform behavior:
     - `supportsStreaming`, `supportsSystemRoleItem`, `supportsNativeTools`, `supportsHostedMcp`, `supportsWebSearch`, `supportsFileUpload`, `supportsBackgroundPoll`, `supportsCostReporting`, `requiresStoreFalse`.
   - Example: `OpenAiSiwcAdapter` declares `requiresStoreFalse = true`, `supportsStreaming = true`, `supportsSystemRoleItem = false` (compiler maps persona/system rules to `instructions` / `developer`), `supportsFileUpload = false`, `supportsHostedMcp = false`.
4. **`UsageRecord`** *(Dual-Mode Metering Contract)*
   - Separates billing mechanics from execution:
     - `billingMode`: `API_METERED | SUBSCRIPTION_ALLOWANCE | LOCAL_BYO | MANUAL_UNKNOWN`
     - `inputTokens`, `cachedInputTokens`, `outputTokens` (nullable when unknown)
     - `estimatedCostUsd` (**nullable** — `null` for `SUBSCRIPTION_ALLOWANCE`, `LOCAL_BYO`, and `MANUAL_UNKNOWN` so UI renders `Subscription` or `Unknown` instead of misleading `$0.00` API spend, satisfying `RUN-11`).
     - Idempotent `ledgerEventKey` (`runId + ":" + sequence`) so retries never double-count.
5. **`RunFailureKind`** *(Normalized Error Taxonomy)*
   - Maps provider-specific HTTP/SDK errors into uniform recovery actions:
     - `RETRYABLE_TRANSIENT` (5xx, network reset → exponential backoff)
     - `RATE_LIMITED_WINDOW` (429 / rolling 5h or weekly cap → queue/cool-down or failover if allowed)
     - `NEEDS_REAUTH` (revoked/expired SIWC refresh token or invalid API key → pause connection, notify owner)
     - `CAPABILITY_UNSUPPORTED` (e.g., task requires file upload on SIWC → block with clear remediation)
     - `CONTEXT_TOO_LONG` / `CONTENT_FILTERED` / `BUDGET_EXCEEDED` / `RUNNER_OFFLINE` / `CANCELLED`.

---

### 1.2 Company-Level Auth vs. Per-Agent Auth & Layered Resolution Rules

Shiftwork must reconcile two opposing user needs: **solo convenience** ("I just want to connect ChatGPT once and run all my agents") vs. **multi-user legal compliance & isolation** (Stage 3 Teamwork).

- **Verified Legal & ToS Boundary:**
  - **Single human owner (`D-120`, Stage 1/2):** One owner using their own SIWC `oaiapp_` connection (once approved by OpenAI) or personal Platform API key across multiple agents they own is permitted. However, all agents share one rolling 5h/weekly quota, and high-volume unattended heartbeats are expected to use Platform API keys.
  - **Multi-user company (Stage 3 Teamwork):** OpenAI Terms of Use, Business Terms, and SIWC Terms **strictly prohibit** sharing a single ChatGPT subscription login, seat, or allowance across multiple human users. Meanwhile, Anthropic (Claude) and Google (Gemini / Antigravity) **strictly prohibit** third-party apps from proxying consumer subscription OAuth tokens at all.
- **Deterministic Resolution Chain (`ProviderConnectionResolver`):**
  1. **Run / Task Override** *(optional, single-run override — e.g., use org API key for a heavy batch task)*
  2. **Agent Override** *(explicit connection pinned to this agent — e.g., high-volume Research agent pinned to an API key)*
  3. **Department / Project Pool** *(Phase 3+ — **Org API Keys ONLY**)*
  4. **Responsible User's Default** *(follows `agent.responsible_user_id`; may be that user's personal SIWC `oaiapp_` or personal API key)*
  5. **Company Shared Default** *(**STRICTLY Org-Billed API Keys / Service Accounts ONLY** — UI and backend reject attaching a personal ChatGPT Plus/Pro/Business SIWC subscription to Company Shared Default)*
  6. **Queued / Manual Handoff Fallback** *(if no valid credential resolves, task enters `QUEUED_NO_CONNECTION` or `AWAITING_MANUAL_HANDOFF` per `D-118`/`D-121`)*

> **Non-Negotiable Isolation Rule:** User B's agent **must never** fall back onto User A's personal subscription (SIWC or personal key). If User B has no default and the company has no shared Org API key, the run pauses cleanly for connection or Manual Handoff.

---

### 1.3 Local Laptop vs. Cloud SaaS Execution Tradeoffs

| Dimension | Pure Cloud SaaS (`D-115` Default: Phases 1–2) | Hybrid Cloud Control Plane + Optional Local Bridge (`AF-072`: Phase 3) | Pure Local App (Paperclip Baseline — Rejected) |
| --- | --- | --- | --- |
| **Where runs execute** | Spring Boot worker processes (`:control-plane`) calling HTTPS provider APIs | Control plane in cloud; repo/CLI tasks routed via outbound encrypted daemon (`shiftwork-runner`) on user's laptop | Local machine only |
| **OpenAI SIWC compliance** | **Requires commercial `oaiapp_` client ID** via `request-client-id`. OSS SIWC (`dynamic_agent_client`) & `~/.codex/auth.json` import are **forbidden** on remote servers (SIWC Terms §1) | Local CLI (`codex` / `claude` / `gemini`) keeps auth tokens strictly local on user's disk (compliant with SIWC §1 for OSS/local tools) | Local OSS SIWC works self-serve |
| **SIWC Preview Inference limits** | Must send `POST /v1/responses` with `store: false`, `stream: true`; no `{role: "system"}` item (`instructions`/`developer` only); no `/v1/chat/completions`, `/v1/files`, Assistants, Embeddings, Image/Audio, Batch, File Search, Code Interpreter, computer use, hosted MCP, `tool_search`; `GET /v1/models` filtered by `visibility == "list"`; **no ChatGPT memories/history** | Full local CLI capabilities (filesystem, git, local tools) when laptop is awake | Full local capabilities |
| **Anthropic / Google subs** | **Prohibited** in cloud (must use BYOK API keys or Manual Handoff `AF-074`) | User's own installed local CLI signed in directly with vendor (subject to vendor CLI terms) | Local CLIs only |
| **Cross-device availability (`EXT-08`)** | **100% available** from any browser/phone; scheduled runs continue while laptop sleeps | Falls back to cloud API/queue when laptop is offline (`RUNNER_OFFLINE`) | Dead when laptop is closed |
| **Verdict for Shiftwork** | **Primary Foundation (Phases 1–2)** — delivers `D-115` & `EXT-08` immediately via BYOK API + Manual Handoff, adding SIWC `oaiapp_` upon OpenAI approval | **Phase 3 Opt-In Extension** — unlocks `RUN-05` local repo/CLI work without breaking cloud-first canonical state | **Rejected** — violates `D-115` & `EXT-08` |

---

### 1.4 Agent-as-Employee Identity & Human-Parity Settings Strategy

Treating agents like employees makes delegation, accountability, and communication intuitive—but shipping 19 HR/email/Slack features on Day 1 would stall Shiftwork's solo-founder MVP (`P-102`).

- **Phase 1 (Minimal Viable Employee Record):** Name, job title, role charter (`AGENTS.md` + instruction files in Postgres), generated avatar, status (`Active | Paused | Archived`), `responsible_user_id` (the accountable human), and basic capabilities (`publish_docs`, `assign_tasks`).
- **Phase 2 (Operational Employee):** Separates **`responsible_user_id`** (billing/auth/legal accountability) from **`reports_to_agent_id`** (`ORG-03` org hierarchy with cycle rejection), adds working hours/timezones (`RUN-03`), live availability status (`Running`, `Waiting approval`, `Rate-limited`), onboarding readiness gate, and private Shiftwork-hosted working memory (compensating for SIWC exposing zero ChatGPT memories).
- **Phase 3 (External Colleague Parity):** Unlocks dedicated agent email addresses (`agent@company.shiftwork` / custom MX), Slack/Teams presence, AI disclosure footers & reply-to-supervisor controls, SLAs, OOO coverage delegation, and human+AI org charts—all scoped to multi-user companies where external communication risk is warranted.

---

## 2. Phased Implementation Roadmap

### Phase 1: Cloud Foundation — BYOK APIs, Manual Handoff, Core Agent Identity & Layered Auth Model

**Goal:** Deliver the full `D-115`–`D-124` Stage 1 & Stage 2 foundation immediately without waiting on OpenAI `oaiapp_` review. A solo creator signs in with Google (Supabase Auth), creates agents, connects a BYOK API key (OpenAI, Anthropic, or Gemini) **or** uses Manual Handoff, runs tasks (on-demand or scheduled), writes/edits company docs, and views full run/activity history.

**Included Features (`51`):**
- **Workspace Shell & Agent Chrome:** `AF-001`, `AF-002`, `AF-003`, `AF-004`, `AF-005`, `AF-006`, `AF-007`, `AF-008` *(New task & overflow active; Chat button enabled in Phase 2)*, `AF-009`
- **Overview & Core Identity:** `AF-010`, `AF-011`, `AF-014`, `AF-016` *(built-in Shiftwork capabilities & attached instruction files; no external store)*, `AF-018`, `AF-022`, `AF-023`, `AF-024`, `AF-025`, `AF-095` *(core profile fields)*
- **Runtime & Adapter Abstraction:** `AF-026`, `AF-027`, `AF-028`, `AF-029`, `AF-030`, `AF-031`, `AF-033`, `AF-067`, `AF-069`, `AF-074`, `AF-076`, `AF-077`, `AF-079`
- **Layered Auth & Secret Hygiene:** `AF-034`, `AF-080` *(5-tier precedence minus Phase 3 Dept pool)*, `AF-081`, `AF-082` *(Org API Keys only)*, `AF-083`, `AF-089`, `AF-124`
- **Scheduling, Permissions & Atomic Audit:** `AF-040` *(Shiftwork-native doc/task/search permissions)*, `AF-042`, `AF-047` *(native DB/UI heartbeat engine, not YAML)*, `AF-050`, `AF-051`, `AF-053`, `AF-054`, `AF-055`, `AF-056`, `AF-057`, `AF-058`, `AF-142`

**How It Is Implemented in Shiftwork's Stack:**
- **`:domain` & `:database` (Flyway + jOOQ + Postgres):**
  - Migrations for `agents`, `agent_instruction_files` (`is_root`, `content`, `version`), `ai_connections` (`owner_user_id`, `scope` [`USER_PERSONAL | COMPANY_SHARED_ORG_API`], `provider`, `auth_kind`, `encrypted_secret`, `status`, `last_verified_at`), `tasks`, `task_runs`, `company_documents`, and `audit_events`.
  - **`AF-142` Atomic Task Checkout:** `TaskRunRepository` uses `UPDATE tasks SET active_run_id = :runId WHERE id = :taskId AND active_run_id IS NULL` + Postgres partial unique index `UNIQUE (task_id) WHERE status IN ('QUEUED', 'RUNNING', 'AWAITING_MANUAL')` so two simultaneous starts yield one active run (`RUN-02`).
  - **`AF-047` Scheduling Engine:** Spring `@Scheduled` / durable Postgres `SKIP LOCKED` worker polls due `agent_schedules` respecting `interval_sec`, `cooldown_sec`, `max_concurrent_runs`, and `skip_when_no_actionable_work`. If `ProviderConnectionResolver` yields no valid connection, the task transitions to `QUEUED_NO_CONNECTION` (`D-121`, `RUN-03`).
- **`:control-plane` (Java 25 + Spring Boot):**
  - `ProviderConnectionResolver` evaluates `Task Override → Agent Override → Responsible User Default → Company Shared Default (API Key ONLY)` inside a strict tenant/user boundary check.
  - `AgentRuntimeAdapter` implementations for `OpenAiResponsesApiAdapter`, `AnthropicMessagesApiAdapter`, `GeminiApiAdapter` (using JDK `HttpClient`), and `ManualHandoffAdapter` (packages task brief + linked docs into a `Shiftwork Packet` for copy/paste completion per `D-118`).
  - **`AF-124` Output Redactor:** Streaming/persistence filter scrubs common API key prefixes (`sk-`, `sk-ant-`, `AIza`, bearer tokens) before saving `task_runs` or `audit_events`.
  - Envelope encryption (AES-GCM with server master key from secret manager) for `ai_connections.encrypted_secret`; DTOs never project secret material (`AF-034`).
- **Frontend (`ui/` React + TypeScript):**
  - Extend `WorkspaceShell.tsx` and `CompanyViews.tsx` with Agent sub-nav (`Overview`, `Identity`, `Runtime`, `Permissions`, `Activity`, `Runs`), procedural SVG avatar (`AF-006`), `Effective Connection Inspector` (`AF-081`), `Run test` (`AF-031`), and `Manual Handoff` submission drawer (`AF-074`).

**Local vs. Cloud Behavior:**
- Runs identically in local Docker Compose (`D-108`) and hosted cloud (`D-115`) because all adapters call public provider HTTPS APIs or emit Manual Handoff packets. No local laptop CLI or local file paths required.

**Key Architectural & UX Tradeoffs:**
- *Tradeoff:* Shipping BYOK APIs + Manual Handoff in Phase 1 means users without an API key must use Manual Handoff until OpenAI approves `oaiapp_` in Phase 2. *Why it wins:* Unblocks real end-to-end agent execution and doc publishing (`P-102`) immediately with zero legal/ToS risk, while the `ProviderConnectionResolver` abstraction makes adding SIWC in Phase 2 additive rather than a rewrite.
- *Tradeoff:* Deferring Cost/Budget tabs (`AF-012`, `AF-059`–`AF-066`) to Phase 2 keeps Phase 1 lean, while `UsageRecord` still captures raw token counts in DB from Day 1 so Phase 2 analytics backfill cleanly.

---

### Phase 2: Official ChatGPT Subscription (SIWC `oaiapp_`), Governance, Budgets & Multi-Agent Delegation

**Goal:** Activate official cloud execution against users' ChatGPT Plus/Pro/Business subscriptions via OpenAI SIWC (`oaiapp_...`), deliver full `RUN-11` dual-mode spend & quota governance, multi-agent task delegation (`D-121`), and human approval/review workflows (`ORG-03`, `ORG-06`, `ORG-07`, `ORG-08`, `RUN-07`, `RUN-10`, `EXT-05`).

**Included Features (`46`):**
- **Official SIWC Subscription Execution & Continuity:** `AF-068` *(strictly OpenAI ChatGPT SIWC `oaiapp_` only; Claude/Gemini consumer OAuth excluded)*, `AF-078`, `AF-085`, `AF-086`, `AF-087`, `AF-088`
- **Dual-Mode Ledger, Costs & Budgets (`RUN-11`):** `AF-012`, `AF-013`, `AF-052`, `AF-059`, `AF-060`, `AF-061`, `AF-062`, `AF-063`, `AF-064`, `AF-065`, `AF-066`, `AF-110`, `AF-111` *(Company/User/Agent scopes)*, `AF-112`, `AF-114`, `AF-115`, `AF-117`, `AF-132`, `AF-133`
- **Org Hierarchy, Operational Employee Settings & Memory:** `AF-015`, `AF-096`, `AF-099`, `AF-102`, `AF-105`, `AF-107`, `AF-108`, `AF-109`
- **Multi-Agent Delegation, Approvals & Live Telemetry:** `AF-037`, `AF-118`, `AF-119`, `AF-125`, `AF-126`, `AF-127`, `AF-129`, `AF-136`, `AF-138`, `AF-139`, `AF-149`, `AF-150`, `AF-151`

**How It Is Implemented in Shiftwork's Stack:**
- **OpenAI SIWC (`oaiapp_...`) Integration (`OpenAiSiwcAdapter` + `OAuthRefreshCoordinator`):**
  - PKCE OAuth web flow in `:control-plane` using Shiftwork's approved `oaiapp_` client ID; stores encrypted access/refresh tokens in `ai_connections`.
  - **`AF-088` Serialized Refresh:** Refresh tokens (~30d, single-use rotation) are refreshed inside a transaction holding `SELECT ... FOR UPDATE` on `ai_connections`, preventing concurrent runs from racing and invalidating the token. Scheduled job emits pre-expiry alerts when `refresh_token_last_rotated_at` nears expiration.
  - **SIWC Preview Inference Adapter:** Targets `POST https://api.openai.com/v1/responses` with `store: false` and `stream: true`; compiles `AGENTS.md` + `AF-102` Persona Matrix into top-level `instructions` (or `developer` role item, **never** `{role: "system"}`); strips disallowed features (`files`, hosted MCP, `tool_search`, computer use, code interpreter) per `RuntimeCapabilities`; populates model picker via `GET /v1/models` filtered to `visibility == "list"`.
  - **Working Memory Compensation (`AF-108` + `AF-078`):** Because SIWC does not expose ChatGPT memories or history and mandates `store: false`, Shiftwork stores canonical conversation turns (`ORG-07`), task artifacts, and agent scratchpad notes in PostgreSQL and injects relevant excerpts into `instructions`/context on each run.
- **Dual-Mode Metering & Quotas (`AF-110`–`AF-117`, `AF-059`–`AF-066`):**
  - `ledger_events` table with `UNIQUE (run_id, sequence)` (`AF-066`) records `API_METERED` USD spend (from rate cards + cached/uncached tokens) separately from `SUBSCRIPTION_ALLOWANCE` runs (`AF-062`).
  - `AF-115` Window Saturation Predictor tracks per-connection request timestamps and `429` `Retry-After` signals to estimate rolling 5h/weekly burn and auto-space non-urgent heartbeats (`AF-132`).
  - `AF-086` / `AF-087` Failover & Hybrid Routing: optionally fails over a rate-limited SIWC run onto a Company Org API key (never another human's subscription) when budget permits (`AF-114`).
- **Delegation, Approvals & Streaming (`AF-119`, `AF-126`, `AF-138`, `AF-149`, `AF-151`):**
  - Tool calls exposed to agents are strictly Shiftwork-native backend tools (`create_subtask`, `publish_doc`, `edit_doc`, `submit_plan`, `request_approval`) validated against `AF-118` permissions and `AF-119` risk gates (`ORG-06`/`ORG-08`).
  - Server-Sent Events (SSE) endpoint `/api/runs/{runId}/stream` relays SIWC/API token streams to React UI (`AF-126`), with Postgres-backed cancellation flag + HTTP abort (`RUN-10`).

**Local vs. Cloud Behavior:**
- Fully cloud-executed. Note that OpenAI Business/Enterprise admins can toggle external app access in `admin.openai.com`, so `OpenAiSiwcAdapter` surfaces `403/disabled_by_admin` clearly via `RunFailureKind.NEEDS_REAUTH` / `CAPABILITY_UNSUPPORTED`.

**Key Architectural & UX Tradeoffs:**
- *Tradeoff:* SIWC `store: false` + no ChatGPT memories + no `/v1/files` means Shiftwork must own context assembly and document/memory storage in Postgres. *Why it wins:* Makes cross-adapter continuity (`AF-078`: switching an agent from SIWC to Claude API or Manual Handoff mid-project) seamless and keeps Shiftwork independent of vendor state.
- *Tradeoff:* SIWC enforces `stream: true`, requiring Spring Boot workers to consume SSE streams even for background scheduled jobs and reconcile token counts on the final `response.completed` event.

---

### Phase 3: Multi-User Teamwork, Employee Comms (Agent Email/Slack) & Optional Hybrid Local Bridge

**Goal:** Deliver Stage 3 Teamwork (`ORG-09` team invitations & RBAC), scale layered auth safely across multiple human team members without violating provider ToS, give AI employees human-parity communication channels (Email, Slack), and add an **optional** outbound local runner bridge (`AF-072`) for repository/CLI workflows (`RUN-05`, `EXT-01`).

**Included Features (`28`):**
- **Multi-User Auth Isolation & Offboarding:** `AF-084` *(Dept/Project Org API pools)*, `AF-090` *(offboarding re-binding)*
- **Employee Comms, Directory & Escalation:** `AF-091`, `AF-092`, `AF-093`, `AF-094`, `AF-097`, `AF-098`, `AF-100`, `AF-101`, `AF-104`, `AF-106`, `AF-134`, `AF-135`, `AF-137`, `AF-140`, `AF-141`, `AF-148`
- **Optional Local Runner, Repos & External Tooling (`RUN-05`, `EXT-01`):** `AF-032`, `AF-035` *(scoped strictly to Local Runner / container jobs)*, `AF-038`, `AF-041` *(Local Runner CLI permission mode)*, `AF-072`, `AF-103`, `AF-120`, `AF-122`, `AF-152`, `AF-154`

**How It Is Implemented in Shiftwork's Stack:**
- **Multi-User Isolation & Offboarding (`AF-084`, `AF-090`):**
  - Adds `company_invitations` and `company_memberships` (`OWNER | ADMIN | MEMBER | VIEWER`). Every query in `:database` checks membership (`D-114`).
  - Enforces **strict personal-subscription isolation**: User B can bring their own SIWC `oaiapp_` connection (`Responsible user's default`), or use a **Company/Department Shared Pool (`Org API Key ONLY`)**—never User A's personal ChatGPT subscription.
  - Offboarding a member (`AF-090`) runs inside one database transaction: revokes personal `ai_connections`, flags affected agents `NEEDS_REASSIGNMENT`, and prompts admin to assign a new `responsible_user_id`.
- **Employee Comms (`AF-091`–`AF-094`, `AF-100`, `AF-141`):**
  - Inbound/outbound email via transactional provider (e.g., Resend/Postmark/SES) with custom domain DNS verification (`SPF`/`DKIM`), routing `agent@company.shiftwork` replies into `AF-141` Shared Triage Inbox.
  - **`AF-094` Transparency Guardrails:** Outbound external emails auto-append AI-employee signature (`AF-093`), set `Reply-To` to human supervisor or shared inbox, and pass through `AF-119` approval gate by default until explicitly trusted.
  - Slack App integration (`AF-100`) maps workspace channels and `@agent` mentions to Shiftwork tasks/threads via webhook/Socket Mode.
- **Optional Hybrid Local Runner (`AF-072`, `AF-154`, `AF-038`, `AF-122`):**
  - Lightweight CLI daemon (`shiftwork-runner`) installed **only by users who want local repo/CLI execution**. Opens an outbound TLS WebSocket to Spring Boot (`:control-plane`)—zero inbound ports.
  - Claims repo-bound tasks (`AF-154`), executes local `codex` / `claude` / `gemini` CLI using **local machine credentials** (preserving SIWC Terms §1 local storage guarantee), applies `AF-041` permission flags (`never` / `on-request`), injects only explicitly bound runner env vars (`AF-035`) or short-lived JIT proxy tokens (`AF-122` / `AF-038`), and streams diffs/logs back to cloud Postgres.

**Local vs. Cloud Behavior:**
- Core Shiftwork collaboration, email, Slack, org chart, and cloud API/SIWC agents run 100% in the cloud.
- Only `AF-072` / `AF-041` / local git branch execution requires the optional `shiftwork-runner` on a developer laptop or self-hosted VM; when offline, tasks stay queued (`RUNNER_OFFLINE`) without blocking cloud-only agents.

**Key Architectural & UX Tradeoffs:**
- *Tradeoff:* Making `shiftwork-runner` strictly opt-in in Phase 3 avoids forcing non-technical users to install desktop binaries while giving coding teams real `RUN-05` repo access and compliant local CLI execution.
- *Tradeoff:* Email & Slack bindings amplify prompt-injection risk from untrusted external senders; mitigated by keeping `AF-094` human-approval-before-external-send ON by default and enforcing `AF-120` domain allowlists.

---

### Phase 4: Enterprise Controls, Continuous Coaching & Client Workflows

**Goal:** Support agencies, larger organizations, and enterprise compliance/procurement teams with cloud gateways (Bedrock/Vertex/Azure/OpenRouter), self-hosted VPC models, client portals, continuous prompt coaching, and tamper-evident SIEM exports.

**Included Features (`14`):**
- **Enterprise Routers & Self-Hosted Endpoints:** `AF-070`, `AF-071`
- **Enterprise Governance, Billing & Security:** `AF-113`, `AF-116`, `AF-121`, `AF-123`, `AF-128`, `AF-131`
- **CRM, Client Portals, Coaching & Blueprints (`EXT-06`):** `AF-143`, `AF-144`, `AF-145`, `AF-146`, `AF-147`, `AF-153`

**How It Is Implemented in Shiftwork's Stack:**
- **Cloud Gateways & VPC Endpoints (`AF-070`, `AF-071`):** Adapters for OpenRouter, AWS Bedrock (STS role assumption), GCP Vertex AI, Azure OpenAI, and custom OpenAI-compatible URLs (`vLLM`/`LiteLLM`) paired with SSRF IP-blocklist + `AF-120` egress controls.
- **Enterprise Audit & Security (`AF-128`, `AF-123`, `AF-131`):** Hash-chained `audit_events` (`prev_hash` + `event_hash`) with scheduled JSON/CEF push to Datadog/Splunk (`AF-128`); secret rotation tracker (`AF-123`); read-only `SHADOW` execution mode (`AF-131`) blocking all write tools while persisting proposed diffs/drafts.
- **CRM, Coaching & Blueprints (`AF-143`–`AF-147`, `AF-153`):** Scoped `client_accounts` + guest JWT views (`AF-144`); scorecard aggregations (`AF-146`); LLM-assisted `AGENTS.md` diff proposals triggered from human task-review comments (`AF-147`); versioned JSON/YAML company blueprint export/import with conflict preview (`AF-153`, fulfilling `EXT-06`).

**Local vs. Cloud Behavior:**
- 100% cloud-hosted (`AF-071` VPC endpoints reachable via private link or mTLS/allowlist).

**Key Architectural & UX Tradeoffs:**
- *Tradeoff:* Deferring enterprise gateways, client guest portals, and automatic model downshift (`AF-113`) to Phase 4 prevents premature multi-tenant guest-security and IAM complexity while Phases 1–3 prove core solo and team workflows.

---

## 3. Excluded & Deferred Features Register

### 3.1 Permanently Excluded Features (`8` IDs + Provider Scope Exclusions)

| ID | Feature | Category | Strong Exclusion Rationale |
| --- | --- | --- | --- |
| **AF-017** | `Explore skills` catalog link | Scope / PRD Boundary | `PRD-003` explicitly states `EXT-04` (skill stores and evaluations) is outside Shiftwork's plan. Linking users to an external Paperclip skill marketplace creates broken UX and unvetted prompt-injection vectors. |
| **AF-019** | Collapsible `Advanced management` (local disk prompt toggle) | Architectural Mismatch (`D-115` / `EXT-08`) | Exists solely to toggle local filesystem prompt management (`AF-020`). Shiftwork stores instructions canonically in cloud Postgres so users can work across any browser or device. |
| **AF-020** | External management (`Root path` + `Root file`) | Architectural Mismatch & Security | Pointing a cloud-hosted SaaS agent at `/absolute/path/to/prompts` on a user's laptop fails in cloud workers, breaks cross-device continuity (`EXT-08`), and introduces path-traversal assumptions. Repo-bound prompts in Phase 3 use `AF-154` git repo bindings instead. |
| **AF-021** | Pre-switch root file validation (`Load profile`) | Architectural Mismatch | Dependent directly on `AF-020` local filesystem probing; invalid in a cloud Spring Boot control plane. |
| **AF-036** | Automatic `PAPERCLIP_*` system variable injection | Architectural Mismatch & Brand | Shiftwork is its own product (`D-103`) executing cloud HTTPS calls from a shared JVM—ambient OS process `PAPERCLIP_*` env vars do not apply. Cloud runs receive typed `RunContext` DTOs; Phase 3 local runners receive a scoped `SHIFTWORK_RUN_TOKEN`. |
| **AF-039** | Run-bound secret fetch endpoint (`GET /agents/me/secrets`) | Security / Blast-Radius Risk | Allowing an executing LLM/agent to fetch raw secret strings over HTTP exposes credentials to prompt injection, tool logs, and LLM context exfiltration. Superseded by backend-executed credentialed tool proxies (`AF-089`) and short-lived scoped proxy leases (`AF-122`). |
| **AF-046** | Declarative `adapterType` / `adapterConfig` (`paperclip_runner`, `codexPermissionMode`) | Architectural Mismatch | Couples configuration to Paperclip's legacy `paperclip_runner` schema and conflates transport with connection resolution; replaced by Shiftwork's split `ProviderConnectionResolver` + `AgentRuntimeAdapter` model. |
| **AF-075** | Browser-Extension Assisted Relay Adapter | Legal / ToS, Reliability & Security | Automating or scraping ChatGPT/Claude/Gemini web UIs via a browser extension violates consumer web Terms of Service, breaks on UI DOM updates, cannot execute scheduled cloud runs (`D-115`, `RUN-03`), and exposes user web sessions to extension/XSS risk. Replaced by official SIWC `oaiapp_` (Phase 2), BYOK APIs (Phase 1), and Manual Handoff (`AF-074`). |

> **Critical Provider Scope Exclusion within `AF-068` (Consumer Subscription Adapters):**
> `AF-068` ships in **Phase 2 strictly for OpenAI ChatGPT via approved commercial SIWC (`oaiapp_...`)**. Wrapping or proxying **Anthropic (Claude Pro/Max)** or **Google (Gemini Advanced / Antigravity)** consumer subscription OAuth tokens—either in the cloud or via a third-party harness—is **Permanently Excluded** due to explicit vendor Terms of Service prohibitions. Furthermore, importing local `~/.codex/auth.json` or using OpenAI OSS SIWC (`client_id=dynamic_agent_client`) on Shiftwork's cloud servers is **Permanently Excluded** per SIWC Terms Section 1.

---

### 3.2 Deferred Beyond Phase 4 (`8` IDs)

| ID | Feature | Deferral Rationale |
| --- | --- | --- |
| **AF-043** | Kubernetes-style declarative agent manifest (`apiVersion: paperclip/v1`) | Shiftwork targets side-project builders and teams with clean web forms (`README.md`, `PRD-001`). Maintaining a parallel Kubernetes-style YAML parser/validator adds high schema-migration overhead for niche developer ergonomics; `AF-153` in Phase 4 covers portable export/import cleanly. |
| **AF-044** | Partial-spec safe-merge semantics (YAML) | Sub-feature of the `AF-043` YAML spec editor; unnecessary until/unless declarative YAML editing is introduced. |
| **AF-045** | Declarative appearance schema (YAML) | Sub-feature of `AF-043`; avatar metadata (`characterVersion`, `paletteId`) is managed cleanly via UI and standard JSON REST APIs (`AF-006`). |
| **AF-048** | Declarative `runtimeConfig.aiConnection` block (YAML) | Sub-feature of `AF-043`; connection resolution is configured through the `Runtime` UI and validated REST endpoints (`AF-027`, `AF-080`). |
| **AF-049** | YAML editor state controls (`Reload saved`, dirty indicator, `Save changes`) | Sub-feature of `AF-043` YAML editing experience. |
| **AF-073** | Cloud Sandboxed Ephemeral Container Adapter | Running per-run ephemeral microVMs/containers (Firecracker/gVisor, git caching, network egress proxies) introduces heavy cloud infra cost, cold-start latency, and security surface before `D-119` cloud doc/API workflows or Phase 3 opt-in local runner (`AF-072`) prove demand for hosted compute. |
| **AF-130** | Skill Verification & Sandboxed Evaluation Runner | Aligns with `PRD-003` deferring evaluations (`EXT-04`). Requires stable benchmark suites and sandboxed replay infra; revisit only after Phase 4 scorecards (`AF-146`) and coaching (`AF-147`) mature. |
| **AF-155** | Human-Parity Compensation / ROI Analytics | Comparing token/subscription spend against hypothetical human salaries produces noisy vanity metrics. Real operational ROI is better served by `AF-110` (actual spend/quota) and `AF-146` (completion, rework, SLA, cost-per-task scorecards). |

---

## 4. Complete Accountability Matrix (`AF-001` – `AF-155`)

| ID | Feature | Disposition | Primary Anchor / Notes |
| --- | --- | --- | --- |
| **AF-001** | Two-tier sidebar navigation (Workspace + Agent sub-nav) | **Phase 1** | `WorkspaceShell.tsx`, `ORG-02` |
| **AF-002** | Company switcher & global command search | **Phase 1** | Switcher live (`ORG-01`); add quick-jump palette |
| **AF-003** | Recent agents quick-jump list | **Phase 1** | Client/user preference rail in Agents view |
| **AF-004** | Operator identity footer (`Board`) | **Phase 1** | Human user profile footer via `/api/me` (`ORG-09`) |
| **AF-005** | Breadcrumb location bar | **Phase 1** | Router + page title sync |
| **AF-006** | Generated gradient character avatar | **Phase 1** | Deterministic SVG from `characterVersion` + `paletteId` |
| **AF-007** | Agent title, harness/role subtitle & leadership badge | **Phase 1** | `ORG-02` agent header |
| **AF-008** | Direct header actions (`Chat`, `New task`, `...` overflow) | **Phase 1** | `New task` + `...` in P1; `Chat` unlocks in P2 (`ORG-07`) |
| **AF-009** | Unified agent chrome across configuration & audit tabs | **Phase 1** | Shared `AgentLayout` shell |
| **AF-010** | Activity KPI card | **Phase 1** | Weekly count from `audit_events` (`ORG-05`) |
| **AF-011** | Runs KPI card with failure summary | **Phase 1** | Total & recent failure count from `task_runs` |
| **AF-012** | Costs KPI card (Month to date) | **Phase 2** | `RUN-11` dual-mode ledger (`AF-110`) |
| **AF-013** | Budget used KPI card | **Phase 2** | `RUN-11` budget limits (`AF-065`, `AF-111`) |
| **AF-014** | Agent profile card & creation timestamp | **Phase 1** | `ORG-02` |
| **AF-015** | `Reports to` manager assignment | **Phase 2** | `ORG-03` with DAG cycle rejection |
| **AF-016** | Enabled skills badge & chip list | **Phase 1** | Internal Shiftwork capabilities + attached prompt files |
| **AF-017** | `Explore skills` catalog link | **Excluded** | `EXT-04` (external skill stores) outside plan (`PRD-003`) |
| **AF-018** | Recent tasks feed (`See all tasks`) | **Phase 1** | `ORG-05`, `RUN-01` |
| **AF-019** | Collapsible `Advanced management` section | **Excluded** | Tied to `AF-020` local-disk prompt mode |
| **AF-020** | External management (`Root path` + `Root file`) | **Excluded** | Violates `D-115` / `EXT-08` cloud-canonical workspace |
| **AF-021** | Pre-switch root file validation (`Load profile`) | **Excluded** | Dependent on `AF-020` local disk path probing |
| **AF-022** | Agent instruction `Files` tree with `ROOT` badge | **Phase 1** | Postgres `agent_instruction_files` |
| **AF-023** | Managed-ownership status badge (`Managed by you`) | **Phase 1** | Cloud-managed ownership indicator |
| **AF-024** | Inline instruction file CRUD (`Edit`, `Duplicate`, `Delete`) | **Phase 1** | Cloud prompt editor |
| **AF-025** | System persona & behavioral instruction editor | **Phase 1** | Compiled into provider system/`instructions` |
| **AF-026** | Harness selector with inline help tooltip | **Phase 1** | Selects `AgentRuntimeAdapter` |
| **AF-027** | Connection resolution selector (`Responsible user's default`) | **Phase 1** | Binds `ProviderConnectionResolver` strategy |
| **AF-028** | Model selector with inline help tooltip | **Phase 1** | Capabilities/models filtered by selected adapter |
| **AF-029** | Thinking effort selector with inline help tooltip | **Phase 1** | Maps `ThinkingEffort` (`AF-079`) |
| **AF-030** | Contextual harness extension panel | **Phase 1** | Driven by `RuntimeCapabilities` |
| **AF-031** | `Test your agent` (`Run test`) smoke check | **Phase 1** | Verifies auth + model connectivity (`EXT-02`) |
| **AF-032** | Inline `Environment variables` preview on Runtime tab | **Phase 3** | Applies to `AF-072` Local Runner CLI execution |
| **AF-033** | Adapter execution timeouts & search flags | **Phase 1** | `timeoutSec`, `graceSec`, capability-gated `search` |
| **AF-034** | Write-only secret privacy guarantee | **Phase 1** | `EXT-03` invariant across UI & APIs |
| **AF-035** | Run-start environment variable bindings (`+ Add variable`) | **Phase 3** | Injected only into isolated `AF-072` runner processes |
| **AF-036** | Automatic `PAPERCLIP_*` system variable injection | **Excluded** | Paperclip-specific; replaced by `RunContext` / `SHIFTWORK_RUN_TOKEN` |
| **AF-037** | Company secret reference binding (`Secret access`) | **Phase 2** | Scoped company secret references for tools/webhooks |
| **AF-038** | Zero-env-var `API ACCESS (NO ENV VAR)` (`+ Add API access`) | **Phase 3** | Backend-proxied API/connector access (`EXT-01`) |
| **AF-039** | Run-bound secret fetch endpoint (`GET /agents/me/secrets`) | **Excluded** | Prompt-injection/exfiltration hazard; use proxy `AF-089`/`AF-122` |
| **AF-040** | Dedicated `Permissions / Trust` configuration tab | **Phase 1** | P1: doc/task/search rights; P2+: granular RBAC |
| **AF-041** | Harness permission mode (`codexPermissionMode: never`) | **Phase 3** | Local CLI approval flags via `AF-072` Local Runner |
| **AF-042** | Operator attribution & board oversight | **Phase 1** | `RUN-12` human actor attribution |
| **AF-043** | Kubernetes-style declarative agent manifest (YAML) | **Deferred** | Form-first UX + P4 `AF-153` blueprints better fit Shiftwork |
| **AF-044** | Partial-spec safe-merge semantics (YAML) | **Deferred** | Sub-feature of `AF-043` |
| **AF-045** | Declarative appearance schema (YAML) | **Deferred** | Sub-feature of `AF-043` |
| **AF-046** | Declarative `adapterType` / `adapterConfig` (`paperclip_runner`) | **Excluded** | Paperclip-specific runner YAML schema superseded by Shiftwork model |
| **AF-047** | Declarative `runtimeConfig.heartbeat` scheduling engine | **Phase 1** | Implemented natively in DB/UI for `RUN-03` (without YAML) |
| **AF-048** | Declarative `runtimeConfig.aiConnection` block (YAML) | **Deferred** | Sub-feature of `AF-043` |
| **AF-049** | YAML editor state controls (`Reload saved`, `Save changes`) | **Deferred** | Sub-feature of `AF-043` |
| **AF-050** | Agent-scoped immutable audit timeline | **Phase 1** | `RUN-12`, `ORG-05` |
| **AF-051** | Multi-dimensional activity filters | **Phase 1** | Action/Entity/Date in P1; User filter active in P3 |
| **AF-052** | Audit log `Export CSV` action | **Phase 2** | Streaming CSV export from `audit_events` |
| **AF-053** | Structured machine event codes + human summaries | **Phase 1** | Canonical event taxonomy |
| **AF-054** | Principal attribution pill & `View run` deep link | **Phase 1** | `RUN-12` |
| **AF-055** | Reverse-chronological execution history (`Runs`) | **Phase 1** | Keyset-paginated `task_runs` (`RUN-02`, `RUN-06`) |
| **AF-056** | Run `Status` filter dropdown | **Phase 1** | Includes `queued`, `awaiting_manual`, `rate_limited`, etc. |
| **AF-057** | Run row telemetry & short execution ID | **Phase 1** | Trigger source, duration, status badge |
| **AF-058** | Human-readable failure & cancellation reason line | **Phase 1** | Powered by `RunFailureKind` (`AF-077`) |
| **AF-059** | Cost time-window selector | **Phase 2** | `RUN-11` |
| **AF-060** | Spend ledger summary card | **Phase 2** | `RUN-11` (API USD spend + unknown handling) |
| **AF-061** | Token breakdown card (input, cached, output) | **Phase 2** | Tracks prompt-cache savings |
| **AF-062** | Execution split (`api` vs `subscription` runs) | **Phase 2** | Maps `UsageRecord.billingMode` |
| **AF-063** | `By model` spend & token breakdown | **Phase 2** | `RUN-11` |
| **AF-064** | Unattributed/fallback usage bucket (`unknown / unknown`) | **Phase 2** | Preserves auditability for `MANUAL_UNKNOWN` |
| **AF-065** | Dedicated `Budgets` audit/policy tab | **Phase 2** | `RUN-11` |
| **AF-066** | Cost accounting closure & lease telemetry | **Phase 2** | Idempotent `ledger_events` (`UNIQUE (run_id, seq)`) |
| **AF-067** | Unified Adapter Capability Contract | **Phase 1** | `RuntimeCapabilities` + `AgentRuntimeAdapter` |
| **AF-068** | Consumer Subscription Adapters | **Phase 2** | **ChatGPT SIWC `oaiapp_` ONLY**; Claude/Gemini OAuth **Excluded** |
| **AF-069** | BYOK Commercial API Adapters | **Phase 1** | OpenAI, Anthropic, Gemini APIs immediately |
| **AF-070** | Meta-Router & Aggregator Adapters (OpenRouter/Bedrock/Vertex/Azure) | **Phase 4** | Enterprise cloud IAM & gateway procurement |
| **AF-071** | OpenAI-Compatible & Self-Hosted Endpoint Adapter | **Phase 4** | vLLM/Ollama/LiteLLM with SSRF/egress guardrails |
| **AF-072** | Local Runner & CLI Harness Bridge (`shiftwork-runner`) | **Phase 3** | Opt-in outbound daemon for local repos/CLIs (`RUN-05`) |
| **AF-073** | Cloud Sandboxed Ephemeral Container Adapter | **Deferred** | High infra/security cost premature before P3 bridge |
| **AF-074** | Manual Human-in-the-Loop Handoff Adapter | **Phase 1** | Core `D-118` / `RUN-01` fallback (`Shiftwork Packet`) |
| **AF-075** | Browser-Extension Assisted Relay Adapter | **Excluded** | ToS violation, DOM fragility, breaks cloud scheduling |
| **AF-076** | Connection Health & Capability Matrix UI | **Phase 1** | `EXT-02`, `EXT-09` |
| **AF-077** | Normalized Error & Retry Taxonomy | **Phase 1** | `RunFailureKind` |
| **AF-078** | Session Continuity & Cross-Adapter Context Portability | **Phase 2** | Cloud Postgres checkpointing (vital for SIWC `store: false`) |
| **AF-079** | Normalized Thinking Effort & Parameter Mapping | **Phase 1** | Maps unified knobs to native API fields |
| **AF-080** | Four-Tier Connection Precedence Hierarchy | **Phase 1** | Strict resolution chain (Dept tier activates in P3) |
| **AF-081** | Effective Connection Inspector & Dry-Run Resolver | **Phase 1** | Live trace of winning tier + billing bucket |
| **AF-082** | Company-Level Shared Connection Pools | **Phase 1** | **Org-billed API keys ONLY** (never personal subs) |
| **AF-083** | Responsible User's Default Binding | **Phase 1** | Follows `agent.responsible_user_id` |
| **AF-084** | Department / Project Connection Overrides | **Phase 3** | Stage 3 team/client API key overrides |
| **AF-085** | Agent-Dedicated Service Identity & Key | **Phase 2** | Dedicated API key isolation for heavy heartbeats |
| **AF-086** | Automatic Quota & Rate-Limit Fallback Chains | **Phase 2** | Never crosses user-private subscription boundaries |
| **AF-087** | Subscription-First, API-Burst Hybrid Routing | **Phase 2** | Protects SIWC 5h/weekly quotas during bursts |
| **AF-088** | OAuth Token Refresh & Expiry Early-Warning | **Phase 2** | `SELECT ... FOR UPDATE` serialized refresh for SIWC 30d tokens |
| **AF-089** | Zero-Trust Credential Sharing (Use Without Viewing) | **Phase 1** | Backend-only decryption (`EXT-03`) |
| **AF-090** | Ownership Transfer & Offboarding Re-binding | **Phase 3** | Atomic re-binding when team members leave (`ORG-09`) |
| **AF-091** | Dedicated Agent Email Address & Inbox | **Phase 3** | Custom domain/MX + inbound triage |
| **AF-092** | Email Alias & Role-Group Routing | **Phase 3** | Paired with `AF-091` |
| **AF-093** | Customizable Email & Message Signature | **Phase 3** | Paired with `AF-091` / `AF-100` |
| **AF-094** | AI Disclosure & External Transparency Controls | **Phase 3** | Mandatory disclosure + supervisor reply-to + send gate |
| **AF-095** | Human-Parity Employee Profile Card | **Phase 1** | Core identity in P1; HR fields expand in P3 |
| **AF-096** | Working Hours, Timezone & Shift Schedule | **Phase 2** | Timezone-aware `RUN-03` scheduling |
| **AF-097** | Response & Completion SLA Targets | **Phase 3** | Stall & SLA breach alerts |
| **AF-098** | Out-of-Office (OOO) & Coverage Delegation | **Phase 3** | Auto-delegation during pause/quota exhaustion |
| **AF-099** | Manager (`Reports to`) & Responsible Human Owner Separation | **Phase 2** | Separates `reports_to_agent_id` (`ORG-03`) from `responsible_user_id` |
| **AF-100** | External Messaging Channel Bindings (Slack / Teams / Discord) | **Phase 3** | Slack first, Teams/Discord follow |
| **AF-101** | Multi-Channel Notification & Escalation Preferences | **Phase 3** | Routes alerts across Inbox, Email, Slack, Webhook |
| **AF-102** | Persona, Voice & Guardrail Matrix | **Phase 2** | Structured rules compiled into `instructions` |
| **AF-103** | Git, Linear & External Tool Attribution Identity | **Phase 3** | Commit/PR/ticket author attribution (`EXT-01`) |
| **AF-104** | Custom Avatar Studio & Brand Kit | **Phase 3** | Cloud object storage uploads (`D-115`) |
| **AF-105** | Employee Onboarding Checklist & Readiness Gate | **Phase 2** | Guided activation verification |
| **AF-106** | Pronouns, Locale & Multi-Language Communication Defaults | **Phase 3** | Regional comms formatting |
| **AF-107** | Calendar & Availability Presence | **Phase 2** | Live status (`Running`, `Rate-limited`, `Paused`) |
| **AF-108** | Private Working Memory & Knowledge Scope | **Phase 2** | Postgres memory + scoped docs (`RUN-06`) |
| **AF-109** | Versioned Prompt & Identity History with Rollback | **Phase 2** | `agent_instruction_revisions` diff & restore |
| **AF-110** | Dual-Mode Spend & Subscription Quota Ledger | **Phase 2** | `API_METERED \| SUBSCRIPTION_ALLOWANCE \| LOCAL_BYO \| MANUAL_UNKNOWN` |
| **AF-111** | Multi-Scope Budget Hierarchy | **Phase 2** | Company/User/Agent in P2; Dept/Project in P3 |
| **AF-112** | Soft Threshold Alerts vs. Hard Auto-Pause Caps | **Phase 2** | `RUN-11` enforcement |
| **AF-113** | Automatic Model Downshift on Budget Pressure | **Phase 4** | Opt-in enterprise policy after eval/scorecard maturity |
| **AF-114** | Per-Run Cost Estimate & Pre-Flight Budget Gate | **Phase 2** | Pre-run budget check |
| **AF-115** | Subscription Window Saturation & Cool-Down Predictor | **Phase 2** | Estimates rolling 5h/weekly SIWC burn & backoff |
| **AF-116** | Cost-Center, Project & Client Chargeback Tagging | **Phase 4** | Agency/enterprise finance exports |
| **AF-117** | Runaway Loop & Spend Anomaly Circuit Breaker | **Phase 2** | Max-step/loop/token ceiling aborts |
| **AF-118** | Granular Tool, Data & Action Permission Matrix | **Phase 2** | Per-doc/connector RBAC |
| **AF-119** | Risk-Tiered Human Approval Gates | **Phase 2** | `ORG-06`, `ORG-08`, `EXT-01` |
| **AF-120** | Egress & Domain Allowlist Firewall | **Phase 3** | Controls outbound webhooks, HTTP tools & runner egress |
| **AF-121** | Progressive Trust Levels & Earned Autonomy | **Phase 4** | Scorecard-backed trust promotion |
| **AF-122** | Just-In-Time (JIT) Secret Leases with Auto-Revocation | **Phase 3** | Run-scoped TTL proxy leases for runners/connectors |
| **AF-123** | Secret Vault Rotation & Blast-Radius Explorer | **Phase 4** | Enterprise vault rotation auditing |
| **AF-124** | Automatic Secret & PII Redaction in Logs/Outputs | **Phase 1** | `EXT-03` Day-1 log/output scrubber |
| **AF-125** | Step-by-Step Run Telemetry & Interactive Replay | **Phase 2** | Waterfall trace & step replay |
| **AF-126** | Live Run Stream & Mid-Flight Steering | **Phase 2** | SSE streaming + cooperative cancel (`RUN-10`) |
| **AF-127** | Real-Time Health Monitoring & Alerting Rules | **Phase 2** | Failure streaks, auth expiry, stalled runs |
| **AF-128** | Tamper-Evident Compliance Audit Log & SIEM Export | **Phase 4** | Hash-chained audit log + SIEM push |
| **AF-129** | Prompt & Context Provenance Snapshot per Run | **Phase 2** | Reproducible run snapshot in Postgres |
| **AF-130** | Skill Verification & Sandboxed Evaluation Runner | **Deferred** | `EXT-04` evaluations outside current plan (`PRD-003`) |
| **AF-131** | Shadow / Dry-Run Mode | **Phase 4** | Read-only dry-run staging |
| **AF-132** | Rate & Concurrency Throttling per Agent and Provider | **Phase 2** | Prevents shared connection stampedes |
| **AF-133** | Emergency Global Kill Switch ("Pause All Agents") | **Phase 2** | Company-wide halt & cancel |
| **AF-134** | Unified Human + AI Employee Directory | **Phase 3** | Stage 3 Teamwork directory |
| **AF-135** | Interactive Org Chart with Mixed Human/AI Nodes | **Phase 3** | Visualizes `ORG-03` + `responsible_user_id` |
| **AF-136** | Agent Capacity, Concurrency & Workload Meter | **Phase 2** | Queue depth vs `maxConcurrentRuns` |
| **AF-137** | Skill- & Capacity-Aware Smart Task Routing | **Phase 3** | Suggests/assigns across human + AI roster |
| **AF-138** | Structured Agent-to-Agent Delegation & Subtask Spawning | **Phase 2** | `D-121`, `RUN-01` intra-company delegation |
| **AF-139** | Cross-Agent Handoff Protocol with Context Packets | **Phase 2** | Structured handoff artifacts |
| **AF-140** | Tiered Escalation Chains | **Phase 3** | AI Peer → AI Manager → Human Owner → Admin |
| **AF-141** | Shared Team Inbox & Triage Queue | **Phase 3** | Unifies email, Slack & webhook intake |
| **AF-142** | Atomic Task Checkout & Lease Locking | **Phase 1** | `RUN-02` Postgres conditional claim |
| **AF-143** | External Client / Account CRM Linkage | **Phase 4** | Client-scoped context & tone |
| **AF-144** | Client-Portal & External Collaborator Guest Views | **Phase 4** | Sandboxed guest collaboration |
| **AF-145** | Cross-Functional Pod & Squad Templates | **Phase 4** | Reusable human+AI squad presets |
| **AF-146** | Agent Performance Scorecards & QA Reviews | **Phase 4** | Completion, rework, SLA & cost-per-task metrics |
| **AF-147** | Supervisor Feedback Loop & Continuous Coaching | **Phase 4** | Turns review comments into `AGENTS.md` diff proposals |
| **AF-148** | Scheduled Shift Briefings & Standup Digests | **Phase 3** | Automated shift/team summaries |
| **AF-149** | Plan-Before-Execute Review Gate on Complex Tasks | **Phase 2** | `RUN-07` versioned plan approval |
| **AF-150** | Work-Product & Document Co-Authoring Attribution | **Phase 2** | `RUN-06`, `EXT-05` doc history & restore |
| **AF-151** | Dependency-Aware Task Unblocking & Auto-Wake | **Phase 2** | `wakeOnDemand` on blocker/approval completion |
| **AF-152** | External Ticket & Webhook Intake Triggers | **Phase 3** | Linear/Jira/GitHub/Stripe webhooks (`EXT-01`) |
| **AF-153** | Portable Org & Agent Blueprint Import/Export | **Phase 4** | `EXT-06` export/import with conflict review |
| **AF-154** | Workspace & Repository Binding per Project/Task | **Phase 3** | `RUN-05` repo binding via GitHub/Local Runner |
| **AF-155** | Human-Parity Compensation / ROI Analytics | **Deferred** | Speculative salary comparison; use `AF-110` + `AF-146` |
