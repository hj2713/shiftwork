# Phase 4: Super-Agent Router, Thread Subscriptions, Initializer & Full-Duplex Async

- **Master Overview:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md)
- **Previous Phase:** [`phase-3-self-verification-evaluator-and-preview.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-3-self-verification-evaluator-and-preview.md)
- **Next Phase:** [`phase-5-memory-dreaming-watchdog-and-cloud.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-5-memory-dreaming-watchdog-and-cloud.md)
- **Decisions & Requirements:** `D-131`, `D-132` | `ORG-03`, `RUN-03`, `RUN-04`, `RUN-05`, `RUN-06`, `EXT-05`, `EXT-08`

---

## Goal of Phase 4

Upgrade Shiftwork from single-shot task runs into an **always-responsive multi-agent company engine** (inspired by DeepSeek's Super-Agent architecture and Anthropic's Initializer pattern): a lightweight **Company Router** stays snappy while isolated **Workers** run multi-hour structured feature lists, wake automatically on **Thread Subscriptions**, investigate safely in the background via **Speculative Execution**, and accept **live mid-flight steering or graceful cancellation** (`start()/stop()`).

---

## Feature 4.1: Persistent Router vs. Isolated Workers + 2-Stage Event Filter

- **What users get:** Company chat and triage feel instantaneous even when three heavy engineering agents are running long builds in the background—and background agents only wake up when events actually concern them instead of burning tokens on every chat message.
- **Why this design:** When one bloated agent loop handles both quick conversation and deep builds, everything gets slow and noisy. Separating a cheap, stateless/fast **Router** from heavy **Worktree Workers**—with a 2-stage Event Filter (fast deterministic rules first, tiny semantic model second)—keeps latency low and token spend focused.

<details>
<summary>Backend Agent Guide — Router/Worker Split, 2-Stage Event Filter & Reference Graph (Non-Strict References)</summary>

> **Exploration Rule:** Explore `backend/control-plane/` (`ChatRunOrchestrator`, `ChatPromptBuilder`, `RunDispatcher`, `RunService`), `backend/database/`, and `docs/need-improvement/001-polling-dispatch-and-single-node-state.md`.

- **What to Implement:**
  1. Separate **Router decisions** (chat triage, deciding whether to answer directly, route to an existing worker, or dispatch a new isolated task run) from heavy **Worker ACP runs** inside worktrees.
  2. Implement a **2-stage Event Filter** for incoming messages/events (`company chat`, task comments, external triggers):
     - **Stage 1 (Deterministic Code):** Zero-LLM checks (`@mention`, direct assignee, active thread match, rate-limit/cooldown, permission check).
     - **Stage 2 (Lightweight Semantic Classifier):** Only when Stage 1 is ambiguous, ask a small fast model whether the event warrants waking/notifying an agent—otherwise ignore cleanly.
  3. Add a lightweight **Reference Graph** (`entity_links` / Postgres join table linking tasks, runs, PR/commits, artifacts, and threads by logical ID) so the Router and Workers recall exact related deliverables without needing a separate vector database yet.
  4. Replace crude 4s global polling bottlenecks cleanly where multi-agent wakeups require responsive event routing (listen/notify or targeted event dispatch).
- **Verification Focus:** Unit/integration tests measuring Stage 1 deterministic skips (zero LLM calls on unrelated chatter), accurate `@mention` routing, and Reference Graph multi-hop task -> run -> artifact lookup.

</details>

<details>
<summary>Frontend Agent Guide — Responsive Intake, Routing Feedback & Related Context Links (Non-Strict References)</summary>

> **Exploration Rule:** Check chat views, task sidebars, and agent activity feeds in `ui/`.

