# Phase 4: Task Types, Two-Stage Mandatory Gates & Native Git / Work-Product Tracking

- **Roadmap Index:** [`README.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/README.md)
- **Previous Phases:** [`phase1.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase1.md), [`phase2.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase2.md), [`phase3.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase3.md) *(Summarized below—no need to re-read)*
- **Next Phase:** None (Completes the Jira-Grade Tasks Initiative; integrates forward cleanly with `EXT-01` GitHub App when enabled)

---

## Goal of Phase 4

Add **Jira-grade workflow rigor and engineering traceability** without killing speed: introduce configurable **Task Types & Two-Stage Mandatory Field Gates (Idea 3)** (fast `BACKLOG` brain-dump → strict validation on `TODO`/`IN_PROGRESS` + optional AI Triage prep), aggregate **Git Commits, Branches, Previews & PRs across runs** into unified **Task Work Products**, and support **Multi-Reviewer Sign-Off Stages** before closing work.

---

## Recap of Phases 1–3 (Self-Contained Context)

- **Phase 1:** Multi-actor assignees (`USER` or `AGENT`), `task_participants` (`COLLABORATOR`/`REVIEWER`/`WATCHER`), `task_read_states`, `task_labels`, `task_activity` before/after diffs, `contract_version` / `task_contract_revisions` (Frozen Acceptance Contract), and optimistic `version`.
- **Phase 2:** Unified `TASK_THREAD` blackboard, `@mentions`, structured `task_clarifications` (`HUMAN_ONLY`/`NOT_CREATOR`/`ANYONE`) + `unblock_descriptor`, 4-layer anti-loop wakeups, and Waiting-On escalation.
- **Phase 3:** Per-agent task-creation allowances (`DISABLED`/`PROPOSE_APPROVAL`/`DIRECT`, depth-2 flattening, quotas, idempotency), subtasks & `BLOCKS`/`DISCOVERED_FROM`/`RELATES_TO` DAG, Beads-style **Ready Queue**, auto-unblock wakeups, and agent/MCP task tools.

---

## Agent Initial Context (Expand Your Role First)

<details>
<summary>Backend Agent Initial Context — `V14` Git Workspaces, `D-133` Previews & Task Schema Extensibility (Non-Strict)</summary>

> **Exploration Rule:** Explore `backend/execution-workspace/`, `backend/control-plane/`, `backend/database/`, `backend/domain/`, and `runner/src/` freely. Check the latest Flyway `V*` migration before adding your migration.

- **Key Existing Building Blocks to Inspect:**
  - **Managed Git Workspaces (`V14`):** `company_workspaces` and `task_runs` (`workspace_state`, `base_branch`, `base_commit_sha`, `run_branch`, `worktree_key`, `workspace_head_sha`) already exist (`GitExecutionWorkspaceManager`, `CompanyWorkspaceService`).
  - **Verification & Previews (`D-133` / Harness Phase 3):** Check `docs/doubts/choices/007-coding-harness-workspaces-and-verification.md` and `tracker/agent harness/phase-3-self-verification-evaluator-and-preview.md` so `task_work_products` aligns seamlessly with sandboxed HTML previews and merge controls!
  - **External GitHub Linking (`EXT-01`):** Kept opt-in on `company_workspaces.workspace_mode = 'EXTERNAL_GITHUB'`. Design `external_objects` cleanly so GitHub PR/branch webhooks plug right in later without changing core task tables.
- **Core Rule for Phase 4:**
  - Keep custom fields structured via `JSONB` + declarative company schemas (`task_types`)—do **not** build a slow Entity-Attribute-Value (EAV) table!
  - Preserve fast `BACKLOG` capture by default unless a company explicitly marks a field mandatory at creation.

</details>

<details>
<summary>Frontend Agent Initial Context — Dynamic Forms, Triage Prep UX & Work Products Panel (Non-Strict)</summary>

> **Exploration Rule:** Inspect `ui/src/TaskWorkspace.tsx`, `ui/src/RunWorkspaceStatus.tsx`, `ui/src/CompanyViews.tsx`, and `ui/src/CompanyGovernance.tsx`. Read `.agents/skills/design-taste-frontend/SKILL.md` and verify both `1440×900` and `390×844` viewports.

- **Core UX Goals:**
  - Keep creating a quick `BACKLOG` idea effortless (title + optional type), while giving users clear inline guidance when promoting a task to `TODO` or starting a run if required fields are missing.
  - Give Task Detail a clean **Deliverables / Code & Work Products** card (commits, branches, diff stats, live previews, docs, future PR pills) inspired by Paperclip's `IssueWorkProducts` and Anthropic's `Antique` review surface—never dumping raw git hashes without context.

</details>

---

## Feature 4.1: Task Types / Templates & Company Custom Field Schemas

- **What the company gets:** Companies can categorize tasks by **Task Type** (`GENERAL`, `CODE_CHANGE`, `RESEARCH`, `BUG`, `REVIEW`, plus company-defined templates) where each type defines its own structured fields (e.g., `repro_steps`, `severity`, `target_repo_area`, `expected_output_format`) stored cleanly in JSONB.
- **Important learnings & anti-bug rules to keep in mind:**
  - **JSONB + Schema Registry (avoiding EAV bloat):** Instead of creating dozens of sparse columns or slow EAV join tables, store custom field values in `tasks.custom_fields_json` validated on write against the company's `task_types.field_schema_json`.
  - **Contract-aware custom fields:** Optionally mark specific schema fields as part of the Frozen Acceptance Contract (Phase 1) so changing them mid-run bumps `contract_version` too!
  - **Safe defaults out of the box:** Every company starts with clean built-in defaults (`GENERAL`, `CODE_CHANGE`, `RESEARCH`, `BUG`) so zero setup is required on day one, while power users can customize fields in Company Settings.

