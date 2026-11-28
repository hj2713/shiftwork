# Shiftwork Agents — Complete Feature Inventory (Reference + Visionary)

> **Purpose**: Exhaustive, implementation-agnostic feature inventory combining (1) every capability observed across the 8 Paperclip agent UI screenshots and (2) visionary Shiftwork-native expansions for an abstracted adapter/connection layer, layered auth resolution, human-parity AI employee identity, dual-mode metering & governance, and CRM/org/task integration.
> **Downstream use**: Every item carries a stable `AF-###` ID so downstream feasibility and planning passes can map each feature to a build phase, defer it, or exclude it with explicit rationale.
> **References**: Read-only baseline context from `docs/planning/FEATURES.md` (`PC-01`–`PC-40`) and `docs/reference/PAPERCLIP-BASELINE.md`.

---

## Part 1: Paperclip Agent Features Observed in Screenshots

### 1A. Workspace Shell & Agent Profile Header

- **AF-001** — **Two-tier sidebar navigation (Workspace + Agent sub-nav)**: Splits global company navigation (`New task`, `Chat`, `Tasks`, `Inbox`, `... More`, `RECENTS`, `Board` operator footer) from agent-scoped `AGENT` (`Overview`, `Identity`, `Harness / Runtime`, `Secrets & variables`, `Permissions / Trust`, `Advanced`) and `AUDIT` (`Activity`, `Runs`, `Costs`, `Budgets`) tabs.
- **AF-002** — **Company switcher & global command search**: Top-left company selector (`Workswitch` badge) paired with a global search trigger (`Q`) to jump across companies, agents, and tasks.
- **AF-003** — **Recent agents quick-jump list**: Pinned `RECENTS` list in the left rail showing recently visited agents with their miniature avatar for one-click switching.
- **AF-004** — **Operator identity footer (`Board`)**: Persistent bottom-left indicator showing the active human operator/persona (`BO Board`) and workspace/flag controls.
- **AF-005** — **Breadcrumb location bar**: Contextual top breadcrumb (`AGENTS > Keshav > <Tab>`) synchronized with browser page titles (`Tab · Agent · Agents · Company · Paperclip`).
- **AF-006** — **Generated gradient character avatar**: Persistent agent profile header featuring an expressive procedural character avatar driven by `characterVersion` and `paletteId`.
- **AF-007** — **Agent title, harness/role subtitle, and leadership crown badge**: Header displays the agent's name (`Keshav`), a crown icon indicating lead/chief-of-staff status, and a compact subtitle (`Codex • General`) showing runtime harness and role.
- **AF-008** — **Direct header actions (`Chat`, `New task`, `...` overflow)**: Top-right action bar on every agent tab to open a direct chat thread with the agent, assign a new task to the agent, or access secondary lifecycle actions via the overflow menu.
- **AF-009** — **Unified agent chrome across configuration and audit tabs**: Keeps the agent header and left `AGENT` / `AUDIT` tab rail pinned across all 10 sub-views so operators never lose agent context while configuring or auditing.

### 1B. Overview Tab

- **AF-010** — **Activity KPI card**: Displays weekly event count (`13`, `Events this week`) as a top-level pulse metric linking contextually to the Activity log.
- **AF-011** — **Runs KPI card with failure summary**: Displays total recent runs (`2`) alongside a rolling reliability sub-label (`0 failed in the last 2 days`).
- **AF-012** — **Costs KPI card (Month to date)**: Surfaces month-to-date spend (`$0.00`, `Month to date`) at a glance on the agent overview.
- **AF-013** — **Budget used KPI card**: Displays monthly budget consumption or an explicit unconfigured state (`-`, `No monthly budget set`).
- **AF-014** — **Agent profile card & creation timestamp**: Shows the agent's creation date (`Created Nov 23, 2026`) and organizational metadata.
- **AF-015** — **`Reports to` manager assignment**: Displays and configures the agent's reporting manager (`No manager` when top-level or unassigned) for org hierarchy and escalation routing.
- **AF-016** — **Enabled skills badge & chip list**: Displays enabled skill count (`5 enabled`) and pill badges for attached skills (e.g., `paperclip-board`, `paperclip-converting-plans-to-tasks`, `paperclip-create-agent`, `para-memory-files`, `first-task`).
- **AF-017** — **`Explore skills` catalog link**: Outbound action (`Explore skills ↗`) from the Skills card to browse and attach additional agent capabilities.
- **AF-018** — **Recent tasks feed (`See all tasks`)**: Shows tasks owned by or assigned to the agent with status indicator, task title (`Paperclip onboarding`), issue key (`WOR-1`), relative age (`4d ago`), and a `See all tasks` link.

