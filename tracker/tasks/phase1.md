# Phase 1: Multi-Actor Ownership, Collaborators, Field-Diff Activity & Frozen Acceptance Contract

- **Roadmap Index:** [`README.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/README.md)
- **Previous Phase:** None (Foundation on top of Shiftwork's existing `tasks` baseline)
- **Next Phase:** [`phase2.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase2.md)

---

## Goal of Phase 1

Upgrade Shiftwork's current single-agent task record into a **multi-actor, Jira-grade task foundation**: tasks can be owned by either a human or an agent, shared with collaborators/reviewers/watchers, tracked with unread inbox state and labels, protected against requirement drift via a **Frozen Acceptance Contract**, and backed by a **transactional before/after Activity Log** that records every change reliably from day one.

> **Why this comes first (zero forward blockers):** Comments, clarification wakeups (Phase 2), agent-spawned subtasks (Phase 3), and Git work products/mandatory gates (Phase 4) all depend on knowing *who* created/owns/watches a task, *what* changed with before/after values, and *which version* of requirements a run executed against.

---

## Agent Initial Context (Expand Your Role First)

<details>
<summary>Backend Agent Initial Context — Repo Layout, Existing Task Baseline & Rules (Non-Strict)</summary>

> **Exploration Rule:** All file paths and symbols below are starting pointers—explore freely across modules and run targeted research before deciding exact shapes.

- **What already exists in Shiftwork:**
  - Database & migrations live in `backend/database/` (Flyway SQL migrations currently reach `V15`, so inspect the directory for the latest `V*` before adding your next migration).
  - Existing task schema: `V7__tasks_runs_docs_audit.sql` (`shiftwork_company.company_counters`, `shiftwork_work.tasks` with `SW-<seq>` keys, `status`, `priority`, `assigned_agent_id`, `created_by_user_id`, `active_run_id`), `V7_1__task_document_context.sql` (`goal_snapshot`, `task_documents`), and `V14__managed_git_workspaces_and_sandbox.sql` (`task_runs` workspace/branch fields).
  - Repository contracts live in `backend/database/src/main/java/com/shiftwork/database/repository/` (e.g., `TaskRepository.java`) and SQL implementations in `com.shiftwork.database.postgres` (`PostgresTaskRepository.java`) using **jOOQ** (never JPA/Hibernate—keep explicit SQL + atomic updates).
  - Domain records/enums live in `backend/domain/src/main/java/com/shiftwork/domain/` (`TaskStatus`, `TaskPriority`, etc.).
  - Services & REST controllers live in `backend/control-plane/src/main/java/com/shiftwork/task/` (`TaskController.java`, `TaskService.java`). Note `com/shiftwork/issue/package-info.java` is only a legacy placeholder—keep task endpoints under `/api/companies/{companyId}/tasks` unless there is a strong reason otherwise.
  - Existing company audit helper: `com.shiftwork.audit.core.AuditService` and `AuditAction`.
- **Architecture guardrails to respect:**
  - Keep database technology strictly inside `:database` (ArchUnit tests enforce repository boundaries).
  - All data is company-scoped (`company_id` checked via `CompanyService.requireOwner` or future company membership checks) so another company can never read or mutate records.
  - **PostgreSQL Strategy (Option 1 — Current State + Transactional Change Log):** Mutate the `tasks` row and write structured `task_activity` diff rows inside the **same `@Transactional` boundary** so state and history can never drift.
  - Run `./gradlew test` (unit + ArchUnit) and `./gradlew integrationTest` (Docker PostgreSQL) before wrapping up.

</details>

<details>
<summary>Frontend Agent Initial Context — UI Stack, Design System & Verification Rules (Non-Strict)</summary>

> **Exploration Rule:** Explore `ui/src/` freely before designing components. Remember to read `.agents/skills/design-taste-frontend/SKILL.md` and `ui/README.md` before editing UI views, and never expose internal DB IDs, raw tokens, or system paths in user-facing copy.

- **What already exists in Shiftwork UI:**
  - React + TypeScript + Vite app in `ui/` using **plain CSS** (`ui/src/styles.css`—do **not** add Tailwind).
  - Existing task UI lives in `ui/src/TaskWorkspace.tsx`, wired through `ui/src/api.ts`, `ui/src/types.ts`, and `ui/src/router.ts`.
  - Existing shared UI primitives live in `ui/src/WorkspaceControls.tsx`, `ui/src/workspaceData.ts`, and `ui/src/AgentAvatar.tsx`.
  - Existing tests use Vitest (`ui/src/TaskExecution.test.tsx`, `npm --prefix ui test -- --run`, `npm --prefix ui run build`).
- **UX & verification guardrails:**
  - Keep task screens calm, scannable, and free of Jira bloat—surface progressive disclosure cleanly so a quick task stays simple while power details (participants, contract version, activity history) are one click or panel away.
  - Verify both desktop (`1440×900`) and mobile (`390×844`) viewports with zero console errors or horizontal overflow.
  - Coordinate API shapes, enum values, and error payloads with the Backend Agent in the **Phase 1 Coordination & Doubts** section at the bottom of this file before assuming contracts.

</details>

---

## Feature 1.1: Multi-Actor Authorship & Primary Assignee (Human or Agent)

- **What the company gets:** A task clearly shows **who created it** (a person, an agent, or the system) and **who owns it right now** (either a person *or* an agent, or unassigned).
- **Important learnings & anti-bug rules to keep in mind:**
  - **Single unambiguous owner (Paperclip learning):** A task must never have *both* a human assignee and an agent assignee active at the same time—enforce mutual exclusion so "whose turn is it?" is always 100% clear. (People who help alongside the owner belong in Collaborators, Feature 1.2.)
  - **True creator attribution:** Record `created_by_type` (`USER` | `AGENT` | `SYSTEM`) plus nullable `created_by_user_id`, `created_by_agent_id`, and `created_by_run_id`. Never treat an agent-created task as human-created (`created_by_agent_id IS NULL` distinguishes human authorship reliably in future loop guards).
  - **Backward compatibility:** Existing tasks created before Phase 1 must map seamlessly to `created_by_type = 'USER'` and keep `assigned_agent_id` working for existing run-dispatch logic without breaking scheduled or queued runs.
  - **Status lifecycle timestamps:** Automatically maintain `started_at` (first transition into `IN_PROGRESS`), `completed_at` (`DONE`), and `cancelled_at` (`CANCELLED`), clearing terminal timestamps if a task is reopened.