<details>
<summary>Backend Agent Guide — `task_types`, `custom_fields_json` Validation & Default Templates</summary>

- **Things to design & verify:**
  1. Create `task_types` (`id`, `company_id`, `key` e.g. `GENERAL`/`BUG`/`CODE_CHANGE`/`RESEARCH`, `name`, `description`, `icon`, `field_schema_json` JSONB defining field key, label, type `TEXT|MARKDOWN|SELECT|MULTI_SELECT|BOOLEAN|URL|NUMBER`, options, default, and `requiredAt`: `NEVER|CREATE|READY|IN_PROGRESS`, `contractRelevant` boolean, `isDefault`, `archived_at`).
  2. Seed default task types lazily or via migration/company creation (`GENERAL` as default).
  3. Add `task_type_id` (or key) and `custom_fields_json` (`JSONB NOT NULL DEFAULT '{}'::jsonb`) to `tasks`, validating field types and option allowlists on create/update and recording custom-field diffs cleanly in `task_activity`!

</details>

<details>
<summary>Frontend Agent Guide — Task Type Selector, Dynamic Fields & Template Settings</summary>

- **Things to design & verify:**
  1. Add a **Task Type** selector to the task creation/edit dialog that dynamically renders that type's custom fields cleanly using Shiftwork's form controls.
  2. Display custom field values neatly in a compact metadata grid on Task Detail (omitting empty optional fields so cards stay clean).
  3. Add a **Task Types & Fields** section in Company Settings so owners can add custom fields or tweak mandatory rules per type.

</details>

---

## Feature 4.2: Two-Stage "Capture vs. Dispatch" Mandatory Gates (+ Optional AI Triage Prep)

- **What the company gets (Idea 3):**
  - **Stage 1 — Capture (`BACKLOG`):** Anyone can jot down a task in 2 seconds with just a `title` (plus any fields explicitly marked `requiredAt = CREATE`).
  - **Stage 2 — Ready / Dispatch (`TODO`, `IN_PROGRESS`, or Starting a Run):** Moving a task out of `BACKLOG`—or starting a run—validates all `requiredAt = READY` / `IN_PROGRESS` rules (e.g., `acceptance_criteria`, `assignee`, `linkedDocIds`, `repro_steps` on `BUG`, unblocked dependencies).
  - **Optional "Prepare with AI":** If fields are missing in `BACKLOG`, users can click **"Draft missing details with AI"** to have a lightweight triage pass inspect company docs and propose `acceptance_criteria`, `linkedDocIds`, custom fields, and a suggested assignee for 1-click confirmation!
- **Important learnings & anti-bug rules to keep in mind:**
  - **Structured `422` validation errors:** When a transition or run start is blocked by missing mandatory fields, return a structured list of missing field keys + human labels (`missingFields: [{ key, label, reason }]`) so the UI opens an inline **"Complete required fields to proceed"** prompt instead of a generic error banner!
  - **Allow `BACKLOG` default on quick capture:** Keep existing `POST /tasks` callers working cleanly (allow passing `status: 'BACKLOG'` for quick capture, and validate `TODO` rules if created directly in `TODO`).

<details>
<summary>Backend Agent Guide — `TaskTransitionValidator`, Structured `422` Payloads & Triage Suggestion Helper</summary>

- **Things to design & verify:**
  1. Build a centralized `TaskTransitionValidator` checking both structural invariants (assignee required for `IN_PROGRESS`, zero unresolved `BLOCKS` edges from Phase 3) and type-configured mandatory rules (`requiredAt = CREATE | READY | IN_PROGRESS`) covering built-in fields (`description`, `acceptanceCriteria`, `assignee`, `priority`, `dueAt`, `linkedDocIds`) and `custom_fields_json` keys.
  2. Return HTTP `422` with error code `MISSING_REQUIRED_FIELDS` and structured `details.missingFields` whenever a user or agent attempts a gated transition/start without required data.
  3. Add an optional endpoint (`POST /api/companies/{companyId}/tasks/{taskId}/triage-suggest`) that drafts (never auto-commits without confirmation unless configured) missing acceptance criteria, suggested task type/fields, and recommended assignee based on agent `role_type` and company docs.

</details>

<details>
<summary>Frontend Agent Guide — Quick Backlog Capture, Inline Completion Modal & AI Triage Drafts</summary>

- **Things to design & verify:**
  1. Provide a fast **Quick Capture** input at the top of Tasks (creates a `BACKLOG` item with just a title + Enter) alongside the full **New Task** modal.
  2. When a user moves a task from `BACKLOG → TODO` or clicks **Start Run** and receives `MISSING_REQUIRED_FIELDS`, open a focused **"Complete required fields"** modal pre-filled with just the missing fields—and offer a **"Draft with AI"** button if available—so they finish in seconds without losing context.

</details>

---