### 1C. Identity & External Prompt Management Tab

- **AF-019** — **Collapsible `Advanced management` section**: Progressively discloses disk-backed external prompt configuration so basic users only edit the inline root prompt by default.
- **AF-020** — **External management (`Root path` + `Root file`)**: Points an agent to a local directory on disk (`Root path`, e.g., `/absolute/path/to/agent/prompts`) and entry file (`Root file`, e.g., `AGENTS.md`).
- **AF-021** — **Pre-switch root file validation (`Load profile`)**: Checks that the target `Root file` exists on disk before switching the agent from UI-managed prompts to external management.
- **AF-022** — **Agent instruction `Files` tree with `ROOT` badge**: Lists prompt/instruction files attached to the agent (`+` to add files) and marks the primary entry file with a `ROOT` badge.
- **AF-023** — **Managed-ownership status badge (`Managed by you`)**: Indicates whether an instruction file is edited inside the web control plane (`Managed by you`) vs externally synced on disk, alongside file modification metadata.
- **AF-024** — **Inline instruction file CRUD (`Edit`, `Duplicate`, `Delete`)**: Toolbar actions on the active instruction card (`AGENTS.md`) to edit, copy, or remove prompt files directly in the UI.
- **AF-025** — **System persona & behavioral instruction editor**: Multi-paragraph markdown/text area defining identity, chief-of-staff/role duties, communication tone, and output rules (e.g., plain-language reporting, hiding raw internal IDs, referencing tasks by key like `PIX-3`).

### 1D. Harness / Runtime Tab

- **AF-026** — **Harness selector with inline help tooltip**: Dropdown (`Harness ?`) selecting the execution harness/runtime adapter (e.g., `Codex`).
- **AF-027** — **Connection resolution selector (`Responsible user's default`)**: Dropdown (`Connection`) selecting which AI credential/account backs the agent, including provider-branded `Responsible user's default` dynamic resolution (`aiConnection` in YAML).
- **AF-028** — **Model selector with inline help tooltip**: Dropdown (`Model ?`) choosing the target model for the selected harness/connection (e.g., `gpt-6.1-sol`).
- **AF-029** — **Thinking effort selector with inline help tooltip**: Dropdown (`Thinking effort ?`, e.g., `Auto`) controlling reasoning depth / compute effort per run.
- **AF-030** — **Contextual harness extension panel**: Secondary right-hand card in the Harness/Runtime grid reserved for harness-specific runtime options.
- **AF-031** — **`Test your agent` (`Run test`) smoke check**: Dedicated verification card ("Check that your runtime and model can respond") with a `Run test` button to validate connectivity, auth, and model response before assigning real work.
- **AF-032** — **Inline `Environment variables` preview on Runtime tab**: Surfaces bound runtime environment variables (`+ Add variable`) directly beneath the harness settings so operators see runtime config in one place.
- **AF-033** — **Adapter execution timeouts & search flags (from YAML runtime schema)**: Per-agent runtime parameters (`search: false`, `graceSec: 15`, `timeoutSec: 0`) controlling web search capability, graceful shutdown window, and run timeout.

### 1E. Secrets & Variables Tab

- **AF-034** — **Write-only secret privacy guarantee**: Explicit security invariant banner ("Secrets this agent can reach. Values are never shown here.") ensuring secret values cannot be read back in the UI after storage.
- **AF-035** — **Run-start environment variable bindings (`+ Add variable`)**: Maps an expected process env var key (e.g., `GH_TOKEN`) to a stored company secret, resolved and injected only when a run starts.
- **AF-036** — **Automatic `PAPERCLIP_*` system variable injection**: Automatically injects platform-managed `PAPERCLIP_*` context variables into every agent run environment without manual binding.
- **AF-037** — **Company secret reference binding (`Secret access`)**: Distinguishes agent-scoped bindings to company-level secret references from raw hardcoded strings.
- **AF-038** — **Zero-env-var `API ACCESS (NO ENV VAR)` (`+ Add API access`)**: Binds company secrets by alias for on-demand retrieval without ever writing secret values into process environment variables.
- **AF-039** — **Run-bound secret fetch endpoint (`GET /agents/me/secrets`)**: Allows an executing agent to fetch authorized secrets by alias on demand through a run-scoped API token, keeping secrets out of child-process env dumps and logs.

### 1F. Permissions / Trust Tab & Execution Safety Controls

