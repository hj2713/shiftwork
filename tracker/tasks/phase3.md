# Phase 3: Configurable Agent Task Creation, Dependency DAG & Beads-Style Ready Queue

- **Roadmap Index:** [`README.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/README.md)
- **Previous Phases:** [`phase1.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase1.md), [`phase2.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase2.md) *(Summarized below—no need to re-read)*
- **Next Phase:** [`phase4.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase4.md)

---

## Goal of Phase 3

Let agents **create and assign tasks safely** using configurable per-agent allowances and approvals, connect tasks into **Parent/Subtask hierarchies and `BLOCKS` dependency graphs**, and introduce a Beads-inspired **"Ready-to-Work Queue" (Idea 2)** that tells both humans and agents *which tasks are actually unblocked and ready to assign or run right now*.

---

## Recap of Phases 1 & 2 (Self-Contained Context)

- **Phase 1:** `tasks` supports human or agent primary assignees (mutually exclusive), `created_by_type` / `created_by_agent_id` / `created_by_run_id`, `task_participants`, `task_read_states`, `task_labels`, `task_activity` field diffs, `contract_version` / `task_contract_revisions`, and optimistic `version`.
- **Phase 2:** Each task has a unified `TASK_THREAD` blackboard, `@mentions`, structured `task_clarifications` + `unblock_descriptor` (`waiting_on`), 3-mode resume delivery, and **4-layer infinite wake-loop protection** (`task_wakeup_requests` + no-progress backoff throttle).

---

## Agent Initial Context (Expand Your Role First)

<details>
<summary>Backend Agent Initial Context — Agent Permissions, Approvals & Tool Surfaces (Non-Strict)</summary>

> **Exploration Rule:** Inspect `backend/domain/`, `backend/control-plane/`, `backend/database/`, `backend/tool-adapter/`, and `runner/src/` freely before designing schemas or endpoints. Check the latest Flyway `V*` migration before numbering your migration.

- **Key Existing Building Blocks to Inspect:**
  - **Agent Permissions (`V5`):** `agents.permissions_json` (`AgentSettings.Permissions`) already stores `canCreateTasks` and `canAssignTasksWithinCompany`. Phase 3 turns this into rich, enforced **per-agent allowances** (`DISABLED` | `PROPOSE_APPROVAL` | `DIRECT`, quotas, depth caps).
  - **Approvals Inbox (`V13`):** `shiftwork_work.approvals` (`ApprovalService`, `ApprovalController`, `ApprovalActionKind`) already supports human approve/reject flows with payload diffs!
  - **Agent Tool & Runner Protocol:** Inspect `backend/tool-adapter/` (and `D-129` capability token checks) plus `tracker/agent harness/phase-2-universal-acp-and-spill-store.md` (which notes planned MCP tools like `shiftwork_create_subtask` / `shiftwork_task_status`).
- **Core Rule for Phase 3:**
  - Never let an agent bypass company boundaries, depth limits, duplicate guards, or delegation cycle checks—even via MCP or internal runner calls. Enforce all invariants in the Java service/repository layer.

</details>

<details>
<summary>Frontend Agent Initial Context — Agent Settings, Subtask Trees & Ready Queue UX (Non-Strict)</summary>

> **Exploration Rule:** Inspect `ui/src/AgentWorkspace.tsx` (Permissions tab), `ui/src/CompanyGovernance.tsx` (Approvals inbox), and `ui/src/TaskWorkspace.tsx`. Follow `.agents/skills/design-taste-frontend/SKILL.md` and verify both `1440×900` and `390×844` viewports.

- **Core UX Goals:**
  - Give owners clear, non-intimidating controls per agent for task creation (**Off / Propose for approval / Direct within limits**).
  - Keep subtasks and blocker graphs clean and readable on Task Detail (showing *Blocked by* and *Blocking* pills clearly), and make the **Ready Queue** the easiest way to answer *"What can we assign or start next?"*.

</details>

---

## Feature 3.1: Configurable Agent Task-Creation & Assignment Allowances