## Feature 4.3: Task-Level Work Products & Git Commit / Branch / PR Tracking

- **What the company gets:** Every deliverable produced while working on a task—**Git branches, commits, diff summaries, HTML live previews, published company docs, downloadable artifacts, and future GitHub Pull Requests**—lives in one clean **Deliverables & Code** panel on the task, aggregated across all runs of that task.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Paperclip `issue_work_products` + `external_objects` + Anthropic `Antique` learning:** Don't wait for GitHub PRs to show code progress! Shiftwork's `V14` workspaces already generate `run_branch` and `workspace_head_sha` on every run. Aggregating those into `task_work_products` gives instant Jira-style development panels for local-first Shiftwork repos today, while `external_objects` acts as a clean sync cache when GitHub App (`EXT-01`) connects later.
  - **Git Trailer Convention (`Shiftwork-Task: SW-XX`):** Automatically append `Shiftwork-Task: <taskKey>` (and `Shiftwork-Run: <runId>`) as Git commit trailers whenever Shiftwork's harness/runner creates commits, and parse `SW-\d+` / `Shiftwork-Task:` trailers when ingesting commits so even multi-task or external commits link back accurately!
  - **One primary deliverable marker (`is_primary`):** Highlight the main branch/preview/PR clearly while keeping secondary commits and artifacts accessible.

<details>
<summary>Backend Agent Guide — `task_work_products`, `external_objects`, Git Commit Ingestion & Trailers</summary>

- **Things to design & verify:**
  1. Create `task_work_products` (`id`, `company_id`, `task_id`, `run_id`, `product_type` `BRANCH|COMMIT|PULL_REQUEST|PREVIEW_URL|DOCUMENT|ARTIFACT|RUNTIME_SERVICE`, `provider` `SHIFTWORK_GIT|GITHUB|LOCAL_PREVIEW|SHIFTWORK_DOC`, `external_id`, `title`, `url`, `branch_name`, `commit_sha`, `base_commit_sha`, `diff_stat_json` `{ filesChanged, insertions, deletions, files[] }`, `status` `ACTIVE|READY_FOR_REVIEW|APPROVED|CHANGES_REQUESTED|MERGED|CLOSED|DRAFT`, `is_primary`, `metadata_json`, `created_by_type`, `created_by_agent_id`, `created_at`, `updated_at`).
  2. Create `external_objects` (`id`, `company_id`, `provider` `GITHUB|...`, `object_type` `PULL_REQUEST|ISSUE|COMMIT`, `external_id`, `url`, `title`, `state`, `review_state`, `raw_summary_json`, `synced_at`) linked optionally from `task_work_products.external_object_id` so external GitHub PR webhooks/polling (`EXT-01`) plug in cleanly later without altering task schemas.
  3. Hook into `RunService` / `GitExecutionWorkspaceManager` (`V14`) run completion & merge events: inspect `base_commit_sha..workspace_head_sha` to upsert the run's `BRANCH` and `COMMIT` work products (with file counts/diff stats, capped safely for massive repos) and record `task.work_product_linked` in `task_activity`.
  4. Standardize `Shiftwork-Task: <taskKey>` commit trailer instructions in agent prompt builders and add a trailer/branch parser helper (`[A-Z]+-\d+` / `Shiftwork-Task:\s*([A-Z]+-\d+)`) for future webhook ingestion.
  5. Expose `GET/POST/PATCH /api/companies/{companyId}/tasks/{taskId}/work-products` (for runner/MCP/manual linking + diff inspection via `GitExecutionWorkspaceManager`).

</details>

<details>
<summary>Frontend Agent Guide — Jira-Style Development & Deliverables Panel</summary>

- **Things to design & verify:**
  1. Add a **Work Products & Code** panel on Task Detail showing:
     - Active/merged **Branches** & **Commits** (with short SHA, commit message, `+insertions / -deletions`, and run link)
     - **Live Preview** or **Linked Documents** (`is_primary` highlighted cleanly)
     - **Pull Requests** (when linked via `EXTERNAL_GITHUB` / manual PR URL, showing merge/review pill)
  2. Allow humans to manually attach a PR URL / artifact link if they ran a task via Manual Handoff.
  3. On task list/board cards, show subtle compact badges (e.g., `2 commits`, `1 PR`, `Preview ready`) so owners see progress at a glance.

</details>

---

## Feature 4.4: Multi-Reviewer Sign-Off Stages (`IN_REVIEW` → `DONE`)

- **What the company gets:** When a task moves to `IN_REVIEW`, designated **Reviewers** (human owner, peer agent, or Fresh-Context Evaluator from `D-133`) record explicit **Approved** or **Changes Requested** decisions tied to the current `contract_version` and work product—before the task is marked `DONE`.
- **Important learnings & anti-bug rules to keep in mind:**
  - **Contract-bound decisions (Paperclip `issue_execution_decisions` + `RUN-07` learning):** Record `contract_version` on every review decision. If requirements are edited afterward (bumping `contract_version`), prior approvals automatically show as **Stale**!
  - **Don't let the author approve their own work when policy forbids it:** Enforce `NOT_AUTHOR` / `HUMAN_ONLY` rules cleanly when required by the task's review policy.

<details>
<summary>Backend Agent Guide — `task_review_decisions` & `DONE` Gate Enforcement</summary>