- **AF-040** — **Dedicated `Permissions / Trust` configuration tab**: Top-level agent navigation tab governing tool access, autonomy trust level, and execution boundaries.
- **AF-041** — **Harness permission mode (`codexPermissionMode: never`)**: Declarative adapter safety setting controlling whether the underlying CLI/runner may escalate permissions or execute unrestricted actions (`never` / approval modes).
- **AF-042** — **Operator attribution & board oversight (`on behalf of Board`)**: Binds automated agent actions and run cancellations to an authorizing human/board principal for trust accountability.

### 1G. Advanced Declarative YAML Spec Tab

- **AF-043** — **Kubernetes-style declarative agent manifest (`apiVersion: paperclip/v1`, `kind: Agent`)**: Exposes the full agent configuration as a versioned, portable YAML resource (`spec:` block) for copy-paste, diffing, or bulk editing.
- **AF-044** — **Partial-spec safe-merge semantics**: Guarantees that omitted YAML fields remain unchanged rather than wiping tabs like instruction file contents, inherited access, or audit history.
- **AF-045** — **Declarative appearance schema (`schemaVersion`, `characterVersion`, `paletteId`)**: Encodes avatar character generation and color theme (`cap-v1`, `tangerine-cobalt`) in portable config.
- **AF-046** — **Declarative `adapterType` and `adapterConfig` block**: Exposes `paperclip_runner`, `provider`, `model`, `search`, `graceSec`, `timeoutSec`, and `codexPermissionMode` in code-editable YAML.
- **AF-047** — **Declarative `runtimeConfig.heartbeat` scheduling engine**: Fine-grained polling and wake control via `enabled`, `cooldownSec` (`10`), `intervalSec` (`300`), `wakeOnDemand` (`true`), `maxConcurrentRuns` (`20`), and `skipTimerWhenNoActionableWork` (`true`).
- **AF-048** — **Declarative `runtimeConfig.aiConnection` block**: Encodes connection mode and ownership resolution directly inside the agent's versioned YAML spec.
- **AF-049** — **YAML editor state controls (`Reload saved`, dirty indicator, `Save changes`)**: Provides server-state reload (`Reload saved`), live dirty tracking (`No unsaved changes`), and explicit commit (`Save changes`).

### 1H. Audit: Activity Tab

- **AF-050** — **Agent-scoped immutable audit timeline (`Scoped to one agent`)**: Chronicles "Everything Keshav did and everything done to Keshav" in reverse chronological order.
- **AF-051** — **Multi-dimensional activity filters**: Filters audit events by `Responsible user`, `Action`, `Entity`, and `From` / `To` date range pickers.
- **AF-052** — **Audit log `Export CSV` action**: Exports the filtered agent activity trail to CSV for compliance, accounting, or external reporting.
- **AF-053** — **Structured machine event codes + human summaries**: Pairs plain-language descriptions with canonical event identifiers (e.g., `cost.accounting_closure_timed_out`, `cost.reported`, `environment.lease_released`, `native.cancellation_dispatch_acknowledged`, `native.cancellation_intent_recorded`).
- **AF-054** — **Principal attribution pill & `View run` deep link**: Every activity row displays the authorizing actor (`on behalf of Board`) and a direct `View run` link to inspect the originating execution.

### 1I. Audit: Runs Tab

- **AF-055** — **Reverse-chronological execution history (`Runs`)**: Lists every execution of the agent ("newest first") capped cleanly at `Showing the 200 most recent runs.`
- **AF-056** — **Run `Status` filter dropdown**: Filters execution history by lifecycle outcome (e.g., `All statuses`, `cancelled`, `failed`, etc.).
- **AF-057** — **Run row telemetry & short execution ID**: Each row displays a short hash ID (`38e020da`, `f96b20e1`), color-coded status badge (`cancelled`, `failed`), trigger source (`On Demand`), wall-clock duration (`8s`, `6s`), and relative timestamp (`4h ago`, `4d ago`).
- **AF-058** — **Human-readable failure & cancellation reason line**: Surfaces root-cause outcome summaries directly in the list (e.g., `Cancelled by a board operator`, `Native session failed`).

### 1J. Audit: Costs & Budgets Tabs