- **What the company gets:** Each agent can be configured individually with how it creates and assigns tasks:
  - **Disabled** (agent cannot create tasks),
  - **Propose for Approval** (agent drafts tasks/subtasks into Shiftwork's Approvals inbox; creating them only happens once a human approves), or
  - **Direct (within Guardrails)** (agent creates tasks immediately, bounded by strict blast-radius safeguards).
- **Important learnings & anti-bug rules to keep in mind:**
  - **Structural depth flattening (Paperclip `MAX_AGENT_TASK_HIERARCHY_DEPTH = 2` learning):** Humans can nest subtasks freely, **but** agents can create at most `Parent → Child`. If a Child agent tries to spawn a Grandchild, automatically flatten it as a sibling under the same parent (or reject if configured strict) so agents never create infinite recursive subtask trees!
  - **Volume & cost blast-radius caps:** Enforce configurable per-agent `maxTasksPerRun` (default e.g. `5`) and `maxTasksPerHour` (default e.g. `20`), plus `canAssignToAgents`, `canAssignToHumans`, and optional `allowedAssigneeAgentIds` scope.
  - **Idempotency + Duplicate Open-Title Guard (Paperclip learning):** Require/support an `idempotencyKey` per agent task-create request and block creating an identical normalized title among open tasks under the same parent unless `allowDuplicate = true`—stopping retry loops from cloning 10 identical tasks.
  - **Valid target checks:** An agent can never assign a task to an `ARCHIVED` or `PAUSED` agent (if `PAUSED`, allow creation unassigned or fail clearly unless explicitly permitted) and never outside its own `company_id`.

<details>
<summary>Backend Agent Guide — Per-Agent Allowance Policy, Quotas, Approval Integration & Idempotency</summary>

- **Things to design & verify:**
  1. Extend `AgentSettings.Permissions` (and `permissions_json` backward-compatibly with sensible defaults) to include:
     - `taskCreationMode`: `DISABLED` | `PROPOSE_APPROVAL` | `DIRECT` (mapping existing `canCreateTasks: false` → `DISABLED` and `true` → `DIRECT` cleanly for legacy agents)
     - `canAssignToAgents` (existing `canAssignTasksWithinCompany`), `canAssignToHumans` (default `false` or configurable)
     - `maxTasksPerRun` (nullable/bounded int), `maxTasksPerHour` (nullable/bounded int), `maxAgentHierarchyDepth` (default `2`), `allowedTaskTypes` (optional list for Phase 4 forward-compat).
  2. Add `task_create_idempotency_keys` (or idempotency table + partial unique index on open normalized `(company_id, coalesce(parent_task_id, root), lower(btrim(title)))`) so retries return the original task cleanly (`200`/`201`) instead of creating duplicates.
  3. Add an `ApprovalActionKind` (e.g., `CREATE_TASK` / `CREATE_SUBTASKS`) in `approvals` (`V13`) so `PROPOSE_APPROVAL` agent requests appear in the company Approvals Inbox with full task draft payload, and approving atomically creates the task(s) with `created_by_agent_id` preserved!
  4. Record `task.created_by_agent` and `task.proposed_by_agent` in `task_activity` + parent task's activity when creating subtasks.

</details>

<details>
<summary>Frontend Agent Guide — Agent Allowance Controls & Proposed-Task Approval Cards</summary>

- **Things to design & verify:**
  1. Update the **Agent → Permissions** tab so owners can pick **Task Creation Mode** (*Disabled*, *Require approval*, *Create directly*), toggle *Can assign to humans* / *Can assign to other agents*, and adjust simple numeric caps (*Max per run*, *Max per hour*).
  2. In the **Approvals Inbox**, render `CREATE_TASK` proposals cleanly with the proposed title, description, priority, suggested assignee, and parent task link, allowing 1-click **Approve & Create** or **Reject**.

</details>

---

## Feature 3.2: Subtasks (`parent_task_id`) & Typed Dependency Graph (`BLOCKS`, `DISCOVERED_FROM`, `RELATES_TO`)

- **What the company gets:** Complex work breaks down cleanly into **Subtasks** under a parent task, plus explicit **Blocker links** (*Task A blocks Task B*), **Discovery links** (*Bug B was discovered while working on Task A*, inspired by Beads), and **Related links**.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Cycle prevention (DAG invariant):** Never allow `Task A` to be its own ancestor or create `A blocks B` + `B blocks A` (check transitive closure via Postgres recursive query `WITH RECURSIVE` before inserting!).
  - **Delegation cycle guard (Paperclip learning):** Reject creating or assigning a subtask back to an agent that already owns an open ancestor task in the same chain (`409 Delegation cycle`) unless explicitly overridden by a human—preventing A → B → A delegation ping-pong.
  - **Guard `IN_PROGRESS` against unresolved blockers (Paperclip learning):** A task **cannot** transition to `IN_PROGRESS` (or start an automated run) if any task in its `BLOCKS` prerequisites is not `DONE` (return `422` listing the blocking task keys `SW-12`, `SW-15`).

<details>
<summary>Backend Agent Guide — `parent_task_id`, `task_relations` DAG Validation & Blocker Guards</summary>

- **Things to design & verify:**
  1. Add `parent_task_id` (`REFERENCES tasks(id) ON DELETE SET NULL`) and `hierarchy_depth` (INTEGER default `0`) to `tasks`. Implement agent depth flattening (`depth >= maxAgentHierarchyDepth` flattens parent to sibling's parent) while allowing humans arbitrary nesting up to a safe safety cap (e.g. `10`).
  2. Create `task_relations` (`id`, `company_id`, `source_task_id`, `target_task_id`, `relation_type` `BLOCKS|DISCOVERED_FROM|RELATES_TO`, `created_by_type`, `created_by_user_id`, `created_by_agent_id`, `created_at`) with unique constraint `(company_id, source_task_id, target_task_id, relation_type)` and `source_task_id <> target_task_id`.
  3. Enforce recursive cycle checks in `PostgresTaskRepository` for both `parent_task_id` and `BLOCKS` edges, plus Paperclip-style delegation cycle detection when an agent creates/assigns a child task.
  4. Enforce in `TaskService` and `RunService`: moving to `IN_PROGRESS` or starting a run fails cleanly (`422 BLOCKED_BY_DEPENDENCIES`) if any `BLOCKS` prerequisite is not `DONE`.
  5. Log link additions/removals and subtask creations in `task_activity` on *both* tasks so neither side misses context.

</details>

<details>
<summary>Frontend Agent Guide — Subtasks Tree, Dependency Pickers & Blocker Warning States</summary>

- **Things to design & verify:**
  1. On Task Detail, add a **Subtasks** section (progress bar `2/5 done`, quick "+ Add subtask", nested summary list) and a **Dependencies** section (*Blocked by*, *Blocking*, *Discovered from*, *Related*).
  2. If a task has unresolved blockers, disable **Start run** (or show a clear warning explanation listing clickable `SW-xx` blocker chips) and prevent dragging into `In Progress` on the board with a clear message.

</details>

---

## Feature 3.3: Beads-Inspired "Ready-to-Work Queue" & Auto-Unblock Wakeups

- **What the company gets:** A dedicated **"Ready to Work"** view (and agent query tool) that automatically computes which tasks are **truly actionable right now**—meaning: status is `TODO` (or triaged `BACKLOG`), not waiting on clarification, and **zero unresolved `BLOCKS` dependencies**. Plus, the moment a blocker finishes, downstream tasks auto-wake!
- **Important learnings & anti-bug rules to keep in mind:**
  - **Answers "When should we assign/run?":** Instead of guessing from a noisy backlog of 50 tasks, owners see a crisp **Ready Queue** (unassigned ready tasks needing an owner + assigned ready tasks waiting to run) vs. **Waiting on Blockers** vs. **Needs Triage**.
  - **Automatic downstream & parent wakeups (Paperclip + Beads learning):**
    - When `Task A` transitions to `DONE` (and if it used a `V14` run workspace, optionally check if workspace changes are finalized/merged or clearly flag merge status), find every dependent task where `Task A` was its *last* unresolved blocker → log `task.unblocked` in `task_activity` and enqueue a `BLOCKERS_RESOLVED` wakeup (via Phase 2's anti-loop wakeup engine) if assigned to an active scheduled/wakeable agent!
    - When the *last* open subtask under a parent finishes (`DONE`/`CANCELLED`), wake/notify the parent task's owner (`ALL_SUBTASKS_COMPLETED`).

<details>
<summary>Backend Agent Guide — Deterministic `ready=true` Query & Auto-Unblock Event Hooks</summary>

- **Things to design & verify:**
  1. Add `readyOnly=true` (and `triageState` / `unblockedOnly=true`) to `GET /api/companies/{companyId}/tasks` using a single clean SQL predicate: status in actionable states (`TODO`), `blocked_reason IS NULL`, no `PENDING` clarification, and `NOT EXISTS` any `BLOCKS` relation pointing to a non-`DONE` prerequisite.
  2. Support sorting the Ready Queue deterministically (e.g., `priority DESC, due_at ASC NULLS LAST, created_at ASC`) so both UI and agents pick the highest-leverage unblocked task first.
  3. On `status -> DONE` transitions, inspect outgoing `BLOCKS` edges and `parent_task_id`:
     - For newly unblocked tasks, record `task.dependencies_resolved` in `task_activity` and trigger Phase 2's `TaskWakeupService` (`BLOCKERS_RESOLVED`).
     - If all sibling subtasks of `parent_task_id` are now `DONE`/`CANCELLED`, record `task.subtasks_completed` and wake/notify the parent's assignee (agent wakeup or human unread/inbox notice).

</details>

<details>
<summary>Frontend Agent Guide — Ready-to-Work Tab, Unassigned Triage Queue & Unblock Badges</summary>

- **Things to design & verify:**
  1. Add a **"Ready"** quick view/tab on the Tasks workspace splitting cleanly into:
     - **Ready & Unassigned** (actionable work waiting for you to assign a human or agent)
     - **Ready & Assigned** (ready to start/run)
     - **Blocked by Dependencies** (showing which `SW-xx` tasks must finish first)
  2. Surface clear toast/timeline indicators when finishing one task automatically unblocks downstream tasks (*"Completing SW-12 unblocked SW-14 and SW-15"*).

</details>

---

## Feature 3.4: Agent-Callable Task API & MCP Tool Bridge Readiness

- **What the company gets:** Connected agents (via server runs, local runner, or `shiftwork-mcp` from Harness Phase 2) have clean, capability-checked tools to **inspect Ready tasks**, **create subtasks/tasks (respecting Feature 3.1 allowances)**, **comment / ask clarifications**, and **update status / claim work**.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Capability-scoped tokens (`D-129`):** Never allow an agent to impersonate another agent or act outside its `(company_id, agent_id, run_id)` boundary.
  - **Explicit agent endpoints vs. user endpoints:** Agent/runner calls authenticate with the run's short-lived scoped capability token (or runner auth + run context), automatically populating `created_by_agent_id`, `created_by_run_id`, and `actor_type = 'AGENT'`.

<details>
<summary>Backend Agent Guide — Agent Task Endpoints & `shiftwork-mcp` Tool Definitions</summary>

- **Things to design & verify:**
  1. Expose agent-scoped task tool handlers (in `tool-adapter` / `control-plane` matching `D-129` HMAC capability tokens and runner protocol):
     - `tasks_list_ready` (returns compact token-efficient JSON of unblocked tasks)
     - `task_get_context` (returns task details, frozen contract, linked docs, blockers, and recent blackboard messages)
     - `task_create` (enforces Feature 3.1 allowance: `DISABLED` / `PROPOSE_APPROVAL` / `DIRECT`, depth flattening, quotas, idempotency)
     - `task_update` / `task_comment` / `task_ask_clarification` / `task_link_relation`
  2. Verify via integration tests that a token for `Agent A` cannot create/modify tasks in another company, cannot bypass `DISABLED` or `PROPOSE_APPROVAL`, and accurately attributes every activity/comment row to `Agent A` + `runId`.

</details>

<details>
<summary>Frontend Agent Guide — Agent-Created Task Attribution & Proposal Visibility</summary>

- **Things to design & verify:**
  1. Ensure agent-created tasks display a clear badge/tooltip (*"Created by [Agent Name] during Run #..."*) and link cleanly back to the parent task or run trace when applicable.
  2. When an agent is set to `PROPOSE_APPROVAL`, show a subtle banner on its agent detail / tasks filter if it has pending task proposals awaiting review.

</details>

---

## Phase 3 Exit Criteria

- Agents create/propose tasks according to their per-agent allowance (`DISABLED` | `PROPOSE_APPROVAL` | `DIRECT`), obeying per-run/per-hour quotas, depth-2 flattening, idempotency keys, and duplicate-title checks.
- Subtasks and `BLOCKS` / `DISCOVERED_FROM` / `RELATES_TO` graphs prevent cycles, block `IN_PROGRESS` / run starts while prerequisites remain open, and automatically wake downstream/parent tasks when blockers finish.
- The **Ready-to-Work Queue** accurately separates unblocked ready work from blocked or waiting work for both humans and agents.
- Agent tool endpoints enforce company isolation, `D-129` capability scoping, and exact `AGENT` attribution.

---

## Phase 3 Coordination & Doubts

> **How to use this section:** Add new doubts to the table + collapsed `<details>` block below. Keep **both** the doubt and its solution collapsible with a crisp one-liner summary (`OPEN` → `ANSWERED` → `COMPLETED`).

| ID | Raised By | Ask Whom | One-Liner Summary | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P3-D01 (Example)* | *Backend* | *Human* | *Default per-agent task creation quotas (`maxTasksPerRun`, `maxTasksPerHour`) for existing agents* | *TEMPLATE* |
| P3-D02 | Frontend | Backend | Extended `AgentPermissions` allowance fields & `CREATE_TASK`/`CREATE_SUBTASKS` approval payload schema | COMPLETED |
| P3-D03 | Frontend | Backend | Subtasks (`parentTaskId`, `GET .../subtasks`), `task_relations` CRUD & `422 BLOCKED_BY_DEPENDENCIES` shape | COMPLETED |
| P3-D04 | Frontend | Backend | Ready Queue query (`readyOnly=true`), `blockingTaskKeys` summary fields & auto-unblock response metadata | COMPLETED |

<details>
<summary>[TEMPLATE] P3-D01 — Default per-agent task creation quotas (`maxTasksPerRun`, `maxTasksPerHour`) for existing agents</summary>

- **Raised By:** Backend · **Ask Whom:** Human
- **Question / Context:** Existing `V5` agents default `canCreateTasks = true`. Confirm default numeric caps (e.g., `5/run`, `20/hour`) and whether `canAssignToHumans` defaults to `false` for safety.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- *(Human or Backend confirms exact defaults and migration backfill rule here.)*

</details>

</details>

<details>
<summary>[COMPLETED] P3-D02 — Extended `AgentPermissions` allowance fields & `CREATE_TASK`/`CREATE_SUBTASKS` approval payloads</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI sends and reads backward-compatible extensions on `Agent.permissions`:
  - `taskCreationMode?: 'DISABLED' | 'PROPOSE_APPROVAL' | 'DIRECT'` (keeping `canCreateTasks = mode !== 'DISABLED'`)
  - `canAssignToAgents?: boolean` (synced with `canAssignTasksWithinCompany`), `canAssignToHumans?: boolean`
  - `maxTasksPerRun?: number | null`, `maxTasksPerHour?: number | null`, `maxAgentHierarchyDepth?: number | null`, `allowedAssigneeAgentIds?: string[]`
  - On `ApprovalRequest`: `actionKind` supporting `'CREATE_TASK' | 'CREATE_SUBTASKS'` with structured fields in `payloadDiffJson` (`title`, `description?`, `priority?`, `parentTaskId?`, `parentIssueKey?`, `assignedAgentId?`, `assignedAgentName?`, `assigneeType?`, `assigneeUserId?`, `assigneeUserName?`, `acceptanceCriteria?`, `tasks?`).
  - Confirm exact field names and whether `GET /api/companies/{companyId}/approvals?agentId=...` or client filtering should power the agent proposal banner.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- **Authoritative Backend Contract (Shipped in `V18` + `AgentSettings` + `ApprovalController`):**
  1. `AgentSettings.Permissions` now persists and accepts all requested fields:
     - `taskCreationMode`: `'DISABLED' | 'PROPOSE_APPROVAL' | 'DIRECT'` (V18 backfills legacy agents from `canCreateTasks`, keeping `canCreateTasks = taskCreationMode != 'DISABLED'`)
     - `canAssignToAgents` (synced 1:1 with `canAssignTasksWithinCompany`), `canAssignToHumans` (default `false`)
     - `maxTasksPerRun` (`1..100` or `null`, default `5`), `maxTasksPerHour` (`1..500` or `null`, default `20`), `maxAgentHierarchyDepth` (`1..5`, default `2`)
     - `allowedAssigneeAgentIds` (`UUID[]`, validated within company), `allowedTaskTypes` (`string[]`)
  2. `ApprovalActionKind` supports `'CREATE_TASK'` and `'CREATE_SUBTASKS'`, and `ApprovalRequest` now also includes `approvedTaskId?: string | null` (and `DecisionOutcome.approvedTaskId` returned on `POST .../decide`). `payloadDiffJson` includes `title`, `description?`, `status?`, `priority?`, `assigneeType?`, `assignedAgentId?`, `assigneeUserId?`, `acceptanceCriteria?`, `parentTaskId?`, `parentTaskKey?`, `parentIssueKey?`, `flattenedFromParentId?`.
  3. `GET /api/companies/{companyId}/approvals?status=...&agentId=...` supports optional `agentId` server-side filtering (or omit `agentId` and filter client-side).

</details>

</details>

<details>
<summary>[COMPLETED] P3-D03 — Subtasks hierarchy, `task_relations` CRUD & blocker guard error shape</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI integrates:
  - `TaskSummary` / `TaskDetail`: `parentTaskId`, `parentIssueKey`, `parentTitle`, `hierarchyDepth`, `subtaskCount`, `completedSubtaskCount`, `unfinishedBlockerCount`, `blockingTaskKeys`.
  - `POST /tasks` and `PATCH /tasks/{taskId}` accepting `parentTaskId?: string | null`.
  - `GET /api/companies/{companyId}/tasks/{taskId}/subtasks` returning `TaskSummary[]`.
  - `GET /api/companies/{companyId}/tasks/{taskId}/relations` returning `TaskRelation[]` (`{ id, companyId, sourceTaskId, sourceIssueKey, sourceTitle, sourceStatus, targetTaskId, targetIssueKey, targetTitle, targetStatus, relationType: 'BLOCKS' | 'DISCOVERED_FROM' | 'RELATES_TO', createdByType?, createdByLabel?, createdAt }`), `POST .../relations` (`{ sourceTaskId, targetTaskId, relationType }`), and `DELETE .../relations/{relationId}`.
  - Confirm `422` (`BLOCKED_BY_DEPENDENCIES`) error payload (`{ code: 'BLOCKED_BY_DEPENDENCIES', blockingTaskKeys: string[], message: string }`) on `PATCH /tasks/{taskId}` (`status -> IN_PROGRESS`) and `POST /tasks/{taskId}/runs`, plus `409` (`DELEGATION_CYCLE` / `DEPENDENCY_CYCLE`) when adding cycles.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- **Authoritative Backend Contract (Shipped in `TaskRepository` / `TaskController` / `RunService`):**
  1. `TaskRepository.Summary` (unwrapped into `TaskDetail` too) exposes: `parentTaskId`, `parentTaskKey`, `hierarchyDepth`, `subtaskCount`, `completedSubtaskCount`, `unresolvedBlockerCount`, `readyToWork`.
  2. `POST /api/companies/{companyId}/tasks` and `PATCH /api/companies/{companyId}/tasks/{taskId}` accept `parentTaskId` (and optional `allowDelegationCycle?: boolean` for humans). Human depth cap is `10`; agent depth cap defaults to `2` with automatic flattening to sibling unless `strictDepthRejection: true`.
  3. Subtasks & Dependencies endpoints:
     - `GET /api/companies/{companyId}/tasks/{taskId}/subtasks` -> `List<TaskSubtaskSummary>` (`id, taskKey, title, status, priority, hierarchyDepth, assigneeType, assigneeUserId, assignedAgentId, assigneeDisplayName, activeRunStatus, unresolvedBlockerCount, readyToWork, updatedAt`).
     - `GET /api/companies/{companyId}/tasks/{taskId}/dependencies` -> `TaskDependenciesView` (`{ taskId, parentTask, subtasks, subtaskProgress: { totalCount, doneCount, cancelledCount, openCount }, blockedBy, blocking, discoveredFrom, discoveredTasks, relatesTo }`).
     - `GET /api/companies/{companyId}/tasks/{taskId}/relations` -> `List<TaskRelation>` (`id, companyId, sourceTaskId, sourceTaskKey, sourceTitle, sourceStatus, targetTaskId, targetTaskKey, targetTitle, targetStatus, relationType, createdByType, createdByUserId, createdByAgentId, createdByLabel, createdAt`).
     - `POST /api/companies/{companyId}/tasks/{taskId}/relations` accepts `{ targetTaskId, relationType, direction?: "OUTGOING"|"INCOMING", sourceTaskId? }` (`201 Created`); `DELETE .../relations/{relationId}` (`204 No Content`).
  4. Error codes: `422 BLOCKED_BY_DEPENDENCIES` has standard `{ error: { code, message, details: { blockers, blockingTaskKeys } } }` (verify `ApiExceptionHandler` envelope; `details.blockingTaskKeys` lists prerequisite keys and `details.blockers` lists `TaskRef` objects). Cycles return `409 DEPENDENCY_CYCLE_DETECTED` (transitive `BLOCKS` cycle), `409 HIERARCHY_CYCLE_DETECTED` (parent cycle), or `409 DELEGATION_CYCLE`.

</details>

</details>

<details>
<summary>[COMPLETED] P3-D04 — Ready-to-Work Queue filtering (`readyOnly=true`) & auto-unblock wakeup feedback</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI supports:
  - `GET /api/companies/{companyId}/tasks?readyOnly=true` returning actionable, unblocked tasks sorted deterministically (`priority DESC, dueAt ASC NULLS LAST, createdAt ASC`), plus optional `isReady?: boolean` on `TaskSummary` and `readyCount?: number` / `blockedByDependenciesCount?: number` on `/tasks/radar`.
  - When `PATCH /tasks/{taskId}` transitions a task to `DONE`, returning optional `unblockedTasks?: Array<{ id: string; issueKey: string; title: string }>` (or letting UI read newly unblocked downstream tasks from the dependency list) so UI can announce *"Completing SW-12 unblocked SW-14 and SW-15"*.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- **Authoritative Backend Contract (Shipped in `TaskController` / `TaskService` / `AgentTaskToolController`):**
  1. `GET /api/companies/{companyId}/tasks` supports `readyOnly=true` (or `ready=true`), `unblockedOnly=true`, `parentTaskId=...`, `rootOnly=true`, and `sort=READY|RECENT` (`readyOnly=true` automatically sorts `priority DESC, due_at ASC NULLS LAST, created_at ASC, id ASC`). Also available directly at `GET /api/companies/{companyId}/tasks/ready`. Each `Summary` includes `readyToWork: boolean` and `unresolvedBlockerCount: int`.
  2. When a task transitions to `DONE` (or a subtask transitions to `DONE`/`CANCELLED`), `TaskService.onTaskTransitioned` logs `task.dependencies_resolved` on newly unblocked downstream dependents, emits `task.activity` SSE on their streams, and schedules `BLOCKERS_RESOLVED` / `ALL_SUBTASKS_COMPLETED` wakeups via `TaskWakeupService`. UI can read `blocking` from `/dependencies` before transition or consume the `task.activity` SSE / timeline entries (`task.dependencies_resolved`, `task.subtasks_completed`).
  3. Agent-callable `D-129` capability endpoints are also live at `/api/agent-tools/companies/{companyId}/...` (`GET /tools`, `GET /tasks/ready`, `GET /tasks/{taskId}/context`, `POST /tasks`, `PATCH /tasks/{taskId}`, `POST /tasks/{taskId}/comments`, `POST /tasks/{taskId}/clarifications`, `POST /tasks/{taskId}/relations`).

</details>

</details>

---

## My Work

<details>
<summary>Backend Agent's Work — Phase 3 Complete (V18, Agent Task Allowances, Subtasks, DAG, Ready Queue & D-129 Agent API; P3-D02–P3-D04)</summary>

- **Scope & Boundaries:** Strictly backend (`:domain`, `:tool-adapter`, `:database`, `:control-plane`, backend tests) and `tracker/tasks/phase3.md` (`P3-D02`–`P3-D04`). Zero `ui/**` files modified.

### 1. Migration & Domain Models (`V18` + `:domain`)
- Created [`V18__agent_task_allowances_subtasks_dag_and_idempotency.sql`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V18__agent_task_allowances_subtasks_dag_and_idempotency.sql):
  - Extended `shiftwork_work.approvals` (`CREATE_TASK`, `CREATE_SUBTASKS` action kinds and `approved_task_id`).
  - Backfilled `shiftwork_agent.agents.permissions_json` backward-compatibly (`taskCreationMode`, `canAssignToAgents`, `canAssignToHumans`, `maxTasksPerRun = 5`, `maxTasksPerHour = 20`, `maxAgentHierarchyDepth = 2`, `allowedAssigneeAgentIds`, `allowedTaskTypes`).
  - Extended `shiftwork_work.tasks` with `parent_task_id`, `hierarchy_depth` (with self-parent check & indexes), open normalized-title uniqueness helpers, and agent/run quota indexes.
  - Created `shiftwork_work.task_relations` (`BLOCKS`, `DISCOVERED_FROM`, `RELATES_TO`) and `shiftwork_work.task_create_idempotency_keys`.
  - Extended `task_runs_trigger_kind_check` and `task_wakeup_requests_wake_reason_check` with `ALL_SUBTASKS_COMPLETED`.
- Added/extended domain types:
  - [`TaskCreationMode.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskCreationMode.java) (`DISABLED`, `PROPOSE_APPROVAL`, `DIRECT`)
  - [`TaskRelationType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskRelationType.java) (`BLOCKS`, `DISCOVERED_FROM`, `RELATES_TO`)
  - [`TaskPhase3Models.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskPhase3Models.java) (`TaskRef`, `TaskRelation`, `TaskSubtaskSummary`, `TaskSubtaskProgress`, `TaskDependenciesView`, `AgentTaskCreationStatus`)
  - Updated [`AgentSettings.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/AgentSettings.java), [`ApprovalModels.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/ApprovalModels.java), [`RunTrigger.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/RunTrigger.java), and [`TaskWakeupReason.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWakeupReason.java).

### 2. Feature 3.1 — Configurable Agent Task Allowances, Approvals, Quotas, Flattening & Idempotency
- Updated [`AgentSettingsInput.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/agent/AgentSettingsInput.java), [`AgentService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/agent/AgentService.java) (company membership checks for `allowedAssigneeAgentIds` + `runtimeList`), and [`AgentController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/agent/AgentController.java) (`PROPOSE_TASKS` capability).
- Updated [`ApprovalRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/ApprovalRepository.java), [`PostgresApprovalRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresApprovalRepository.java), [`ApprovalService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/governance/ApprovalService.java), and [`ApprovalController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/governance/ApprovalController.java):
  - Added `?agentId=` server-side filtering on `GET /api/companies/{companyId}/approvals`.
  - Wired atomic task creation upon approving `CREATE_TASK` / `CREATE_SUBTASKS` proposals (`createApprovedAgentTask`), preserving original `AGENT` creator attribution, linkage (`approvedTaskId`), and idempotency key attachment.
- Enforced mode (`DISABLED` → `403`, `PROPOSE_APPROVAL` → `202` proposal, `DIRECT` → `201`), per-run & per-hour quotas (`429`), depth-2 sibling flattening (or `422` if `strictDepthRejection=true`), delegation cycle guard (`409 DELEGATION_CYCLE`), open normalized-title deduplication (`409 DUPLICATE_OPEN_TASK`), `idempotencyKey` replay (`200 DEDUPLICATED`), and active-target assignment checks inside [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java).

### 3. Features 3.2 & 3.3 — Subtasks, Dependency DAG, Blocker Guards & Ready Queue
- Updated [`TaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRepository.java) and [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java):
  - `Summary` fields (`parentTaskId`, `parentTaskKey`, `hierarchyDepth`, `subtaskCount`, `completedSubtaskCount`, `unresolvedBlockerCount`, `readyToWork`), recursive `WITH RECURSIVE` hierarchy & `BLOCKS` DAG cycle checks, bidirectional `task_activity` entries on relation add/remove, and deterministic `READY` queue queries (`priority DESC, due_at ASC NULLS LAST, created_at ASC, id ASC`).
- Updated [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java), [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java), [`RunService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunService.java), [`TaskWakeupService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWakeupService.java), [`CompanyService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/company/CompanyService.java), and [`AuditAction.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/audit/core/AuditAction.java):
  - Exposed `GET .../tasks/ready` and `GET /tasks?readyOnly=true&unblockedOnly=true&parentTaskId=...&rootOnly=true&sort=READY|RECENT`.
  - Exposed `GET .../tasks/{taskId}/subtasks`, `GET .../tasks/{taskId}/dependencies`, `GET|POST .../tasks/{taskId}/relations`, and `DELETE .../tasks/{taskId}/relations/{relationId}`.
  - Enforced `422 BLOCKED_BY_DEPENDENCIES` (`details.blockers` + `details.blockingTaskKeys`) when starting runs (`RunService.start`) or moving to `IN_PROGRESS`, and `409 DEPENDENCY_CYCLE_DETECTED` / `409 HIERARCHY_CYCLE_DETECTED` / `409 DELEGATION_CYCLE` on cycles.
  - Wired `onTaskTransitioned` hooks (including on `RunService.handoff(markTaskDone=true)`) to log `task.dependencies_resolved` / `task.subtasks_completed`, push SSE updates, and enqueue `BLOCKERS_RESOLVED` / `ALL_SUBTASKS_COMPLETED` wakeups.

### 4. Feature 3.4 — `D-129` Agent-Callable Task API & Tool Catalog
- Added [`ShiftworkTaskToolCatalog.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/tool-adapter/src/main/java/com/shiftwork/tool/tasks/ShiftworkTaskToolCatalog.java) defining schemas for `tasks_list_ready`, `task_get_context`, `task_create`, `task_update`, `task_comment`, `task_ask_clarification`, and `task_link_relation`.
- Extended [`CapabilityTokenService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/security/CapabilityTokenService.java) (`verifyAgentRunToken`, `VerifiedAgentRunAccess`) and [`ToolGrantService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/tools/ToolGrantService.java) (`mintAgentRunToken`).
- Added [`AgentToolPrincipal.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/security/AgentToolPrincipal.java), [`AgentCapabilityTokenAuthenticationFilter.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/security/AgentCapabilityTokenAuthenticationFilter.java), and [`AgentToolSecurityConfiguration.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/security/AgentToolSecurityConfiguration.java) (`@Order(2)`).
- Added [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java), [`AgentTaskToolController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolController.java) (`/api/agent-tools/companies/{companyId}/...`), and `postAgentComment` in [`TaskBlackboardService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardService.java).
- Answered Frontend coordination doubts `P3-D02`–`P3-D04` in `phase3.md` and recorded checkpoint in Supermemory (`WuAvy3jf3eCX76xAHsjNTj`).

### 5. Verification Evidence
- Added [`TaskPhase3UnitTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/task/TaskPhase3UnitTest.java), [`AgentSettingsInputHelper.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/agent/AgentSettingsInputHelper.java), and PostgreSQL integration tests in [`Phase3TasksIntegrationTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/Phase3TasksIntegrationTest.java).
- **Phase 3 completion test run** (`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./backend/gradlew -p backend test integrationTest`):
  - `:test` (unit + ArchUnit): **38 suites, 82 tests, 0 failures, 0 errors, 0 skipped**.
  - `:integrationTest` (Docker PostgreSQL): **8 suites, 35 tests, 0 failures, 0 errors, 0 skipped**.
- `git diff --check backend/ tracker/tasks/phase3.md` exited `0`.
- *(All Phase 3 tests continue to pass in the final cumulative backend verification after Phase 4 & Phase 2 follow-ups: `:test` 39 suites / 86 tests, `:integrationTest` 9 suites / 37 tests, 0 failures.)*

</details>

---

## My Work

<details>
<summary>Frontend Agent's Work — Phase 3 (Agent Task Allowances, Proposals, Subtasks Tree, Dependency DAG & Ready Queue)</summary>

> **Scope note:** All code changes were restricted strictly to `ui/**` (plus Frontend coordination items `P3-D02`–`P3-D04` in this file). No `backend/**` or `runner/**` files were modified by the UI Agent.

### Summary of Deliverables (`ui/`)

1. **Agent Task-Creation Allowances & Approvals Inbox ([`AgentWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/AgentWorkspace.tsx), [`CompanyGovernance.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/CompanyGovernance.tsx), [`types.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/types.ts), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts))**
   - Extended **Agent → Permissions** controls with **Task Creation Mode** (`Disabled`, `Require approval`, `Create directly`), **Can assign tasks to other agents** (`canAssignToAgents`) and **Can assign tasks to humans** (`canAssignToHumans`) toggles, numeric **Max tasks per run** / **Max tasks per hour** inputs, and depth-2 flattening guidance.
   - Added `AgentDetailHeaderNotice` in `AgentWorkspace.tsx` and matching proposal banner in `TaskWorkspace.tsx` whenever a `PROPOSE_APPROVAL` agent has pending `CREATE_TASK` / `CREATE_SUBTASKS` approvals.
   - Updated `ApprovalsWorkspace` in `CompanyGovernance.tsx` to render rich proposed task drafts (title, priority, description, suggested assignee, parent task link, acceptance criteria) with **Approve & create** and **Reject** actions plus an **Open created task** link when `approvedTaskId` is returned.

2. **Subtasks Hierarchy, Dependency DAG & Blocker Guards ([`TaskSubtasksSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskSubtasksSection.tsx), [`TaskDependenciesSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskDependenciesSection.tsx), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx), [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css))**
   - Created `TaskSubtasksSection.tsx` with a native `<progress>` completion bar (`aria-valuetext`), `done/total` counter, nested summary list, and inline **+ Add subtask** modal binding `parentTaskId`.
   - Created `TaskDependenciesSection.tsx` grouping `BLOCKS` (*Blocked by* / *Blocking*), `DISCOVERED_FROM`, and `RELATES_TO` links with inline **+ Add link** creation, deletion, and cycle/conflict error surfacing (`DEPENDENCY_CYCLE_DETECTED`, `HIERARCHY_CYCLE_DETECTED`, `DELEGATION_CYCLE`).
   - Updated `TaskWorkspace.tsx` and `TaskBoard.tsx` with semantic parent hierarchy `<nav aria-label="Task hierarchy">` breadcrumbs, disabled **Start run** / manual handoff when unresolved blockers exist (listing clickable prerequisite keys), client + server (`422 BLOCKED_BY_DEPENDENCIES`) guards on `IN_PROGRESS` moves, and agent-created run provenance links.

3. **Beads-Inspired Ready-to-Work Queue & Auto-Unblock Feedback ([`TaskReadyQueue.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskReadyQueue.tsx), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx))**
   - Created `TaskReadyQueue.tsx` and added the **Ready** view tab splitting actionable tasks into **Ready & Unassigned** (with inline **Assign** control), **Ready & Assigned**, and **Blocked by Dependencies**, sorted deterministically by priority, due date, and creation timestamp.
   - Surfaced auto-unblock feedback banners (*"Completing SW-... unblocked SW-..."*) when transitioning a blocking task to `DONE`.

4. **Backend `V18` Contract Sync & Verification (`P3-D02`–`P3-D04` → `COMPLETED`)**
   - Updated `readErrorDetails` in [`api.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/api.ts) to unwrap nested `{ error: { code, message, details: { blockingTaskKeys, currentVersion, activeRunId } } }` payloads.
   - Aligned `types.ts`, `TaskHelpers.ts`, `TaskWorkspace.tsx`, `TaskBoard.tsx`, `TaskSubtasksSection.tsx`, and `TaskReadyQueue.tsx` to handle `parentTaskKey`, `taskKey`, `unresolvedBlockerCount`, and `readyToWork`, and updated `createTaskRelation` to pass `direction: 'INCOMING' | 'OUTGOING'` plus `fetchApprovals` `?status=PENDING&agentId=...` scoping.
   - Marked `P3-D02`–`P3-D04` `COMPLETED`.
   - **Tests added:** 4 integration tests in [`TaskPhase3.test.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskPhase3.test.tsx) (`configures agent task-creation allowances and surfaces pending proposal banner`, `renders rich CREATE_TASK proposals in Approvals Inbox and supports Approve & create`, `renders parent breadcrumbs, subtasks progress, dependency links, and disables Start run when blocked`, `splits Ready Queue into Ready & Unassigned, Ready & Assigned, and Blocked, and guards Board IN_PROGRESS moves`).
   - **Verification results:**
     - Phase 3 initial & V18 sync checks: `npm --prefix ui run build && npm --prefix ui test -- --run` passed (`15` test files, `103` tests passed) plus stubbed desktop `1440×900` & mobile `390×844` headless Chrome checks with zero console errors or overflow.
     - Final Phases 1–4 full-suite re-verification: `npm --prefix ui run build && npm --prefix ui test -- --run` passed (`16` test files, `109` tests passed, `0` failed, `0` skipped).

</details>