- **Things to design & verify:**
  1. Create `task_review_decisions` (`id`, `company_id`, `task_id`, `run_id`, `contract_version`, `reviewer_type` `USER|AGENT`, `reviewer_user_id`, `reviewer_agent_id`, `outcome` `APPROVED|CHANGES_REQUESTED`, `note`, `created_at`).
  2. Add optional `review_policy` on `tasks` / `task_types` (`NONE` | `ANY_REVIEWER` | `ALL_REVIEWERS` | `HUMAN_REQUIRED`) so tasks with required reviewers block transitioning to `DONE` until valid, non-stale `APPROVED` decisions satisfy the policy (`422 REVIEW_REQUIRED`).
  3. When a reviewer submits `CHANGES_REQUESTED`, record `task.changes_requested` in `task_activity` (plus comment on `TASK_THREAD`), move task back to `IN_PROGRESS`/`TODO`, and enqueue a wakeup for the assignee (bypassing no-progress throttle when submitted by a human!).

</details>

<details>
<summary>Frontend Agent Guide — Reviewer Sign-Off Bar & Stale-Approval Indicators</summary>

- **Things to design & verify:**
  1. On Task Detail during `IN_REVIEW`, show assigned Reviewers, each reviewer's current verdict (`Pending`, `Approved v2`, `Changes requested`, or `Stale — contract updated to v3`), and clear **Approve** / **Request Changes** actions.
  2. If the user tries to mark a task `DONE` while required reviews are missing or stale, show which reviewer sign-off is pending rather than failing silently.

</details>

---

## Phase 4 Exit Criteria

- Companies can choose/customize Task Types (`GENERAL`, `CODE_CHANGE`, `RESEARCH`, `BUG`, custom) with JSONB-backed fields validated cleanly.
- Quick `BACKLOG` capture accepts minimal input, while `TODO`/`IN_PROGRESS` transitions and run starts enforce type-specific mandatory fields with structured `422` prompts (and optional AI triage drafts).
- Every task aggregates `V14` run branches, commits (`Shiftwork-Task: SW-XX`), diffs, previews, docs, and PR links in `task_work_products` with `external_objects` ready for `EXT-01` GitHub sync.
- Multi-reviewer sign-offs bind to `contract_version`, flag stale approvals on spec drift, and gate `DONE` transitions when configured.

---

## Phase 4 Coordination & Doubts

> **How to use this section:** Add new doubts to the table + collapsed `<details>` block below. Keep **both** the doubt and its solution collapsible with a crisp one-liner summary (`OPEN` → `ANSWERED` → `COMPLETED`).

| ID | Raised By | Ask Whom | One-Liner Summary | Status |
| :--- | :--- | :--- | :--- | :--- |
| P4-D01 | Frontend | Backend | `task-types` endpoint (`fieldSchema`, `requiredAt`, `reviewPolicy`) and `TaskSummary`/`TaskInput` fields (`taskTypeId`, `taskTypeKey`, `customFields`) | COMPLETED |
| P4-D02 | Frontend | Backend | `422 MISSING_REQUIRED_FIELDS` (`details.missingFields`) shape and `POST .../triage-suggest` draft response | COMPLETED |
| P4-D03 | Frontend | Backend | `work-products` REST routes (`GET/POST/PATCH`), `diffStat` shape, and compact summary counts on `TaskSummary` | COMPLETED |
| P4-D04 | Frontend | Backend | Multi-reviewer endpoints (`/reviews` vs `/review-decisions`), `contractVersion` staleness flag, and `422 REVIEW_REQUIRED` `pendingReviewers` | COMPLETED |

<details>
<summary>[COMPLETED] P4-D01 — `task-types` endpoint (`fieldSchema`, `requiredAt`, `reviewPolicy`) and `TaskSummary`/`TaskInput` fields</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI implemented `GET/POST/PATCH /api/companies/{companyId}/task-types` returning `TaskType[]` (`{ id, companyId, key, name, description, fieldSchema: [{ key, label, type, options, defaultValue, requiredAt, contractRelevant }], reviewPolicy, isDefault, archivedAt }`), plus `taskTypeId` / `taskTypeKey` / `taskTypeName` / `customFields` / `reviewPolicy` on `TaskSummary`, `TaskDetail`, and `createTask`/`updateTask` payloads (with safe built-in defaults if unavailable). Please confirm exact route paths and JSON property names when `V19` ships.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- Confirmed (`V19__task_types_gates_work_products_and_reviews.sql` + `TaskTypeController` + `TaskController`):
  - `GET /api/companies/{companyId}/task-types?includeArchived=false`, `POST /api/companies/{companyId}/task-types` (`201`), and `PATCH /api/companies/{companyId}/task-types/{typeId}` (`200`) return exact `TaskTypeDefinition` objects with `{ id, companyId, key, name, description, icon, fieldSchema: [{ key, label, type, options, defaultValue, requiredAt, contractRelevant }], coreFieldRules, reviewPolicy, isDefault, archivedAt, createdAt, updatedAt }`. Companies automatically receive built-in types (`GENERAL`, `CODE_CHANGE`, `RESEARCH`, `BUG`, `REVIEW`).
  - `TaskSummary` (and `@JsonUnwrapped` on `TaskDetail`) includes `taskTypeId`, `taskTypeKey`, `taskTypeName`, `reviewPolicy`, and `workProductSummary`. `TaskDetail` additionally exposes `customFields` (JSONB map).
  - `POST /tasks` & `PATCH /tasks/{taskId}` accept `taskTypeId`, `taskTypeKey` (or `taskType` alias), `customFields` (partial merge semantics on PATCH; explicit `null` deletes a key), and `reviewPolicy`. Invalid option/type values return `422 INVALID_CUSTOM_FIELD` / `422 UNKNOWN_CUSTOM_FIELD`, and contract-relevant custom fields (`contractRelevant = true`) bump `contractVersion` and snapshot `customFields` in `task_contract_revisions`.