- **AF-059** — **Cost time-window selector**: Filters agent spend and token metrics across `Month to Date`, `7 Days`, `30 Days`, `Year to Date`, `All Time`, and `Custom` ranges.
- **AF-060** — **Spend ledger summary card**: Reports total USD spend (`$0.00`) alongside underlying accounting event count (`2 ledger events`).
- **AF-061** — **Token breakdown card (input, cached, output)**: Tracks total tokens plus `in X (Y cached) • out Z` granularity to distinguish prompt-cache savings from uncached tokens.
- **AF-062** — **Execution split (`api` vs `subscription` runs)**: Tracks total runs broken down by billing/auth mode (`0 api • 1 subscription`), separating metered API calls from flat-rate subscription usage.
- **AF-063** — **`By model` spend & token breakdown**: Lists per-provider and per-model usage (`OpenAI / gpt-6.1-sol`, `OpenAI • Subscription`, `$0.00 (0%)`, `0 tok`).
- **AF-064** — **Unattributed/fallback usage bucket (`unknown / unknown`)**: Captures events where provider or model metadata could not be resolved so ledger totals remain auditable.
- **AF-065** — **Dedicated `Budgets` audit/policy tab**: Top-level `AUDIT` tab for setting and reviewing monthly or period spending limits (referenced by the Overview `Budget used` card).
- **AF-066** — **Cost accounting closure & lease telemetry**: Background accounting lifecycle hooks (visible in Activity: `cost.accounting_closure_timed_out`, `environment.lease_released`) ensuring runs settle costs and release execution environments cleanly.

---

## Part 2: Visionary & Shiftwork-Specific Expansion Features

### 2A. Abstracted Adapter & Connection Layer

- **AF-067** — **Unified Adapter Capability Contract**: Standardized interface every runtime/provider adapter implements, declaring supported capabilities (`streaming`, `tool_use`, `vision`, `thinking_effort`, `cancel`, `resume_session`, `token_metering`, `cost_reporting`, `workspace_mount`).
- **AF-068** — **Consumer Subscription Adapters (ChatGPT / Claude / Gemini Web & OAuth)**: Native adapters that execute agent runs via connected ChatGPT Plus/Pro/Team, Claude Pro/Max, or Gemini Advanced subscriptions without requiring separate API billing.
- **AF-069** — **BYOK Commercial API Adapters**: First-class API-key connectors for OpenAI, Anthropic, Google Gemini, Mistral, xAI, and Groq with per-provider model discovery and pricing tables.
- **AF-070** — **Meta-Router & Aggregator Adapters (OpenRouter / Bedrock / Vertex / Azure)**: Unified gateway adapters supporting multi-provider routing, custom deployment IDs, and enterprise cloud IAM/billing bindings.
- **AF-071** — **OpenAI-Compatible & Self-Hosted Endpoint Adapter**: Configurable base-URL adapter for vLLM, Ollama, LM Studio, LiteLLM proxies, and private VPC endpoints with custom headers and TLS options.
- **AF-072** — **Local Runner & CLI Harness Bridge**: Encrypted outbound worker daemon (`shiftwork-runner`) allowing cloud-orchestrated tasks to run inside local CLIs (Codex CLI, Claude Code, Gemini CLI, Aider, custom shell runners) with zero inbound firewall ports.
- **AF-073** — **Cloud Sandboxed Ephemeral Container Adapter**: Managed remote execution containers per run with configurable CPU/RAM, git checkout, network egress allowlists, and automatic teardown.
- **AF-074** — **Manual Human-in-the-Loop Handoff Adapter**: Formal `Manual Handoff` adapter that packages an agent prompt, context files, and acceptance checklist into a copyable brief (`Shiftwork Packet`) so a human can run it manually in any external AI app and paste/upload the signed result back.
- **AF-075** — **Browser-Extension Assisted Relay Adapter**: Companion browser bridge for executing or capturing outputs from web-only AI interfaces that lack official headless APIs, preserving structured run receipts.
- **AF-076** — **Connection Health & Capability Matrix UI**: Real-time connection cards showing live status (`Healthy`, `Rate-limited`, `Auth expired`, `Degraded`), latency, last verified timestamp, and capability badges.
- **AF-077** — **Normalized Error & Retry Taxonomy**: Translates provider-specific failures (`429`, `context_length_exceeded`, `auth_revoked`, `runner_offline`, `content_filter`) into uniform Shiftwork recovery states (`retryable`, `needs_reauth`, `escalate_fallback`, `blocked`).
- **AF-078** — **Session Continuity & Cross-Adapter Context Portability**: Abstracted conversation/memory checkpointing so a task paused on one adapter (e.g., local CLI) can resume cleanly on another (e.g., cloud API or manual handoff).
- **AF-079** — **Normalized Thinking Effort & Parameter Mapping**: Translates unified Shiftwork knobs (`Thinking effort: Low/Medium/High/Auto`, `Temperature`, `Web search`, `Max output`) into each provider's native flags automatically.

### 2B. Layered Authentication & Ownership Resolution