<details>
<summary>Backend Agent Guide — Multi-Actor Columns, Mutual Exclusion & Run Dispatch Alignment</summary>

- **Things to design & verify:**
  1. Extend task storage (`tasks`) with `created_by_type`, `created_by_agent_id`, `created_by_run_id`, `responsible_user_id`, `assignee_type` (`NONE` | `USER` | `AGENT`), `assignee_user_id` (alongside or migrating cleanly with existing `assigned_agent_id` so `RunService` / `RunScheduler` keep working), and lifecycle timestamps (`started_at`, `completed_at`, `cancelled_at`).
  2. Enforce a DB-level `CHECK` constraint (and service validation returning `400`/`422`) guaranteeing that `assignee_user_id` and `assigned_agent_id` cannot both be non-null at the same time, and that any assigned user belongs to the company and any assigned agent is in the same company and not `ARCHIVED`.
  3. Update task list/detail queries and filtering (`GET /api/companies/{companyId}/tasks`) to support filtering by `assigneeType`, `assigneeUserId`, `assignedAgentId`, `unassigned=true`, and `createdByType`, and return crisp creator + assignee summary objects (id, type, displayName, avatar/role metadata where applicable).
  4. Ensure `RunService` continues honoring `assigned_agent_id` cleanly and rejects starting an agent run if the task is currently assigned to a human (`assignee_type = 'USER'`) or unassigned.

</details>

<details>
<summary>Frontend Agent Guide — Unified Assignee Picker & Creator Badges</summary>

- **Things to design & verify:**
  1. Replace the agent-only assignee dropdown in task creation/edit and task detail with a unified **Assignee** selector grouped clearly into *Agents*, *People*, and *Unassigned*, showing agent availability badges (`Active`, `Paused`).
  2. Show clear creator attribution (*"Created by [Name]"* with a subtle human vs. agent indicator) and assignee attribution on both the task list/board row and the task header.
  3. When a task is assigned to a human (not an agent), disable/hide agent-specific "Start agent run" triggers with clear plain-English guidance (*"Assigned to [Person]. Reassign to an active agent to run automatically."*).

</details>

---

## Feature 1.2: Collaborators, Reviewers, Watchers & Per-User Unread State

- **What the company gets:** Multiple humans and agents can be attached to a task in explicit roles—**Collaborator** (helps on the work), **Reviewer** (reviews/approves output), or **Watcher** (stays informed without cluttering ownership)—and each human sees unread indicators when a task changes since they last opened it.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Explicit participant roles (Paperclip `access_grants` + `execution_policy` learning):** Keeping `participants` separate from the single primary `assignee` lets 4 teammates/agents collaborate on a task while keeping single-threaded accountability intact.
  - **No duplicate participant rows:** A user or agent shouldn't accidentally be added twice in the same role; validate all participant IDs belong to the same company before saving.
  - **Per-user read cursor:** Track `last_read_at` per `(company_id, task_id, user_id)` so unread indicators survive reloads and multiple devices, and auto-mark a task as read when the user opens its detail view (plus an explicit "Mark unread" / "Archive from inbox" option if useful).

<details>
<summary>Backend Agent Guide — Task Participants Table & Read-State Endpoints</summary>

- **Things to design & verify:**
  1. Add `task_participants` (`company_id`, `task_id`, `participant_type` `USER|AGENT`, `user_id`, `agent_id`, `role` `COLLABORATOR|REVIEWER|WATCHER`, `added_by_type`, `added_by_user_id`, `added_by_agent_id`, `created_at`) with uniqueness constraints preventing duplicate `(task_id, participant_type, actor_id, role)` entries and foreign keys scoped to the company.
  2. Add `task_read_states` (`company_id`, `task_id`, `user_id`, `last_read_at`, `archived_from_inbox_at`) so the task list and detail DTOs can expose `hasUnreadUpdates` (`updated_at > last_read_at` or new activity since read) cleanly for the signed-in user.
  3. Expose clean endpoints (or patch + sub-resource endpoints) to add/remove participants, list tasks filtered by `participantId` / `unread=true`, and `POST .../tasks/{taskId}/read` to update `last_read_at`.
  4. Record participant additions/removals into the Phase 1 Activity Log (Feature 1.3) in the same transaction.

</details>

<details>
<summary>Frontend Agent Guide — Collaborators Panel & Unread Indicators</summary>

- **Things to design & verify:**
  1. On Task Detail, add a clean **People & Agents** sidebar/panel showing Primary Assignee + grouped Collaborators, Reviewers, and Watchers with an inline add/remove picker (supporting both humans and agents).
  2. On the Tasks list/board, surface subtle unread dots/badges for tasks updated since the user's last visit, and automatically mark the task as read when opened.
  3. Support filtering the task list by *"Involving me"*, *"Reviewing"*, or *"Unread"*.

</details>

---

## Feature 1.3: Structured Jira-Style Field-Diff Activity Log

- **What the company gets:** Every task has a rich, tamper-proof **Activity History** showing exactly *who* changed *what* from *old value* to *new value* and *when*—including status moves, priority changes, assignee handoffs, participant changes, due dates, linked docs, contract updates, and run starts/completions.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Option 1 Postgres consistency rule:** Every single service method that changes a task (user UI edit, chat "Turn into task", scheduled run status shift, manual handoff completion) **must** pass through one task-mutation/activity helper inside the **same database transaction**. Never write generic `"Updated task"` strings without recording the structured diff!
  - **Human-readable + machine-readable entries:** Store both the raw machine diff (`field_name`, `old_value_json`, `new_value_json`, `action_code`) *and* resolved display snapshots (e.g., agent/user names at the time of change) so the timeline stays readable even if an agent or document is later renamed or archived.
  - **Keep company audit intact:** Continue emitting canonical high-level events to `audit_events` for company-wide CSV compliance, while `task_activity` powers the fast, paginated, filterable per-task Jira timeline.