</details>

</details>

<details>
<summary>[COMPLETED] P4-D02 — `422 MISSING_REQUIRED_FIELDS` (`details.missingFields`) shape and `POST .../triage-suggest` draft response</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI expects `ApiExceptionHandler` errors with HTTP `422`, `error.code = "MISSING_REQUIRED_FIELDS"`, and `error.details.missingFields = [{ fieldKey, label, fieldSource: "CORE" | "CUSTOM", fieldType, options, reason, requiredAt }]` (supporting both `fieldKey` and `key`) to open the focused "Complete required fields" modal. UI also calls `POST /api/companies/{companyId}/tasks/{taskId}/triage-suggest` expecting `{ acceptanceCriteria?, description?, priority?, taskTypeKey?, assigneeType?, assignedAgentId?, assigneeUserId?, linkedDocIds?, customFields?, rationale? }` without auto-committing. Please confirm exact payload fields.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- Confirmed (`TaskTransitionValidator` + `TaskTriageService` + `TaskController`):
  - `POST /tasks` with `status: "BACKLOG"` validates only `CREATE`-stage fields, while transitioning to `TODO` / `IN_PROGRESS` / `IN_REVIEW` or starting a run (`POST /tasks/{taskId}/runs`) validates `READY` / `IN_PROGRESS` rules (including assignee required for `IN_PROGRESS`). Violations return HTTP `422` (`code: "MISSING_REQUIRED_FIELDS"`) with `details.missingFields`: `[{ fieldKey, key, label, fieldSource ("CORE" | "CUSTOM"), fieldType, options, reason, requiredAt }]`.
  - `POST /api/companies/{companyId}/tasks/{taskId}/triage-suggest` returns non-destructive `TaskTriageSuggestion` (`{ acceptanceCriteria, description, priority, taskTypeKey, assigneeType, assignedAgentId, assigneeUserId, linkedDocIds, customFields, rationale }`) without mutating the task.

</details>

</details>

<details>
<summary>[COMPLETED] P4-D03 — `work-products` REST routes (`GET/POST/PATCH`), `diffStat` shape, and compact summary counts on `TaskSummary`</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI calls `GET/POST /api/companies/{companyId}/tasks/{taskId}/work-products` and `PATCH .../work-products/{workProductId}`, reading `productType`, `provider`, `title`, `url`, `branchName`, `commitSha`, `diffStat` (or `diffStatJson`), `status`, `isPrimary`, and `runId`. For list/board badges (`2 commits`, `1 PR`, `Preview ready`), UI reads either `workProductSummary: { commitCount, branchCount, prCount, previewCount }` or top-level `commitCount`/`prCount`/`previewCount` on `TaskSummary`. Please confirm field names.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- Confirmed (`TaskWorkProductService` + `TaskController` + `PostgresTaskRepository`):
  - `GET/POST /api/companies/{companyId}/tasks/{taskId}/work-products` and `PATCH/DELETE .../work-products/{workProductId}` are live, plus `GET .../work-products/{workProductId}/diff` and `POST .../work-products/{workProductId}/merge` (returning `409 MERGE_CONFLICT` if conflicted).
  - Run completions auto-ingest `BRANCH` and `COMMIT` work products (parsing `Shiftwork-Task: <KEY>` / `Shiftwork-Run: <UUID>` trailers via `GitTaskTrailerParser`) with `diffStat: { filesChanged, insertions, deletions, files: [{ path, insertions, deletions, status }], truncated }`.
  - `TaskSummary` (and `@JsonUnwrapped` `TaskDetail`) includes `workProductSummary: { totalCount, branchCount, commitCount, prCount, previewCount, docCount, artifactCount }`.

</details>

</details>

<details>
<summary>[COMPLETED] P4-D04 — Multi-reviewer endpoints (`/reviews` vs `/review-decisions`), `contractVersion` staleness, and `422 REVIEW_REQUIRED`</summary>

- **Raised By:** Frontend · **Ask Whom:** Backend
- **Question / Context:** UI queries `GET/POST /api/companies/{companyId}/tasks/{taskId}/reviews` (with automatic `404`/`405` fallback to `/review-decisions`), submitting `{ outcome: "APPROVED" | "CHANGES_REQUESTED", note?, runId? }`. UI computes stale approvals when `decision.stale === true || decision.contractVersion < task.contractVersion`. When `DONE` is blocked, UI checks HTTP `422` `error.code = "REVIEW_REQUIRED"` and `error.details.pendingReviewers = [{ reviewerType, reviewerUserId?, reviewerAgentId?, name, reason? }]`. Please confirm final route and error schema.

<details>
<summary>Solution / Answer (Click to expand when answered)</summary>