- **AF-080** — **Four-Tier Connection Precedence Hierarchy**: Deterministic resolution chain evaluated at run start: `Task/Run Override` → `Agent Personal Connection` → `Department/Team Pool` → `Responsible Human Owner's Default` → `Company Shared Default`.
- **AF-081** — **Effective Connection Inspector & Dry-Run Resolver**: UI widget on every agent's Runtime tab showing the exact connection, credential owner, and billing bucket that *would* be used right now, with an expandable trace explaining why each tier matched or fell through.
- **AF-082** — **Company-Level Shared Connection Pools**: Org-wide shared API keys or team subscriptions managed by admins, assignable to specific roles, departments, or all general agents.
- **AF-083** — **Responsible User's Default Binding**: Dynamic pointer (`Responsible user's default`) that automatically follows whoever is currently assigned as the agent's responsible human owner—ideal when transferring an agent between employees.
- **AF-084** — **Department / Project Connection Overrides**: Allows a specific client project or department (e.g., Client A's dedicated API key) to override company defaults for all agents operating on that project's tasks.
- **AF-085** — **Agent-Dedicated Service Identity & Key**: Ability to pin a high-volume or compliance-sensitive agent to its own dedicated API key or subscription seat for clean isolation and rate-limit independence.
- **AF-086** — **Automatic Quota & Rate-Limit Fallback Chains**: Ordered failover rules (e.g., `Primary: Owner's Claude Sub` → `Fallback 1: Company Anthropic API` → `Fallback 2: OpenRouter Sonnet` → `Fallback 3: Manual Handoff`) triggered automatically on `429` or exhausted subscription windows.
- **AF-087** — **Subscription-First, API-Burst Hybrid Routing**: Policy mode that routes routine/background heartbeats through flat-rate subscriptions while automatically bursting time-critical or high-concurrency runs onto metered API keys.
- **AF-088** — **OAuth Token Refresh & Expiry Early-Warning**: Proactive monitoring of subscription/OAuth tokens with Slack/email alerts to the credential owner *before* expiry, plus one-click re-auth links.
- **AF-089** — **Zero-Trust Credential Sharing (Use Without Viewing)**: Allows team members or agents to execute runs through a colleague's or company's shared connection without ever exposing underlying keys, cookies, or OAuth tokens.
- **AF-090** — **Ownership Transfer & Offboarding Re-binding**: Automated wizard when a human leaves or changes teams that audits every agent/task relying on their `Responsible user's default` and reassigns ownership cleanly in one action.

### 2C. Agent-as-Employee Identity & Settings (Human-Parity Employee Directory & Comms)

- **AF-091** — **Dedicated Agent Email Address & Inbox (`agent@company.shiftwork` or Custom Domain)**: Provisions each AI employee with a real routable email identity (supporting custom company DNS/MX, SPF/DKIM) to receive tasks, reply to threads, and CC teammates or clients.
- **AF-092** — **Email Alias & Role-Group Routing**: Supports functional aliases (`billing-bot@`, `ops-chief@`, `keshav+legal@`) and distribution list membership alongside the agent's canonical address.
- **AF-093** — **Customizable Email & Message Signature**: Rich signature block per agent (name, job title, department, reporting manager, disclosure footer like *"AI Employee at Workswitch — Supervised by Priya"*).
- **AF-094** — **AI Disclosure & External Transparency Controls**: Configurable policies controlling whether external emails/messages carry automatic AI-employee disclosure badges, reply-to headers pointing to the human supervisor, or human review before external send.
- **AF-095** — **Human-Parity Employee Profile Card**: Full HR/CRM-style profile fields: `Display Name`, `Preferred Name`, `Job Title`, `Role Type`, `Department`, `Employment Status` (`Active`, `On Leave/Paused`, `Onboarding`, `Offboarded`), `Start Date`, and `Bio / Charter`.
- **AF-096** — **Working Hours, Timezone & Shift Schedule**: Defines when an agent is "on shift" (e.g., `Mon–Fri 09:00–18:00 America/New_York` or `24/7 Continuous`), controlling heartbeat scheduling, non-urgent batching, and expected response times.
- **AF-097** — **Response & Completion SLA Targets**: Configurable SLA thresholds per priority (`Acknowledge within 5m`, `First draft within 2h`) with automatic warning notifications if an agent is queued or stalled.
- **AF-098** — **Out-of-Office (OOO) & Coverage Delegation**: Allows pausing an agent for maintenance, prompt upgrades, or quota reset with an automatic OOO responder and fallback coverage agent.
- **AF-099** — **Manager (`Reports to`) & Responsible Human Owner Separation**: Explicitly separates the *org-chart manager* (who may be another lead AI agent like Chief of Staff) from the *responsible human owner* (the accountable human employee for billing, trust, and legal sign-off).
- **AF-100** — **External Messaging Channel Bindings (Slack / Microsoft Teams / Discord)**: Native app presence so each AI employee appears as a reachable colleague in Slack/Teams channels, responds to `@mentions`, and posts status updates in threads.
- **AF-101** — **Multi-Channel Notification & Escalation Preferences**: Per-agent routing rules specifying where the agent pings humans for approvals, blockers, or daily digests (Shiftwork Inbox, Email, Slack DM, Teams, Webhook).
- **AF-102** — **Persona, Voice & Guardrail Matrix**: Structured identity sliders and rules (tone formality, verbosity, citation strictness, forbidden claims, escalation phrasing) layered cleanly over `AGENTS.md`.
- **AF-103** — **Git, Linear & External Tool Attribution Identity**: Dedicated bot/employee commit author name, noreply email, GitHub App/SSH identity, and PR/ticket signature so code commits and tickets trace unambiguously to the specific AI employee.
- **AF-104** — **Custom Avatar Studio & Brand Kit**: Upload custom portrait/logo, pick generated character variants/palettes, or auto-sync department color coding across the org chart and chat UI.
- **AF-105** — **Employee Onboarding Checklist & Readiness Gate**: Structured onboarding workflow for new agents (Identity defined → Connection verified → `Run test` passed → Permissions reviewed → Budget set → Manager assigned → Promoted to Active).
- **AF-106** — **Pronouns, Locale & Multi-Language Communication Defaults**: Configures preferred language, date/currency format, and locale conventions when communicating with regional teams or clients.
- **AF-107** — **Calendar & Availability Presence**: Publishes real-time presence (`Available`, `In a run (3/5 slots)`, `Waiting on approval`, `Off shift`, `Rate-limited`) into the company directory and chat sidebar.
- **AF-108** — **Private Working Memory & Knowledge Scope**: Links the agent to personal scratchpads, PARA memory files, or scoped company knowledge bases with retention and reset controls.
- **AF-109** — **Versioned Prompt & Identity History with Rollback**: Git-like diff history for `AGENTS.md`, skills, and persona settings showing who changed an instruction, when, and one-click rollback if quality regresses.