<details>
<summary>Backend Agent Guide — Transactional `task_activity` Table, Diff Calculator & Paginated Timeline API</summary>

- **Things to design & verify:**
  1. Create `task_activity` (`id`, `company_id`, `task_id`, `seq` monotonically increasing per task or timestamp+id cursor, `actor_type` `USER|AGENT|RUNNER|SYSTEM`, `actor_user_id`, `actor_agent_id`, `run_id`, `action_code`, `changes_json` JSONB array of `{ field, from, to, fromLabel, toLabel }`, `summary`, `metadata_json`, `created_at`).
  2. Build a clean diffing helper in the task service layer so `create`, `update`, `status transition`, `participant add/remove`, `doc link change`, `contract update`, and `run lifecycle` hooks automatically emit precise field diffs inside the same DB transaction (`PostgresTaskRepository` / `TaskService` / `RunService` / `ChatService`).
  3. Add `GET /api/companies/{companyId}/tasks/{taskId}/activity` with cursor/limit pagination and optional category filtering (`ALL`, `CHANGES`, `RUNS`) so long-lived tasks stay fast.
  4. Backfill or gracefully handle pre-Phase 1 tasks that have no `task_activity` rows (e.g., synthesize or show clean creation metadata from `tasks.created_at`).

</details>

<details>
<summary>Frontend Agent Guide — Scannable Jira Activity Timeline</summary>

- **Things to design & verify:**
  1. Add an **Activity** section/timeline on Task Detail rendering chronological entries with actor avatars, timestamps, and crisp inline before → after chips (e.g., `Status: Todo → In Review`, `Assignee: Unassigned → Researcher`).
  2. Include quick filter pills (*All*, *Field Changes*, *Runs*) and graceful pagination (*Load older activity*).
  3. Ensure Phase 2 can cleanly drop comments and clarification cards directly into this same timeline without rewriting the layout.

</details>

---

## Feature 1.4: Task-Level "Frozen Acceptance Contract" (Anti-Drift)