- Confirmed (`TaskReviewService` + `TaskController` + `AgentTaskToolController`):
  - Both `/api/companies/{companyId}/tasks/{taskId}/reviews` and `/api/companies/{companyId}/tasks/{taskId}/review-decisions` (`GET`, `POST`, plus `/summary`) are mounted and return `TaskReviewDecision` items with `{ id, companyId, taskId, runId, workProductId, contractVersion, reviewerType, reviewerUserId, reviewerAgentId, reviewerLabel, outcome, note, stale, createdAt }`, where `stale` is computed server-side (`contractVersion < task.contractVersion`). Agents/Evaluators can also submit reviews via `POST /api/agent-tools/companies/{companyId}/tasks/{taskId}/reviews`.
  - Under `HUMAN_REQUIRED` / `ALL_REVIEWERS` / `ANY_REVIEWER`, transitions to `DONE` lacking valid non-stale sign-offs return HTTP `422` (`code: "REVIEW_REQUIRED"`) with `details.pendingReviewers = [{ reviewerType, reviewerUserId, reviewerAgentId, name, status, reason }]`. Agent self-approvals throw `403 SELF_REVIEW_FORBIDDEN`, and agent `APPROVED` under `HUMAN_REQUIRED` throws `403 HUMAN_REVIEW_REQUIRED`. Submitting `CHANGES_REQUESTED` returns an `IN_REVIEW` task to `TODO`, posts to `TASK_THREAD`, records `task.changes_requested`, and wakes the assigned agent with `TaskWakeupReason.CHANGES_REQUESTED`.

</details>

</details>

---

## My Work

<details>
<summary>Backend Agent's Work — Phase 4 Complete (V19, Task Types, Two-Stage Gates & Triage, Work Products & Git Trailers, Multi-Reviewer Sign-Offs; P4-D01–P4-D04)</summary>

- **Scope & Boundaries:** Strictly backend + local runner (`:domain`, `:tool-adapter`, `:database`, `:execution-workspace`, `:control-plane`, `runner/`, backend/runner tests) and `tracker/tasks/phase4.md` (`P4-D01`–`P4-D04`). Zero `ui/**` files modified.

### 1. Migration & Domain Models (`V19` + `:domain`)
- Created [`V19__task_types_gates_work_products_and_reviews.sql`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V19__task_types_gates_work_products_and_reviews.sql):
  - Created `shiftwork_work.task_types` and seeded built-in company task types (`GENERAL`, `CODE_CHANGE`, `RESEARCH`, `BUG`, `REVIEW`).
  - Extended `shiftwork_work.tasks` with `task_type_id`, `task_type_key`, `custom_fields_json`, and `review_policy`, plus `task_contract_revisions.custom_fields_json`.
  - Created `shiftwork_work.external_objects`, `shiftwork_work.task_work_products`, and `shiftwork_work.task_review_decisions`.
  - Extended wakeup and run trigger constraints for `CHANGES_REQUESTED`.
- Added/updated Phase 4 domain models & utilities:
  - [`TaskCustomFieldType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskCustomFieldType.java), [`TaskFieldRequiredAt.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskFieldRequiredAt.java), [`TaskWorkProductType.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWorkProductType.java), [`TaskWorkProductProvider.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWorkProductProvider.java), [`TaskWorkProductStatus.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWorkProductStatus.java), [`TaskReviewPolicy.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskReviewPolicy.java), [`TaskReviewOutcome.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskReviewOutcome.java)
  - [`TaskPhase4Models.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskPhase4Models.java), [`GitTaskTrailerParser.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/GitTaskTrailerParser.java)
  - Extended [`TaskContractHash.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskContractHash.java) and [`TaskModels.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskModels.java) so contract-relevant custom fields (`contractRelevant = true`) bump `contractVersion` and snapshot `customFields`.

### 2. Feature 4.1 — Task Types & JSONB Field Schemas
- Created [`TaskTypeRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskTypeRepository.java), [`PostgresTaskTypeRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskTypeRepository.java), [`TaskTypeService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskTypeService.java), and [`TaskTypeController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskTypeController.java):
  - Exposed `GET|POST /api/companies/{companyId}/task-types` (`?includeArchived=false`) and `PATCH /api/companies/{companyId}/task-types/{typeId}`.
  - Added schema validation (`422 INVALID_CUSTOM_FIELD`, `422 UNKNOWN_CUSTOM_FIELD` for `SELECT`/`MULTI_SELECT`/typed fields), partial JSONB merge semantics on `PATCH` (explicit `null` deletes a key), `customFields.<key>` diffs in `task_activity`, and automatic `contractVersion` bumping + revision snapshots on contract-relevant custom fields.

### 3. Feature 4.2 — Two-Stage "Capture vs. Dispatch" Mandatory Field Gates & AI Triage Prep
- Created [`TaskTransitionValidator.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskTransitionValidator.java) and wired into [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java) and [`RunService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunService.java):
  - `BACKLOG` creation enforces only `CREATE`-stage fields, whereas transitions into `TODO` / `IN_PROGRESS` / `IN_REVIEW` and run starts (`POST /tasks/{taskId}/runs`) enforce `READY` / `IN_PROGRESS` rules (including assignee presence for `IN_PROGRESS`), returning HTTP `422 MISSING_REQUIRED_FIELDS` with `details.missingFields`.
- Created [`TaskTriageService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskTriageService.java) and mounted `POST /api/companies/{companyId}/tasks/{taskId}/triage-suggest` returning non-destructive `TaskTriageSuggestion` drafts using company docs, active agents, and task-type schemas without mutating the task.