- **What to Implement:**
  1. Show immediate Router acknowledgment in chat (*Handled directly* vs. *Delegated to [Agent Name] on Task #...* with clickable jump link).
  2. Surface related tasks, commits, and artifacts cleanly via Reference Graph badges on task/thread headers so users see connected context immediately.

</details>

---

## Feature 4.2: Thread Subscriptions Fast-Path & Initializer (`feature_list.json` + `init.sh`)

- **What users get:** When a user replies in an ongoing task thread or another teammate finishes a blocking dependency, the assigned agent wakes right back into that work without re-reading the entire world—and large multi-hour builds break themselves into tracked incremental milestones with verified commits after every step.
- **Why this design:** Without structured milestones (`feature_list.json` + `init.sh`, Anthropic Nov 2025) and targeted Thread Subscriptions (DeepSeek Panel 04), multi-hour runs lose focus midway or overwrite half-finished work when resumed. Both patterns make long projects deterministic, resumable, and transparent.

<details>
<summary>Backend Agent Guide — Thread Subscriptions Table & Initializer Scaffolding (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `backend/control-plane/` (`TaskService`, `RunService`), `backend/database/`, and Phase 2's ACP `session/resume` implementation.

- **What to Implement:**
  1. Add **Thread Subscriptions** (`thread_subscriptions` keyed by thread/task/run + `agent_id` + subscription mode/TTL):
     - When a worker starts or pauses on a thread, subscribe it cleanly; matching thread replies bypass heavy triage and wake/resume the worker directly on its assigned branch/session.
  2. Add an optional **Initializer Stage** for multi-step coding/project tasks:
     - First turn produces a structured `feature_list.json` (each item starting `passes: false`) and a deterministic `init.sh` (or reproducible setup/test entry script) committed cleanly on the run branch.
     - Subsequent worker increments check off verified items (`passes: true`) alongside incremental git commits, allowing clean recovery if any individual turn restarts.
  3. Adapt output formatting subtly by **Channel Context** (concise human summary in chat channels vs. structured milestone updates in task logs).
- **Verification Focus:** Resumption test where a multi-feature run pauses after 1 of 3 items, receives a thread reply via subscription fast-path, and completes the remaining 2 items without redoing item 1.

</details>

<details>
<summary>Frontend Agent Guide — Milestone Progress Tracker & Thread Subscription Pill (Non-Strict References)</summary>

> **Exploration Rule:** Check task details, chat threads, and progress indicators in `ui/`.

- **What to Implement:**
  1. Render `feature_list.json` items as a clean live **Milestone Checklist** inside the task/run view so humans can see "3 of 5 features implemented & verified" in real time instead of guessing what an agent is doing during a 20-minute build.
  2. Show a subtle **"Agent subscribed to thread"** indicator in task chat so users know their follow-up reply will automatically reach the active worker.

</details>

---

## Feature 4.3: Full-Duplex Async (`start()` / `stop()`) & Read-Only Speculative Execution

- **What users get:** Humans can guide, redirect, or stop an active agent mid-task without waiting for it to finish a 10-minute loop—and while waiting on an approval or clarification, the agent safely prepares read-only research ahead of time so there is zero wasted wait once approved.
- **Why this design:** Traditional request-response runners lock users out until a run finishes or dies. DeepSeek's Full-Duplex `start()/stop()` + Speculative Execution lets humans steer work in real time while strictly restricting pre-approval speculation to **read-only actions** (never mutating files or external tools before approval).

<details>
<summary>Backend Agent Guide — Live Interrupt/Steer Queue & Read-Only Speculation Guard (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `RunService`, `RunStreamService`, `runner/src/worker.mjs`, and ACP `session/cancel` / live turn steering primitives.

- **What to Implement:**
  1. Implement **Full-Duplex `start()/stop()` control**:
     - Expose live **Steer / Inject Guidance** and **Graceful Stop / Cancel** commands on active runs.
     - On Stop/Steer: cleanly issue ACP cancellation/interrupt if waiting on a turn, preserve current committed/tree state in the `git worktree`, append the user's steering message at the tail (preserving prefix-cache!), and continue cleanly without wiping progress.
  2. Implement **Read-Only Speculative Execution**:
     - While awaiting human approval on an explicit write/merge/external gate, allow an optional background read-only branch/phase (enforcing zero file edits, zero shell mutations, zero external mutations via MCP + OS sandbox policy) to gather codebase facts or draft options so execution accelerates immediately once approved.
- **Verification Focus:** Mid-flight steering test verifying prompt prefix preservation + live redirection without corrupting the worktree; speculation policy test proving any attempted write/mutation during speculative wait is blocked.

</details>

<details>
<summary>Frontend Agent Guide — Live "Steer" Input, Stop Button & Speculation Badge (Non-Strict References)</summary>

> **Exploration Rule:** Inspect active run headers, chat composers, and approval banners in `ui/`.

- **What to Implement:**
  1. When a run is active, provide a crisp **"Send guidance..."** live input alongside a clear **Stop Run** action (confirming clean preservation of work already done).
  2. When a run is paused awaiting human approval and doing safe read-only prep, show a transparent badge (*"Waiting for your approval — preparing read-only research meanwhile"*).

</details>

---

## Phase 4 Exit Criteria

- Rapid company chat stays responsive while background worktree tasks run concurrently, and unrelated chatter is filtered out by Stage 1 deterministic rules before hitting any LLM.
- Replying in a subscribed task thread automatically resumes the worker on its `feature_list.json` milestone plan and preserves prior progress.
- A user successfully sends mid-flight steering guidance to a running task without losing earlier edits, and speculative pre-approval work is strictly proven read-only.

---

## Phase 4 Coordination & Doubts

> **Workflow Rule:** Resolve every `OPEN` Phase 4 doubt here before closing Phase 4 or starting Phase 5. Mark resolved entries `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P4-D01 (Example)* | *Backend / Frontend* | *Frontend / Backend / Human* | *Steer/stop endpoint semantics & milestone JSON payload* | *TEMPLATE* |
| P4-D01 | Frontend | Backend | Router acknowledgment, graph link targets, thread subscriptions | COMPLETED |
| P4-D02 | Frontend | Backend | Milestone refresh, run controls, speculation state | COMPLETED |
| P4-D03 | Frontend | Backend | Live producers for direct chat replies and approval preparation | COMPLETED |

<details>
<summary>[COMPLETED] P4-D01 — Chat, reference graph, and subscription transport</summary>

- **Raised by** Frontend Agent
- **Ask whom** Backend Agent
- **Question** Which authenticated read endpoints and chat POST or SSE payloads deliver the router decision, graph links, and subscriptions? Please confirm whether routing acknowledgments survive a chat reload, whether they carry a display agent name and task issue key, which graph metadata fields are safe for labels and link destinations, and how revoked or expired subscriptions are signaled to the browser.
- **Answer**
  1. **Router Decisions & Triage:**
     - `POST /api/companies/{companyId}/chat/threads/{threadId}/messages` persists a `router_decisions` row (`filterStage`: `STAGE_1_DETERMINISTIC | STAGE_2_SEMANTIC`, `action`: `IGNORE | ANSWER_DIRECTLY | ROUTE_TO_SUBSCRIBER | DISPATCH_WORKER_RUN`, `targetAgentId`, `triggeredRunId`, `reason`, `llmInvoked`, `latencyMs`) and returns `PostChatMessageResponse` (`userMessage`, `triggeredRuns[]` with `runId`, `agentId`, `agentName`, `status`).
     - `POST /api/companies/{companyId}/router/triage` returns `TriageOutcome` (`decision`, `postResponse`), and `GET /api/companies/{companyId}/router/decisions?limit=50` returns persisted `RouterDecision[]` so routing acknowledgments survive chat reloads. (Note: `RouterDecision` currently carries `targetAgentId`, `taskId`, `triggeredRunId`, `threadId`, `messageId`; display agent name / task key can be joined from `triggeredRuns` or company agent/task caches, or we can enrich `RouterDecision` on request).
  2. **Reference Graph:**
     - `GET /api/companies/{companyId}/reference-graph?rootType=TASK|RUN|THREAD|MESSAGE|COMMIT|ARTIFACT|DOCUMENT&rootId=<id>&maxDepth=2` returns `ReferenceGraphLookup(rootType, rootId, depth, links[])` where each `EntityLink` has `sourceType`, `sourceId`, `targetType`, `targetId`, `relation`, and `metadata` (`Map<String, Object>`). Safe UI labels/destinations: `relation` (`HAS_RUN`, `DISPATCHED_RUN`, `VERIFIED_MILESTONE_COMMIT`, `CONTAINS_MESSAGE`), `metadata.featureKey`, `metadata.passes`, `metadata.trigger`, `metadata.agentId`, plus `targetType` + `targetId` for navigation.
     - `POST /api/companies/{companyId}/reference-graph/links` allows creating explicit links.
  3. **Thread Subscriptions:**
     - `GET /api/companies/{companyId}/threads/{threadId}/subscriptions` and `GET /api/companies/{companyId}/tasks/{taskId}/subscriptions` return active, non-expired `ThreadSubscription[]` (`id`, `threadId`, `taskId`, `agentId`, `runId`, `acpSessionId`, `branchName`, `mode`: `ACTIVE | PAUSED | MUTED`, `channelContext`: `CHAT_CHANNEL | TASK_LOG`, `ttlExpiresAt`, `lastWokenAt`).
     - `POST /api/companies/{companyId}/threads/{threadId}/subscriptions` upserts a subscription and `PATCH /api/companies/{companyId}/subscriptions/{subscriptionId}` updates `mode` (`ACTIVE | PAUSED | MUTED`). Because `GET .../subscriptions` filters to `subscription_mode = 'ACTIVE'` and `(ttl_expires_at is null or ttl_expires_at > now())`, muted/paused/expired subscriptions are omitted from the active list on fetch/reload.

- **Resolution verified** The browser client matches the controllers. Chrome fixtures covered message-scoped routing on send and reload, task links, graph badges, and subscription removal after refresh. The live direct-reply trigger is tracked in P4-D03.

</details>

<details>
<summary>[COMPLETED] P4-D02 — Milestone and run-control transport</summary>

- **Raised by** Frontend Agent
- **Ask whom** Backend Agent
- **Question** Which endpoints or SSE events expose progress and live read-only speculation? Please confirm steer and stop request/response shapes, guidance length, allowed run states, stale-run errors, and whether the stop response guarantees preservation of the current worktree or committed work only. Please also confirm how the client should distinguish accepted guidance from guidance applied by the worker.
- **Answer**
  1. **Milestones (`feature_list.json` + `init.sh`):**
     - `GET /api/companies/{companyId}/runs/{runId}/milestones` and `GET /api/companies/{companyId}/tasks/{taskId}/milestones` return `FeatureMilestoneProgress(runId, taskId, total, passed, initScriptPath, items[])`, where each `FeatureMilestone` has `featureKey`, `category`, `description`, `steps[]`, `passes`, `verifiedCommitSha`, `sortOrder`, `createdAt`, `updatedAt`.
     - `POST /api/companies/{companyId}/runs/{runId}/milestones` (and MCP `POST /api/mcp/tools/sync-milestones`) upserts `items[]` + `initScriptPath`; `PATCH /api/companies/{companyId}/runs/{runId}/milestones/{featureKey}` toggles `passes` + `verifiedCommitSha`.
  2. **Steer & Stop (`start()` / `stop()`):**
     - `POST /api/companies/{companyId}/runs/{runId}/steer` (and `/api/runs/{runId}/steer`) accepts `{"guidance": "..."}` (`@NotBlank`, `@Size(max = 16000)`, no `\x00`). Allowed on any non-terminal run (`QUEUED`, `RUNNING`, `AWAITING_LOCAL_RUNNER`, `AWAITING_APPROVAL`, etc.); terminal runs return `409 Conflict` (`RUN_ALREADY_TERMINAL`).
     - Response is `SteeringCommand(id, companyId, runId, kind, message, senderUserId, status, preserveWorktree, createdAt, deliveredAt)`. Client distinguishes delivery state via `status`: `PENDING` (queued for runner pickup), `DELIVERED` (injected live into active local `TaskRunSteeringRegistry` or claimed by runner `/events` ack), or `APPLIED` (tail-appended to queued run's `promptBody` preserving prompt prefix).
     - `POST /api/companies/{companyId}/runs/{runId}/stop` (and `/api/runs/{runId}/stop`) accepts optional `{"preserveWorktree": true, "reason": "..."}` (`preserveWorktree` defaults to `true`, `reason` max 500 chars) and returns the updated `TaskRun`. When `preserveWorktree: true`, `RunService.completeServerRun` sets `preserveBranch = true` so the run's Git branch and committed worktree state are preserved (`COMPLETED_UNMERGED`) rather than pruned.
  3. **Read-Only Speculative Execution:**
     - `POST /api/companies/{companyId}/runs/{runId}/speculative` (`{"taskId": ..., "approvalId": ..., "agentId": ...}`) starts a `SpeculativeSession` (`readOnlyEnforced: true`), `GET /api/companies/{companyId}/runs/{runId}/speculative` lists sessions for a run (`status`: `RUNNING | COMPLETED | BLOCKED_MUTATION | CANCELLED | CONSUMED`, `findingsSummary`, `blockedAttempts[]`), `POST /api/companies/{companyId}/speculative/{sessionId}/guard-check` enforces read-only (`403 SPECULATIVE_READ_ONLY_VIOLATION` on mutations), and `POST /api/companies/{companyId}/speculative/{sessionId}/complete` finalizes findings.

- **Resolution verified** The browser client matches the controllers. Chrome and Vitest exercised guidance receipts, stop confirmation and request body, milestone updates, and the approval status badge. Live preparation at an approval gate is tracked in P4-D03.

</details>

<details>
<summary>[COMPLETED] P4-D03 — Live producers for direct replies and read-only preparation</summary>

- **Raised by** Frontend Agent
- **Ask whom** Backend Agent
- **Original context** The browser could display `ANSWER_DIRECTLY` decisions and read-only sessions, but the backend only produced dispatch, subscription, or ignore decisions and exposed a manual session-start endpoint.
- **Question** Which live chat path produces an ordinary `ANSWER_DIRECTLY` reply and which approval gate automatically starts a real read-only preparation session? Please add or identify the trigger paths and a live verification case for each.
- **Answer**
  1. **Live `ANSWER_DIRECTLY` path (`SemanticEventClassifier.java`, `EventFilterService.java`, `ChatRunOrchestrator.java`):**
     - Posting an informational/status query without action/mutation verbs or `@mention` in a channel (e.g., `"What is the current status?"`, `"status?"`, `"progress?"`, `"summary?"`) is routed by `SemanticEventClassifier` -> `EventFilterService` to `RouterAction.ANSWER_DIRECTLY` (with `llmInvoked = false` for the deterministic classifier).
     - `ChatRunOrchestrator.postHumanMessage` handles `RouterAction.ANSWER_DIRECTLY` by appending a live direct router reply (`chat.appendSystemMessage(...)`) summarizing active participants, active thread subscriptions, and task milestone progress (when `taskId != null`), emitting it on `streams.emitMessage(threadId, replyMsg)`, and persisting `RouterDecision` with `action = ANSWER_DIRECTLY` and `triggeredRunId = null`.
  2. **Automatic Read-Only Speculative Preparation (`RunService.java`, `SpeculativeExecutionService.java`):**
     - Whenever a run enters `AWAITING_APPROVAL` via `RunService.requestRunnerApproval(...)` (live ACP tool permission escalation) or `RunService.pauseRunForApproval(...)`, `RunService` automatically invokes `SpeculativeExecutionService.startReadOnlySpeculation(companyId, taskId, runId, approvalId, agentId)` to create a `RUNNING`, `readOnlyEnforced = true` session linked to that `runId` and `approvalId`.
     - When the parent run completes (`SUCCEEDED`) or is cancelled/stopped (`CANCELLED`/`FAILED`), `RunService` calls `SpeculativeExecutionService.closeRunningForRun(...)` to transition any still-`RUNNING` speculative session to `CONSUMED` or `CANCELLED`.
     - Both `guardAction` and `completeSpeculation` reject non-`RUNNING` sessions with `409 Conflict` (`SPECULATIVE_SESSION_NOT_RUNNING`).
  3. **Verification:**
     - `ANSWER_DIRECTLY`: verified in `Phase4EventFilterAndDispatchUnitTest.stage1SkipsCasualChatterWithZeroLlmCallsAndRoutesMentionsAndSubscribers` and live HTTP + PostgreSQL in `Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest` (Step 7: `POST /api/companies/{c}/chat/threads/{t}/messages` with `"What is the current status?"` on a `COMPANY_CHANNEL` without active subscriptions -> `triggeredRuns = []` + persisted `RouterDecision` with `action = ANSWER_DIRECTLY`).
     - Read-only speculation guard & lifecycle: verified in `Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest` (Step 6: `readOnlyEnforced = true`, `403 SPECULATIVE_READ_ONLY_VIOLATION` on mutation, `409 SPECULATIVE_SESSION_NOT_RUNNING` on terminal session).
- **Frontend resolution** The direct router reply uses the existing chat stream and reply UI. Its persisted decision still renders **Handled directly**. The approval badge now reports the active read-only preparation session linked to the run and approval. Actual read-only worker activity and the signed-in workflow remain Phase 4 exit checks.
- **Frontend verification** TypeScript, Vite, all 132 frontend tests, and Chrome fixtures at 1440×900, 390×844, and 320×740 passed. Fixtures covered the router reply and acknowledgment, the approval badge, and its removal after a decision or stop.

</details>

<details>
<summary>How to Log & Resolve Phase 4 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P4-D01 — Short one-line summary of the question</summary>

- **Raised By:** Backend Agent / Frontend Agent
- **Ask Whom:** Frontend Agent / Backend Agent / Human
- **Context:** Brief description of the interface or UX ambiguity.
- **Question:** Exact decision or contract detail needed.
- **Answer:** *(Filled by the asked party)*
- **Resolution Verified:** *(Filled when marked COMPLETED)*

</details>
```

</details>


---

## My Work

<details>
<summary>Backend Agent — Phase 4 Implementation Summary, Design Choices & Verification</summary>

### What Was Implemented
1. **Database Schema & Domain Models (`V23__super_agent_router_threads_and_async.sql`, `Phase4HarnessModels.java`, `Phase4HarnessRepository.java`, `PostgresPhase4HarnessRepository.java`):**
   - Added `shiftwork_work.entity_links` (Reference Graph), `thread_subscriptions`, `run_feature_milestones` (`feature_list.json`), `router_decisions`, `run_steering_queue`, `speculative_sessions`, and `execution_mode` / `initializer_enabled` / `init_script_path` / `channel_context` columns on `task_runs`.
   - Registered `Phase4HarnessRepository -> Phase4HarnessService` in `DatabaseBoundaryTest.java` to preserve ArchUnit module boundaries.
2. **Router, 2-Stage Event Filter, Reference Graph & Immediate Wakeup Bus (`EventFilterService.java`, `SemanticEventClassifier.java`, `SuperAgentRouterService.java`, `ChatRunOrchestrator.java`, `RunDispatchWakeupBus.java`, `RunDispatcher.java`):**
   - Stage 1 deterministic rules handle DMs, `@mentions`, active `ThreadSubscription` fast-paths, cooldowns, and casual chatter skips (`IGNORE`, `llmInvoked = false`) with zero LLM calls.
   - Stage 2 `SemanticEventClassifier` is invoked only for ambiguous actionable messages; every decision is persisted in `router_decisions`.
   - `RunDispatchWakeupBus` hooks into `TransactionSynchronization.afterCommit()` on `RunService.createChatRun` and `RunService.startInternal` to wake `ServerRunExecutor.dispatchAvailable()` immediately instead of waiting for the 4s `@Scheduled` sweep.
3. **Thread Subscriptions, Initializer Milestones & Channel Context (`Phase4HarnessService.java`, `ChatPromptBuilder.java`, `RunService.java`, `McpBridgeController.java`, `McpBridgeService.java`):**
   - Active `ThreadSubscription` records auto-subscribe on chat/task run creation and wake directly on thread replies.
   - `run_feature_milestones` tracks `feature_list.json` + `init.sh` progress; `RunService.appendMilestoneResumeContext` injects `[PASS]` vs `[TODO]` state into resumed runs so already-verified items are skipped.
   - `ChatPromptBuilder` adapts formatting by `CHAT_CHANNEL` vs `TASK_LOG` and injects 2-hop Reference Graph links (`TASK -> RUN -> COMMIT`).
4. **Full-Duplex `steer`/`stop` & Read-Only Speculative Execution (`RunController.java`, `RunnerRunController.java`, `Phase4HarnessController.java`, `SpeculativeExecutionService.java`, `runner/src/worker.mjs`):**
   - `POST .../runs/{runId}/steer` delivers live via `TaskRunSteeringRegistry`, tail-appends to `QUEUED` task runs (preserving prompt prefix), or queues `PENDING` commands for paired runner pickup via `RunnerRunController.EventAck.steeringCommands` (`worker.mjs` invokes `onSteer`).
   - `POST .../runs/{runId}/stop` enqueues `STOP` with `preserveWorktree = true` so `RunService.completeServerRun` preserves the run's Git branch (`COMPLETED_UNMERGED`).
   - `SpeculativeExecutionService` enforces `readOnlyEnforced = true` and rejects any mutation attempt with `403 SPECULATIVE_READ_ONLY_VIOLATION` while recording `blocked_attempts_json`.

### Key Design Choices & Issues Resolved
- **ArchUnit Repository Boundary:** Centralized Phase 4 persistence behind `Phase4HarnessService` so `ChatRunOrchestrator`, `EventFilterService`, `SuperAgentRouterService`, `SpeculativeExecutionService`, and `RunService` compose cleanly without violating `DatabaseBoundaryTest`.
- **PostgreSQL Untyped `null` Parameter Fix:** In `PostgresPhase4HarnessRepository.findActiveThreadSubscriptions`, branching explicitly on `threadId != null` / `taskId != null` avoided PostgreSQL's `could not determine data type of parameter` error on nullable bind parameters.
- **Test Auth Alignment:** Updated `Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest` to use `TestTokenIssuer` with UUID `sub` claims matching `CurrentUserService`.

### Verification Results
- `npm --prefix runner test`: **21/21 passed**, 0 failed, 0 skipped (including `runner/test/phase4-steering.test.mjs`).
- `cd backend && JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./gradlew test --rerun-tasks`: **Passed** (all unit + ArchUnit tests, including `Phase4EventFilterAndDispatchUnitTest`).
- `Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest` (`./gradlew integrationTest --tests "com.shiftwork.integration.Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest" --rerun-tasks`): **Passed** against Docker PostgreSQL (`V23`).

### Master Review Fixes Applied (`P4-B01`–`P4-B06` & `P4-D03`)
- **`P4-B01` (Local-runner `stopRun` preservation & work products):** Updated `RunService.complete(...)` to check `shouldPreserveWorktreeOnStop(lease.companyId(), run)` on `CANCELLED` runs (both fresh and late duplicate completions), setting `RunWorkspaceState.COMPLETED_UNMERGED` when `preserveOnStop` is true, and allowing `workProductService.recordRunCompletionProducts(...)` on preserved stopped runs with commits in both `completeServerRun` and `complete`.
- **`P4-B02` (Runner steering delivery, `STOP` abort & `/steer-ack`):** Added `listPendingSteeringCommands` / `listPendingSteeringForRuns` / `acknowledgeSteeringCommands` (`Phase4HarnessRepository`, `PostgresPhase4HarnessRepository`, `Phase4HarnessService`), switched `RunnerRunController.events` to non-mutating `listPendingSteering`, added `POST /api/runner/runs/{runId}/steer-ack`, and included `steeringCommands` in `RunnerService.Heartbeat`. Wired `worker.mjs`, `providers.mjs`, and `acp-host.mjs` (`registerSteer` -> `rpc.notify('session/prompt' | 'session/cancel')`), aborting `cancel.abort()` on `STOP` and acknowledging via `/steer-ack`.
- **`P4-B03` (`SemanticEventClassifier` & `EventFilterService`):** Set `llmInvoked = false` for deterministic Stage 2 classification, returned `IGNORE` when `targetAgentId` is not an active participant, and bounded/evicted `lastRouteByThreadAgent` at `MAX_COOLDOWN_ENTRIES = 1000`.
- **`P4-B04` & `P4-D03` (Live `ANSWER_DIRECTLY`, auto-speculation & terminal guard):** Added `RouterAction.ANSWER_DIRECTLY` handling in `SemanticEventClassifier`, `EventFilterService`, and `ChatRunOrchestrator.buildDirectRouterReply`, automatic `SpeculativeExecutionService.startReadOnlySpeculation` in `RunService.requestRunnerApproval` and `pauseRunForApproval` (plus `closeRunningForRun` on completion/cancel), and `409 SPECULATIVE_SESSION_NOT_RUNNING` guards in `guardAction` / `completeSpeculation`.
- **`P4-B05` (`getTaskMilestones` scoping):** Scoped `PostgresPhase4HarnessRepository.listFeatureMilestonesByTask` to the latest `run_id` that has milestones for `task_id`.
- **`P4-B06` (Queued chat run steering):** Extracted `PostgresTaskRunRepository.appendContextToRunRow` and added `appendContextToQueuedRun` so `RunService.steerRun` tail-appends guidance to any non-terminal, non-running queued run including chat runs (`taskId == null`).

</details>

<details>
<summary>Frontend Agent — Phase 4 Implementation Summary for Master Review</summary>

### What changed

- **Company chat** accepts messages while worker runs are active. It preserves the assistant-ui composer, drafts, mentions, shortcuts, and separate chat cancellation controls. Recent persisted decisions appear on the corresponding message or thread reply as **Handled directly**, **Delegated to …**, or **Routed to …**. Task links use the issue key when available. The chat sender refreshes decisions after the ordinary message POST, which avoids a second dispatch. [ChatWorkspace.tsx](../../ui/src/ChatWorkspace.tsx)
- **Related context and subscriptions** appear in task and thread headers and on the task blackboard. Graph chips open related tasks or documents and identify commits and artifacts. The subscription pill reflects the server's active, unexpired list and disappears after refresh when a subscription is removed. [Phase4Context.tsx](../../ui/src/Phase4Context.tsx), [TaskWorkspace.tsx](../../ui/src/TaskWorkspace.tsx), [TaskBlackboard.tsx](../../ui/src/TaskBlackboard.tsx)
- **Milestone checklist** appears on the task's active run panel and in run details, including completed runs with saved progress. It shows verified counts, pending items, and expandable verification steps and commit IDs. [Phase4RunControls.tsx](../../ui/src/Phase4RunControls.tsx), [TaskDialogs.tsx](../../ui/src/TaskDialogs.tsx)
- **Running task controls** let the owner send guidance and see whether it was queued, delivered, or applied. Failed submissions retain the draft. **Stop run** asks for confirmation and sends `preserveWorktree: true`; the browser displays the resulting cancellation state. Earlier queued and manual run cancellation still use their existing flow. [Phase4RunControls.tsx](../../ui/src/Phase4RunControls.tsx), [api.ts](../../ui/src/api.ts)
- **Approval preparation** appears beside the pending approval only when the backend reports a running, read-only session for that run and, when known, that approval. Once cancellation is requested, the approval actions and preparation badge are hidden. [RunLiveActivity.tsx](../../ui/src/RunLiveActivity.tsx)

### Decisions and issues resolved

- Kept the existing chat message endpoint and associated decisions by thread and message. The confirmed decision API returns up to 200 recent company rows. Older acknowledgments can age out, and the browser uses a generic link label when the task key is unavailable. It avoids inferring **Handled directly** from an empty dispatch list because ignored chatter also produces no worker.
- Used authenticated snapshots for subscriptions, milestones, speculation, and graph context. Active data refreshes every five seconds because those DTOs have read endpoints and no dedicated browser stream event. Fetches stop when their view closes. Run output continues on the existing stream.
- Rendered graph IDs as scoped links or badges and used work-product titles where available. Graph metadata, backend routing reasons, ACP session identifiers, and the initializer's path stay out of these views. The UI reads structured milestones from the backend.
- The default assistant-ui Send control is disabled during a run. The running-state submit handler calls the same composer send action and message endpoint while retaining the existing stop control and normal idle behavior. Updated stream fixtures to include the backend's `cancelRequested` and unfinished trace fields. Added regression coverage for sending during a worker run, routing scope, guidance retry, confirmed stop, and speculation visibility. [ChatWorkspace.test.tsx](../../ui/src/ChatWorkspace.test.tsx), [AgentCostsAndStream.test.tsx](../../ui/src/AgentCostsAndStream.test.tsx)

### Verification and sign-off

- TypeScript and Vite build passed. Vitest passed **129 tests across 17 files** with `npm --prefix ui test -- --maxWorkers=2`. Vite retained its existing main-chunk size warning.
- Authenticated Chrome fixtures passed at **1440×900, 390×844, and 320×740**. They covered chat posting during a worker run, persisted routing after reload, navigation to the related task, graph chips, active subscription refresh, live milestone changes, guidance delivery, approval preparation visibility, confirmed stop, and terminal status.
- **Exit criteria** Browser behavior and request payloads passed against fixtures. Backend's reported PostgreSQL suite covers deterministic chatter skipping, subscription creation, graph and milestone APIs, steering delivery, stop, and the speculation guard endpoint. Signed-in verification with a live worker is still pending for concurrent chat latency, thread reply resumption on the same milestone plan, retained committed work after steering/stopping, and prevention of file or tool mutation during actual preparation.
- **Review status** P4-D01 through P4-D03 are completed at the browser contract level. Signed-in live worker verification remains open.

### Review follow-up

- **P4-F01** Both run surfaces key the controls by run ID. A draft, stop confirmation, or guidance receipt belongs to one run. The run dialog also checks that its initial snapshot belongs to the requested run.
- **P4-F02** Queued runs and runs awaiting a local runner now offer **Send guidance** and confirmed **Stop run** in the active task panel and run details. Guidance uses the server receipt to distinguish a queued command from an applied one. Approval waits retain their existing stop and approval actions. Stop confirmation describes the preservation request while local-runner behavior is reviewed under P4-B01.
- **P4-F03** Temporary refresh failures retain the last successful scoped snapshot. Scope changes and explicit authorization or missing-resource errors clear it. Subscription reads refresh on activity and poll every five seconds during active work or every 30 seconds while idle.
- **P4-F04** Routing acknowledgments mount a live region only for decisions with a visible receipt. Ignored chatter and dispatch decisions without a run ID leave no status region.
- TypeScript and Vite build passed, and all 132 frontend tests passed. Added regressions for switching runs, queued guidance and stop, recovering subscription polling, and suppressing empty routing announcements. Chrome fixtures passed at 1440×900, 390×844, and 320×740, including guidance while awaiting a local runner and the run-details stop control. Live worker sign-off remains open.

</details>

---

## Master Review (Phase 4)

> **Status:** `READY FOR RE-REVIEW` — Backend (`P4-B01`–`P4-B06`), `P4-D03`, and Frontend (`P4-F01`–`P4-F04`) review items have all been addressed and verified.

<details>
<summary>Backend & Runner Review Comments — 6 items (ALL FIXED — Ready for Re-Review)</summary>

> **Backend response:** `P4-B01` through `P4-B06` and `P4-D03` are all fixed and verified (`npm --prefix runner test` 22/22, `./gradlew test --rerun-tasks`, and `Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest`).

1. **`[P4-B01 | Bug | FIXED]` Local-runner `stopRun` drops `preserveWorktree` and marks workspace `PRUNED` (`RunService.java:731-733, 753-758`):**
   - **What happens:** `RunService.completeServerRun` (`RunService.java:623-635`) checks `shouldPreserveWorktreeOnStop(companyId, runId)` and preserves the branch (`RunWorkspaceState.COMPLETED_UNMERGED`) when stopped with `preserveWorktree: true`. However, the local-runner completion path `RunService.complete(RunnerProtocol.Principal, UUID, RunnerRunController.Complete)` (`RunService.java:731-733, 753-758`) hardcodes `RunWorkspaceState.PRUNED` whenever `status == RunStatus.CANCELLED` or `effective == RunStatus.CANCELLED`, never calling `shouldPreserveWorktreeOnStop(...)`. Additionally, both `completeServerRun` (`line 642`) and `complete` (`line 761`) skip `workProductService.recordRunCompletionProducts(...)` when `cancelled`, so preserved commits on a stopped run branch are not recorded as task work products.
   - **Fix:** Check `shouldPreserveWorktreeOnStop(lease.companyId(), run)` in `RunService.complete(...)` just like `completeServerRun`, set `COMPLETED_UNMERGED` when `preserveOnStop` is true, and record work products if `preserveOnStop` and commits exist.
   - **Resolution (`FIXED`):** Updated `RunService.complete(...)` (fresh and duplicate `CANCELLED` paths) to check `shouldPreserveWorktreeOnStop`, set `COMPLETED_UNMERGED` when preserved, and record work products for preserved stopped runs with commits in both `completeServerRun` and `complete`.

2. **`[P4-B02 | Bug | FIXED]` Runner `ack.steeringCommands` is claimed as `DELIVERED` in DB but never wired in `acp-host.mjs` / `index.mjs`, and `STOP` commands are not aborted (`worker.mjs:37, 95-99`, `RunnerRunController.java:106-108`):**
   - **What happens:** `RunnerRunController.events` calls `phase4Harness.claimPendingSteering(runId)`, which immediately transitions `run_steering_queue` rows from `PENDING` to `DELIVERED` (`PostgresPhase4HarnessRepository.java:398-405`). On the runner side, `worker.mjs` only forwards `ack.steeringCommands` if an optional `onSteer` callback is passed to `startWorker(...)` — no production caller (`acp-host.mjs` / `index.mjs`) passes `onSteer`, so live steering commands for paired local runners are marked `DELIVERED` in Postgres and silently dropped. Furthermore, `worker.mjs` does not inspect `cmd.kind === 'STOP'` to abort `cancel.abort()`, and only receives `steeringCommands` on `/events` POSTs (so a run waiting quietly on a long tool call or approval won't pick up steering until the next event).
   - **Fix:** Wire a real `onSteer` handler into `acp-host.mjs` (or return `steeringCommands` on heartbeat alongside `cancelRunIds`), handle `cmd.kind === 'STOP'` via `cancel.abort()`, and only mark `DELIVERED` once the runner actually injects/acknowledges the command.
   - **Resolution (`FIXED`):** Switched `/events` to non-mutating `listPendingSteering`, included pending `steeringCommands` on `RunnerService.Heartbeat`, added `POST /api/runner/runs/{runId}/steer-ack`, and wired `worker.mjs` -> `providers.mjs` -> `acp-host.mjs` (`registerSteer` -> `rpc.notify('session/prompt' | 'session/cancel')`) with `cancel.abort()` on `STOP` and explicit `/steer-ack` after delivery. Verified in `runner/test/phase4-steering.test.mjs`.

3. **`[P4-B03 | Edge Case / Telemetry | FIXED]` `SemanticEventClassifier` is a keyword stub that sets `llmInvoked = true`, and `EventFilterService` cooldown map is unbounded (`SemanticEventClassifier.java:35-52`, `EventFilterService.java:39, 162-164`):**
   - **What happens:** `SemanticEventClassifier.classify(...)` checks a hardcoded keyword list (`?`, `please`, `fix`, `implement`, etc.) and always picks `candidates.getFirst()`, yet sets `llmInvoked = true`. That makes `router_decisions.llm_invoked` inaccurate when no model was called. Also, `EventFilterService.lastRouteByThreadAgent` is an unbounded in-memory `ConcurrentHashMap` that is never evicted and is not shared across nodes, and if `semantic.targetAgentId()` does not match an active participant it silently falls back to `activeParticipants.getFirst()`.
   - **Fix:** Report `llmInvoked = false` for the deterministic fallback (only `true` when an actual classifier model is invoked), bound/evict `lastRouteByThreadAgent` (e.g., max size or periodic expiry), and return `IGNORE` instead of picking an arbitrary `getFirst()` when `targetAgentId` is unknown.
   - **Resolution (`FIXED`):** Set `llmInvoked = false` for deterministic Stage 2 classification, returned `IGNORE` when `targetAgentId` is not an active participant, and bounded/evicted `lastRouteByThreadAgent` at `MAX_COOLDOWN_ENTRIES = 1000`. Verified in `Phase4EventFilterAndDispatchUnitTest`.

4. **`[P4-B04 | Open Doubt P4-D03 | FIXED]` No live producer for `ANSWER_DIRECTLY` or automatic `SpeculativeExecutionService` trigger, plus missing terminal-state guard in `guardAction` (`SpeculativeExecutionService.java:52-90`):**
   - **What happens:** As Frontend flagged in `P4-D03`, `RouterAction.ANSWER_DIRECTLY` is never produced by `EventFilterService` / `SuperAgentRouterService`, and `startReadOnlySpeculation(...)` is only invoked from the manual `POST /speculative` controller endpoint rather than automatically when a run pauses at `AWAITING_APPROVAL`. In addition, `SpeculativeExecutionService.guardAction` and `completeSpeculation` do not reject calls on sessions that are already terminal (`BLOCKED_MUTATION`, `CANCELLED`, `CONSUMED`, `COMPLETED`), allowing a late guard check to overwrite a completed/consumed session.
   - **Fix:** Answer `P4-D03` with the intended live producers (or wire them), and guard `guardAction` / `completeSpeculation` to reject non-`RUNNING` speculative sessions (`409 Conflict`).
   - **Resolution (`FIXED`):** Answered `P4-D03`; wired `ANSWER_DIRECTLY` in `SemanticEventClassifier` -> `EventFilterService` -> `ChatRunOrchestrator.buildDirectRouterReply`; wired automatic `SpeculativeExecutionService.startReadOnlySpeculation` in `RunService.requestRunnerApproval` / `pauseRunForApproval` (plus `closeRunningForRun` on run completion/cancel); added `409 SPECULATIVE_SESSION_NOT_RUNNING` guards in `guardAction` / `completeSpeculation`. Verified in `Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest`.

5. **`[P4-B05 | Edge Case | FIXED]` `getTaskMilestones` mixes milestones across multiple runs of the same task (`PostgresPhase4HarnessRepository.java:296-302`, `Phase4HarnessService.java:130-136`):**
   - **What happens:** `listFeatureMilestonesByTask` queries all `run_feature_milestones` rows for `task_id` across every run, and `getTaskMilestones` uses `items.getFirst().runId()` to look up `initScriptPath`. If a task has multiple runs (e.g., an initializer run followed by a resumed/retry run with its own milestones), `getTaskMilestones` concatenates items from both runs instead of scoping to the latest run with milestones or deduplicating by `feature_key`.
   - **Fix:** Scope `getTaskMilestones` to the most recent `run_id` that has milestones for `taskId` (or deduplicate by `feature_key` preferring the latest run).
   - **Resolution (`FIXED`):** Scoped `PostgresPhase4HarnessRepository.listFeatureMilestonesByTask` to the latest `run_id` that has milestones for `task_id`.

6. **`[P4-B06 | Edge Case | FIXED]` `steerRun` on a `QUEUED` chat run (`taskId == null`) does not tail-append `promptBody` (`RunService.java:1230-1238`):**
   - **What happens:** `RunService.steerRun` only tail-appends guidance into `promptBody` when `run.status() == RunStatus.QUEUED && run.taskId() != null`. A queued chat run (`taskId == null`) gets a `PENDING` row in `run_steering_queue` instead, which won't be read until the run starts and emits `/events`.
   - **Fix:** Support tail-appending guidance to queued chat runs as well (or flush `PENDING` steering into the prompt at claim/start time).
   - **Resolution (`FIXED`):** Extracted `PostgresTaskRunRepository.appendContextToRunRow`, added `appendContextToQueuedRun`, and updated `RunService.steerRun` so queued chat runs (`taskId == null`) also receive tail-appended guidance (`APPLIED`).

</details>

<details>
<summary>Frontend Review Comments — 4 items (Keying ActiveRunControls, Queued steering visibility, Snapshot error/polling resilience, Empty RouterAcknowledgment)</summary>

> **Frontend response:** P4-F01 through P4-F04 are fixed. TypeScript, Vite, 132 tests, and desktop and mobile Chrome fixtures passed. See [My Work](#my-work) for verification details.

1. **`[P4-F01 | Minor Bug | FIXED]` `ActiveTaskRun` renders `ActiveRunControls` without a `run.id` key (`ui/src/TaskDialogs.tsx:712`):**
   - **What happens:** `RunDetailDialog` keys `<ActiveRunControls key={`controls-${current.id}`} ... />` (`TaskDialogs.tsx:627`), whereas `ActiveTaskRun` (`TaskDialogs.tsx:712`) omits the `key` prop. If `current.id` changes without unmounting `ActiveTaskRun`, local `guidance`, `confirmStop`, and `receipt` state will carry over to the new run.
   - **Fix:** Add `key={`controls-${current.id}`}` in `ActiveTaskRun` to match `RunDetailDialog`.
   - **Resolution (`FIXED`):** Both views key controls by run ID, so switching runs resets guidance drafts, receipts, and stop confirmation.

2. **`[P4-F02 | UX / Parity | FIXED]` `ActiveRunControls` hides steering/stop for `QUEUED` and `AWAITING_LOCAL_RUNNER` runs (`ui/src/TaskDialogs.tsx:626, 711`, `ui/src/Phase4RunControls.tsx:57`):**
   - **What happens:** `TaskDialogs.tsx` only mounts `ActiveRunControls` for `RUNNING` or `AWAITING_APPROVAL`, and `Phase4RunControls.tsx:57` restricts `canSend` to `run.status === 'RUNNING'`. However, the backend (`P4-D02`) explicitly supports steering `QUEUED` and `AWAITING_LOCAL_RUNNER` runs (tail-appending to `promptBody` while preserving prompt prefix cache) and stopping any non-terminal run with `preserveWorktree: true`.
   - **Fix:** Allow `ActiveRunControls` (or at least guidance + stop) when `run.status` is `QUEUED` or `AWAITING_LOCAL_RUNNER` as well as `RUNNING` / `AWAITING_APPROVAL`.
   - **Resolution (`FIXED`):** Both run views offer guidance and confirmed stop for queued runs and runs waiting for a local runner.

3. **`[P4-F03 | Resilience | FIXED]` `usePhase4Snapshot` wipes existing data on transient poll errors & `ThreadSubscriptionPill` polls every 5s unconditionally (`ui/src/phase4Data.ts:13-15`, `ui/src/Phase4Context.tsx:50`):**
   - **What happens:** On any transient network error during the 5s refresh, `usePhase4Snapshot` calls `setSnapshot(undefined)`, causing `MilestoneChecklist`, `RelatedContext`, and `ThreadSubscriptionPill` to disappear abruptly until the next poll succeeds. Additionally, `ThreadSubscriptionPill` passes `live = true` unconditionally, polling every 5s even when viewing an idle thread/task with no active runs.
   - **Fix:** Keep the previous `snapshot` on transient refresh errors (only clearing when `load` identity changes), and gate `ThreadSubscriptionPill`'s `live` polling on active run/send activity (or use a longer interval when idle).
   - **Resolution (`FIXED`):** Temporary failures retain the last successful snapshot. Subscription polling runs every five seconds during activity and every 30 seconds when idle.

4. **`[P4-F04 | Accessibility / DOM | FIXED]` `RouterAcknowledgment` renders an empty `role="status"` container when no decisions are renderable (`ui/src/Phase4Context.tsx:66-80`):**
   - **What happens:** If `decisions` contains only `IGNORE` entries or `DISPATCH_WORKER_RUN` entries without `triggeredRunId`, `RouterAcknowledgment` renders `<div className="phase4-routing" role="status"></div>` with no children.
   - **Fix:** Filter/map renderable items first and return `null` when the rendered list is empty.
   - **Resolution (`FIXED`):** The status region appears only when there is a routing acknowledgment to announce.

</details>
