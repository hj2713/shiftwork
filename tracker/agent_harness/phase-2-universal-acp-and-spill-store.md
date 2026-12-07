# Phase 2: Universal ACP Runtime, `shiftwork-mcp` & Large-Output Spill-Store

- **Master Overview:** [`agent-coding-harness-roadmap.md`](agent-coding-harness-roadmap.md)
- **Previous Phase:** [`phase-1-managed-git-workspace.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-1-managed-git-workspace.md)
- **Next Phase:** [`phase-3-self-verification-evaluator-and-preview.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-3-self-verification-evaluator-and-preview.md)
- **Decisions & Requirements:** `D-124`, `D-129`, `D-132` | `RUN-03`, `RUN-04`, `RUN-06`, `RUN-07`, `EXT-05`, `EXT-07`, `EXT-08`

---

## Goal of Phase 2

Replace fragile bespoke loops and vendor-specific CLI parsing with **one Universal ACP (Agent Client Protocol) client** inside Shiftwork's harness so **both API keys and provider subscriptions** execute on native Codex, Claude Code, Antigravity/Gemini (and future ACP agents like Hermes or OpenClaw), share identical Shiftwork company tools through **`shiftwork-mcp`**, stream structured steps live, and offload massive tool outputs (100 MB+ builds/logs) into a **Spill-Store** without crashing or rotting the AI's context window.

---

## Feature 2.1: Universal ACP Host Engine (Subscriptions + API Keys) & Hygiene Guards

- **What users get:** Users choose Codex, Claude, Antigravity/Gemini (or compatible future agents) using either their subscription or an API key, and get identical Shiftwork autonomy, permissions, streaming progress, and session recovery—no "weak agent for API keys vs. strong agent for subscriptions" gap.
- **Why this design:** Maintaining a separate TypeScript loop (e.g., Pi Agent) for API keys while streaming vendor CLIs for subscriptions creates prompt/behavior divergence and double maintenance. Speaking **ACP** natively across all vendor runtimes gives Shiftwork best-in-class coding agents everywhere, keeps local consumer subscriptions compliant on the user's paired runner, and makes future engines plug-and-play.

<details>
<summary>Backend Agent Guide — ACP Client Host, Runtime Routing, Session Resume & Process Hygiene (Non-Strict References)</summary>

> **Exploration Rule:** Explore `runner/src/` (`worker.mjs`, `providers.mjs`), `backend/agent-adapter/`, `backend/control-plane/` (`RunService`, `ServerRunExecutor`, `RunDispatcher`, `RunStreamService`), `backend/domain/` (`RuntimeCapabilities`, `AgentSettings`, `RunnerProtocol`), and upstream ACP SDK/specs (`@agentclientprotocol/sdk`, `@agentclientprotocol/codex-acp`, `@agentclientprotocol/claude-agent-acp`, `agy acp` / `gemini --acp`).

- **What to Implement:**
  1. **Unified ACP Host Client (in `runner/` and server execution path where applicable):** Spawn the configured ACP agent inside Phase 1's isolated `git worktree` and `0o700` credential sandbox:
     - Codex (`@agentclientprotocol/codex-acp` or `codex app-server`): wire `CODEX_API_KEY` / `OPENAI_API_KEY` for API-key runs, or isolated `$CODEX_HOME/auth.json` for ChatGPT/SIWC subscriptions.
     - Claude (`@agentclientprotocol/claude-agent-acp`): wire `ANTHROPIC_API_KEY` for API keys, or isolated local Claude Code OAuth on the paired local runner.
     - Antigravity / Gemini (`agy acp` / `gemini --acp`): wire `GEMINI_API_KEY` for API keys, or isolated local Google OAuth on the paired local runner.
     - Keep adapter registration data-driven/extensible so future ACP targets (`hermes acp`, `openclaw acp`, `opencode acp`) drop cleanly into the same registry.
  2. **Provider ToS Guardrails:** Enforce routing checks so consumer Claude/Antigravity OAuth runs only target paired local runners (`AI-CONNECTIONS.md`), while API keys and OpenAI SIWC can run locally or server-side.
  3. **Process-Group & Payload Safety:** Spawn child processes in detached process groups (`PGID`) so timeout/cancellation terminates entire build/test subtrees without orphaned processes; never pass huge prompts on CLI argv (`E2BIG`)—stream cleanly over ACP JSON-RPC stdio; enforce prompt **prefix-cache discipline** (keep system rules & immutable prefix static; append volatile workspace updates at the end).
  4. **Session Continuity (`session/resume` + Git Checkpoints):** Prefer ACP `session/resume` over heavy `session/load` replay where supported, combined with lightweight Git tree checkpoints so runs survive runner restarts cleanly.
- **Verification Focus:** Adapter contract tests across mocked/real ACP stdio streams verifying init -> prompt -> tool permission callbacks -> incremental event mapping -> clean PGID cancel, plus provider routing ToS guard tests.

</details>

<details>
<summary>Frontend Agent Guide — Unified Runtime Selector & ACP Execution Status (Non-Strict References)</summary>

> **Exploration Rule:** Inspect agent settings, runtime selector controls, and run streaming UI in `ui/`.

- **What to Implement:**
  1. Unify agent runtime selection UX so users pick provider/engine + auth connection (API key vs. paired local subscription) cleanly without confusing technical differences like "TS Core vs. Raw CLI".
  2. Show live run lifecycle states cleanly (*Connecting runtime*, *Thinking*, *Editing workspace*, *Running command*, *Awaiting approval*, *Resuming session*).
  3. Surface clear remediation cards when a paired local runner is offline for a local-subscription agent.

</details>

---

## Feature 2.2: `shiftwork-mcp` Bridge & Capability-Scoped Tool Governance

