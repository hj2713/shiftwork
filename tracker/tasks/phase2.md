# Phase 2: Unified Blackboard (`TASK_THREAD`), Clarifications & Anti-Loop Wakeups

- **Roadmap Index:** [`README.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/README.md)
- **Previous Phase:** [`phase1.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase1.md) *(Summarized below—no need to re-read)*
- **Next Phase:** [`phase3.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase3.md)

---

## Goal of Phase 2

Turn every task into a **Unified Multi-Actor Blackboard (Idea 1)** where humans and agents discuss requirements, `@mention` collaborators, and resolve structured **Clarification Questions** without breaking runs—protected by **4-layer infinite wake-loop prevention** (learned directly from Paperclip) and a **"Waiting-On Radar"** so blocked work never gets forgotten.

---

## Recap of Phase 1 (Self-Contained Context)

- Tasks already track `created_by_type` (`USER` | `AGENT` | `SYSTEM`), `created_by_agent_id`, `created_by_run_id`, and a mutually exclusive primary assignee (`assignee_type`: `NONE` | `USER` | `AGENT`, `assignee_user_id` or `assigned_agent_id`).
- `task_participants` stores `COLLABORATOR`, `REVIEWER`, and `WATCHER` memberships for users and agents; `task_read_states` tracks per-user unread status.
- `task_activity` records transactional before/after field diffs (`actor_type`, `actor_user_id`, `actor_agent_id`, `run_id`, `changes_json`, `seq`).
- Tasks carry versioned `acceptance_criteria` + `contract_version` + `task_contract_revisions` + `task_labels` + optimistic `version`.

---

## Agent Initial Context (Expand Your Role First)

<details>
<summary>Backend Agent Initial Context — Existing Chat Engine, SSE, Runs & Phase 2 Guardrails (Non-Strict)</summary>

> **Exploration Rule:** Explore freely across `backend/control-plane/`, `backend/database/`, `backend/domain/`, and `backend/agent-adapter/`. Check the latest Flyway `V*` migration before adding your next migration.

- **Key Existing Building Blocks to Inspect:**
  - **Built-in Chat Engine (`V10`, `V15`):** `chat_threads` already defines `thread_kind IN ('AGENT_DM', 'COMPANY_CHANNEL', 'TASK_THREAD')` and `task_id` FK! Inspect `com.shiftwork.chat.ChatService`, `ChatController`, `ChatRepository`, `PostgresChatRepository`, `ChatPromptBuilder`, `ChatMentionResolver`, `ChatHandoffParser`, and SSE streaming (`ChatStreamService` / `RunStreamService`).
  - **Run Dispatch & Live Control:** Inspect `com.shiftwork.run.RunService`, `RunDispatcher`, `RunStreamService`, `TaskRunRepository`, and `AgentSchedule` (`agent_schedules.wake_on_demand`, `cooldown_sec`, `workingHours`).
  - **Hierarchy & Approvals (`V13`):** `agents.reports_to_agent_id` and `shiftwork_work.approvals` already exist for manager escalations.
- **Core Rule for Phase 2:**
  - **Do NOT build a duplicate chat system for tasks.** Reuse `TASK_THREAD` (`chat_threads` + `chat_messages` with `V15` `content_parts` & `reply_to_message_id`) as the discussion backbone of every task, and interleave/merge it cleanly with `task_activity` in the task blackboard API!
  - **Strict Authorship & Anti-Loop Invariant:** Every comment/interaction MUST carry exact `sender_kind` (`HUMAN` | `AGENT` | `SYSTEM`), `sender_user_id` / `sender_agent_id`, and `run_id`, and MUST pass through the 4-layer wakeup guard before queueing any agent run.

</details>

<details>
<summary>Frontend Agent Initial Context — Existing `@assistant-ui/react` Chat, Mentions & Task Detail UI (Non-Strict)</summary>

> **Exploration Rule:** Inspect `ui/src/ChatWorkspace.tsx`, `ui/src/ChatAgentMention.tsx`, `ui/src/ChatVisualContent.tsx`, `ui/src/TaskWorkspace.tsx`, `ui/src/api.ts`, and `ui/src/types.ts`. Follow `.agents/skills/design-taste-frontend/SKILL.md` and `ui/README.md`, and verify desktop (`1440×900`) and mobile (`390×844`) viewports.

- **What You Already Have to Reuse:**
  - `ChatWorkspace.tsx` already implements `@assistant-ui/react` message rendering, `@agent` mention picker with avatars/roles, nested `replyToMessageId` reply threads, rich `contentParts` (tables, charts, metrics, images), and live SSE streaming.
  - `TaskWorkspace.tsx` renders Task Detail, Status, Acceptance Contract, Runs, and Phase 1's Activity Timeline.
- **Core UX Goal:**
  - Make Task Detail feel like **one unified Blackboard** (Frozen Contract + Specs on top, Discussion/Comments + Clarifications + Field-Change Activity Cards below)—NOT two disconnected pages where users have to jump back and forth between "Tasks" and "Chat" to clarify work.

</details>

---

## Feature 2.1: Unified Task Blackboard (`TASK_THREAD` Comments, Replies & `@Mentions`)

- **What the company gets:** Humans and agents can comment directly on any task, reply in threads, attach rich structured blocks (tables, diffs, charts), and `@mention` teammates (people or agents) to pull them into the conversation—all streamed live without page reloads.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Idea 1 (Zero Split-Brain):** Instead of building a separate `task_comments` table that lacks reply threads, rich blocks, and SSE streaming, every task lazily provisions a single `TASK_THREAD` (`chat_threads` where `thread_kind = 'TASK_THREAD' AND task_id = :taskId`).
  - **Unified timeline view:** On Task Detail, users see one clean chronological stream combining **Discussion Messages** (`chat_messages`), **Field/Status Changes** (`task_activity`), and **Run/Clarification Cards**, with filter pills (*All*, *Discussion*, *Activity*, *Clarifications*).
  - **Idempotent posting (`clientRequestId`):** Support an idempotency key on comment creation (Paperclip learning) so network retries or double-clicks never post duplicate comments or trigger duplicate runs.
  - **Don't auto-wake agents on terminal tasks:** Mentioning or commenting on a `DONE` or `CANCELLED` task records the message without waking agents unless the user explicitly reopens the task.

<details>
<summary>Backend Agent Guide — Lazy `TASK_THREAD` Binding, Merged Blackboard Endpoint & Mention Routing</summary>

- **Things to design & verify:**
  1. Ensure at most **one** `TASK_THREAD` exists per task (add a partial unique index on `chat_threads (company_id, task_id) WHERE thread_kind = 'TASK_THREAD' AND task_id IS NOT NULL`), lazily created inside a race-safe `findOrCreateTaskThread(companyId, taskId)` on first comment, mention, or thread subscription.
  2. Support `client_request_id` idempotency on `chat_messages` (scoped per `thread_id`) so agent tool retries or UI retries return the existing message cleanly.
  3. Expose a unified or paired **Task Blackboard** API (e.g., `GET /api/companies/{companyId}/tasks/{taskId}/timeline` + live SSE stream reusing `ChatStreamService` + task activity events) so the UI can render comments, replies, clarifications, and `task_activity` diffs in chronological order without N+1 waterfalls.
  4. When an actor `@mentions` an agent or human on a task thread, optionally auto-add them as a `task_participants` (`COLLABORATOR` or `WATCHER`) and record the mention in `task_activity`.
  5. Keep `ChatService` DM/channel behaviors intact—only extend `TASK_THREAD` and task-scoped prompt context (`TaskPromptBuilder` / `ChatPromptBuilder`) so agents running on a task receive recent unresolved task comments and clarifications in their prompt!

</details>

<details>
<summary>Frontend Agent Guide — Embedded Task Blackboard Composer, Mentions & Timeline Filters</summary>

- **Things to design & verify:**
  1. Embed a compact, Shiftwork-styled Blackboard stream + composer inside Task Detail (reusing mention autocomplete, Markdown, reply-to-message, and `contentParts` rendering from `ChatWorkspace` components).
  2. Render `task_activity` field-change entries inline as subtle system dividers (*"Alice changed Priority from Medium to High · 2m ago"*) alongside full comment bubbles and clarification cards, with filter tabs (*All*, *Comments & Clarifications*, *History*).
  3. Support `@mentioning` both **Agents** and **Users** in the task composer, plus live SSE updates when an agent posts a comment or run update while the user is viewing the task.

</details>

---

## Feature 2.2: Structured Clarification Requests, `BLOCKED` Descriptor & 3-Mode Resume

- **What the company gets:** When an agent encounters missing info or needs a decision mid-task, it doesn't fail or hallucinate. It posts a structured **Clarification Card** (free-text or multiple-choice options), moves the task to `BLOCKED` showing *exactly who we are waiting on*, and **automatically resumes** the moment the right person (or peer agent) answers.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Typed `unblock_descriptor` (Paperclip learning):** Every `BLOCKED` task stores *who* is blocking it (`waiting_on_type`: `USER` | `AGENT` | `EXTERNAL`, `waiting_on_user_id` / `waiting_on_agent_id`, `reason_code`: `NEEDS_CLARIFICATION` | `WAITING_ON_DEPENDENCY` | `WAITING_ON_APPROVAL` | `EXTERNAL`, and `next_action`). Leaving `BLOCKED` automatically clears these fields!
  - **Resolver policy enforcement (Paperclip learning):** Each clarification carries `resolver_policy`:
    - `HUMAN_ONLY` (e.g., product/spend decision — backend MUST reject `403` if an agent tries to resolve it!)
    - `NOT_CREATOR` (peer agent or human can answer, but the asking agent cannot answer its own question)
    - `ANYONE` (designated addressee or owner)
  - **3-Mode Response Delivery (Paperclip learning):** When a clarification is answered, record a durable delivery entry (`payload_sha256` + `delivery_mode`):
    1. **`STEERED`:** If the agent's run is currently live and supports mid-flight steering (full-duplex), inject the answer directly into the active turn.
    2. **`COALESCED`:** If a run is already queued/waiting, attach the answer to its pending context payload.
    3. **`WAKE_FALLBACK`:** If no run is active, enqueue a `CLARIFICATION_ANSWERED` wakeup run (respecting anti-loop rules) and move the task back to `TODO`/`IN_PROGRESS`.

<details>
<summary>Backend Agent Guide — `task_clarifications`, `unblock_descriptor` Invariants & Delivery State Machine</summary>

- **Things to design & verify:**
  1. Add `waiting_on_type`, `waiting_on_user_id`, `waiting_on_agent_id`, `blocked_reason`, `unblock_descriptor` (JSONB), `blocked_transition_at`, and `blocked_owner_notified_at` to `tasks` (with a `CHECK` constraint or service invariant rejecting `unblock_descriptor` unless `status = 'BLOCKED'`, and auto-clearing on exit from `BLOCKED`).
  2. Create `task_clarifications` (or generalized `task_interactions`) linked to `task_id`, `chat_message_id`, `requested_by_type`, `requested_by_agent_id`, `requested_by_user_id`, `requested_by_run_id`, `addressee_type`, `addressee_user_id`, `addressee_agent_id`, `resolver_policy` (`HUMAN_ONLY` | `NOT_CREATOR` | `ANYONE`), `question_payload` (JSONB: prompt, options, allowFreeText), `status` (`PENDING` | `ANSWERED` | `CANCELLED` | `EXPIRED`), `answer_payload` (JSONB), `resolved_by_type`, `resolved_at`.
  3. Create `task_clarification_deliveries` (`clarification_id`, `run_id`, `delivery_mode` `STEERED|COALESCED|WAKE_FALLBACK`, `payload_sha256`, `delivered_at`) to guarantee an answer is never lost or delivered twice.
  4. Expose endpoints to ask a clarification (for agent/runner/MCP), answer/dismiss a clarification (enforcing `resolver_policy`!), and mark a task `BLOCKED` / unblocked.
  5. When a run pauses for clarification, update `task_runs` cleanly (e.g., `FAILED`/`SUCCEEDED` paused-for-input or dedicated state—align cleanly with `task_runs_one_active_per_task` so the answered clarification can start or resume work without hitting a stale active-run lock!).

</details>

<details>
<summary>Frontend Agent Guide — Inline Clarification Cards & Answer Controls</summary>

- **Things to design & verify:**
  1. Render pending clarifications as high-clarity interactive cards both in the Task Blackboard stream AND in a pinned **"Waiting for Clarification"** banner at the top of Task Detail.
  2. Support quick-reply buttons (if the agent offered choices) + free-text input, clearly showing who is allowed to answer (e.g., *"Human decision required"* vs. *"Waiting on Researcher Agent"*).
  3. Show resolved clarifications cleanly as collapsed/settled Q&A records (*"Answered by Himanshu · Resumed Run #4"*).

</details>

---

## Feature 2.3: 4-Layer Infinite Wake-Loop Prevention (Paperclip Hardening)

- **What the company gets:** Agents can freely collaborate, mention each other, and wake on comments without **ever** getting stuck in an infinite "Agent A replies → wakes Agent B → replies → wakes Agent A" token-burning loop.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Layer 1 — Self-Comment Suppression:** Never wake an agent for a comment authored by that same agent (`sender_agent_id == assignee_agent_id`) or created by the currently active run (`message.run_id == active_run_id`).
  - **Layer 2 — Merged Per-`(Agent, Task)` Wakeup Queue & Idempotency:** If 5 comments or mentions hit the same `(agent_id, task_id)` within seconds, merge/coalesce them into **one** wakeup request (`task_wakeup_requests` with a partial unique idempotency key per pending wake reason) instead of spawning 5 queued runs.
  - **Layer 3 — No-Progress Exponential Backoff Throttle (Critical!):** Track consecutive terminal runs for `(agent_id, task_id)` that produced **no visible task progress** (e.g., no deliverable, no status change, no new clarification, no commit/doc edit). After **`2` consecutive no-op runs**, routine/agent-triggered comment wakes enter an escalating cooldown (**2 min → 4 min → 8 min → 16 min → 30 min max**). **Human comments ALWAYS bypass this cooldown** so a person can nudge a stuck agent immediately!
  - **Layer 4 — Delegation / Ping-Pong Cycle Guard:** Reject or block automatic mention-handoff wakeups if the target agent is already waiting in the active ancestor chain of the same thread/run (`hopDepth` + ancestor agent set).

<details>
<summary>Backend Agent Guide — `task_wakeup_requests`, Progress Scoring & Throttle Service</summary>

- **Things to design & verify:**
  1. Create `task_wakeup_requests` (`id`, `company_id`, `task_id`, `agent_id`, `wake_reason` `MENTION|COMMENT|CLARIFICATION_ANSWERED|ASSIGNED|BLOCKERS_RESOLVED`, `idempotency_key`, `source_message_id`, `status` `PENDING|DISPATCHED|COALESCED|THROTTLED|CANCELLED`, `eligible_at`, `created_at`) with partial unique constraints preventing duplicate `PENDING` wakes for the same `(agent_id, task_id)` or `idempotency_key`.
  2. Implement `TaskWakeupPolicy` evaluating all 4 layers deterministically before calling `RunService`:
     - Check task is not `DONE`/`CANCELLED` and agent is `ACTIVE`.
     - Check Layer 1 (self-comment / same-run suppression).
     - Check Layer 3 (`no_progress_streak` on `(agent_id, task_id)`): count consecutive finished runs without meaningful `task_activity` / document / artifact / clarification progress; reset streak to `0` immediately whenever a human comments or real progress occurs.
     - Check Layer 4 (delegation cycle / hop cap).
  3. Write thorough unit + integration tests specifically simulating: (a) agent commenting on its own task (zero wakeup), (b) burst of 5 comments in 100ms (single merged wakeup), (c) 2 no-op agent wakes followed by 3rd agent comment (throttled with `eligible_at` delay), and (d) human comment during throttle (immediate bypass!).

</details>

<details>
<summary>Frontend Agent Guide — Wakeup Status, Throttle Notice & Manual "Wake Now" Override</summary>

- **Things to design & verify:**
  1. When an agent wakeup is throttled due to consecutive no-progress runs, show a calm, helpful notice on the task (*"Automatic wake paused after 2 runs with no progress — next retry in Xm, or post guidance / click Run now to override"*).
  2. Never silently swallow why an agent didn't auto-reply when mentioned—surface `"Agent is paused"` or `"Waiting on cooldown"` transparently.

</details>

---

## Feature 2.4: "Waiting-On Radar" & Auto-Escalation

- **What the company gets:** A dedicated **"Needs My Input / Waiting on Me"** view across the company's Tasks page, plus automatic escalation if Agent A is blocked waiting on Agent B, and Agent B is paused, archived, or unresponsive.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Never leave a clarification stranded:** If `waiting_on_agent_id` becomes `PAUSED` or `ARCHIVED` (or exceeds an optional `clarification_timeout`), automatically notify/escalate via `agents.reports_to_agent_id` (from `V13`) or reassign `waiting_on` to the company owner (`responsible_user_id`), logging the escalation in `task_activity` + `TASK_THREAD`.
  - **Consistent badge counts:** The sidebar or Tasks header badge for *"Needs Input"* should count both tasks assigned to the human AND tasks blocked with `waiting_on_type = 'USER'`.

<details>
<summary>Backend Agent Guide — Waiting-On Queries & Escalation Hook</summary>

- **Things to design & verify:**
  1. Add fast filtered query params on `GET /api/companies/{companyId}/tasks`: `waitingOnMe=true`, `blocked=true`, `needsClarification=true`, plus a lightweight summary count endpoint for UI badges.
  2. Hook into agent pause/archive transitions (and a periodic scheduler sweep or lazy check) so any `PENDING` clarification addressed to a paused/archived agent emits an escalation notice to `reports_to_agent_id` (if active) or falls back to the human owner (`HUMAN_ONLY` / owner user) and records a `task.clarification_escalated` activity item.

</details>

<details>
<summary>Frontend Agent Guide — "Needs Your Input" Filter & Escalation Banner</summary>

- **Things to design & verify:**
  1. Add a prominent quick-filter pill/tab on the Tasks page: **Needs Your Input** (showing count badge) alongside All Tasks / My Tasks.
  2. Display clear *"Escalated from [Paused Agent]"* context on escalated clarification cards so the owner immediately understands why they are seeing the question.

</details>

---

## Phase 2 Exit Criteria

- Every task lazily owns a single `TASK_THREAD` where humans and agents comment, reply, render rich `contentParts`, and `@mention` each other in one unified timeline alongside `task_activity` field-change cards.
- Agents can raise structured clarifications (`HUMAN_ONLY`, `NOT_CREATOR`, `ANYONE`), transition the task cleanly to `BLOCKED` with `unblock_descriptor`, and resume via `STEERED`, `COALESCED`, or `WAKE_FALLBACK` delivery when answered.
- All 4 wake-loop safeguards pass automated tests (self-comment suppression, burst coalescing, 2-strike no-progress exponential throttle with human bypass, and cycle prevention).
- Paused/archived agent clarifications escalate cleanly to manager/owner and appear in the **Needs Your Input** queue.

## Phase 2 Frontend Checkpoint

<details>
<summary>Implementation, verification, and remaining work</summary>

- Task Detail subscribes to `/tasks/{taskId}/stream` even with no existing thread. It reconnects when the stream closes, merges live messages and field changes into the blackboard, updates clarification cards directly from the stream, and displays task-specific wakeup status from the timeline. Comments render Markdown and structured parts with mentions and reply attribution, preserve the request ID across a retry of the same payload, and display readable wakeup outcomes.
- `npm --prefix ui run build` and 106 frontend tests passed. Chrome fixture checks covered the blackboard, Markdown and replies, live clarifications, posting an answer with a choice and text, reconnect, the wake override, and Needs Your Input at 1440×900 and 390×844. The existing PostgreSQL integration report for `Phase2TasksIntegrationTest` passed.
- The final browser flow still needs a fresh Spring Boot build. The current backend checkout failed at `TaskWakeupService.toRunTrigger` because the switch omitted the newer `CHANGES_REQUESTED` enum value. `P2-D06`–`P2-D08` track live field edits, timeline pagination, and settled clarification delivery details.

</details>

---

## Phase 2 Coordination & Doubts

> **How to use this section:** Add new doubts to the table + collapsed `<details>` block below. Keep **both** the doubt and its solution collapsible with a single-line summary visible for human review (`OPEN` → `ANSWERED` → `COMPLETED`).

| ID | Raised By | Ask Whom | One-Liner Summary | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P2-D01 (Example)* | *Backend* | *Frontend* | *Unified Blackboard endpoint shape merging `chat_messages`, `task_activity`, and `clarifications`* | *TEMPLATE* |
| P2-D02 | Frontend | Backend | Unified Task Blackboard `GET .../timeline` shape, `TASK_THREAD` binding & `clientRequestId` + `targetUserIds` | COMPLETED |
| P2-D03 | Frontend | Backend | `task_clarifications` & `unblock_descriptor` DTOs, answer/dismiss endpoints, and 3-mode resume fields | COMPLETED |
| P2-D04 | Frontend | Backend | `task_wakeup_requests` status, throttle countdown, `wake-now` override, and mention `wakeupOutcomes` | COMPLETED |
| P2-D05 | Frontend | Backend | Waiting-On Radar filters (`waitingOnMe`, `blocked`, `needsClarification`) & `/tasks/radar` badge API | COMPLETED |
| P2-D06 | Frontend | Backend | Live delivery of ordinary task edits | COMPLETED |
| P2-D07 | Frontend | Backend | Unified timeline pagination and long-thread replay | COMPLETED |
| P2-D08 | Frontend | Backend | Persisted clarification delivery summary on reload | COMPLETED |

<details>
<summary>[COMPLETED] P2-D06 — Live delivery of ordinary task edits</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Evidence:** The UI consumes `task.activity` on the task stream. `TaskService.update` and `updateFromAgent` persist field-change activity but do not publish the standard edit event. The relation and mention paths call `emitTaskActivity` explicitly.
- **Question:** Can the ordinary update path publish the committed activity entry after the transaction commits so another open task view receives priority, assignee, and status edits live?
- **Answer:** Yes — `TaskService.emitTaskActivityStream` now schedules SSE broadcast via `TransactionSynchronizationManager.registerSynchronization` `afterCommit()` (with immediate fallback when no transaction synchronization is active) and emits `task.activity` on `TaskService.update`, `updateFromAgent`, `blockTask`, `unblockTask`, `returnTaskFromReviewOnChangesRequested`, `addParticipant`, `removeParticipant`, `removeParticipantByActor`, `attachLabel`, `detachLabel`, and `recordCustomActivity`. Verified in `Phase2TasksIntegrationTest#timelinePaginationDeliveryMetadataAndTaskEditSse` (both `PATCH /tasks/{taskId}` priority edit and `POST /tasks/{taskId}/labels/{labelId}` emit live `event:task.activity` on `GET /tasks/{taskId}/stream`).
- **Frontend Verification:** Verified `TaskBlackboard` already subscribes to `/tasks/{taskId}/stream` (`event: task.activity`), appends committed activity entries, and refreshes task state automatically.

</details>

<details>
<summary>[COMPLETED] P2-D07 — Unified timeline pagination and long-thread replay</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Evidence:** `TaskBlackboardResponse` omits `hasMore` and a continuation cursor. `getTimeline` reads at most 200 messages from `afterSeq=0`, only applies `beforeSeq` to activity, and slices the merged result to the requested limit.
- **Question:** Can `/timeline` return the newest page and a continuation cursor for messages, activity, and clarifications together, including threads with more than 200 messages?
- **Answer:** Implemented in `TaskBlackboardResponse` (`hasMore`, `nextBeforeCursor`, `nextBeforeSeq`), `TaskBlackboardController.timeline`, and `TaskBlackboardService.getTimeline`:
  - `GET /api/companies/{companyId}/tasks/{taskId}/timeline` now accepts `beforeCursor` (`"<isoInstant>|<uuid>"`), `before` (ISO `Instant`), or `beforeSeq` alongside `limit`, fetches `clampedLimit + 1` rows from each relevant source (`ChatService.listThreadMessagesBeforeSeqForInternal` / `listThreadMessagesBeforeTimestampForInternal`, `TaskService.runtimeListActivity` / `runtimeListActivityBeforeTimestamp`, and clarifications), merges across the window without capping at `afterSeq=0` + 200 messages, and returns the newest page plus `hasMore`, `nextBeforeCursor`, and `nextBeforeSeq`.
  - Verified in `Phase2TasksIntegrationTest#timelinePaginationDeliveryMetadataAndTaskEditSse` across a 205-comment + activity + clarification timeline (`>200` messages) paging cleanly with `beforeCursor` down to message `#1` with zero duplicates or gaps.
- **Frontend Verification:** Updated `TaskBlackboardPage`, `fetchTaskBlackboard`, and `TaskBlackboard` (`loadOlder`) to store `nextBeforeCursor` and pass `beforeCursor` when loading older timeline pages (falling back to `beforeSeq` when absent). Verified with unit tests in `TaskPhase2.test.tsx`.

</details>

<details>
<summary>[COMPLETED] P2-D08 — Persisted clarification delivery summary on reload</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Evidence:** `/answer` returns the delivery mode and run ID. The timeline and clarifications endpoints return the saved answer but omit delivery metadata, leaving a reopened card without the run outcome shown immediately after answering.
- **Question:** Can settled clarification reads expose the latest delivery mode and run ID from `task_clarification_deliveries`?
- **Answer:** Implemented on `TaskClarification` (`deliveryMode`, `resumedRunId`) via a `left join lateral` onto the newest `shiftwork_work.task_clarification_deliveries` row in `PostgresTaskClarificationRepository`, and hydrated in `TaskClarificationService.answer`. Both `GET /api/companies/{companyId}/tasks/{taskId}/clarifications` and `GET /api/companies/{companyId}/tasks/{taskId}/timeline` (`clarification` payload) now return `deliveryMode` (`STEERED | COALESCED | WAKE_FALLBACK`) and `resumedRunId` on reload. Verified in `Phase2TasksIntegrationTest#timelinePaginationDeliveryMetadataAndTaskEditSse`.
- **Frontend Verification:** Confirmed `TaskClarificationCard` renders persisted `deliveryMode` in the settled summary and updated it to also display `resumedRunId` (`#...`) inside the settled details body on reload. Verified in `TaskPhase2.test.tsx`.

</details>

<details>
<summary>[TEMPLATE] P2-D01 — Unified Blackboard endpoint shape merging `chat_messages`, `task_activity`, and `clarifications`</summary>

- **Raised By:** Backend · **Ask Whom:** Frontend
- **Question / Context:** Confirm whether Frontend prefers a single discriminated union timeline endpoint (`KIND = MESSAGE | ACTIVITY | CLARIFICATION`) or two parallel endpoints merged on the client by timestamp/cursor.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- *(Frontend response: Frontend strongly prefers a single discriminated union `GET /api/companies/{companyId}/tasks/{taskId}/timeline` returning `{ threadId, items, hasMore, nextBeforeCursor }` with `kind: 'MESSAGE' | 'ACTIVITY' | 'CLARIFICATION'` so initial load needs zero N+1 waterfalls; Frontend also merges live SSE events from `/chat/threads/{threadId}/stream` cleanly on top.)*

</details>

</details>

<details>
<summary>[COMPLETED] P2-D02 — Unified Task Blackboard timeline endpoint, lazy TASK_THREAD binding & idempotent comments</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - `TaskDetail.threadId?: string | null` (plus lazy creation on first open/comment via `GET .../tasks/{taskId}/timeline` or `POST .../chat/threads` with `{ threadKind: 'TASK_THREAD', taskId, reuseExisting: true }`).
  - `GET /api/companies/{companyId}/tasks/{taskId}/timeline?filter=ALL|DISCUSSION|CLARIFICATIONS|HISTORY` returning `{ threadId: string | null, items: TaskBlackboardItem[], hasMore: boolean, nextBeforeSeq: number | null }` where each item has `{ id, kind: 'MESSAGE' | 'ACTIVITY' | 'CLARIFICATION', createdAt, message?: ChatMessage, activity?: TaskActivityItem, clarification?: TaskClarification }`.
  - Extending `POST /api/companies/{companyId}/chat/threads/{threadId}/messages` (or `POST .../tasks/{taskId}/comments`) to accept `clientRequestId?: string` (idempotent per thread) and `targetUserIds?: string[]` alongside `targetAgentIds?: string[]` and `replyToMessageId?: string`.
  - Confirm whether `GET .../chat/threads/{threadId}/stream` emits `chat.message` / `chat.run.*` events for `TASK_THREAD` and whether `task.activity` / `task.clarification` SSE events are also emitted on that stream.

<details>
<summary>Solution / Answer (Confirmed by Backend in V17 / Control-Plane)</summary>

- **Lazy `TASK_THREAD` singleton (`V17` `chat_threads_unique_task_thread`):** Use `GET /api/companies/{companyId}/tasks/{taskId}/thread` (`ChatThreadSummary`) to lazily create or reuse the single `TASK_THREAD` for a task (no separate `threadId` column added on `TaskSummary`/`TaskDetail`).
- **Unified timeline:** `GET /api/companies/{companyId}/tasks/{taskId}/timeline?filter=ALL|DISCUSSION|ACTIVITY|CLARIFICATIONS&beforeSeq=&limit=` returns `TaskBlackboardResponse`: `{ threadId: UUID | null, items: Array<{ kind: 'MESSAGE' | 'ACTIVITY' | 'CLARIFICATION', id, createdAt, seq, message, activity, clarification }>, pendingClarifications: TaskClarification[], wakeupStatus: TaskWakeupStatusSummary }`.
- **Idempotent task comments & company-wide `@mentions`:** Use `POST /api/companies/{companyId}/tasks/{taskId}/comments` with `{ body, mentionAgentIds?, mentionUserIds?, replyToMessageId?, clientRequestId? }` (`201 Created` on insert, `200 OK` on deduplicated `clientRequestId` retry). Mentions resolve across all active company agents & members, auto-add `COLLABORATOR` task participants + `TASK_THREAD` agent participants, record `task.mentioned` activity, and return `{ threadId, message, mentionedAgentIds, mentionedUserIds, wakeups, deduplicated }`.
- **Live SSE:** `GET /api/companies/{companyId}/tasks/{taskId}/stream` (and `/chat/threads/{threadId}/stream` for that `threadId`) both broadcast `chat.message`, `chat.run.*`, `task.activity`, and `task.clarification` events.

</details>

</details>

<details>
<summary>[COMPLETED] P2-D03 — Structured Clarifications, unblockDescriptor & 3-mode resume DTOs</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - On `TaskSummary` & `TaskDetail`: `waitingOnType?: 'USER' | 'AGENT' | 'EXTERNAL' | null`, `waitingOnUserId?: string | null`, `waitingOnAgentId?: string | null`, `waitingOnLabel?: string | null`, `blockedReason?: 'NEEDS_CLARIFICATION' | 'WAITING_ON_DEPENDENCY' | 'WAITING_ON_APPROVAL' | 'EXTERNAL' | null`, `unblockDescriptor?: { waitingOnType, waitingOnUserId?, waitingOnAgentId?, waitingOnLabel?, reasonCode, nextAction?, escalatedFromAgentId?, escalatedFromAgentName? } | null`, `pendingClarificationCount?: number`, `hasEscalatedClarification?: boolean`.
  - `TaskClarification`: `{ id, taskId, chatMessageId?, requestedByType, requestedByAgentId?, requestedByUserId?, requestedByLabel, addresseeType, addresseeUserId?, addresseeAgentId?, addresseeLabel, resolverPolicy: 'HUMAN_ONLY' | 'NOT_CREATOR' | 'ANYONE', questionPayload: { prompt, options?: Array<{ id?: string; label: string; value?: string }>, allowFreeText?: boolean }, status: 'PENDING' | 'ANSWERED' | 'CANCELLED' | 'EXPIRED', answerPayload?: { text?: string | null; selectedOption?: string | null } | null, resolvedByType?, resolvedByLabel?, resolvedAt?, deliveryMode?: 'STEERED' | 'COALESCED' | 'WAKE_FALLBACK' | null, resumedRunId?: string | null, escalatedFromAgentId?, escalatedFromAgentName?, escalatedAt?, createdAt }`.
  - Endpoints: `GET /api/companies/{companyId}/tasks/{taskId}/clarifications`, `POST /api/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/answer` (`{ selectedOption?, text?, clientRequestId? }` → `200 TaskClarification`), and `POST .../dismiss` (`200 TaskClarification`).

<details>
<summary>Solution / Answer (Confirmed by Backend in V17 / Control-Plane)</summary>

- **On `TaskSummary` & `TaskDetail` (unwrapped summary):** `blockedDescriptor` (`UnblockDescriptor | null`: `{ waitingOnType: 'USER' | 'AGENT' | 'EXTERNAL', waitingOnUserId, waitingOnUserName, waitingOnAgentId, waitingOnAgentName, reasonCode: 'NEEDS_CLARIFICATION' | 'WAITING_ON_DEPENDENCY' | 'WAITING_ON_APPROVAL' | 'EXTERNAL', nextAction, clarificationId, blockedTransitionAt, blockedOwnerNotifiedAt }`) and `pendingClarificationCount` (`number`). Any transition out of `BLOCKED` automatically clears all `waiting_on_*` / `blocked_reason` / `unblock_descriptor` fields in DB.
- **Clarification endpoints (`TaskClarificationController`):**
  - `GET /api/companies/{companyId}/tasks/{taskId}/clarifications?status=` → `TaskClarification[]`
  - `POST /api/companies/{companyId}/tasks/{taskId}/clarifications` → `{ question, options?: string[], allowFreeText?, addresseeType?: 'USER'|'AGENT'|'ANY_HUMAN', addresseeUserId?, addresseeAgentId?, resolverPolicy?: 'HUMAN_ONLY'|'NOT_CREATOR'|'ANYONE', requestedByAgentId?, requestedByRunId?, nextAction?, pauseActiveRun?, expiresAt? }` → `201 TaskClarification` (pauses active run + transitions task to `BLOCKED`).
  - `POST /api/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/answer` → `{ answerText?, selectedOption?, extra?, actingAgentId? }` → `200 ClarificationAnswerResult` (`{ clarification, delivery, triggeredRunId, taskUnblocked }`), where `delivery` is `{ id, clarificationId, runId, deliveryMode: 'STEERED' | 'COALESCED' | 'WAKE_FALLBACK', payloadSha256, deliveredAt }`. Enforces `403` (`CLARIFICATION_HUMAN_ONLY`, `CLARIFICATION_SELF_RESOLVE_FORBIDDEN`).
  - `POST /api/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/dismiss` → `200 TaskClarification` (auto-unblocks when `pending == 0`).
  - `POST /api/companies/{companyId}/tasks/{taskId}/block` & `POST .../unblock` → `200 TaskDetail`.
- **`TaskClarification` exact shape:** `questionPayload` uses `{ question: string, options: string[], allowFreeText: boolean }`; `answerPayload` uses `{ answerText, selectedOption, extra }`; escalation fields are `escalatedAt, escalatedFromAgentId, escalatedFromAgentName, escalationReason`; `addresseeUserName` / `addresseeAgentName` carry resolved labels.

</details>

</details>

<details>
<summary>[COMPLETED] P2-D04 — Wakeup status, no-progress throttle notice, Wake-Now override & mention outcomes</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - `wakeupStatus` on `TaskDetail` (or `GET /api/companies/{companyId}/tasks/{taskId}/wakeup-status`): `{ state: 'IDLE' | 'PENDING' | 'COALESCED' | 'THROTTLED' | 'PAUSED_AGENT' | 'CYCLE_BLOCKED', agentId?, agentName?, wakeReason?, noProgressStreak?, eligibleAt?, cooldownRemainingSec?, message? }`.
  - `POST /api/companies/{companyId}/tasks/{taskId}/wake-now` returning `{ runId?: string; status?: RunStatus; wakeupStatus?: TaskWakeupStatus }` to let a human override throttle cooldown immediately.
  - On `POST .../messages` response (`{ userMessage, triggeredRuns, wakeupOutcomes? }`), include optional `wakeupOutcomes?: Array<{ agentId, agentName, status: 'TRIGGERED' | 'COALESCED' | 'THROTTLED' | 'PAUSED' | 'CYCLE_BLOCKED' | 'SELF_SUPPRESSED' | 'TERMINAL_TASK', eligibleAt?, reason? }>` so the UI explains transparently why a mentioned agent paused or waited on cooldown.

<details>
<summary>Solution / Answer (Confirmed by Backend in V17 / Control-Plane)</summary>

- **Wakeup status:** `GET /api/companies/{companyId}/tasks/{taskId}/wakeup-status` (also returned as `wakeupStatus` on `GET .../timeline`) returns `TaskWakeupStatusSummary`: `{ taskId, agentId, agentName, noProgressStreak, throttled: boolean, throttledUntil: Instant | null, suppressionReason: string | null, activeWakeup: TaskWakeupRequest | null }`, where `activeWakeup` includes `status: 'PENDING' | 'DISPATCHED' | 'COALESCED' | 'THROTTLED' | 'CANCELLED'`, `coalescedCount`, `eligibleAt`, `runId`, and `contextNotes`.
- **Manual human wake override:** `POST /api/companies/{companyId}/tasks/{taskId}/wake` (optional body `{ agentId? }`) returns `202 Accepted` with the started/active `TaskRun`, resets `noProgressStreak = 0`, clears `throttledUntil`, and bypasses backoff & cycle guards (just like any human comment).
- **Comment wakeup outcomes:** `POST /api/companies/{companyId}/tasks/{taskId}/comments` returns `wakeups: Array<{ agentId, agentName, status: TaskWakeupStatus, runId, suppressionReason, coalesced, deduplicated }>` reporting per-agent suppression (`SELF_COMMENT_SUPPRESSED`, `TERMINAL_TASK`, `DELEGATION_CYCLE_GUARD`, `NO_PROGRESS_THROTTLE`), coalescing, or dispatched `runId`.

</details>

</details>

<details>
<summary>[COMPLETED] P2-D05 — Waiting-On Radar filters & lightweight badge counts endpoint</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - `GET /api/companies/{companyId}/tasks` query params: `waitingOnMe=true`, `blocked=true`, `needsClarification=true`.
  - `GET /api/companies/{companyId}/tasks/radar-counts` returning `{ needsInputCount: number, waitingOnMeCount: number, assignedToMeCount: number, unreadCount: number }` so the left sidebar and Tasks header pill stay synced without fetching full task lists on every route. Confirm path and fields.

<details>
<summary>Solution / Answer (Confirmed by Backend in V17 / Control-Plane)</summary>

- **Task list filters confirmed:** `GET /api/companies/{companyId}/tasks` accepts `waitingOnMe=true`, `blocked=true`, and `needsClarification=true` (boolean params alongside existing Phase 1 filters).
- **Radar summary endpoint path & fields:** `GET /api/companies/{companyId}/tasks/radar` returns `TaskRadarSummary`: `{ needsInputCount, assignedToMeCount, waitingOnUserCount, pendingClarificationsCount, blockedCount }`.
- **Auto-escalation:** Pausing or archiving an agent in `AgentService` (and periodic `RunDispatcher` sweep) escalates all `PENDING` clarifications addressed to that agent up `reports_to_agent_id` to the nearest `ACTIVE` manager, or falls back to the company owner with `HUMAN_ONLY` policy and records `task.clarification_escalated` + system thread message.

</details>

</details>

---

## My Work

<details>
<summary>Frontend Agent's Work — Phase 2 (Unified Task Blackboard, Clarifications, Anti-Loop Wakeup UI & Waiting-On Radar)</summary>

> **Scope note:** All code changes were restricted strictly to `ui/**` (plus Frontend coordination items `P2-D01`–`P2-D08` in this file). No `backend/**` or `runner/**` files were modified by the UI Agent.

### Summary of Deliverables (`ui/`)

1. **Phase 2 Contracts & API Client ([`types.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/types.ts), [`api.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/api.ts), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts))**
   - Added `TaskClarification`, `TaskUnblockDescriptor`, `TaskWakeupStatus`, `TaskMentionWakeupOutcome`, `TaskBlackboardItem`, `TaskBlackboardPage`, and `TaskRadarCounts` types, along with `waitingOnMe`, `blocked`, and `needsClarification` list filter params.
   - Added `fetchTaskBlackboard`, `fetchTaskClarifications`, `answerTaskClarification`, `dismissTaskClarification`, `wakeTaskNow`, and `fetchTaskRadarCounts`, and extended comment creation to support `clientRequestId`, `targetUserIds` / `mentionUserIds`, and `wakeupOutcomes`.