### 2D. Budgets, Metering, Secrets & Governance

- **AF-110** — **Dual-Mode Spend & Subscription Quota Ledger**: Tracks both **hard USD API spend** (tokens × rate card) and **subscription utilization** (messages/tokens/compute units against rolling 3h/5h/weekly/monthly provider windows) in one unified ledger.
- **AF-111** — **Multi-Scope Budget Hierarchy (Company / Department / User / Agent / Project)**: Enforces nested spending caps across the whole company, per human owner's quota, per department, per client project, and per individual AI employee.
- **AF-112** — **Soft Threshold Alerts vs. Hard Auto-Pause Caps**: Configurable thresholds (e.g., notify at 50%/80%, downgrade model at 90%, auto-pause non-urgent runs at 100%) with emergency override by Board/Admin.
- **AF-113** — **Automatic Model Downshift on Budget Pressure**: Policy option to gracefully step down from frontier models to faster/cheaper models when an agent approaches its monthly cap rather than halting completely.
- **AF-114** — **Per-Run Cost Estimate & Pre-Flight Budget Gate**: Estimates likely token/dollar impact before launching expensive multi-step or batch runs and blocks/asks approval if it exceeds remaining budget.
- **AF-115** — **Subscription Window Saturation & Cool-Down Predictor**: Visualizes rolling subscription quota burn rate and predicts exact reset times (e.g., *"Claude Max 5h window at 88% — resets in 42m"*), spacing out non-urgent heartbeats automatically.
- **AF-116** — **Cost-Center, Project & Client Chargeback Tagging**: Attaches billable tags (`client_id`, `project_code`, `cost_center`) to every run ledger event for client invoicing and internal finance exports.
- **AF-117** — **Runaway Loop & Spend Anomaly Circuit Breaker**: Real-time detector that catches infinite tool loops, repeated identical failures, or sudden token spikes and kills/pauses the run immediately.
- **AF-118** — **Granular Tool, Data & Action Permission Matrix**: Fine-grained RBAC/ABAC under `Permissions / Trust` controlling read/write/delete rights across files, repos, company docs, external APIs, email sending, and task creation.
- **AF-119** — **Risk-Tiered Human Approval Gates**: Classifies sensitive actions (`send external email`, `merge PR`, `deploy`, `spend > $X`, `create/fire agent`, `access prod secret`) to pause execution and request one-click human sign-off with diff preview.
- **AF-120** — **Egress & Domain Allowlist Firewall**: Controls which external domains, MCP servers, and webhooks an agent's runtime environment is permitted to contact.
- **AF-121** — **Progressive Trust Levels & Earned Autonomy**: Promotes agents across trust tiers (`Supervised` → `Standard` → `Trusted` → `Autonomous`) based on verified run track record or explicit manager promotion.
- **AF-122** — **Just-In-Time (JIT) Secret Leases with Auto-Revocation**: Extends `GET /agents/me/secrets` so secret access is scoped to a single run ID, time-boxed (TTL), purpose-tagged, and automatically revoked when the run completes or cancels.
- **AF-123** — **Secret Vault Rotation & Blast-Radius Explorer**: Tracks which agents and runs accessed which secret aliases and automates key rotation alerts or zero-downtime secret rollovers.
- **AF-124** — **Automatic Secret & PII Redaction in Logs/Outputs**: Scans stdout, run transcripts, chat messages, and exports to mask leaked tokens, keys, or PII before persistence or UI rendering.
- **AF-125** — **Step-by-Step Run Telemetry & Interactive Replay**: Full waterfall trace of every run showing prompt assembly, tool calls, MCP invocations, file diffs, token timing, and step-by-step replay/forking for debugging.
- **AF-126** — **Live Run Stream & Mid-Flight Steering (`Pause / Inject Guidance / Kill`)**: Lets supervisors watch an active run live, inject clarifying instructions mid-execution without restarting, or cleanly cancel with receipt.
- **AF-127** — **Real-Time Health Monitoring & Alerting Rules**: Configurable monitors for consecutive run failures, heartbeat stalls, runner disconnections, or SLA breaches delivered via webhook, Slack, or Inbox.
- **AF-128** — **Tamper-Evident Compliance Audit Log & SIEM Export**: Immutable, cryptographically chained audit trail with scheduled CSV/JSON/webhook export to Datadog, Splunk, or compliance archives.
- **AF-129** — **Prompt & Context Provenance Snapshot per Run**: Stores a hash/snapshot of the exact `AGENTS.md`, skills, model, connection tier, and task inputs used for each run so historical results remain reproducible.
- **AF-130** — **Skill Verification & Sandboxed Evaluation Runner**: Runs benchmark test suites against an agent whenever its model, harness, or prompt changes before promoting changes to production.
- **AF-131** — **Shadow / Dry-Run Mode**: Executes an agent against real incoming work in read-only mode, logging proposed actions and emails for human review without executing side effects.
- **AF-132** — **Rate & Concurrency Throttling per Agent and Provider**: Fine-grained limits (`maxConcurrentRuns`, requests/minute, daily run ceiling) to prevent noisy-neighbor saturation across shared company connections.
- **AF-133** — **Emergency Global Kill Switch ("Pause All Agents")**: Single company-wide panic control that halts all scheduled heartbeats, cancels in-flight runs, and freezes outbound external comms instantly.