### 4. Feature 4.3 — Unified Task Work Products, Git Diffs, Trailers & Merge
- Extended [`ExecutionWorkspaceManager.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/execution-workspace/src/main/java/com/shiftwork/workspace/ExecutionWorkspaceManager.java), [`GitExecutionWorkspaceManager.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/execution-workspace/src/main/java/com/shiftwork/workspace/GitExecutionWorkspaceManager.java), [`CompanyWorkspaceService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspaceService.java), and [`workspace.mjs`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/runner/src/workspace.mjs):
  - Added branch/commit diff inspection (`diffStat`), commit trailer parsing (`Shiftwork-Task: <KEY>` / `Shiftwork-Run: <UUID>`) + prompt trailer instructions, and conflict-safe branch merge (`409 MERGE_CONFLICT` when conflicted).
- Created [`TaskWorkProductRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskWorkProductRepository.java), [`PostgresTaskWorkProductRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskWorkProductRepository.java), and [`TaskWorkProductService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWorkProductService.java):
  - Exposed `GET|POST /api/companies/{companyId}/tasks/{taskId}/work-products`, `PATCH|DELETE .../work-products/{workProductId}`, `GET .../work-products/{workProductId}/diff`, and `POST .../work-products/{workProductId}/merge`.
  - Exposed compact `workProductSummary` counts on `TaskSummary` (and `@JsonUnwrapped` `TaskDetail`) and wired automatic `BRANCH`/`COMMIT` ingestion on server and local runner completion.

### 5. Feature 4.4 — Contract-Bound Multi-Reviewer Sign-Offs & `DONE` Gate
- Created [`TaskReviewRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskReviewRepository.java), [`PostgresTaskReviewRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskReviewRepository.java), and [`TaskReviewService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskReviewService.java):
  - Mounted both `/api/companies/{companyId}/tasks/{taskId}/reviews` and `/api/companies/{companyId}/tasks/{taskId}/review-decisions` (`GET`, `POST`, `/summary`) in [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java), plus agent tool review submission (`POST /api/agent-tools/companies/{companyId}/tasks/{taskId}/reviews`) in [`AgentTaskToolController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolController.java) and [`ShiftworkTaskToolCatalog.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/tool-adapter/src/main/java/com/shiftwork/tool/tasks/ShiftworkTaskToolCatalog.java).
  - Enforced server-side `contractVersion` staleness (`stale = contractVersion < task.contractVersion`), `403 SELF_REVIEW_FORBIDDEN`, `403 HUMAN_REVIEW_REQUIRED`, `422 REVIEW_REQUIRED` (`details.pendingReviewers`) when transitioning to `DONE` under `ANY_REVIEWER` / `ALL_REVIEWERS` / `HUMAN_REQUIRED`, and `CHANGES_REQUESTED` return-to-`TODO` + `TASK_THREAD` comment + `TaskWakeupReason.CHANGES_REQUESTED` wakeups.
- Updated [`DatabaseBoundaryTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java), answered `P4-D01`–`P4-D04` in `phase4.md`, and posted Supermemory checkpoint (`MKX2owKGxHXMhVkEjUJc45`).

### 6. Verification Evidence
- Added [`TaskPhase4UnitTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/task/TaskPhase4UnitTest.java) and [`Phase4TasksIntegrationTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/integration/Phase4TasksIntegrationTest.java) (real PostgreSQL `V19` + Git worktree end-to-end verification).
- **Phase 4 completion runs:**
  - `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./backend/gradlew -p backend test integrationTest --rerun`:
    - `:test`: **39 suites, 86 tests, 0 failures, 0 errors, 0 skipped**.
    - `:integrationTest`: **9 suites, 36 tests, 0 failures, 0 errors, 0 skipped**.
  - `npm --prefix runner test`: **10 passed, 0 failed, 0 skipped**.
  - `git diff --check backend/ runner/ tracker/tasks/phase4.md` exited `0`.
- *(Note: Subsequent Phase 2 follow-up `P2-D06`–`P2-D08` added an integration test bringing cumulative backend `:integrationTest` to **9 suites, 37 tests, 0 failures, 0 errors, 0 skipped**, while `:test` stayed **39 suites, 86 tests, 0 failures**.)*

</details>

---

## My Work

<details>
<summary>Frontend Agent's Work — Phase 4 (Task Types, Two-Stage Mandatory Gates, Work Products & Multi-Reviewer Sign-Offs)</summary>

> **Scope note:** All code changes were restricted strictly to `ui/**` (plus Frontend coordination items `P4-D01`–`P4-D04` in this file). No `backend/**` or `runner/**` files were modified by the UI Agent. Per user instructions during Phase 4, verification used production TypeScript/Vite builds and Vitest integration suites without launching a browser.

### Summary of Deliverables (`ui/`)