2. **Unified Task Blackboard & Live `@Mentions` ([`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx), [`ChatAgentMention.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/ChatAgentMention.tsx), [`chatData.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/chatData.ts))**
   - Built `TaskBlackboard` merging `MESSAGE` (`TASK_THREAD`), `ACTIVITY` (`task_activity` diffs), and `CLARIFICATION` entries chronologically with *All*, *Discussion*, *Clarifications*, and *History* filters, pagination, and a client-side fallback merge when `/timeline` is unavailable.
   - Added compact Blackboard composer supporting `@Agent` and `@Person` autocomplete (`renderActorMentions`, IME `isComposing`-safe `Enter` handling), `replyToMessageId` quotes, idempotent `clientRequestId` retries, lazy `TASK_THREAD` binding, terminal-task (`DONE` / `CANCELLED`) non-wake guidance, `ChatVisualContent` rendering, and transparent `wakeupOutcomes` notices.
   - Subscribed to live `/tasks/{taskId}/stream` (and thread SSE reconnect/replay) handling `chat.*`, `task.activity`, and `task.clarification` events.

3. **Clarification Cards, Wakeup Throttle UI & Waiting-On Radar ([`TaskClarificationCard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskClarificationCard.tsx), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx), [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx), [`WorkspaceShell.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/WorkspaceShell.tsx), [`WorkspaceFlow.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/WorkspaceFlow.tsx), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css))**
   - Built `TaskClarificationCard` with quick-reply options, free-text input, `resolverPolicy` badges (*Human decision required* vs. *Peer or person can answer*), `"Escalated from [Agent]"` notices, and collapsible `<details>` settled Q&A records.
   - Added a pinned **"Waiting for clarification"** banner and no-progress throttle notice (*"Automatic wake paused after 2 runs with no progress..."* + **"Run now"** manual override calling `wakeTaskNow`).
   - Added **"Needs your input"** (with count badge), **Blocked**, and **Needs clarification** filter pills, `"Waiting on ..."` / `"Escalated"` card indicators, and a live `Tasks` attention count badge in `WorkspaceShell`.