### 2E. Task, CRM & Employee Structure Integration

- **AF-134** — **Unified Human + AI Employee Directory (CRM-Style People Hub)**: Single searchable company directory listing both human staff and AI employees with unified filters for department, skills, manager, availability, and workload.
- **AF-135** — **Interactive Org Chart with Mixed Human/AI Nodes**: Visual hierarchy tree showing human founders/managers, AI leads, and sub-agents, supporting drag-and-drop `Reports to` reassignment and span-of-control inspection.
- **AF-136** — **Agent Capacity, Concurrency & Workload Meter**: Real-time utilization gauge comparing active/queued tasks and concurrent runs against the agent's `maxConcurrentRuns` and shift schedule to prevent overload.
- **AF-137** — **Skill- & Capacity-Aware Smart Task Routing**: Suggests or auto-assigns unassigned tasks to the best-fit human or AI employee based on required skills, current queue depth, SLA urgency, and connection availability.
- **AF-138** — **Structured Agent-to-Agent Delegation & Subtask Spawning**: Allows lead agents (e.g., Chief of Staff) to decompose parent tasks into scoped child tasks assigned to specialist agents, respecting org depth limits and isolated workspaces.
- **AF-139** — **Cross-Agent Handoff Protocol with Context Packets**: Formal handoff workflow (`Researcher` → `Engineer` → `Reviewer`) passing structured artifacts, open questions, and acceptance criteria seamlessly between employees.
- **AF-140** — **Tiered Escalation Chains (AI Peer → AI Manager → Human Owner → Board)**: Automatic escalation ladder triggered when an agent hits a blocker, confidence threshold, repeated failure, or SLA deadline.
- **AF-141** — **Shared Team Inbox & Triage Queue**: Unified inbox where inbound emails, Slack threads, and external tickets arrive and get triaged, claimed, or routed to human or AI employees without duplicate work.
- **AF-142** — **Atomic Task Checkout & Lease Locking**: Ensures only one employee (human or AI run) holds the active execution lease on a task attempt at a time, eliminating duplicate starts and race conditions.
- **AF-143** — **External Client / Account CRM Linkage**: Associates specific AI employees with external clients, vendors, or CRM accounts so agents inherit account context, tone guidelines, and client-scoped permissions.
- **AF-144** — **Client-Portal & External Collaborator Guest Views**: Allows external clients to view or interact with designated client-facing AI employees (e.g., support or account coordinator) inside tightly sandboxed project spaces.
- **AF-145** — **Cross-Functional Pod & Squad Templates**: Groups humans and AI employees into reusable functional squads (e.g., *Launch Squad*, *Finance Ops Pod*) with shared goals, budgets, and channels.
- **AF-146** — **Agent Performance Scorecards & QA Reviews**: Evaluates each AI employee on task completion rate, human rework rate, SLA adherence, cost per completed task, and supervisor quality ratings.
- **AF-147** — **Supervisor Feedback Loop & Continuous Coaching**: Inline human corrections on task deliverables (`"Don't include raw IDs next time"`) automatically propose diffs to the agent's `AGENTS.md` or memory files for one-click approval.
- **AF-148** — **Scheduled Shift Briefings & Standup Digests**: Automated start-of-shift plans and end-of-shift status summaries compiled per department or manager from completed runs and open blockers.
- **AF-149** — **Plan-Before-Execute Review Gate on Complex Tasks**: Forces agents to submit a structured execution plan on high-impact tasks for manager/human approval before spawning runs or modifying files.
- **AF-150** — **Work-Product & Document Co-Authoring Attribution**: Tracks fine-grained authorship on Shiftwork Docs and deliverables across human and AI contributors with full version history and diff restore.
- **AF-151** — **Dependency-Aware Task Unblocking & Auto-Wake**: Automatically wakes sleeping/scheduled agents via `wakeOnDemand` the moment an upstream blocking task or human approval completes.
- **AF-152** — **External Ticket & Webhook Intake Triggers (Linear / Jira / GitHub / Stripe)**: Maps external events directly to agent task creation and assignment rules, turning outside webhooks into structured Shiftwork tasks.
- **AF-153** — **Portable Org & Agent Blueprint Import/Export**: Exports an entire company org chart, agent YAML specs, skills, and role templates as a versioned bundle to clone proven AI teams across companies.
- **AF-154** — **Workspace & Repository Binding per Project/Task**: Connects agents dynamically to the right codebase, branch, or cloud folder at task checkout without mixing files across unrelated projects.
- **AF-155** — **Human-Parity Compensation / ROI Analytics**: Compares each AI employee's total API + subscription cost and supervisor review time against throughput and value delivered for workforce planning.