- **What users get:** No matter which coding agent a user runs, the agent automatically understands Shiftwork company context: it can report structured progress, update subtasks, request human approval before risky actions, and safely call personal tools (like scoped Gmail read-only via existing Phase 2 tokens) under Shiftwork's permissions.
- **Why this design:** ACP standardizes the chat/file/terminal channel, **not** Shiftwork's business tools. Delivering company tools through one standard **MCP server (`shiftwork-mcp`)** attached to every ACP session keeps Shiftwork's governance, capability bitmasks (`D-129`), and audit trail unified across every vendor without re-writing custom tool schemas per agent.

<details>
<summary>Backend Agent Guide — `shiftwork-mcp` Server & Capability-Verified Tool Calls (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `backend/tool-adapter/`, `backend/control-plane/` capability token & approval services (`D-129`), `AgentRuntimeAdapter.ToolPermission`, and `runner/src/`.

- **What to Implement:**
  1. Stand up `shiftwork-mcp` (invocable as a scoped stdio MCP bridge passed into ACP `session/new` / `mcpServers` config, backed by authenticated control-plane tool endpoints + short-lived HMAC capability tokens).
  2. Expose essential governed Shiftwork tools first:
     - `shiftwork_task_status` / `shiftwork_create_subtask`
     - `shiftwork_request_approval` (pauses run cleanly until human approves/rejects)
     - `shiftwork_publish_artifact`
     - `shiftwork_spill_read` (covered in Feature 2.3)
     - Existing capability-scoped personal tools (e.g., Gmail read-only where `(company_id, owner_user_id, agent_id)` grant permits it, enforcing `D-129` bitmask).
  3. Intercept ACP `session/request_permission` callbacks inside Shiftwork's permission policy: auto-allow safe workspace-scoped operations permitted by the agent's policy, block unsafe host escape paths outside the assigned `git worktree`, and route sensitive operations through Shiftwork approval gates.
- **Verification Focus:** End-to-end tool call tests verifying capability-denied calls fail deterministically, worktree path escape attempts are rejected, and approval-gated calls pause and resume cleanly.

</details>

<details>
<summary>Frontend Agent Guide — Approval Cards & Scoped Tool Activity (Non-Strict References)</summary>

> **Exploration Rule:** Check live run trace, tool call badges, and approval UI in `ui/`.

- **What to Implement:**
  1. Render Shiftwork MCP tool invocations clearly in the run timeline (distinguishing workspace actions, Shiftwork governance actions, approval requests, and connected personal tool reads).
  2. When a run triggers `shiftwork_request_approval` or an ACP permission escalation, show an immediate inline Approve / Reject card with the plain-English action summary and consequences.

</details>

---

## Feature 2.3: Large-Output Spill-Store & Normalized Live Event Stream

- **What users get:** Long test suites, build logs, or multi-megabyte scrapes never blow up agent memory, freeze the browser tab, or truncate silently—the agent receives a crisp summary with exact search/slice access to the full log, and users can inspect full outputs on demand.
- **Why this design:** ACP terminal output caps bytes cleanly via `outputByteLimit`, raw `stdio` lacks backpressure, and storing 100 MB traces directly in database event rows or model prompts causes "Context Rot" and DB lag. Offloading oversized outputs to Shiftwork's storage layer (inspired by DeepSeek Harness Spill-Store) preserves every byte while keeping prompts and live UI snappy.

<details>
<summary>Backend Agent Guide — Spill-Store Pipeline, Compact Summaries & Lean Run Events (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `StorageService` / `LocalDiskStorageService`, `PostgresTaskRunRepository`, `RunStreamController`, `RunStreamService`, and `RunService`.

- **What to Implement:**
  1. Add a **Spill-Store threshold filter** (e.g., inline cap around `4 KB` / configurable line threshold) in the harness event/tool-output pipeline:
     - Small outputs stay inline for fast reading.
     - Oversized stdout/stderr/file-search payloads stream directly to company/run storage objects via `StorageService` (with `spill_id`, `byte_size`, `line_count`, head/tail preview, and SHA/content hash), returning a concise bounded summary + `spill_id` locator to the ACP agent.
  2. Provide `shiftwork_spill_read` (offset/line-range + regex/grep filtering, bounded slice size) inside `shiftwork-mcp` so the agent inspects only the relevant error lines when needed (SWE-agent ACI principle).
  3. Normalize ACP `session/update` notifications into Shiftwork's `RunStreamService` SSE/DB events so `run_events` stays compact and queryable without multi-megabyte JSON blobs.
  4. Expose an authenticated backend endpoint to fetch paged/chunked spill artifacts for the UI inspector.
- **Verification Focus:** Stress test feeding >10 MB noisy stdout through a tool run; verify Postgres `run_events` stays bounded, the returned model summary stays under cap, and `shiftwork_spill_read` retrieves targeted middle/tail line ranges accurately.

</details>

<details>
<summary>Frontend Agent Guide — Scannable Step Timeline & On-Demand Log Drawer (Non-Strict References)</summary>

> **Exploration Rule:** Check run detail timeline, virtualized/scrollable log drawers, and SSE event consumers in `ui/`.

- **What to Implement:**
  1. Group noisy raw ACP chunks into clean, scannable step cards (Thinking / Planning / File Edits / Commands / Tool Calls) instead of dumping walls of unreadable JSON.
  2. When a step has spilled large output, show the compact summary inline with a **"View full log (X MB)"** action that lazy-loads chunks on demand so the browser never freezes on 100 MB traces.

</details>

---

## Phase 2 Exit Criteria

- A user can execute a coding task in Shiftwork using both an API-key configuration and a local paired subscription via the exact same ACP + `shiftwork-mcp` path.
- Worktree escape attempts or unauthorized MCP tool calls are blocked deterministically.
- A simulated noisy build producing >10 MB of terminal output spills cleanly to storage while the UI stays smooth and the agent can inspect exact error lines via `shiftwork_spill_read`.

## Phase 2 frontend checkpoint

- Agent Runtime separates provider selection from authentication and groups connections by API key, paired local subscription, or cloud subscription. Offline paired devices show recovery steps.
- Run Detail and Active Run group the existing tool events into readable steps. Run Detail can replay completed-run activity on demand. Pending decisions for the displayed run can be approved or rejected inline through the existing approvals API.
- The frontend type check, build, 108 tests, and desktop and mobile Chrome fixtures passed. The fixtures covered runtime selection, offline remediation, a live tool trace, inline approval, and activity replay.
- Exit criteria remain open. The backend ACP host and MCP bridge, normalized step events, permission continuation, and spill log paging are required for the API-key and paired-subscription runs, permission denial, and the >10 MB output check.

---

## Phase 2 Coordination & Doubts

> **Workflow Rule:** Resolve every `OPEN` Phase 2 doubt here before closing Phase 2 or advancing to Phase 3. Mark resolved entries `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| P2-D01 | Frontend | Backend | Normalized ACP lifecycle and step events | COMPLETED |
| P2-D02 | Frontend | Backend | Spill references and authenticated log paging | COMPLETED |
| P2-D03 | Frontend | Backend | ACP permission approval and run continuation | COMPLETED |
| P2-D04 | Frontend | Backend | Runtime provider and engine selection | COMPLETED |

<details>
<summary>[COMPLETED] P2-D01 — Normalized ACP lifecycle and step events</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** The current run stream provides `run.started`, `run.status`, `run.delta`, `run.tool_call`, and `run.completed`. Tool calls carry a sequence, name, and summary. The browser uses these fields for live status, grouped tool activity, and replay.
- **Question:** Which event names and DTOs will represent connecting to the runtime, thinking, planning, editing, running a command, awaiting approval, and resuming? Please provide step IDs, update semantics, and replay and completion ordering.
- **Answer:**
  1. **Compatible SSE event names (`RunStreamService`):** Keep existing SSE event names (`run.started`, `run.status`, `run.delta`, `run.tool_call`, `run.completed`, `run.heartbeat`) so existing `ui/src/runStream.ts` subscribers require no breaking rename.
  2. **Lifecycle & runtime phases (`run.started`, `run.status`):** DB `"status"` events now emit SSE `run.status` (cursor-backed via `Last-Event-ID`) with `{ runId, sequence, status, runtimePhase?, stepId?, engineId?, approvalId?, summary? }`. Valid `AcpModels.RuntimePhase` values: `CONNECTING | THINKING | PLANNING | EDITING | RUNNING_COMMAND | CALLING_TOOL | AWAITING_APPROVAL | RESUMING | COMPLETED`. `run.started` also includes optional `runtimePhase` and `engineId`.
  3. **Grouped tool steps (`run.tool_call`):** Both DB `"tool_call"` and `"tool_result"` events emit SSE `run.tool_call` (cursor-backed) with `{ runId, sequence, toolName, summary, stepId?, category?, stepStatus?, spillId?, spillByteSize?, spillLineCount?, streamKind?, preview? }`. `stepStatus` (`AcpModels.StepStatus`: `PENDING | IN_PROGRESS | COMPLETED | FAILED | AWAITING_APPROVAL`) allows grouping updates sharing the same `stepId` (from ACP `toolCallId`).
  4. **Ordering & replay:** All events persist in monotonically sequenced order (`cursor = run_events.id`). On SSE reconnect with `Last-Event-ID`, missed `run.status`, `run.delta`, and `run.tool_call` events replay in sequence order; any buffered incomplete line tail flushes cleanly as `run.delta` right before `run.completed`.
- **Resolution Verified:** Implemented in [AcpModels.java](../../backend/domain/src/main/java/com/shiftwork/domain/AcpModels.java), [RunStreamService.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunStreamService.java), [AcpHostAdapter.java](../../backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpHostAdapter.java), and [acp-host.mjs](../../runner/src/acp-host.mjs); verified by unit and runner event-streaming tests.

</details>

<details>
<summary>[COMPLETED] P2-D02 — Spill references and authenticated log paging</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** The current run events provide no spill locator or paged log resource. The browser needs both before it can show a full-log action.
- **Question:** What are the event fields for spill ID, size, preview, and stream identity? Please share the company/run-scoped read route, continuation field, page limits, encoding, and HTTP errors for expired or unavailable logs.
- **Answer:**
  1. **SSE / tool fields:** When output exceeds the `4096`-byte (`4 KB`) inline cap, `run.tool_call` carries `spillId` (UUID), `spillByteSize` (`long`), `spillLineCount` (`int`), `streamKind` (`stdout | stderr | combined | tool_output`), and bounded redacted `preview` (`<= ~2 KB`, head + tail).
  2. **Authenticated read endpoints ([RunSpillController.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunSpillController.java)):**
     - `GET /api/companies/{companyId}/runs/{runId}/spills` (and `/api/runs/{runId}/spills`) -> `List<RunSpillSummary>`
     - `GET /api/companies/{companyId}/runs/{runId}/spills/{spillId}` (and `/api/runs/{runId}/spills/{spillId}`) supporting `?cursor=<lineOrOffset>`, `?startLine=<1-based>`, `?limit=<1..500, default 200>`, `?grep=<regex <=512 chars>`, `?byteOffset=<0-based>`, `?maxBytes=<1..65536, default 16384>`.
  3. **Response DTO (`AcpModels.RunSpillPage`):** `{ spillId, runId, companyId, streamKind, byteSize, lineCount, sha256, encoding: "utf-8", startOffset, endOffset, nextCursor, hasMore, content, matches }`. Pass `nextCursor` as `?cursor=...` to load the next slice (`null` when `!hasMore`). All secrets are redacted before storage.
  4. **HTTP error codes:** `400 INVALID_INPUT` (invalid cursor, negative offset, or invalid grep regex), `404` (missing spill or cross-company/cross-run access), `410 SPILL_EXPIRED` (past 30-day retention or blob missing from storage).
- **Resolution Verified:** Verified >10 MB payload offload, secret redaction, middle/tail paging, regex `grep`, `400`/`404`/`410` handling in [RunSpillServiceTest.java](../../backend/src/test/java/com/shiftwork/run/RunSpillServiceTest.java) and [Phase2AcpMcpAndSpillIntegrationTest.java](../../backend/src/test/java/com/shiftwork/integration/Phase2AcpMcpAndSpillIntegrationTest.java).

</details>

<details>
<summary>[COMPLETED] P2-D03 — ACP permission approval and run continuation</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** The browser currently displays pending approvals scoped by run ID while the run awaits approval. It uses the existing approval decision route and listens for run status changes.
- **Question:** Will MCP and ACP permission requests use the same approval record and decision endpoint? Please specify whether the event carries the approval ID, what fields contain the action and consequences, and whether approval continues the session in place or requeues the run. How should the browser display a rejection or expiry?
- **Answer:**
  1. **Unified approval record & endpoint:** Yes. Both ACP `session/request_permission` escalations (`POST /api/runner/runs/{runId}/approvals`) and `shiftwork-mcp` `shiftwork_request_approval` (`POST /api/mcp/tools/request-approval`) create standard rows in `shiftwork_work.approvals` (using `ApprovalActionKind.TOOL_PERMISSION` or `PUBLISH_DOC`/`CREATE_TASK`/`CREATE_SUBTASKS`) and are decided via the existing `POST /api/approvals/{approvalId}/decide` / `POST /api/companies/{companyId}/approvals/{approvalId}/decide` route.
  2. **Payload & SSE notification:** When a run pauses for permission, `task_runs` sets `status = 'AWAITING_APPROVAL'`, `runtime_phase = 'AWAITING_APPROVAL'`, and `pending_approval_id`, and emits `run.status` with `{ status: "AWAITING_APPROVAL", runtimePhase: "AWAITING_APPROVAL", approvalId, summary }`. `ApprovalRequest` exposes `actionKind`, `summary`, `payloadDiffJson` (ACP `toolCall`, command/path, consequences, and option IDs), `riskTier`, and nullable `acpSelectedOptionId`. `DecideApprovalRequest` accepts optional `selectedOptionId`.
  3. **Continuation vs requeue:** On `APPROVED`: if `acp_approval_in_place = true` (active ACP `session/request_permission`), SQL returns `task_runs` directly to `RUNNING` (`runtime_phase = 'RESUMING'`) with an extended lease while the host polls `GET /api/runner/runs/{runId}/approvals/{approvalId}` and resumes the ACP session in place; if `inPlace = false`, the run requeues (`QUEUED` / `AWAITING_LOCAL_RUNNER`) with stored `acpSessionId` for `session/resume`.
  4. **Rejection / expiry:** On `REJECTED` (or `EXPIRED`), `task_runs` transitions to `CANCELLED`, listeners emit terminal cancellation, and the host aborts the ACP turn via `session/cancel`; render the run's `CANCELLED` status with `"Rejected in approvals inbox"` from the approval card.
- **Resolution Verified:** Verified PostgreSQL state machine (`AWAITING_APPROVAL -> RUNNING` on in-place approval and `CANCELLED` on rejection) and runner polling in [Phase2AcpMcpAndSpillIntegrationTest.java](../../backend/src/test/java/com/shiftwork/integration/Phase2AcpMcpAndSpillIntegrationTest.java) and [acp-mcp.test.mjs](../../runner/test/acp-mcp.test.mjs).

</details>

<details>
<summary>[COMPLETED] P2-D04 — Runtime provider and engine selection</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** Agent settings currently persist provider, model, and connection. The browser uses existing provider labels and groups connections by authentication.
- **Question:** Will provider alone choose the ACP engine, or does the frontend need an engine ID and availability from a runtime catalog or capabilities response? Please confirm supported combinations for API keys, paired subscriptions, and Cloud SIWC and the states for an offline runner or unavailable engine.
- **Answer:**
  1. **Optional explicit `engineId` + catalog endpoints:** Agent settings now include optional nullable `engineId` (`AgentSettings.engineId`, defaulting automatically from `provider` when omitted: `OPENAI -> codex-acp`, `ANTHROPIC -> claude-agent-acp`, `GEMINI -> agy-acp`). The ordered engine catalog is returned by `GET /api/me/connections/engines`, `GET /api/companies/{companyId}/runtime/engines`, and inside `GET /api/me/connections/capabilities` (`engines: RuntimeEngineDescriptor[]`).
  2. **Catalog item shape (`RuntimeEngineDescriptor`):** `{ engineId, displayName, provider, supportedAuthKinds, availableOnServer, requiresLocalRunner, supportsSessionResume, experimental }` (`codex-acp`, `claude-agent-acp`, `agy-acp`, plus `hermes-acp`, `openclaw-acp`, `opencode-acp` as extensible `experimental: true` entries).
  3. **Supported auth/runner combinations & ToS guardrails (`D-124`):**
     - `SERVER_API_KEY` & `LOCAL_API_KEY`: supported on `codex-acp`, `claude-agent-acp`, `agy-acp` (and OpenAI-compatible experimental engines).
     - `CLOUD_SIWC_OAUTH`: supported on OpenAI (`codex-acp`).
     - `LOCAL_CHATGPT_SUBSCRIPTION`: supported on paired local runners (`codex-acp` + experimental OpenAI engines).
     - `LOCAL_CLAUDE_SUBSCRIPTION` (`claude-agent-acp`) & `LOCAL_ANTIGRAVITY_SUBSCRIPTION` (`agy-acp`): permitted on paired local runners (`runnerId != null` via `POST /api/me/connections`) and **blocked from server-side cloud OAuth transport** outside explicit local-dev mode (`POLICY_OR_TIER_BLOCKED`). When an offline paired runner is targeted, runs wait as `AWAITING_LOCAL_RUNNER` with `failureKind = RUNNER_OFFLINE` (`LOCAL_CLI_MISSING` / `CAPABILITY_UNSUPPORTED` when engine binary is missing on host).
- **Resolution Verified:** Verified deterministic catalog ordering, `Agent.engineId` persistence, paired-runner `LOCAL_CLAUDE_SUBSCRIPTION` binding & claiming, and ToS guardrail enforcement in [Phase2AcpMcpAndSpillIntegrationTest.java](../../backend/src/test/java/com/shiftwork/integration/Phase2AcpMcpAndSpillIntegrationTest.java) and [AcpHostAdapterTest.java](../../backend/src/test/java/com/shiftwork/adapter/acp/AcpHostAdapterTest.java).

</details>

<details>
<summary>How to Log & Resolve Phase 2 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P2-D01 — Short one-line summary of the question</summary>

- **Raised By:** Backend Agent / Frontend Agent
- **Ask Whom:** Frontend Agent / Backend Agent / Human
- **Context:** Brief description of the interface or UX ambiguity.
- **Question:** Exact decision or schema detail needed.
- **Answer:** *(Filled by the asked party)*
- **Resolution Verified:** *(Filled when marked COMPLETED)*

</details>
```

</details>

---

## My Work

<details>
<summary>Backend Agent — Phase 2 Universal ACP, shiftwork-mcp & Large-Output Spill-Store Implementation Review</summary>

### 1. Summary of Work Done
- **Flyway Migration & Domain/Database Models ([V20__universal_acp_mcp_and_spill_store.sql](../../backend/database/src/main/resources/db/migration/V20__universal_acp_mcp_and_spill_store.sql)):**
  - Created `shiftwork_work.run_spills`, added nullable `engine_id` to `shiftwork_agent.agents`, added ACP lifecycle/continuation columns on `shiftwork_work.task_runs` (`acp_engine_id`, `acp_session_id`, `runtime_phase`, `pending_approval_id`, `acp_approval_in_place`), extended `approvals_action_kind_check` with `'TOOL_PERMISSION'`, and added `acp_permission_request_id` / `acp_selected_option_id` to `approvals`.
  - Added [AcpModels.java](../../backend/domain/src/main/java/com/shiftwork/domain/AcpModels.java), updated [AgentSettings.java](../../backend/domain/src/main/java/com/shiftwork/domain/AgentSettings.java), [TaskRun.java](../../backend/domain/src/main/java/com/shiftwork/domain/TaskRun.java), [ApprovalModels.java](../../backend/domain/src/main/java/com/shiftwork/domain/ApprovalModels.java), and [RunnerProtocol.java](../../backend/domain/src/main/java/com/shiftwork/domain/RunnerProtocol.java) (`AcpExecutionContext`) while preserving backward-compatible constructors.
  - Added [RunSpillRepository.java](../../backend/database/src/main/java/com/shiftwork/database/repository/RunSpillRepository.java), [PostgresRunSpillRepository.java](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresRunSpillRepository.java), registered `RunSpillRepository` -> `RunSpillService` in [DatabaseBoundaryTest.java](../../backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java), and updated [PostgresAgentRepository.java](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresAgentRepository.java), [PostgresApprovalRepository.java](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresApprovalRepository.java), and [PostgresTaskRunRepository.java](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java).
- **Universal ACP Host Engine & Permission Guardrails (`backend/agent-adapter`, `runner/src`):**
  - Built [AcpEngineRegistry.java](../../backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpEngineRegistry.java) & [acp-engines.mjs](../../runner/src/acp-engines.mjs) supporting `codex-acp`, `claude-agent-acp`, `agy-acp`, plus extensible `hermes-acp`, `openclaw-acp`, and `opencode-acp` entries, with Provider ToS guardrails (`D-124`) blocking consumer OAuth subscription transport on non-local-dev servers.
  - Built [AcpJsonRpcClient.java](../../backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpJsonRpcClient.java), [AcpHostAdapter.java](../../backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpHostAdapter.java), [ProcessUtils.java](../../backend/common/src/main/java/com/shiftwork/common/process/ProcessUtils.java) (`terminateProcessTree`), and [acp-host.mjs](../../runner/src/acp-host.mjs) (`detached: true` PGID `process.kill(-pid)` cleanup): bidirectional NDJSON JSON-RPC over stdio (immune to argv `E2BIG`), prefix-cache prompt ordering, `session/resume` continuity, and [AcpPermissionPolicy.java](../../backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpPermissionPolicy.java) auto-allowing safe worktree reads/edits, hard-blocking path escapes outside `worktreeRoot`, and escalating shell/sensitive actions through Shiftwork approvals.
  - Wired ACP routing into [ConnectionService.java](../../backend/control-plane/src/main/java/com/shiftwork/connection/ConnectionService.java), [ConnectionController.java](../../backend/control-plane/src/main/java/com/shiftwork/connection/ConnectionController.java), [RunService.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunService.java), [RunnerRunController.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunnerRunController.java), [ApprovalController.java](../../backend/control-plane/src/main/java/com/shiftwork/governance/ApprovalController.java), [ApprovalService.java](../../backend/control-plane/src/main/java/com/shiftwork/governance/ApprovalService.java), [providers.mjs](../../runner/src/providers.mjs), and [worker.mjs](../../runner/src/worker.mjs).
- **`shiftwork-mcp` Stdio Server & Capability-Verified Control-Plane Bridge (`D-129`):**
  - Created [shiftwork-mcp.mjs](../../runner/src/shiftwork-mcp.mjs) exposing `shiftwork_task_status`, `shiftwork_create_subtask`, `shiftwork_request_approval`, `shiftwork_publish_artifact`, `shiftwork_spill_read`, and `gmail_search_recent`.
  - Created [McpBridgeService.java](../../backend/control-plane/src/main/java/com/shiftwork/mcp/McpBridgeService.java), [McpBridgeController.java](../../backend/control-plane/src/main/java/com/shiftwork/mcp/McpBridgeController.java), extended [AgentToolSecurityConfiguration.java](../../backend/control-plane/src/main/java/com/shiftwork/security/AgentToolSecurityConfiguration.java) for `/api/mcp/**`, added `DocumentService.createForAgentRun` ([DocumentService.java](../../backend/control-plane/src/main/java/com/shiftwork/doc/DocumentService.java)), and added `ToolGrantService.findFirstGrantedConnectionId` ([ToolGrantService.java](../../backend/control-plane/src/main/java/com/shiftwork/tools/ToolGrantService.java)).
- **Large-Output Spill-Store & Normalized Live SSE Events:**
  - Extended [StorageService.java](../../backend/control-plane/src/main/java/com/shiftwork/storage/StorageService.java) & [LocalDiskStorageService.java](../../backend/control-plane/src/main/java/com/shiftwork/storage/LocalDiskStorageService.java) with streaming line-range slicing (`BufferedReader` + regex grep) and seekable byte-range slicing (`SeekableByteChannel`).
  - Built [RunSpillService.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunSpillService.java) & [RunSpillController.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunSpillController.java) (4 KB inline cap, secret redaction before write, SHA-256 checksum, bounded head/tail preview, `400`/`404`/`410 SPILL_EXPIRED`).
  - Enhanced [RunStreamService.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunStreamService.java) to normalize `"status"` -> `run.status` (`runtimePhase`, `approvalId`) and `"tool_call"`/`"tool_result"` -> `run.tool_call` (`stepId`, `category`, `stepStatus`, `spillId`, `spillByteSize`, `spillLineCount`, `preview`).

### 2. Design Rationale & Choices Considered
- **Separate `/api/mcp/**` Security-Matched Inside Existing `AgentToolSecurityConfiguration` vs Unauthenticated Localhost Proxy:** Reused Shiftwork's `AgentCapabilityTokenAuthenticationFilter` (`ROLE_SHIFTWORK_AGENT_TOOL`, short-lived HMAC capability tokens) so every MCP tool call is cryptographically bound to `(runId, companyId, ownerUserId, agentId)` without relaxing Spring Security fail-closed rules.
- **Keep Existing SSE Event Names (`run.tool_call`, `run.status`, `run.delta`) with Additive Fields vs Inventing Brand-New SSE Event Types:** `ui/src/runStream.ts` filters strictly on known event names; enriching `run.tool_call` and `run.status` preserves 100% UI compatibility (`P2-D01`) while delivering step grouping and spill pointers cleanly.
- **Hybrid In-Place + Requeue Approval Continuation:** Active ACP `session/request_permission` pauses inline (`acp_approval_in_place = true`, returning `AWAITING_APPROVAL -> RUNNING` / `RESUMING`) so local CLI process context is not lost, whereas disconnected/async approvals fall back cleanly to requeue + `session/resume` (`acp_session_id`).
- **Dual Fallback in Runner (`providers.mjs`):** Activates ACP host when `run.acp.engineId` is set and an engine binary or explicit override is present, keeping non-ACP `LOCAL_API_KEY` / legacy Codex execution paths working cleanly where binaries aren't installed yet.

### 3. Issues Encountered & Fixes Applied During Implementation & Testing
1. **Non-Deterministic `AcpEngineRegistry.catalog()` Ordering:** Initial `Map.copyOf(LinkedHashMap)` shuffled engine order across JVMs, failing deterministic catalog ordering assertions. **Fix:** Separated `ORDERED_ENGINES` (`List.copyOf`) alongside the lookup map.
2. **Paired Runner Blocked from Creating & Claiming Claude/Antigravity Subscriptions:** `ConnectionService.create` previously rejected `LOCAL_CLAUDE_SUBSCRIPTION` and `LOCAL_ANTIGRAVITY_SUBSCRIPTION` unconditionally (`422 UNSUPPORTED_CONNECTION_MODE`), and `PostgresTaskRunRepository.claimOne` hardcoded `r.auth_kind in ('LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY')`. **Fix:** Allowed paired-runner subscription bindings (`runnerId != null`) in `ConnectionService.create` and included all three `LOCAL_*_SUBSCRIPTION` kinds + `LOCAL_API_KEY` in `claimOne` (still gated on `runner.supported_providers` & `supportedAuthKinds`).
3. **Subtask Self-Delegation Cycle (`409 DELEGATION_CYCLE`):** Defaulting `assignedAgentId` to `principal.agentId()` when omitted on `shiftwork_create_subtask` violated `AgentTaskToolService`'s open-ancestor anti-cycle guard. **Fix:** Left `assignedAgentId` nullable in `McpBridgeService.createSubtask`.
4. **Java Ternary Unboxing NPE on `maxResults`:** `input == null ? 5 : input.maxResults()` unboxed `null` `Integer` to `int` in `McpBridgeController.gmailSearch`, returning `500` instead of `403 TOOL_ACCESS_DENIED`. **Fix:** Kept boxed `Integer` cleanly (`input == null ? null : input.maxResults()`).
5. **Mockito 4-arg vs 5-arg `ApprovalRepository.decide` Default Method Trap:** `CostBudgetAndApprovalTest` mocked `ApprovalRepository` and stubbed the 4-arg `decide`, which Mockito bypassed when calling the 5-arg default method. **Fix:** Invoked 4-arg `repo.decide` whenever `selectedOptionId` is blank while still routing Postgres 4-arg calls to 5-arg with default option IDs.
6. **Sandbox Env Stripping Verified by Test Failure:** `acp-mcp.test.mjs` initially passed test control via a custom env var (`TEST_MODE`), which `extractSafeBaseEnv` scrubbed cleanly — moved the test trigger into the JSON-RPC prompt body to verify scrubbed env behavior and PGID grandchild cleanup cleanly.

### 4. Verification Summary (Observed After Final Code Edit)
- `cd backend && JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./gradlew test integrationTest`:
  - `test`: **91** tests across **42** suites — **0** failures, **0** errors, **0** skips (including [AcpHostAdapterTest.java](../../backend/src/test/java/com/shiftwork/adapter/acp/AcpHostAdapterTest.java), [RunSpillServiceTest.java](../../backend/src/test/java/com/shiftwork/run/RunSpillServiceTest.java), [McpBridgeServiceTest.java](../../backend/src/test/java/com/shiftwork/mcp/McpBridgeServiceTest.java), [CostBudgetAndApprovalTest.java](../../backend/src/test/java/com/shiftwork/governance/CostBudgetAndApprovalTest.java), and [DatabaseBoundaryTest.java](../../backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java)).
  - `integrationTest` (Docker Testcontainers PostgreSQL 17.12): **38** tests across **10** suites — **0** failures, **0** errors, **0** skips (including [Phase2AcpMcpAndSpillIntegrationTest.java](../../backend/src/test/java/com/shiftwork/integration/Phase2AcpMcpAndSpillIntegrationTest.java)).
- `npm --prefix runner test`: **14** tests — **14** passed, **0** failed, **0** skipped (including [acp-mcp.test.mjs](../../runner/test/acp-mcp.test.mjs) covering `shiftwork-mcp` stdio JSON-RPC, out-of-worktree denial, >4 KB spill upload, in-place permission escalation, `session/resume`, and detached PGID grandchild termination).
- `git diff --check`: passed with 0 formatting/whitespace issues.

### 5. Master Review Follow-Up (`B-01`–`B-13` & Cross-Team Alignment)
All Critical, High, Medium, and Low Backend/Runner findings in [master_review.md](master_review.md) (`B-01`–`B-13`) plus Frontend's coordination asks (`REV-C01`–`REV-C05`) were verified against source and resolved:
- **`B-01` / `B-04` / `B-12` (Runner Sandbox, CLI Staging, Claude/Antigravity Detection & `helper.mjs`):** Fixed `createRunSandbox({ authKind, sourceEnv, authorizedOverrides })` call signature and `CODEX_API_KEY` handling in [acp-host.mjs](../../runner/src/acp-host.mjs); added `LOCAL_CLAUDE_SUBSCRIPTION` & `LOCAL_ANTIGRAVITY_SUBSCRIPTION` credential staging in [sandbox.mjs](../../runner/src/sandbox.mjs); added Claude/Antigravity/ACP engine detection in [providers.mjs](../../runner/src/providers.mjs) (`resolveInstalledBinary` via `env.PATH`); and forwarded `{ cwd, client, onEvent }` in [helper.mjs](../../runner/src/helper.mjs).
- **`B-02` (Unify Server Runs on `AcpHostAdapter` + `shiftwork-mcp`):** Registered `AcpHostAdapter` in [AdapterConfiguration.java](../../backend/control-plane/src/main/java/com/shiftwork/config/AdapterConfiguration.java) and wired it into [ServerRunExecutor.java](../../backend/control-plane/src/main/java/com/shiftwork/run/ServerRunExecutor.java) with worktree paths, `shiftwork-mcp` capability tokens, `RunSpillService`, `session/resume`, inline `AWAITING_APPROVAL` polling, and cancellation tree termination.
- **`B-03` (Runner Git Bundle Push-Back & Ephemeral Worktree Cleanup):** Added dirty-worktree auto-commit (excluding `.env*`, `*.key`, `*.pem`, `*.p12`), `POST /api/runner/runs/{runId}/workspace/bundle`, `GitExecutionWorkspaceManager.importRunBundle`, runner `createRunBundle` + pre-complete upload in [worker.mjs](../../runner/src/worker.mjs), and immediate removal of completed server `worktreeDir` directories while preserving `refs/heads/shiftwork/run/<runId>`.
- **`B-05` / `B-06` (ToS Split Flags, Starvation Fix & `AWAITING_APPROVAL` Concurrency):** Split `localChatGpt` vs `localCli` server claim flags, unified `RunService.resolveExecutionRoute` across `startInternal`, `smokeTest`, `redispatch`, and `createChatRun`, excluded saturated companies (`not (company_id = any(cast(? as uuid[])))`) in `claimOne`/`claimOneServerRun`, and counted `(status = 'RUNNING' or (status = 'AWAITING_APPROVAL' and acp_approval_in_place))` across company/agent concurrency checks.
- **`B-07` / `B-08` (Approvals Lifecycle, `PUBLISH_DOC` Execution, `workspace_state` Separation & Sequence Allocation):** Reserved `workspace_state = 'FAILED'` strictly for provisioning failures, set rejected approvals to `PRUNED`, accepted late usage metrics & runner events during `AWAITING_APPROVAL`, wired `PUBLISH_DOC` approvals to `DocumentService.createForAgentRun`, allocated server status sequences in `>= 1,000,000,000`, replaced hardcoded `sequence: 1` in `worker.mjs`, emitted `tool_result` (`FAILED`) fallback if spill upload fails, added `GET /api/companies/{companyId}/approvals/{approvalId}`, redaction on stored approval payloads, and `selectedOptionId` validation against recorded options (`422`).
- **`B-09` / `B-10` / `B-11` / `B-13` (Path Policy, Streaming >16 MB Spills & Bounds, Token TTL, Robustness):** Hardened `AcpPermissionPolicy` & `acp-engines.mjs` (`file`, `uri`/`file://`, `.git/**`, `.env*`, missing read/edit path escalation, agent write policy), added `/api/runner/runs/{runId}/spills/stream` + 30s/60s runner upload timeouts + 16 KiB line / 256 KiB page grep bounds in `LocalDiskStorageService`, extended MCP capability token TTL (`>= max(900, timeout + grace + 600)`s), preserved `payload.acp` in `appendContextToQueuedTaskRun`, and used surrogate-safe truncation.
- **Post-Review Verification (Observed After Final Code Edit):**
  - `cd backend && ./gradlew test --rerun-tasks`: **92** unit/ArchUnit tests across **42** suites — **0** failures, **0** errors, **0** skips.
  - `cd backend && ./gradlew integrationTest` (run across the **7** harness/runtime/auth/chat/baseline PostgreSQL suites cleanly in two Gradle worker batches due to 11-context worker memory limits): **34** tests (**31** across `AcceptanceAndRaceIntegrationTest`, `ChatAndToolIsolationIntegrationTest`, `ChatGptAuthIntegrationTest`, `Phase1WorkspaceAndSandboxIntegrationTest`, and `ShiftworkApplicationTests`; plus **2** in `Phase2AcpMcpAndSpillIntegrationTest` and **1** in `Phase2ServerAcpEndToEndIntegrationTest`) — **0** failures, **0** errors, **0** skips.
  - `npm --prefix runner test`: **17** tests — **17** passed, **0** failed, **0** skipped.

</details>

## My work

<details>
<summary>Frontend Agent</summary>

### Scope and implementation

- **Agent Runtime.** Split runtime provider from authentication. Pinned connections are filtered to the selected provider and grouped into API keys, paired local subscriptions, and cloud subscriptions. The save still uses the existing provider, auth kind, and connection override fields. An offline connection card identifies the paired device when available, explains how to start the runner, and links to Local Runners. Run details use the same actionable wording for an offline runner. [AgentRuntimeTab.tsx](../../ui/src/AgentRuntimeTab.tsx), [connectionPresentation.ts](../../ui/src/connectionPresentation.ts), [TaskWorkspace.tsx](../../ui/src/TaskWorkspace.tsx)
- **Run activity.** Reused the company-scoped run SSE stream in Active Run and Run Detail. The UI groups adjacent tool calls into workspace reads, edits, commands, Shiftwork tools, approval requests, or connected Gmail reads. Unknown tools keep a generic label. Output remains visible in a scrollable area. Live runs keep their subscription open through completion so the browser can receive the last event page. Completed runs offer **Load run activity**, which starts replay only when requested. [RunLiveActivity.tsx](../../ui/src/RunLiveActivity.tsx), [runStream.ts](../../ui/src/runStream.ts), [styles.css](../../ui/src/styles.css)
- **Inline approvals.** While the run awaits approval, the UI reads pending approvals through the existing company approvals API and filters by the current run ID. Cards show the action, risk label, summary, and decision consequence without rendering the raw payload. The UI confirms the choice, uses the existing decision endpoint, and removes a successfully decided request. An empty list is checked again when the run is still awaiting its first approval, to accommodate the status appearing before the request. [RunApprovals.tsx](../../ui/src/RunApprovals.tsx), [api.ts](../../ui/src/api.ts)

### Choices, issues, and resolutions

- I kept provider labels from the current API instead of introducing a separate ACP engine value. The backend contract did not yet specify how a provider selects an engine or which engines are available on a given runner. That decision is tracked in P2-D04.
- Current SSE events contain run status, text, and tool names and summaries. Grouping uses that evidence and does not infer thinking, planning, or session resumption from text. Completed activity replay uses the existing stream. Full-log paging needs a spill locator and an authenticated read endpoint. P2-D01 and P2-D02 record the exact contracts needed.
- Inline decisions use the current approval API and its run behavior. P2-D03 tracks how MCP and ACP permission requests will identify their approval, resume or reject the session, and report expiry. Backend and runner code were outside this frontend pass.
- The first type check caught an unsupported Testing Library option in a new assertion. I removed it and reran the build. Chrome's loopback fixture needed sandbox approval, and its initial connection selector needed to target the grouped select. The corrected fixture passed at both sizes. Screenshot review also caught excess spacing between step cards, which I tightened and rechecked.

### Verification and review

- The frontend type check, build, and all 108 tests passed. The new tests cover saving a selected provider and connection, showing offline recovery, grouping legacy tool events, and limiting inline decisions to pending requests for the displayed run. [AgentRuntimeTab.test.tsx](../../ui/src/AgentRuntimeTab.test.tsx), [AgentCostsAndStream.test.tsx](../../ui/src/AgentCostsAndStream.test.tsx)
- Chrome fixture checks passed at **1440×900** and **390×844** for authentication selection, offline guidance, live tool steps, inline approval, and on-demand replay. The tests specifically covered the rejection path and the browser fixture covered approval.
- **Review boundary.** This checkpoint verifies the browser against existing API shapes. Phase 2 sign-off still needs API-key and paired-subscription runs on the same ACP and MCP path, an end-to-end permission denial and continuation check, and an output spill over 10 MB with exact retrieval through both the tool and the browser inspector. P2-D01 through P2-D04 remain open.

### Master review follow-up

- The frontend now uses the V20 contracts for engine selection, paired Claude and Antigravity connections, ACP phases and updates by step ID, spill log paging, and permission option decisions. Runs wait for the final SSE result, and tests cover output and usage arriving after a terminal status. The 117 frontend tests, build, and desktop/mobile Chrome fixtures passed.
- P2-D01 through P2-D04 have backend answers and frontend fixture coverage. Real run verification and the open questions about approval display, decision lookup, and server-side search bounds remain in the review coordination section. [Master review coordination](master_review.md#agent-communication--cross-team-alignment-must-resolve-together)

</details>