4. **Backend Alignment & Verification Passes (`P2-D01`–`P2-D08` → `COMPLETED`)**
   - **V17 Route & DTO Alignment (during Phase 3 pass):** Aligned `api.ts`, `TaskBlackboard.tsx`, and `TaskClarificationCard.tsx` to V17 backend endpoints/shapes (`GET .../tasks/radar`, `POST .../tasks/{taskId}/wake`, `POST .../tasks/{taskId}/comments`, `filter=ACTIVITY` on `/timeline`, `blockedDescriptor`, `questionPayload.question`, `answerText`) with backward-compatible fallbacks.
   - **SSE Refresh Sync (`P2-D02` verification):** Wired `task.activity` and `task.clarification` SSE events cleanly in `types.ts`, `api.ts`, `chatData.ts`, and `TaskBlackboard.tsx`.
   - **Post-Phase-4 Backend Query/Delivery Sync (`P2-D06`–`P2-D08`):**
     - `P2-D06`: Confirmed `TaskBlackboard` already listens to `task.activity` on `/tasks/{taskId}/stream` and refreshes task state automatically.
     - `P2-D07`: Updated `TaskBlackboardPage`, `fetchTaskBlackboard`, and `TaskBlackboard` (`loadOlder`) to store `nextBeforeCursor` and pass `beforeCursor` for >200-message threads (falling back to `beforeSeq`).
     - `P2-D08`: Updated `TaskClarificationCard` to display persisted `resumedRunId` short reference alongside `deliveryMode` on settled clarifications after reload.
   - **Tests added:** 4 integration tests in [`TaskPhase2.test.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskPhase2.test.tsx) (`renders unified blackboard, answers escalated clarifications, and triggers manual wake-now override`, `filters Waiting-On Radar via Needs your input and displays sidebar badge count`, `streams live TASK_THREAD agent replies and renders rich contentParts in Task Blackboard`, `pages older timeline items via nextBeforeCursor and shows persisted resumedRunId on clarifications`).
   - **Verification results:** Passed initial Phase 2 checks (`14` test files, `99` tests passed + stubbed desktop `1440×900` / mobile `390×844` headless Chrome checks), V17/SSE sync checks (`15` files, `103` tests passed), and final Phases 1–4 full-suite verification (`npm --prefix ui run build && npm --prefix ui test -- --run`: `16` test files, `109` tests passed, `0` failed, `0` skipped).

</details>

<details>
<summary>Backend Agent's Work — Phase 2 Core (V17, Blackboard, Clarifications, 4-Layer Wakeups, Radar & Auto-Escalation; P2-D02–P2-D05)</summary>

- **Scope & Boundaries:** Strictly backend (`:domain`, `:database`, `:control-plane`, backend tests) and `tracker/tasks/phase2.md` (`P2-D02`–`P2-D05`). Zero `ui/**` files modified.

### 1. Migration & Domain Models (`V17` + `:domain`)
- Created [`V17__task_blackboard_clarifications_and_wakeups.sql`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V17__task_blackboard_clarifications_and_wakeups.sql):
  - Enforced single `TASK_THREAD` per task (`chat_threads_unique_task_thread` partial unique index) and idempotent `client_request_id` support on `chat_messages`.
  - Extended `task_runs_trigger_kind_check` with `COMMENT_WAKE`, `CLARIFICATION_ANSWERED`, and `BLOCKERS_RESOLVED`.
  - Extended `shiftwork_work.tasks` with `waiting_on_type`, `waiting_on_user_id`, `waiting_on_agent_id`, `blocked_reason`, `unblock_descriptor`, `blocked_transition_at`, `blocked_owner_notified_at`, `CHECK` constraints (`tasks_blocked_descriptor_only_when_blocked`, `tasks_waiting_on_actor_consistency`), and `tasks_waiting_on_radar`.
  - Created `shiftwork_work.task_clarifications`, `shiftwork_work.task_clarification_deliveries`, `shiftwork_work.task_wakeup_requests`, and `shiftwork_work.task_agent_wake_state`.
- Updated [`RunTrigger.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/RunTrigger.java) and added Phase 2 enums/models:
  - [`TaskWaitingOnType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWaitingOnType.java), [`TaskBlockedReason.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskBlockedReason.java), [`TaskClarificationAddresseeType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskClarificationAddresseeType.java), [`TaskClarificationResolverPolicy.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskClarificationResolverPolicy.java), [`TaskClarificationStatus.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskClarificationStatus.java), [`TaskClarificationDeliveryMode.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskClarificationDeliveryMode.java), [`TaskWakeupReason.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWakeupReason.java), [`TaskWakeupStatus.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWakeupStatus.java)
  - [`TaskPhase2Models.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskPhase2Models.java) (`BlackboardFilter`, `BlackboardItemKind`, `UnblockDescriptor`, `ClarificationQuestion`, `ClarificationAnswer`, `TaskClarification`, `TaskClarificationDelivery`, `ClarificationAnswerResult`, `TaskWakeupRequest`, `TaskWakeupStatusSummary`, `TaskRadarSummary`, `BlackboardItem`, `TaskBlackboardResponse`).

### 2. Feature 2.1 — Unified Task Blackboard (`TASK_THREAD`, `@mentions`, Live SSE & Prompts)
- Updated [`ChatRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/ChatRepository.java), [`PostgresChatRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresChatRepository.java), and [`ChatService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/chat/ChatService.java) with race-safe `findTaskThread`, `findOrCreateTaskThread`, `addThreadParticipant`, and `clientRequestId` idempotent message appends.
- Implemented [`TaskBlackboardService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardService.java) and [`TaskBlackboardController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardController.java):
  - `GET /api/companies/{companyId}/tasks/{taskId}/thread`
  - `GET /api/companies/{companyId}/tasks/{taskId}/timeline?filter=ALL|DISCUSSION|ACTIVITY|CLARIFICATIONS`
  - `POST /api/companies/{companyId}/tasks/{taskId}/comments` (`201` created / `200` deduplicated via `clientRequestId`, company-wide `@agent`/`@user` resolution auto-adding `COLLABORATOR` task participants & `TASK_THREAD` participants and recording `task.mentioned`)
  - `GET /api/companies/{companyId}/tasks/{taskId}/stream` SSE stream extending [`ChatStreamService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/chat/ChatStreamService.java) with `task.activity` and `task.clarification` alongside `chat.message` / `chat.run.*`.
- Added [`TaskContextPromptEnricher.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskContextPromptEnricher.java) wired into [`RunService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunService.java) and [`ChatPromptBuilder.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/chat/orchestration/ChatPromptBuilder.java).

### 3. Feature 2.2 — Structured Clarifications, `BLOCKED` Descriptor & 3-Mode Resume
- Created [`TaskClarificationRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskClarificationRepository.java), [`PostgresTaskClarificationRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskClarificationRepository.java), [`TaskClarificationService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationService.java), and [`TaskClarificationController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationController.java) (`/clarifications`, `/answer`, `/dismiss`, `/block`, `/unblock`).
- Enforced `HUMAN_ONLY` and `NOT_CREATOR` resolver policies (`403 CLARIFICATION_HUMAN_ONLY`, `403 CLARIFICATION_SELF_RESOLVE_FORBIDDEN`), paused active runs cleanly on clarification creation so `task_runs_one_active_per_task` never blocks resume, auto-unblocked to `TODO` when pending count reaches `0`, cleared `waiting_on_*`/`blocked_reason`/`unblock_descriptor` on any exit from `BLOCKED` (and in `TaskRunRepository.submit`), and delivered answers across 3 modes with `payload_sha256` logging:
  - `STEERED` via [`TaskRunSteeringRegistry.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/TaskRunSteeringRegistry.java)
  - `COALESCED` via [`TaskRunRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRunRepository.java) / [`PostgresTaskRunRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java) (`appendContextToQueuedTaskRun` updating `packet_payload`)
  - `WAKE_FALLBACK` enqueueing `CLARIFICATION_ANSWERED`.

### 4. Feature 2.3 — 4-Layer Anti-Loop Wakeups & Overrides
- Created [`TaskWakeupRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskWakeupRepository.java), [`PostgresTaskWakeupRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskWakeupRepository.java), [`TaskWakeupPolicy.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWakeupPolicy.java), and [`TaskWakeupService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWakeupService.java):
  - **Layer 1:** Self-comment & same-active-run suppression, plus terminal-task suppression.
  - **Layer 2:** Per-`(agent, task)` wakeup queue merging, idempotency, and burst coalescing (`coalescedCount`).
  - **Layer 3:** 2-strike no-progress exponential backoff (`2m -> 4m -> 8m -> 16m -> 30m` max) with **immediate human comment / `POST .../wake` bypass & streak reset**.
  - **Layer 4:** Trace ancestor cycle guard & `MAX_HOP_DEPTH = 3`.
- Exposed `GET .../wakeup-status` and `POST .../wake` (`202 TaskRun`), routed `TASK_THREAD` wakes in [`ChatRunOrchestrator.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/chat/ChatRunOrchestrator.java), and added scheduled dispatches in [`RunDispatcher.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunDispatcher.java).

### 5. Feature 2.4 — Waiting-On Radar & Auto-Escalation
- Added `waitingOnMe=true`, `blocked=true`, `needsClarification=true` filters on `GET /api/companies/{companyId}/tasks` and `GET /api/companies/{companyId}/tasks/radar` in [`TaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRepository.java), [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java), and [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java).
- Wired auto-escalation on `PAUSED`/`ARCHIVED` agent updates in [`AgentService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/agent/AgentService.java) (and periodic sweep in `RunDispatcher`) walking `reports_to_agent_id` to nearest `ACTIVE` manager or falling back to company owner (`HUMAN_ONLY`).
- Updated [`AuditAction.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/audit/core/AuditAction.java), [`DatabaseBoundaryTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java), answered `P2-D02`–`P2-D05` in `phase2.md`, and posted Supermemory checkpoint (`pwhhy4cJXsNusprmd1CgxN`).

### 6. Phase 2 Core Verification Evidence
- Added [`TaskPhase2UnitTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/task/TaskPhase2UnitTest.java) and [`Phase2TasksIntegrationTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/Phase2TasksIntegrationTest.java).
- **Phase 2 Core test run** (`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./backend/gradlew -p backend test integrationTest`):
  - `:test` (unit + ArchUnit): **37 suites, 78 tests, 0 failures, 0 errors, 0 skipped**.
  - `:integrationTest` (Docker PostgreSQL): **7 suites, 33 tests, 0 failures, 0 errors, 0 skipped**.

</details>

<details>
<summary>Backend Agent's Work — Follow-Up Doubt Resolutions (P2-D06–P2-D08 After Phase 4)</summary>

- **Scope & Boundaries:** Resolved open Frontend doubts `P2-D06`, `P2-D07`, and `P2-D08` in `phase2.md`. Strictly backend only (`ui/**` untouched).

### 1. `P2-D06` — Live `task.activity` SSE on Ordinary Task Edits After Commit
- Updated `emitTaskActivityStream` in [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L1048-L1076) to register `TransactionSynchronizationManager.registerSynchronization` `afterCommit()` callbacks (with immediate fallback when synchronization is inactive), broadcasting `task.activity` via `ChatStreamService`.
- Wired `emitTaskActivityStream` across `recordCustomActivity`, `update`, `updateFromAgent`, `blockTask`, `unblockTask`, `returnTaskFromReviewOnChangesRequested`, `addParticipant`, `removeParticipant`, `removeParticipantByActor`, `attachLabel`, and `detachLabel` ([`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L1014-L1034)).

### 2. `P2-D07` — Unified Timeline Pagination & `>200`-Message Replay
- Extended `TaskBlackboardResponse` in [`TaskPhase2Models.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskPhase2Models.java#L178-L190) with `hasMore`, `nextBeforeCursor`, and `nextBeforeSeq` (preserving the 4-arg constructor).
- Added bounded timestamp/sequence window queries in [`ChatRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/ChatRepository.java), [`PostgresChatRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresChatRepository.java) (`listMessagesBeforeTimestamp`), [`ChatService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/chat/ChatService.java) (`listThreadMessagesBeforeSeqForInternal`, `listThreadMessagesBeforeTimestampForInternal`), [`TaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRepository.java), [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java) (`listActivityBeforeTimestamp`), and [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java) (`runtimeListActivityBeforeTimestamp`).
- Updated [`TaskBlackboardController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardController.java) and [`TaskBlackboardService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardService.java) so `GET /api/companies/{companyId}/tasks/{taskId}/timeline` supports `beforeCursor` (`"<isoInstant>|<uuid>"`), `before` (ISO `Instant`), and `beforeSeq`, fetches `clampedLimit + 1` items across messages (`>200`-safe), activity, and clarifications without the old `afterSeq=0` 200-message cap, and returns newest pages downward with `hasMore`, `nextBeforeCursor`, and `nextBeforeSeq`.

### 3. `P2-D08` — Persisted Clarification Delivery Metadata on Reload
- Added `deliveryMode` (`TaskClarificationDeliveryMode`) and `resumedRunId` (`UUID`) to `TaskClarification` in [`TaskPhase2Models.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskPhase2Models.java) (preserving the 30-arg constructor).
- Added a `left join lateral` onto the newest `shiftwork_work.task_clarification_deliveries` row (`latest_delivery_mode`, `latest_delivery_run_id`) in [`PostgresTaskClarificationRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskClarificationRepository.java) and hydrated `answered` on `POST .../answer` in [`TaskClarificationService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationService.java#L342-L352), exposing `deliveryMode` and `resumedRunId` across `/answer`, `/clarifications`, and `/timeline`.

### 4. Follow-Up Verification Evidence
- Added end-to-end integration test `timelinePaginationDeliveryMetadataAndTaskEditSse()` in [`Phase2TasksIntegrationTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/Phase2TasksIntegrationTest.java#L333-L459) covering `P2-D08` (`deliveryMode` + `resumedRunId` persistence), `P2-D06` (live `event:task.activity` SSE on `PATCH /tasks/{id}` priority change and `task.label_added`), and `P2-D07` (cursor pagination across 205 comments + activity + clarification down to message `#1` with 0 duplicates/gaps).
- **Cumulative full backend test run after follow-up edits** (`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./backend/gradlew -p backend test integrationTest`):
  - `:test` (unit + ArchUnit): **39 suites, 86 tests, 0 failures, 0 errors, 0 skipped**.
  - `:integrationTest` (Docker PostgreSQL): **9 suites, 37 tests, 0 failures, 0 errors, 0 skipped**.
- `git diff --check backend/ tracker/tasks/phase2.md` exited `0`; recorded update in Supermemory (`XfBcme4SKYGXxKJiJx1LJa`).

</details>