---

## Summary Index

| Section | Category | ID Range | Count |
| --- | --- | --- | --- |
| **1A** | Workspace Shell & Agent Profile Header | `AF-001` – `AF-009` | 9 |
| **1B** | Overview Tab | `AF-010` – `AF-018` | 9 |
| **1C** | Identity & External Prompt Management Tab | `AF-019` – `AF-025` | 7 |
| **1D** | Harness / Runtime Tab | `AF-026` – `AF-033` | 8 |
| **1E** | Secrets & Variables Tab | `AF-034` – `AF-039` | 6 |
| **1F** | Permissions / Trust & Execution Safety | `AF-040` – `AF-042` | 3 |
| **1G** | Advanced Declarative YAML Spec Tab | `AF-043` – `AF-049` | 7 |
| **1H** | Audit: Activity Tab | `AF-050` – `AF-054` | 5 |
| **1I** | Audit: Runs Tab | `AF-055` – `AF-058` | 4 |
| **1J** | Audit: Costs & Budgets Tabs | `AF-059` – `AF-066` | 8 |
| **2A** | Abstracted Adapter & Connection Layer | `AF-067` – `AF-079` | 13 |
| **2B** | Layered Authentication & Ownership Resolution | `AF-080` – `AF-090` | 11 |
| **2C** | Agent-as-Employee Identity & Settings | `AF-091` – `AF-109` | 19 |
| **2D** | Budgets, Metering, Secrets & Governance | `AF-110` – `AF-133` | 24 |
| **2E** | Task, CRM & Employee Structure Integration | `AF-134` – `AF-155` | 22 |
| **Total** | | **`AF-001` – `AF-155`** | **155** |