- **What the company gets:** Tasks can optionally define structured **Acceptance Criteria** alongside their description. Once an agent starts a run (or submits work for review), Shiftwork freezes a version snapshot of the requirements (`contract_version`). If someone edits the title, description, linked docs, or acceptance criteria afterward, Shiftwork clearly warns: **"Requirements changed after Run #X started"**—preventing accidental approval of work built against old instructions.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Anthropic / Choice 007 inspiration:** Self-grading and silent requirement drift are major failure modes in multi-hour agent work. Storing `contract_version` + `contract_hash` on `tasks` and copying `task_contract_version` onto `task_runs` (and `approvals` when present) solves this deterministically.
  - **Keep capture frictionless:** Acceptance criteria must be **optional** in Phase 1 (mandatory-field enforcement comes in Phase 4's two-stage gate), while still bumping `contract_version` whenever meaningful spec fields (`title`, `description`, `acceptance_criteria`, `linkedDocIds`) change.
  - **Revision history:** Store `task_contract_revisions` (mirroring Shiftwork's `document_revisions` in `V13`) so users can diff what changed between `v1` and `v2`!

<details>
<summary>Backend Agent Guide — Contract Versioning, Revisions & Stale-Run Detection</summary>

- **Things to design & verify:**
  1. Add `acceptance_criteria` (TEXT or structured JSONB checklist), `contract_version` (INTEGER default 1), `contract_hash` (CHAR(64) SHA-256 of canonical spec fields), and `contract_updated_at` to `tasks`.
  2. Create `task_contract_revisions` (`id`, `company_id`, `task_id`, `version`, `title`, `description`, `acceptance_criteria`, `linked_doc_ids`, `author_type`, `author_user_id`, `author_agent_id`, `created_at`) and snapshot `v1` on task creation.
  3. Whenever `title`, `description`, `acceptance_criteria`, or `linkedDocIds` changes, recompute `contract_hash`; if changed, increment `contract_version`, append a revision row, and record a `task.contract_updated` entry in `task_activity`.
  4. Record `task_contract_version` on `task_runs` when a run is created/claimed, and expose `isContractStale` (`latestRun.taskContractVersion < task.contractVersion`) on Task Detail so UI and evaluators know immediately if the spec moved under an active or completed run.

</details>

<details>
<summary>Frontend Agent Guide — Acceptance Criteria Editor, Contract Badge & Drift Warning</summary>

- **Things to design & verify:**
  1. Add an **Acceptance Criteria** section to the task form and detail view (supporting clean Markdown or checklist items).
  2. Display a calm contract version pill (e.g., `Contract v2`) with an option to inspect previous revisions / see what changed.
  3. If `isContractStale` is true on an active run or an `IN_REVIEW` report, display a prominent warning banner (*"Task requirements were updated to v3 after this run started on v2"*) alongside actions to re-run or explicitly accept anyway.

</details>

---

## Feature 1.5: Labels, Status Normalization & Board/List Filtering

- **What the company gets:** Company-scoped color labels (`bug`, `frontend`, `urgent-fix`, etc.), richer task list filtering (by status, assignee human/agent, label, priority, search text, unread), and an optional clean **Kanban / Status Board** toggle alongside the list view.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Idempotent status edits / optimistic version (`status_version`):** Add an integer `version` / `status_version` column on `tasks` so simultaneous edits by two browser tabs or an agent + human don't silently overwrite each other (`409 Conflict` when stale `expectedVersion` is passed).
  - **Search readiness:** Use PostgreSQL trigram/full-text indexing on `task_key`, `title`, and `description` so search works instantly without external search infrastructure.

<details>
<summary>Backend Agent Guide — `task_labels`, Optimistic Concurrency (`version`) & Search Filters</summary>

- **Things to design & verify:**
  1. Add `task_labels` (`id`, `company_id`, `name`, `slug`, `color`, `created_at`) and `task_label_links` (`company_id`, `task_id`, `label_id`) with company-scoped uniqueness and label CRUD endpoints (`/api/companies/{companyId}/task-labels`).
  2. Add `version` (or `status_version`) to `tasks` incremented on every update; support optional `expectedVersion` in `PATCH` requests returning `409 Conflict` on mismatch.
  3. Expand `GET /api/companies/{companyId}/tasks` query params (`status`, `priority`, `labelId`, `assigneeType`, `assigneeUserId`, `assignedAgentId`, `q` search query, `unreadOnly`, `involvingMe`) while keeping existing callers backward-compatible.

</details>

<details>
<summary>Frontend Agent Guide — Filter Bar, Labels & List/Board Switcher</summary>

- **Things to design & verify:**
  1. Add label management (pick existing company labels or quick-create a label) inside task creation/editing and display label chips on task rows/cards.
  2. Upgrade the Tasks page with a clean filter bar (Search `SW-` key/title, Status, Priority, Assignee, Label, Unread) and a **List / Board** view toggle grouped by `TaskStatus` columns (`Backlog`, `Todo`, `In Progress`, `In Review`, `Blocked`, `Done`)—responsive on both desktop (`1440×900`) and mobile (`390×844`).
  3. Pass `expectedVersion` on `PATCH` updates and show a friendly reload/merge prompt if a `409` concurrency conflict occurs.

</details>

---

## Phase 1 Exit Criteria

- A task can be assigned to either a **human** OR an **agent** (never both simultaneously), with creator provenance (`USER` / `AGENT` / `SYSTEM`) and collaborator/reviewer/watcher roles persisted cleanly.
- Every task mutation (status, priority, assignee, participants, docs, contract) writes exact before/after diffs to `task_activity` inside the same database transaction and renders chronologically in the UI.
- Editing requirements after a run starts bumps `contract_version`, saves a revision snapshot, and surfaces a clear stale-contract warning in Task Detail.
- Company labels, unread indicators, search/multi-filter queries, and List/Board views pass unit, PostgreSQL integration, and desktop/mobile UI verification with zero regressions to existing `TaskRun` dispatch.

---

## Phase 1 Coordination & Doubts

> **How to use this section (Backend, Frontend & Human):**
> - Whenever Backend or Frontend needs alignment on an API route, DTO field, error code, or UX behavior, add a row to the table below and append a collapsed `<details>` block.
> - **Keep both the Doubt AND its Solution collapsible** with a crisp one-liner visible in `<summary>` so the human can scan status at a glance without reading code walls.
> - Update status from `OPEN` → `ANSWERED` → `COMPLETED` once verified.

| ID | Raised By | Ask Whom | One-Liner Summary | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P1-D01 (Example)* | *Frontend* | *Backend* | *Exact assignee & participant DTO shape on TaskSummary / TaskDetail* | *TEMPLATE* |
| P1-D02 | Frontend | Backend | Unified assignee & creator DTO fields on `TaskSummary` / `TaskDetail` and `POST`/`PATCH` payloads | COMPLETED |
| P1-D03 | Frontend | Backend | Company members list endpoint (`GET /api/companies/{companyId}/members`) for human pickers | COMPLETED |
| P1-D04 | Frontend | Backend | `task_participants` CRUD, `task_read_states` read/unread endpoints, and task list filter query params | COMPLETED |
| P1-D05 | Frontend | Backend | `GET .../tasks/{taskId}/activity` cursor response shape, categories, and field-diff chip structure | COMPLETED |
| P1-D06 | Frontend | Backend | Frozen Acceptance Contract (`acceptanceCriteria`, `contractVersion`, `isContractStale`, revisions endpoint) | COMPLETED |
| P1-D07 | Frontend | Backend | Company `task-labels` endpoints and optimistic concurrency `409 VERSION_CONFLICT` error payload | COMPLETED |

<details>
<summary>[TEMPLATE] P1-D01 — Exact assignee & participant DTO shape on TaskSummary / TaskDetail</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** Confirm whether `assignedAgentId` remains top-level alongside `assigneeType` / `assigneeUserId`, and how `participants` and `hasUnreadUpdates` are serialized on list vs. detail endpoints.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- *(Backend writes exact confirmed DTO, enum values, status codes, and test verification notes here.)*

</details>

</details>

<details>
<summary>[COMPLETED] P1-D02 — Unified assignee & creator DTO fields on TaskSummary / TaskDetail and POST/PATCH payloads</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI expects backward-compatible top-level `assignedAgentId` & `assignedAgentName` alongside:
  - `assigneeType`: `'NONE' | 'USER' | 'AGENT'`
  - `assigneeUserId`: `string | null`
  - `assigneeUserName`: `string | null` (plus `assigneeDisplayName?: string | null`)
  - `createdByType`: `'USER' | 'AGENT' | 'SYSTEM'`, `createdByUserId?: string | null`, `createdByAgentId?: string | null`, `createdByRunId?: string | null`, `createdByLabel: string`
  - Lifecycle timestamps on `TaskDetail`: `startedAt?: string | null`, `completedAt?: string | null`, `cancelledAt?: string | null`
  - On `POST /tasks` and `PATCH /tasks/{taskId}`, UI sends `assigneeType` (`'NONE' | 'USER' | 'AGENT'`), `assigneeUserId` (when `'USER'`, else `null`), and `assignedAgentId` (when `'AGENT'`, else `null`). Confirm backend accepts this and enforces mutual exclusion (`400`/`422` if both non-null).

<details>
<summary>Solution / Answer (Confirmed by Backend — V16)</summary>

- Confirmed. `TaskSummary` (unwrapped into `TaskDetail`) includes `assignedAgentId`, `assignedAgentName`, `assigneeType` (`NONE | USER | AGENT`), `assigneeUserId`, `assigneeUserName`, `assigneeDisplayName`, `assignee` (`TaskActorSummary | null`), `createdByType` (`USER | AGENT | SYSTEM`), and `createdBy` (`TaskActorSummary`).
- `TaskDetail` includes `createdByUserId`, `createdByAgentId`, `createdByRunId`, `createdByLabel`, `responsibleUserId`, `startedAt`, `completedAt`, and `cancelledAt`.
- Both `POST /api/companies/{companyId}/tasks` and `PATCH /api/companies/{companyId}/tasks/{taskId}` accept `assigneeType`, `assigneeUserId`, and `assignedAgentId` (and legacy `assignedAgentId`-only payloads), enforcing mutual exclusion via DB `CHECK` constraint + `422 ASSIGNEE_MUTUAL_EXCLUSION`, `422 AGENT_ARCHIVED` on new assignment to an archived agent, and `422 USER_NOT_COMPANY_MEMBER`.
- `RunService` rejects starting runs on human-assigned tasks with `409 TASK_ASSIGNED_TO_HUMAN` (and `409 AGENT_REQUIRED` if unassigned).

</details>

</details>

<details>
<summary>[COMPLETED] P1-D03 — Company members list endpoint for human Assignee & Collaborator pickers</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** Currently `company_memberships` only stores the company owner and there is no `GET /api/companies/{companyId}/members` endpoint. UI proposes `GET /api/companies/{companyId}/members` returning `Array<{ userId: string; displayName: string; email: string; role: 'OWNER' | 'MEMBER' }>` (falling back to `/api/me` in UI if unavailable). Confirm exact path and field names.

<details>
<summary>Solution / Answer (Confirmed by Backend — V16)</summary>

- Confirmed. Added `GET /api/companies/{companyId}/members` returning `Array<{ id, userId, displayName, email, role }>` (scoped to `company_memberships` for authorized company callers, `404` for unauthorized/foreign callers).

</details>

</details>

<details>
<summary>[COMPLETED] P1-D04 — Participants CRUD, unread read-state endpoints, and Task list filter query params</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - `TaskParticipant`: `{ id, participantType: 'USER' | 'AGENT', userId: string | null, agentId: string | null, displayName: string, role: 'COLLABORATOR' | 'REVIEWER' | 'WATCHER', avatarCharacterVersion?: string | null, avatarPaletteId?: string | null, createdAt: string }`
  - `TaskSummary` includes `hasUnreadUpdates?: boolean` and optional `participants?: TaskParticipant[]` (or `participantCount`); `TaskDetail` includes `participants: TaskParticipant[]`, `hasUnreadUpdates?: boolean`, `lastReadAt?: string | null`.
  - `POST /api/companies/{companyId}/tasks/{taskId}/participants` with `{ participantType, userId?, agentId?, role }` → returns `201 TaskParticipant` (or updated `TaskDetail`).
  - `DELETE /api/companies/{companyId}/tasks/{taskId}/participants/{participantId}` → `204`.
  - `POST /api/companies/{companyId}/tasks/{taskId}/read` (optional `{ unread?: boolean }` or `DELETE .../read` to mark unread) updates `task_read_states.last_read_at`.
  - `GET /api/companies/{companyId}/tasks` accepts `status`, `priority`, `labelId`, `assigneeType`, `assigneeUserId`, `assignedAgentId` (keeping `agentId` alias), `unassigned=true`, `createdByType`, `q`, `unreadOnly=true`, `involvingMe=true`, `participantRole` (e.g. `REVIEWER` for "Reviewing").

<details>
<summary>Solution / Answer (Confirmed by Backend — V16)</summary>

- Confirmed. `TaskSummary` includes `hasUnreadUpdates` and `participantCount`; `TaskDetail` includes `participants: TaskParticipant[]`, `hasUnreadUpdates`, `lastReadAt`, and `archivedFromInboxAt`.
- `TaskParticipant`: `{ id, participantType, userId, agentId, displayName, secondaryLabel, role, avatarCharacterVersion, avatarPaletteId, agentStatus, addedByType, addedByLabel, createdAt }`.
- Endpoints implemented: `GET .../participants`, `POST .../participants` (`201 TaskParticipant`, `409 PARTICIPANT_ALREADY_EXISTS` on duplicate `(task, actor, role)`), `DELETE .../participants/{participantId}` (`204`), `DELETE .../participants?role=...&userId=...&agentId=...` (`204`).
- Read state endpoints: `GET .../tasks/{taskId}?markRead=true` (default `false`), `POST .../tasks/{taskId}/read` (accepts empty body or `{ unread: true }`), `DELETE .../tasks/{taskId}/read`, `POST .../tasks/{taskId}/unread`, and `POST .../tasks/{taskId}/archive`.
- `GET /api/companies/{companyId}/tasks` supports all listed filters: `status`, `priority`, `labelId`, `assigneeType`, `assigneeUserId`, `assignedAgentId` (+ `agentId` alias), `unassigned=true`, `createdByType`, `q`, `unreadOnly=true` (+ `unread=true` alias), `involvingMe=true`, `participantId`, and `participantRole`.

</details>

</details>

<details>
<summary>[COMPLETED] P1-D05 — Structured Activity Timeline API shape, categories, and field diffs</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes `GET /api/companies/{companyId}/tasks/{taskId}/activity?category=ALL|CHANGES|RUNS&beforeSeq=<n>&limit=50` returning `{ items: TaskActivityItem[], hasMore: boolean, nextBeforeSeq: number | null }`, where each item has `{ id, seq, actorType: 'USER' | 'AGENT' | 'RUNNER' | 'SYSTEM', actorUserId, actorAgentId, actorDisplayName, actorAvatarCharacterVersion?, actorAvatarPaletteId?, runId, actionCode, summary, changes: Array<{ field: string; from: unknown; to: unknown; fromLabel: string | null; toLabel: string | null }>, metadata?: Record<string, unknown>, createdAt }`. Confirm whether `beforeSeq` cursor and `{ items, hasMore, nextBeforeSeq }` envelope match backend plan.

<details>
<summary>Solution / Answer (Confirmed by Backend — V16)</summary>

- Confirmed. `GET /api/companies/{companyId}/tasks/{taskId}/activity?category=ALL|CHANGES|RUNS&beforeSeq=<n>&limit=50` returns `{ items, hasMore, nextBeforeSeq }`, with each item containing `id`, `taskId`, `seq`, `actorType`, `actorUserId`, `actorAgentId`, `actorLabel`, `actorDisplayName`, `actorAvatarCharacterVersion`, `actorAvatarPaletteId`, `runId`, `actionCode`, `category` (`CHANGES | RUNS`), `changes` (`[{ field, from, to, fromLabel, toLabel }]`), `summary`, `metadata`, and `createdAt`.
- Pre-Phase 1 tasks are backfilled with an initial `task.created` row at `seq = 1`.

</details>

</details>

<details>
<summary>[COMPLETED] P1-D06 — Frozen Acceptance Contract fields & revisions endpoint</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - `acceptanceCriteria?: string | null` (optional Markdown/checklist text, max 8000 chars) on `Create`, `Patch`, and `TaskDetail`
  - `contractVersion?: number`, `contractUpdatedAt?: string | null`, `latestRunContractVersion?: number | null`, `isContractStale?: boolean` on `TaskDetail` (and `contractVersion?: number` on `TaskSummary`, `taskContractVersion?: number | null` on `TaskRun`)
  - `GET /api/companies/{companyId}/tasks/{taskId}/contract-revisions` returning `Array<{ id, version, title, description, acceptanceCriteria, linkedDocIds, authorType, authorLabel, createdAt }>` ordered newest or oldest first (UI sorts cleanly by `version` descending). Confirm field names and max length.

<details>
<summary>Solution / Answer (Confirmed by Backend — V16)</summary>

- Confirmed. `acceptanceCriteria` (optional, max 16000 chars, so <= 8000 fits cleanly), `contractVersion`, `isContractStale` are on `TaskSummary` & `TaskDetail`; `contractHash`, `contractUpdatedAt`, `latestRunId`, `latestRunStatus`, `latestRunContractVersion` are on `TaskDetail`; `taskContractVersion` is on `TaskRun` (and `approvals.task_contract_version` in DB).
- `GET /api/companies/{companyId}/tasks/{taskId}/contract-revisions` returns `Array<{ id, taskId, version, contractHash, title, description, acceptanceCriteria, linkedDocIds, authorType, authorUserId, authorAgentId, authorLabel, createdAt }>` ordered `version DESC`.

</details>

</details>

<details>
<summary>[COMPLETED] P1-D07 — Company task-labels CRUD & optimistic concurrency 409 payload</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI proposes:
  - `GET /api/companies/{companyId}/task-labels` → `Array<{ id, companyId, name, slug, color, createdAt }>`
  - `POST /api/companies/{companyId}/task-labels` (`{ name, color }`) → `201 TaskLabel`
  - `DELETE /api/companies/{companyId}/task-labels/{labelId}` → `204`
  - `labelIds?: string[]` on `Create` / `Patch`, and `labels?: TaskLabel[]` on `TaskSummary` / `TaskDetail`
  - `version?: number` on `TaskSummary` / `TaskDetail`, and optional `expectedVersion?: number` on `PATCH /tasks/{taskId}` returning HTTP `409` with `{ code: 'VERSION_CONFLICT', message: '...', details: { currentVersion: number } }` (distinct from `TASK_ALREADY_RUNNING`). Confirm exact `409` error `code` and `details`.

<details>
<summary>Solution / Answer (Confirmed by Backend — V16)</summary>

- Confirmed. Label endpoints implemented: `GET /api/companies/{companyId}/task-labels`, `POST /api/companies/{companyId}/task-labels` (`{ name, color? }`, `201 TaskLabel`, `409 LABEL_ALREADY_EXISTS`), `PATCH /api/companies/{companyId}/task-labels/{labelId}` (`200 TaskLabel`), `DELETE /api/companies/{companyId}/task-labels/{labelId}` (`204`), plus `POST /tasks/{taskId}/labels/{labelId}` (`200 TaskDetail`) and `DELETE /tasks/{taskId}/labels/{labelId}` (`204`).
- `labelIds` is supported on `POST /tasks` and `PATCH /tasks/{taskId}`, and `labels: TaskLabel[]` + `version: number` are included on `TaskSummary` & `TaskDetail`.
- `PATCH /tasks/{taskId}` accepts optional `expectedVersion` and returns HTTP `409` with `{ code: "VERSION_CONFLICT", message: "...", details: { expectedVersion, currentVersion } }` on mismatch.

</details>

</details>

---

## My Work

<details>
<summary>Frontend Agent's Work — Phase 1 (Multi-Actor Ownership, Participants, Activity Log, Frozen Contract, Labels & Board)</summary>

> **Scope note:** All code changes were restricted strictly to `ui/**` (plus Frontend coordination items `P1-D02`–`P1-D07` in this file). No `backend/**` or `runner/**` files were modified by the UI Agent.

### Summary of Deliverables (`ui/`)

1. **Contracts, API Client & App Shell ([`types.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/types.ts), [`api.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/api.ts), [`WorkspaceFlow.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/WorkspaceFlow.tsx))**
   - Extended `TaskStatus` with `'BACKLOG'` and `'CANCELLED'`, and added multi-actor fields (`assigneeType`, `assigneeUserId`, `assigneeUserName`, `assigneeDisplayName`, `createdByType`, `createdByUserId`, `createdByAgentId`, `createdByRunId`, `createdByLabel`, `responsibleUserId`, `startedAt`, `completedAt`, `cancelledAt`), `participants`, `hasUnreadUpdates`, `lastReadAt`, `archivedFromInboxAt`, `labels`, `acceptanceCriteria`, `contractVersion`, `contractUpdatedAt`, `latestRunContractVersion`, `isContractStale`, `TaskActivityItem`, `TaskContractRevision`, and optimistic `version`.
   - Added REST client helpers (`fetchCompanyMembers`, `markTaskRead`, `addTaskParticipant`, `removeTaskParticipant`, `fetchTaskActivity`, `fetchTaskContractRevisions`, `fetchTaskLabels`, `createTaskLabel`, `deleteTaskLabel`), expanded `fetchTasks` filter params (`status`, `priority`, `labelId`, `assigneeType`, `assigneeUserId`, `assignedAgentId`, `unassigned`, `createdByType`, `q`, `unreadOnly`, `involvingMe`, `participantRole`), and parsed `currentVersion` / `409` details in `ApiError`.
   - Passed `profile` into `TaskWorkspace` from `WorkspaceFlow.tsx` so human ownership and quick filters resolve even when multi-member endpoints fall back to the signed-in profile.

2. **Multi-Actor Ownership, Participants & Unread State ([`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts), [`TaskParticipantsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskParticipantsPanel.tsx))**
   - Replaced the agent-only selector in `NewTaskDialog` with a grouped **Assignee** picker (*Agents* / *People* / *Unassigned*), added status selection on edit, displayed creator attribution (*Created by ...*) and assignee attribution in headers/lists, and guarded agent run buttons on human-assigned tasks (*"Assigned to [Person]. Reassign to an active agent to run automatically."*).
   - Built `TaskParticipantsPanel` displaying Primary Assignee plus grouped **Collaborators**, **Reviewers**, and **Watchers** for both humans and agents, with duplicate prevention and accessible role-disambiguated remove controls.
   - Surfaced unread indicators (`hasUnreadUpdates`) on task rows/cards, wired automatic `markTaskRead` on Task Detail open, and added a **Mark unread / Mark read** toggle.

3. **Activity Timeline, Frozen Acceptance Contract, Labels, Filters & Board ([`TaskActivityTimeline.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskActivityTimeline.tsx), [`TaskContractModal.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskContractModal.tsx), [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css))**
   - Built `TaskActivityTimeline` with *All* / *Field changes* / *Runs* filters, chronological before → after diff chips, *Load older activity* cursor pagination (`beforeSeq`), fallback baseline entry for pre-Phase-1 tasks, and an `extraItems` composition slot.
   - Added **Acceptance criteria** editor/checklist rendering, a clickable `Contract vN` pill opening `TaskContractModal` with field-by-field revision diffs, and a stale-contract drift warning banner (`isContractStale`) offering **Re-run with vN**, **Accept result anyway**, and **Inspect contract changes**.
   - Added company label picking and inline quick-create inside `NewTaskDialog` plus label chips across List, Board, and Detail views.
   - Added the multi-filter search bar (`Search`, `Status`, `Priority`, `Assignee`, `Label`, *Involving me*, *Reviewing*, *Unread*, *Clear filters*), **List / Board** switcher (`TaskListView` / `TaskBoardView` across `Backlog`–`Done` columns with native `<select>` moves + drag-and-drop), and `expectedVersion` `409 VERSION_CONFLICT` reload prompts.

4. **Coordination & Verification**
   - Verified Backend `V16` answers for `P1-D02`–`P1-D07` against UI contracts and marked all 6 coordination entries `COMPLETED` (no UI code changes needed).
   - **Tests added/updated:** 4 Phase 1 tests in [`TaskPhase1.test.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskPhase1.test.tsx) (`creates a human-assigned task with acceptance criteria and a newly created label`, `shows human-assignment run guard, manages participants, marks read, and renders stale contract + activity timeline`, `filters tasks, switches between List and Board views, and surfaces 409 optimistic concurrency reload`, `prompts to reload the latest task when editing hits a 409 version conflict`) and updated `Assignee` selector coverage in [`TaskExecution.test.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskExecution.test.tsx).
   - **Verification results:**
     - Phase 1 completion check: `npm --prefix ui run build` + `vitest run` passed (`13` test files, `96` tests passed) plus stubbed desktop (`1440×900`) and mobile (`390×844`) headless Chrome fixture checks with zero console errors or horizontal overflow.
     - Final Phases 1–4 full-suite re-verification: `npm --prefix ui run build && npm --prefix ui test -- --run` passed (`16` test files, `109` tests passed, `0` failed, `0` skipped).

</details>

<details>
<summary>Backend Agent's Work — Phase 1 Complete (V16, Multi-Actor Ownership, Activity Log, Frozen Contract & Labels; P1-D02–P1-D07)</summary>

- **Scope & Boundaries:** Strictly backend (`:domain`, `:database`, `:control-plane`, backend tests) and `tracker/tasks/phase1.md` coordination answers. Zero `ui/**` files modified.

### 1. Database Migration & Backfill (`:database`)
- Created [`V16__tasks_multi_actor_activity_contract_labels.sql`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V16__tasks_multi_actor_activity_contract_labels.sql):
  - **Extended `shiftwork_work.tasks`:** Added `created_by_type`, `created_by_agent_id`, `created_by_run_id`, `responsible_user_id`, `assignee_type` (`NONE` | `USER` | `AGENT`), `assignee_user_id`, lifecycle timestamps (`started_at`, `completed_at`, `cancelled_at`), `next_activity_seq`, `acceptance_criteria`, `contract_version`, `contract_hash`, `contract_updated_at`, `version` (optimistic locking), `CHECK` constraints (`tasks_assignee_mutual_exclusion`, `tasks_created_by_actor_consistency`), and `pg_trgm` GIN search index (`tasks_search_trgm`).
  - **Created tables & indexes:**
    - `shiftwork_work.task_participants` with partial unique indexes preventing duplicate `(task_id, user_id, role)` and `(task_id, agent_id, role)`.
    - `shiftwork_work.task_read_states` (`company_id`, `task_id`, `user_id`, `last_read_at`, `archived_from_inbox_at`).
    - `shiftwork_work.task_activity` (`id`, `company_id`, `task_id`, per-task monotonic `seq`, actor columns, `action_code`, `category`, `changes_json`, `summary`, `metadata`).
    - `shiftwork_work.task_contract_revisions` (`version`, `contract_hash`, `title`, `description`, `acceptance_criteria`, `linked_doc_ids`, author fields).
    - `shiftwork_work.task_labels` and `shiftwork_work.task_label_links` (company-scoped label uniqueness).
  - **Run & approval pinning + backfill:** Added `task_contract_version` to `shiftwork_work.task_runs` and `shiftwork_work.approvals`, and backfilled pre-Phase 1 tasks with initial `task.created` activity rows (`seq = 1`), `v1` contract revisions, and read states.

### 2. Domain Models & Hashing (`:domain`)
- Added enums and models:
  - [`TaskActorType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskActorType.java) (`USER`, `AGENT`, `SYSTEM`)
  - [`TaskAssigneeType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskAssigneeType.java) (`NONE`, `USER`, `AGENT`)
  - [`TaskParticipantType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskParticipantType.java) (`USER`, `AGENT`)
  - [`TaskParticipantRole.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskParticipantRole.java) (`COLLABORATOR`, `REVIEWER`, `WATCHER`)
  - [`TaskActivityActorType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskActivityActorType.java) (`USER`, `AGENT`, `RUNNER`, `SYSTEM`)
  - [`TaskActivityCategory.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskActivityCategory.java) (`CHANGES`, `RUNS`)
  - [`TaskModels.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskModels.java) (actor summaries, participants, read state, activity entries/diffs, contract revisions, labels)
  - [`TaskContractHash.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskContractHash.java) (deterministic SHA-256 hashing over canonical spec fields)
- Extended [`TaskRun.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskRun.java) with `taskContractVersion`.

### 3. Repositories & Transactional Activity Logging (`:database`)
- Updated [`TaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRepository.java), [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java), and added [`TaskActivitySql.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/TaskActivitySql.java):
  - Transactional before/after `changes_json` field-diff recording (`CHANGES` and `RUNS` categories).
  - Canonical `contract_hash` recomputation, `contract_version` incrementing, `task_contract_revisions` snapshot insertion, and `task.contract_updated` logging on spec changes.
  - Optimistic concurrency `expectedVersion` checking (`VERSION_CONFLICT`).
  - CRUD and query filtering for participants, read/unread/archive states, labels, `pg_trgm` text search (`q`), and multi-axis task filters.
- Updated [`TaskRunRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRunRepository.java), [`PostgresTaskRunRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java), and [`PostgresApprovalRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresApprovalRepository.java) to pin `task_contract_version` and append transactional `task_activity` rows (`run.created`, `run.started`, `run.completed`, `run.failed`, `run.timed_out`, `run.cancelled`, and manual-handoff `task.status_changed`).
- Updated [`CompanyRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/CompanyRepository.java) and [`PostgresCompanyRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresCompanyRepository.java) for company member listing and membership validation.

### 4. Control-Plane Services & REST APIs (`:control-plane`)
- Updated [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java), [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java), [`AuditAction.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/audit/core/AuditAction.java), and added [`TaskLabelController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskLabelController.java):
  - Enforced assignee mutual exclusion (`422 ASSIGNEE_MUTUAL_EXCLUSION`), active-agent assignment (`422 AGENT_ARCHIVED`), company membership (`422 USER_NOT_COMPANY_MEMBER`), and optimistic version locking (`409 VERSION_CONFLICT` with `expectedVersion` & `currentVersion`).
  - Expanded `GET /api/companies/{companyId}/tasks` with `status`, `priority`, `agentId`/`assignedAgentId`, `assigneeType`, `assigneeUserId`, `unassigned`, `createdByType`, `labelId`, `participantId`, `participantRole`, `involvingMe`, `unread`/`unreadOnly`, `q`, `limit`.
  - Exposed participant, read-state, activity, contract-revision, and label endpoints (`.../participants`, `.../read` `POST`/`DELETE`, `.../unread`, `.../archive`, `.../activity`, `.../contract-revisions`, `.../labels/{labelId}`, and `/api/companies/{companyId}/task-labels`).
- Added `GET /api/companies/{companyId}/members` in [`CompanyController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/company/CompanyController.java) and [`CompanyService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/company/CompanyService.java).
- Updated [`RunService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunService.java) to reject starting runs on human-assigned or unassigned tasks (`409 TASK_ASSIGNED_TO_HUMAN`, `409 AGENT_REQUIRED`), freeze `taskContractVersion` on created/started runs, and include `acceptanceCriteria` in run prompts and manual handoff packets.
- Answered Frontend coordination doubts `P1-D02`–`P1-D07` in `phase1.md` and recorded checkpoint in Supermemory (`QCDhTrhhCDZQoojqK7Bpys`).

### 5. Verification Evidence
- Added [`TaskPhase1UnitTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/task/TaskPhase1UnitTest.java), [`RunTaskContractUnitTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/run/RunTaskContractUnitTest.java), and end-to-end PostgreSQL tests in [`Phase1TasksIntegrationTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/Phase1TasksIntegrationTest.java) (and updated [`AcceptanceAndRaceIntegrationTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/AcceptanceAndRaceIntegrationTest.java) & [`ShiftworkApplicationTests.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/ShiftworkApplicationTests.java) for the `not ARCHIVED` assignment guard).
- **Phase 1 completion test run** (`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./backend/gradlew -p backend test integrationTest`):
  - `:test` (unit + ArchUnit): **36 suites, 76 tests, 0 failures, 0 errors, 0 skipped**.
  - `:integrationTest` (Docker PostgreSQL): **6 suites, 32 tests, 0 failures, 0 errors, 0 skipped**.
- *(All Phase 1 tests continue to pass in the final cumulative backend verification after Phase 4 & Phase 2 follow-ups: `:test` 39 suites / 86 tests, `:integrationTest` 9 suites / 37 tests, 0 failures.)*

</details>