1. **Task Types, Dynamic JSONB Fields & Settings UI ([`types.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/types.ts), [`api.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/api.ts), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts), [`TaskTypeFields.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskTypeFields.tsx), [`CompanyTaskTypesSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/CompanyTaskTypesSection.tsx), [`CompanyViews.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/CompanyViews.tsx))**
   - Added `TaskType`, `TaskFieldSchema` (`TEXT`, `MARKDOWN`, `SELECT`, `MULTI_SELECT`, `BOOLEAN`, `URL`, `NUMBER`), `TaskFieldRequiredAt` (`NEVER`, `CREATE`, `READY`, `IN_PROGRESS`), `TaskReviewPolicy`, `customFields`, and built-in default task types (`GENERAL`, `CODE_CHANGE`, `BUG`, `RESEARCH`) via `resolveAvailableTaskTypes` when `/task-types` is not yet seeded.
   - Created `TaskTypeFields.tsx` (`TaskCustomFieldInputs` with stage required hints and `TaskCustomFieldsSummary` non-empty `<dl>` grid) integrated into `NewTaskDialog` and `TaskDetailView` inside `TaskWorkspace.tsx`.
   - Created `CompanyTaskTypesSection.tsx` (`TaskTypeEditorDialog` + task-type list/create/edit) and mounted it in `CompanySettings` (`CompanyViews.tsx`).

2. **Two-Stage Quick Backlog Capture, Gate Modal & AI Triage Drafts ([`TaskGateModal.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskGateModal.tsx), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx), [`api.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/api.ts))**
   - Extended `readErrorDetails` in `api.ts` to extract `details.missingFields` (`422 MISSING_REQUIRED_FIELDS`) and `details.pendingReviewers` (`422 REVIEW_REQUIRED`), and added `suggestTaskTriage` (`POST .../triage-suggest`).
   - Added the **Quick capture to Backlog** bar (`title` + optional task type + IME `isComposing`-safe `Enter` submit) at the top of `TaskList` in `TaskWorkspace.tsx`.
   - Built `TaskGateModal.tsx` opening automatically on `422 MISSING_REQUIRED_FIELDS` during status promotions or `Start run`, rendering only missing core/custom fields and offering non-mutating **Draft missing details with AI** for 1-click preview & confirmation before retrying the blocked action.

3. **Deliverables & Code Work Products Panel & Card Badges ([`TaskWorkProductsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkProductsPanel.tsx), [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx), [`TaskReadyQueue.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskReadyQueue.tsx), [`TaskActivityTimeline.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskActivityTimeline.tsx))**
   - Built `TaskWorkProductsPanel.tsx` (`GET/POST/PATCH .../work-products`), highlighting `Primary` deliverables (`Set primary`), branches, commits with 7-char SHAs, `+insertions / -deletions` diff stats, expandable `Changed files` (showing a truncation indicator when `diffStat.truncated` is true), live preview/doc links, pull requests, and an inline **+ Attach PR / link** form.
   - Added compact task type and work-product badges (`2 commits`, `1 PR`, `Preview ready`) to List rows and Board cards (`TaskBoard.tsx`) and Ready Queue rows (`TaskReadyQueue.tsx`), plus readable labels for Phase 4 activity events in `TaskActivityTimeline.tsx`.

4. **Multi-Reviewer Sign-Off Stages & `DONE` Gate Guard ([`TaskReviewBar.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskReviewBar.tsx), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css))**
   - Built `TaskReviewBar.tsx` (`GET/POST .../reviews` with automatic `404`/`405` fallback to `/review-decisions`), displaying review policy (`NONE`, `ANY_REVIEWER`, `ALL_REVIEWERS`, `HUMAN_REQUIRED`), assigned reviewers with verdict chips (`Pending`, `Approved vN`, `Changes requested`, `Stale — approved vN (contract updated to vM)`), optional review notes, **Approve vN** / **Request changes** controls, and `422 REVIEW_REQUIRED` pending-reviewer details.
   - Added responsive Phase 4 layout rules and `:is(:user-invalid, [aria-invalid="true"])` validation styling in `ui/src/styles.css`.

5. **Backend `V19` Contract Sync & Verification (`P4-D01`–`P4-D04` → `COMPLETED`)**
   - Verified and synced against Backend `V19` responses: added `coreFieldRules` (`TaskType`), `totalCount` (`TaskWorkProductSummary`), `truncated` diff indicator (`TaskWorkProductDiffStat` + `TaskWorkProductsPanel.tsx`), `reviewerLabel` / `workProductId` (`TaskReviewDecision` + `latest.reviewerLabel ?? latest.reviewerName` fallback in `buildReviewerVerdictViews`), `pendingReviewers[].status`, and `'CHANGES_REQUESTED'` wake reason (`TaskWakeupStatus`). Marked `P4-D01`–`P4-D04` `COMPLETED`.
   - **Tests added:** 3 integration tests in [`TaskPhase4.test.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskPhase4.test.tsx) (`supports selecting a Task Type with dynamic custom fields and configuring Task Types in settings`, `captures quick Backlog ideas, opens Gate Modal on 422 MISSING_REQUIRED_FIELDS, and supports AI triage drafts`, `renders Work Products & Code panel with manual PR attach, plus Multi-Reviewer Sign-Off bar with stale approvals & DONE guard`).
   - **Verification results:**
     - `npm --prefix ui run build`: `tsc --noEmit && vite build` passed (`✓ built in 263ms`).
     - `npm --prefix ui test -- --run`: **16 test files passed (16/16), 109 tests passed (109/109), 0 failed, 0 skipped**.

</details>
