# Master Code Review — Tasks Initiative (Phases 1–4)

- **Reviewed Scope:** Backend (`domain/`, `database/`, `control-plane/`, `execution-workspace/`, `tool-adapter/`) and Frontend (`ui/src/`) implementations against [`phase1.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase1.md)–[`phase4.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase4.md).
- **Review Mode:** Read-only code audit & verification. **Zero application files were modified.**
- **Handoff Usage:** Backend and Frontend agents should resolve their assigned items below, align on cross-boundary contracts in the [Coordination & Doubts](#coordination--doubts) section at the bottom, and add regression tests for every bug fixed.

---

## Verification Snapshot

| Suite / Check | Command | Outcome | Notes / Coverage |
| :--- | :--- | :--- | :--- |
| **Backend Compile & Unit Tests** | `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./backend/gradlew -p backend test` | **PASSED** (`BUILD SUCCESSFUL in 33s`) | Root `:test` suite passed; `:integrationTest` (Docker/Postgres integration tests across Phases 1–4) was **not executed** in this audit. |
| **Frontend Typecheck, Build & Unit Tests** | `npm --prefix ui run build && npm --prefix ui test -- --run` | **PASSED** (`16/16` files, `109/109` tests) | `tsc --noEmit && vite build` built in `630ms`; all `109` Vitest tests passed under mocked `jsdom` (`0` failed, `0` skipped). Note: passing tests mock backend JSON payloads, masking live contract mismatches documented below. |

---

## Backend Agent Review

<details>
<summary>Backend Agent Issues (15 verified findings across security, state integrity, concurrency, and architecture — expand to inspect)</summary>

### 1. Critical & High-Severity Bugs (Workflow, State Integrity & Security)

#### B-01 · Stale-Approval Bypass When Editing Acceptance Contract & Marking `DONE` Together
- **Reference:** [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L545-L550) (`prepareAndValidateForUpdate`)
- **Failure Scenario:** `prepareAndValidateForUpdate` calls `reviewService.assertReadyForDone(company, old, effectivePolicy)` passing `old` (whose `old.summary().contractVersion()` is the *previous* version) **before** `PostgresTaskRepository.update()` recomputes `contractHash` and increments `contract_version`. A single `PATCH /tasks/{id}` that modifies `acceptanceCriteria`, `description`, `linkedDocIds`, or a `contractRelevant` custom field **and** sets `status: "DONE"` validates prior approvals against the pre-edit `contractVersion` and closes the task with stale approvals.
- **Recommended Fix:** Precompute whether the candidate update changes the contract hash (`ContractHashService` / `filterContractRelevantCustomFields`) inside `prepareAndValidateForUpdate`, and pass the projected post-edit `contractVersion` (or reject `status == DONE` when a contract-changing edit is part of the same `PATCH` under any non-`NONE` review policy).

#### B-02 · `TODO -> DONE`, `IN_REVIEW -> DONE`, and `BLOCKED -> DONE` Bypass Mandatory Field Gates & Blockers
- **Reference:** [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L259-L261), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L525-L534) (`update`, `prepareAndValidateForUpdate`)
- **Failure Scenario:**
  1. `movingIntoReadyOrWork` and `editingWhileActiveStage` both evaluate to `false` when transitioning from `TODO`, `IN_REVIEW`, or `BLOCKED` straight to `DONE`. Any field gated at `READY` or `IN_PROGRESS` is skipped if a task jumps directly to `DONE`.
  2. `update` checks `assertNoUnresolvedBlockers(company, id)` only when transitioning into `IN_PROGRESS`, letting a task with open `BLOCKS` dependencies close directly as `DONE`.
- **Recommended Fix:** Validate against `TaskFieldRequiredAt.IN_PROGRESS` (covering all `CREATE`/`READY`/`IN_PROGRESS` rules) whenever entering `DONE` unless coming from `CANCELLED`, and decide/enforce whether `DONE` transitions also require `assertNoUnresolvedBlockers`.

#### B-03 · Creating a Task Directly with `status = DONE` Bypasses `TaskReviewService.assertReadyForDone`
- **Reference:** [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L184-L220), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L480-L502) (`create`, `createFromAgent`, `prepareAndValidateForCreate`)
- **Failure Scenario:** Unlike `prepareAndValidateForUpdate`, `prepareAndValidateForCreate` never checks `TaskReviewService.assertReadyForDone`. Creating a task via `POST /tasks` or `AgentTaskToolService.createTask` with `status: "DONE"` on a `HUMAN_REQUIRED`, `ALL_REVIEWERS`, or `ANY_REVIEWER` policy closes the task with zero approvals.
- **Recommended Fix:** Reject creating directly in `DONE` when `effectivePolicy != TaskReviewPolicy.NONE` (or run `reviewService.assertReadyForDone` against a synthetic pre-create detail).

#### B-04 · Changing `taskTypeKey` / `taskType` via `PATCH /tasks/{taskId}` Silently Retains Old Task Type
- **Reference:** [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java#L204-L207) (`Patch.apply`), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L507-L515) (`prepareAndValidateForUpdate`), [`TaskTypeService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskTypeService.java#L113-L135) (`resolveForTask`)
- **Failure Scenario:** Sending `PATCH /tasks/{id}` with `{"taskTypeKey": "BUG"}` (or `{"taskType": "BUG"}`) without `taskTypeId` causes `Patch.apply` to keep `resolvedTypeId = old.summary().taskTypeId()` (non-null). `TaskService` detects `typeExplicitlyChanged = true` and calls `resolveForTask(company, next.taskTypeId(), next.taskTypeKey())`, which checks `if (taskTypeId != null)` **first** and returns the **old** type definition. The task type never changes. Furthermore, even when switching via `taskTypeId`, `prepareAndValidateForUpdate` keeps `old.customFields()` verbatim with `mergeWithExisting = true`, leaving orphaned keys from the old type that trigger `400 UNKNOWN_CUSTOM_FIELD` on later edits.
- **Recommended Fix:** In `Patch.apply`, set `resolvedTypeId = null` when `taskTypeKey`/`taskType` is present in JSON without `taskTypeId` (and vice versa if only `taskTypeId` changed). When changing types, drop keys not present in the new type's schema (or merge only shared keys + apply new schema defaults).

#### B-05 · `TaskService.blockTask` & `unblockTask` Corrupt `contractHash`/`contractVersion` and Bypass Phase 4 Gates
- **Reference:** [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L343-L406) (`blockTask`, `unblockTask`), [`TaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/TaskRepository.java#L320-L329), [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java#L459-L470)
- **Failure Scenario:**
  1. Both `blockTask` and `unblockTask` use the legacy 19-argument `Changes` constructor, passing `taskTypeId = null`, `taskTypeKey = null`, `customFields = null`, `reviewPolicy = null`, and `contractRelevantCustomKeys = Set.of()`. In `PostgresTaskRepository.update`, `filterContractRelevantCustomFields(nextCustomFields, Set.of())` strips all contract-relevant custom fields when hashing, falsely detecting `contractChanged = true`, incrementing `contractVersion`, recording a bogus `task_contract_revisions` entry, and marking valid approvals stale whenever a typed task is blocked or unblocked.
  2. `unblockTask` invokes `tasks.update(...)` directly without `prepareAndValidateForUpdate(...)`, skipping both `TaskTransitionValidator` (Phase 4 mandatory fields) and `TaskReviewService.assertReadyForDone` when unblocking directly to `IN_PROGRESS`, `IN_REVIEW`, or `DONE`.
  3. Also, `PostgresTaskRepository.computeDiffs` (lines 1180–1192) ignores `waitingOnUserId`, `waitingOnAgentId`, and `nextAction` changes when `blockedReason` and `waitingOnType` stay unchanged—causing line 463 (`if (changes.isEmpty()) return old;`) to **silently drop** such updates.
- **Recommended Fix:** Preserve `s.taskTypeId()`, `s.taskTypeKey()`, `old.customFields()`, `s.reviewPolicy()`, and `contractRelevantCustomKeys` (as done in `returnTaskFromReviewOnChangesRequested`), route `unblockTask` through `prepareAndValidateForUpdate`, and track `waitingOnUserId`, `waitingOnAgentId`, and `nextAction` in `computeDiffs`.

#### B-06 · `AgentTaskToolService.verifyCallerScope` Allows `RunStatus.SUCCEEDED` Tokens to Keep Mutating Tasks
- **Reference:** [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java#L672-L677) (`verifyCallerScope`), [`CapabilityTokenService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/security/CapabilityTokenService.java#L30) (`DEFAULT_TTL_SECONDS = 900L`)
- **Failure Scenario:** `verifyCallerScope` rejects `writeOperation` only when the run status is `CANCELLED`, `FAILED`, or `TIMED_OUT`, omitting `RunStatus.SUCCEEDED`. Because capability tokens carry a 900s TTL, a completed run's token can continue mutating tasks, comments, relations, clarifications, work products, and reviews until expiry.
- **Recommended Fix:** Block `writeOperation` for **all** terminal run statuses (including `RunStatus.SUCCEEDED`, e.g., `!runOpt.get().status().isTerminal()`).

#### B-07 · `AgentTaskToolService.updateTask` Throws `NullPointerException` (500) on Null `nextAgent` & Lacks Mutual Exclusion Guards
- **Reference:** [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java#L512-L538) (`updateTask`), [`AgentSettings.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/AgentSettings.java#L70) (`List.copyOf`)
- **Failure Scenario:** `allowedAssigneeAgentIds` is backed by `List.copyOf(...)`, which rejects `null` elements and throws `NullPointerException` on `.contains(null)`. If an unassigned task (`assignedAgentId = null`) is updated with `assigneeType = AGENT` and `assignedAgentId = null`, `!perms.allowedAssigneeAgentIds().contains(nextAgent)` throws `500 NullPointerException` whenever the allowlist is non-empty. `updateTask` also lacks `createTask`'s mutual-exclusion (`assignedAgentId != null && assigneeUserId != null`) and `USER`/`AGENT` ID presence checks.
- **Recommended Fix:** Reuse `createTask`'s assignee validation helper (checking mutual exclusion, non-null target ID, and active/member existence) before evaluating allowlists.

#### B-08 · Missing Agent Clarification-Answer Endpoint + Human-JWT Impersonation/Integrity Gaps
- **Reference:** [`AgentTaskToolController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolController.java#L199-L212), [`TaskClarificationService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationService.java#L206), [`TaskClarificationController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationController.java#L39-L103), [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java#L735), [`TaskBlackboardController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardController.java#L41-L91), [`TaskBlackboardService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardService.java#L252-L282)
- **Failure Scenario:**
  1. `TaskClarificationService.createInternal` wakes an addressee agent (`Agent B`) on `BLOCKED` tasks when a clarification uses `NOT_CREATOR` / `ANYONE`, **but `AgentTaskToolController` exposes no endpoint for an agent to answer a clarification** (`POST .../clarifications/{clarificationId}/answer`). Furthermore, `RunService.startWakeupRun` -> `PostgresTaskRunRepository.insert` sets `tasks.active_run_id` on the still-`BLOCKED` task while `Agent B` has no tool endpoint to resolve the clarification cleanly.
  2. Human-JWT endpoints accept `actingAgentId`, `requestedByAgentId`, `actingRunId`, `requestedByRunId`, and `hopDepth` directly in request bodies without verifying `agent.status == ACTIVE` or run ownership `(companyId, actingAgentId)`, and accept client-supplied `hopDepth` directly (`TaskBlackboardService.java:276`). While `requireOwner` currently gates these endpoints to company `OWNER`s, introducing a non-`OWNER` `MEMBER` role later would expose full agent impersonation and `HUMAN_REQUIRED`/`SELF_REVIEW` bypasses.
- **Recommended Fix:** Add `POST /api/agent-tools/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/answer` authenticated via `AgentToolPrincipal` (`agentId` + `runId`); validate run ownership and `AgentStatus.ACTIVE` on any acting-agent parameters; ignore client-supplied `hopDepth` on human calls and keep impersonation restricted to `OWNER` / dedicated test helpers.

---

### 2. Concurrency, Wakeup & Policy Evaluation Bugs

#### B-09 · Concurrency / TOCTOU Races in `AgentTaskToolService.createTask`, Quota Query Mismatch & Approval Proposal Loss
- **Reference:** [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java#L265-L301), [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java#L434-L490), [`AgentTaskToolService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/AgentTaskToolService.java#L681-L691), [`V18`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V18__agent_task_allowances_subtasks_dag_and_idempotency.sql#L56), [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java#L1543-L1551), [`PostgresApprovalRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresApprovalRepository.java#L180-L201), [`ApprovalService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/governance/ApprovalService.java#L176-L227)
- **Failure Scenarios:**
  1. **Quota & Duplicate Races:** `createTask` checks `maxTasksPerRun`, `maxTasksPerHour`, `findOpenDuplicateByTitle`, and `findCreateIdempotency` **without** locking the calling agent row (`FOR UPDATE`). Concurrent tool calls pass the checks simultaneously, exceeding quotas and creating duplicate tasks/approvals (`saveCreateIdempotency` uses `ON CONFLICT ... DO NOTHING`, leaving orphaned duplicate tasks committed).
  2. **Proposal Count Mismatch:** `PostgresApprovalRepository.countPendingOrApprovedTaskProposalsSince` filters only `and status = 'PENDING'` (line 186), contradicting its name/contract.
  3. **Incomplete `PROPOSE_APPROVAL` Validation & Hash:** `PROPOSE_APPROVAL` skips `TaskTransitionValidator` and `customFields` validation (failing only later when the owner approves), `computeRequestHash` omits `status`, `assigneeType`, `linkedDocIds`, `labelIds`, `taskType`/`taskTypeKey`, and `customFields` (allowing payload changes to falsely return `DEDUPLICATED`), and `ApprovalService.parseProposedTaskChanges` drops `dueAt` and `reviewPolicy` (and parses `linkedDocIds`/`labelIds` without guarding invalid UUID strings).
- **Recommended Fix:** Lock the calling agent row (`FOR UPDATE`) at the start of `createTask`; reserve the idempotency row upfront (or handle unique conflict via `rollback`/reload); include all creation fields in `computeRequestHash`; validate `customFields`/`TaskTransitionValidator` before creating proposals; and preserve `dueAt` and `reviewPolicy` in `parseProposedTaskChanges`.

#### B-10 · Wakeup Anti-Loop Gaps: Broken Layer 4 Trace Lineage, Poisoned Loop, `THROTTLED` Duplicates & Null `idempotencyKey`
- **Reference:** [`V17`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V17__task_blackboard_clarifications_and_wakeups.sql#L131-L161), [`TaskWakeupService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWakeupService.java#L182-L184), [`TaskWakeupService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWakeupService.java#L264-L293), [`PostgresTaskWakeupRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskWakeupRepository.java#L189-L191)
- **Failure Scenarios:**
  1. **Layer 4 Trace Lineage Lost:** `task_wakeup_requests` stores no `trace_id`, `parent_run_id`, or `hop_depth`. When `dispatchDueWakeups` starts a deferred or throttled wakeup, line 286 passes `(parentRunId = null, traceId = null, hopDepth = 0)` to `runs.startWakeupRun(...)`, resetting hop depth to `0` and severing ancestor-cycle detection.
  2. **Poisoned Wakeup Retry Loop:** Line 289 (`catch (RuntimeException ignored) {}`) leaves failed wakeups (e.g., `MISSING_REQUIRED_FIELDS` or budget errors) as `PENDING`/`THROTTLED` with `eligible_at <= now()`, retrying every sweep infinitely.
  3. **Unbounded `THROTTLED` Rows & Null `idempotencyKey` Stale Return:** `task_wakeup_requests_one_pending_per_agent_task` covers `WHERE status = 'PENDING'` only (allowing duplicate `THROTTLED` rows). `coalesceInto` does not record/index coalesced `idempotencyKey`s (`V17` lines 159–161 only index `('PENDING', 'DISPATCHED')`). And at line 182, when `idempotencyKey == null` (e.g., `wakeNow`), `findByIdempotencyKey` returns empty and `evaluateAndScheduleWakeup` returns stale `enqueue.request()` (`PENDING`, `runId = null`) instead of the dispatched row.
- **Recommended Fix:** Persist `trace_id`, `parent_run_id`, and `hop_depth` on `task_wakeup_requests`; coalesce `THROTTLED` requests per `(task_id, agent_id)`; look up the refreshed wakeup by `enqueue.request().id()`; and record backoff / terminal failure state (`SUPPRESSED`/`FAILED`) when `dispatchDueWakeups` fails.

#### B-11 · Clarification 3-Mode Resume Logs `WAKE_FALLBACK` With `runId = null` When Suppressed/Deferred
- **Reference:** [`TaskClarificationService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationService.java#L249-L255), [`TaskClarificationService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskClarificationService.java#L325-L345) (`answer`)
- **Failure Scenario:** If `evaluateAndScheduleWakeup` returns `SUPPRESSED`, `THROTTLED`, or deferred `PENDING` (`triggeredRunId == null && !coalesced`), `answer` still persists `task_clarification_deliveries` with `delivery_mode = WAKE_FALLBACK` and `resumed_run_id = null`, and `dispatchDueWakeups` never backfills `resumed_run_id` when the deferred run later starts. Additionally, when `actingAgentId != null` (line 250), `agents.runtimeAgent` is never checked for `AgentStatus.ACTIVE`.
- **Recommended Fix:** Only record `WAKE_FALLBACK` immediately when `triggeredRunId != null` (otherwise record when `dispatchDueWakeups` dispatches, or record a distinct queued/suppressed state), and require `AgentStatus.ACTIVE` for `actingAgentId`.

#### B-12 · `TaskReviewService.evaluatePolicy` Corruption, Premature Work-Product Approval & Narrow Self-Review Check
- **Reference:** [`TaskReviewService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskReviewService.java#L140-L147), [`TaskReviewService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskReviewService.java#L190-L194), [`TaskReviewService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskReviewService.java#L323-L404)
- **Failure Scenarios:**
  1. **`ANY_REVIEWER` `pending` list (lines 380–397):** Adds every `CHANGES_REQUESTED` decision and then iterates **all** `designatedReviewers` unconditionally—duplicating reviewers who already requested changes and marking valid current-contract `APPROVED` reviewers as `PENDING`.
  2. **`ALL_REVIEWERS` with empty `designatedReviewers` (lines 324–335):** Emits a generic `"Assigned Reviewer"` / `"PENDING"` entry instead of surfacing which reviewer submitted `CHANGES_REQUESTED`.
  3. **Premature Work-Product Approval (lines 191–194):** On the very first `APPROVED` decision, `submitDecisionInternal` transitions all run work products to `TaskWorkProductStatus.APPROVED`, even under `ALL_REVIEWERS` when other reviewers are still pending or requested changes.
  4. **Self-Review Bypass After Reassignment (lines 140–147):** `SELF_REVIEW_FORBIDDEN` only compares `reviewerAgentId` against `task.createdByAgentId()` and current `task.summary().assignedAgentId()`. If Agent A produced the run/work product and the task is later reassigned to Agent B (or unassigned), Agent A can approve its own work.
- **Recommended Fix:** Skip already-decided non-stale reviewers when building `ANY_REVIEWER` `pending`; surface `CHANGES_REQUESTED` entries in `ALL_REVIEWERS`; transition work products to `APPROVED` only when `evaluatePolicy(...).satisfied()` is `true`; and also reject self-review when `reviewerAgentId` matches the target work product's `createdByAgentId()` or `effectiveRunId`'s executing agent.

#### B-13 · Work Product URL Bypass (`//evil.com`, Unvalidated `update`), Primary Index Race & Git Merge Guards
- **Reference:** [`TaskWorkProductService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWorkProductService.java#L191-L195), [`TaskWorkProductService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWorkProductService.java#L265-L351), [`PostgresTaskWorkProductRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskWorkProductRepository.java#L136-L143), [`V19`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V19__task_types_gates_work_products_and_reviews.sql#L147)
- **Failure Scenarios:**
  1. `createInternal` accepts protocol-relative `//attacker.example` via `!cleanUrl.startsWith("/")` (and `/\` forms), while `update` performs **no URL validation at all**, accepting `javascript:alert(1)` or `data:` URLs.
  2. `PostgresTaskWorkProductRepository.upsert` and `update` clear and set `is_primary` without locking the parent task row (`FOR UPDATE`). Concurrent updates can violate `task_work_products_one_primary` (`500`).
  3. `mergeBranchWorkProduct` does not reject merging the company default branch (`main`) into itself (which succeeds as a no-op and marks the work product `MERGED`), and `inspectDiff` passes stored `baseCommitSha`/`headRef` directly to `git rev-parse --verify` without leading-`-` / ref format validation.
- **Recommended Fix:** Extract a shared URL validator requiring `http://`, `https://`, or a safe relative path (`/` followed by non-`/` and non-`\`) and enforce it in both `createInternal` and `update`; lock the parent `tasks` row (`FOR UPDATE`) when updating `is_primary`; reject merging the default branch into itself; and validate `baseCommitSha`/`headRef` against safe git ref/SHA patterns before invoking git.

#### B-14 · Swallowing `RuntimeException` Inside `@Transactional` Methods Risks `UnexpectedRollbackException`
- **Reference:** [`TaskReviewService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskReviewService.java#L180-L225), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java#L718-L772), [`RunService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunService.java#L565-L674)
- **Failure Scenario:** Catching `RuntimeException` around calls to other Spring `@Transactional` beans (`REQUIRED` propagation, e.g., blackboard note or wakeup scheduling inside `submitDecisionInternal`, `onTaskTransitioned`, `completeServerRun`) does **not** clear Spring's `rollbackOnly` flag on the shared physical transaction—causing the outer commit to fail with `UnexpectedRollbackException` (`500`) or leaving Postgres in `current transaction is aborted` state.
- **Recommended Fix:** Publish post-commit side effects via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` or isolate optional side-effect beans with `REQUIRES_NEW` + proper exception handling.

---

### 3. Design, Integration & Performance Improvements

#### B-15 · `ChatService.turnIntoTask` Hardcodes `TODO`, Redundant Blackboard Queries & God Classes
- **Reference:** [`ChatService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/chat/ChatService.java#L285-L294), [`TaskBlackboardService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskBlackboardService.java#L132-L192), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java) (`1,199` lines), [`PostgresTaskRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRepository.java#L1194) (`2,078` lines)
- **Issues:**
  1. `ChatService.turnIntoTask` creates tasks with `TaskStatus.TODO`, failing with `422 MISSING_REQUIRED_FIELDS` whenever the company's default task type has `READY`-gated fields (`acceptanceCriteria` or custom schema fields) instead of capturing into `BACKLOG` (or accepting an optional status).
  2. `TaskBlackboardService.getTimeline` queries clarifications twice (once unbounded via `clarificationService.list(..., null)`, once for `PENDING` on line 191) and repeats task/company auth across `tasks.get`, `clarificationService`, and `wakeupService`.
  3. `TaskService` and `PostgresTaskRepository` combine too many responsibilities (core CRUD, participants, read states, contracts, labels, DAG relations, subtasks, quotas, idempotency) and run per-row queries (`computeDiffs` line 1194, `listSubtasks` lines 1707–1712). Split into cohesive repositories/services (`TaskRelationService`, `TaskParticipantService`, `TaskActivityRepository`).

</details>

---

## Frontend Agent Review

<details>
<summary>Frontend Agent Issues (14 verified findings across live backend contracts, security, state races, accessibility & mobile — expand to inspect)</summary>

### 1. Live Backend Contract Mismatches (Critical)

#### F-01 · `TaskRelation` Field-Name Mismatch (`*IssueKey`/`*Title`/`*Status` vs `*TaskKey`/`*TaskTitle`/`*TaskStatus`) Crashes `TaskDetailView`
- **Reference:** [`types.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/types.ts#L479-L494), [`api.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/api.ts#L807-L810) (`fetchTaskRelations`), [`TaskDependenciesSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskDependenciesSection.tsx#L158-L280), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts#L381-L382) (`blockingKeysForTask`), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L785) (`handleMoveStatus`)
- **Failure Scenario:**
  1. Backend (`TaskPhase3Models.TaskRelation` / `phase3.md` `P3-D03`) serializes `sourceTaskKey`, `sourceTaskTitle`, `sourceTaskStatus`, `targetTaskKey`, `targetTaskTitle`, `targetTaskStatus`. `fetchTaskRelations` passes raw JSON through unnormalized, and UI components read `sourceIssueKey`/`sourceTitle`/`sourceStatus` & `targetIssueKey`/`targetTitle`/`targetStatus`—all `undefined` at runtime. Calling `labelFor(rel.sourceStatus)` / `labelFor(rel.targetStatus)` throws `TypeError: Cannot read properties of undefined (reading 'slice')`, **crashing `TaskDetailView`** on any task with relations, and breaking `blockingKeysForTask`.
  2. Separately, `TaskWorkspace.tsx` (`handleMoveStatus`, line 785) checks `updated.unblockedTasks` on `PATCH /tasks/{id}` -> `DONE` for its auto-unblock toast, which backend (`P3-D04`) does not include in `TaskDetail`.
- **Recommended Fix:** Normalize `sourceTask*`/`targetTask*` in `api.ts` (matching `fetchTaskSubtasks`) or migrate `TaskRelation` types & components to `*TaskKey`/`*TaskTitle`/`*TaskStatus`; align with Backend in [D-01](#coordination--doubts) on whether `PATCH` returns `unblockedTasks`.

#### F-02 · `TaskWorkProductProvider` Mismatch (`'MANUAL'` vs `'CUSTOM'`) Breaks Deliverable Attachment
- **Reference:** [`types.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/types.ts#L694), [`TaskWorkProductsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkProductsPanel.tsx#L71-L78) (`handleAttach`), backend [`TaskWorkProductProvider.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/TaskWorkProductProvider.java#L3-L9)
- **Failure Scenario:** Backend enum accepts `SHIFTWORK_GIT`, `GITHUB`, `LOCAL_PREVIEW`, `SHIFTWORK_DOC`, `CUSTOM`. Frontend declares `'MANUAL'` instead of `'CUSTOM'`, and `handleAttach` explicitly sends `provider: 'MANUAL'` for `BRANCH`, `DOCUMENT`, and `ARTIFACT`. Jackson rejects the request with `400 INVALID_INPUT` against the live backend.
- **Recommended Fix:** Replace `'MANUAL'` with `'CUSTOM'` in `types.ts`, and send `SHIFTWORK_GIT` for `BRANCH`, `SHIFTWORK_DOC` for `DOCUMENT`, `CUSTOM` for `ARTIFACT` (or omit `provider` so `TaskWorkProductService.defaultProviderFor` assigns the canonical default).

#### F-03 · Hardcoded `defaultTaskTypes` Fallbacks Diverge From Seeded Backend Schemas & Stale `customFields` on Type Switch
- **Reference:** [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts#L510-L591) (`defaultTaskTypes`), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L205-L220), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L625), [`TaskGateModal.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskGateModal.tsx#L69), backend [`PostgresTaskTypeRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskTypeRepository.java#L50-L93)
- **Failure Scenarios:**
  1. `defaultTaskTypes` defines `CODE_CHANGE.verification_plan` (non-existent in backend; backend uses `target_repo_area` + `branch_strategy`), `CODE_CHANGE.reviewPolicy: 'ANY_REVIEWER'` (backend `NONE`), `RESEARCH` options `['Decision memo', ...]` (backend `['MARKDOWN_MEMO', ...]`), and omits `REVIEW`. Because `TaskWorkspace.tsx` swallows *all* errors from `fetchTaskTypes` as `[]`, any transient API error drops the UI onto invalid schemas that fail submission with `400 UNKNOWN_CUSTOM_FIELD`.
  2. Changing `taskTypeKey` in `NewTaskDialog` or `TaskGateModal` (including AI triage switching `taskTypeKey`) retains custom field keys from the previous type, causing `400 UNKNOWN_CUSTOM_FIELD`.
  3. `NewTaskDialog.handleReloadLatest` after a `409` conflict does not reset `taskTypeKey`, `typeChanged`, `customFields`, `customFieldsChanged`, or `missingFieldErrors`.
- **Recommended Fix:** Sync `defaultTaskTypes` with `PostgresTaskTypeRepository.seedBuiltIns`, only fall back on `404`/`405`/`501`, prune stale `customFields` when switching task types, and reset type/custom-field state in `handleReloadLatest`.

#### F-04 · `TaskSummary` Lacks `blockingTaskKeys` (`TaskBoard` & `TaskSubtasksSection` Hide Blockers)
- **Reference:** [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx#L112-L117), [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx#L218), [`TaskSubtasksSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskSubtasksSection.tsx#L82), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts#L388-L390)
- **Failure Scenario:** Backend `TaskRepository.Summary` and `TaskSubtaskSummary` return `unresolvedBlockerCount`, not `blockingTaskKeys`. `TaskBoard.tsx` (List & Board views) and `TaskSubtasksSection.tsx` gate blocker pills on `blockers.length > 0` (`blockingKeysForTask`), hiding dependency blockers in List, Board, and Subtask cards against the live backend.
- **Recommended Fix:** Check `unresolvedBlockerTotal(task) > 0` (matching `TaskReadyQueue.tsx` and `TaskWorkspace.tsx`).

#### F-05 · Weak Client Validation in `CompanyTaskTypesSection`, Dropped Search Results & Missing Contract Diffs
- **Reference:** [`CompanyTaskTypesSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/CompanyTaskTypesSection.tsx#L65-L73), [`TaskHelpers.ts`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskHelpers.ts#L174-L218) (`computeContractFieldDiffs`, `filterTasksClientFallback`)
- **Failure Scenarios:**
  1. `CompanyTaskTypesSection` accepts 1-character type keys or digit-leading keys (`1_BUG`, `1st_step`), which backend `TaskTypeService` rejects (`^[A-Z][A-Z0-9_]{1,63}$` and `^[a-zA-Z][a-zA-Z0-9_]{0,63}$`).
  2. `filterTasksClientFallback` runs in `TaskList` even when backend `?q=` succeeded; because `TaskSummary` lacks `description`, tasks matched by backend on `description` are silently filtered out on the client.
  3. `computeContractFieldDiffs` ignores `TaskContractRevision.customFields`, so revisions triggered by `contractRelevant` custom fields render no diff in `TaskContractModal`.
- **Recommended Fix:** Enforce matching regexes client-side, skip client `q` filtering when backend answered the query, and diff `customFields` in `computeContractFieldDiffs`.

---

### 2. Security Bugs

#### F-06 · Protocol-Relative URL Bypass (`//evil.com`) in `TaskWorkProductsPanel.tsx` (+ Markdown Allowlist Defense-in-Depth)
- **Reference:** [`TaskWorkProductsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkProductsPanel.tsx#L15-L18), [`TaskWorkProductsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkProductsPanel.tsx#L243-L256), [`ChatMarkdown.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/ChatMarkdown.tsx#L7-L9)
- **Failure Scenario:** `isSafeExternalUrl` allows `url.trim().startsWith('/')`, which matches protocol-relative URLs like `//attacker.example/phish`. Worse, line 247 omits `target="_blank"` and `rel="noopener noreferrer"` whenever `item.url.startsWith('/')`, navigating the current Shiftwork tab off-origin on click. Meanwhile, `ChatMarkdownLink` does not explicitly guard schemes for non-`react-markdown` consumers.
- **Recommended Fix:** Replace `.startsWith('/')` with `/^\/(?![/\\])/` after trimming (also pass `trimmed` to `href` and `startsWith` checks), and add an explicit `https?:` / `mailto:` / `/` / `#` scheme allowlist in `ChatMarkdownLink`.

---

### 3. State Management, Race Conditions & UX Bugs

#### F-07 · Infinite `runTriage` Retry Loop & Missing `dueAt` Input in `TaskGateModal`
- **Reference:** [`TaskGateModal.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskGateModal.tsx#L15-L26), [`TaskGateModal.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskGateModal.tsx#L127-L167), [`TaskGateModal.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskGateModal.tsx#L256-L360)
- **Failure Scenarios:**
  1. `coreFieldKeys` includes `'dueAt'` (filtering it out of `customMissingSchema`), yet `TaskGateModal` renders no `dueAt` input and omits `dueAt` from `handleSubmit`—trapping users in an unresolvable `422 MISSING_REQUIRED_FIELDS` loop when `dueAt` is required.
  2. `runTriage` depends on `triageAction` (`useAction()` returns a new object every render), and `useEffect` (`lines 163–167`) triggers `runTriage()` whenever `autoSuggestOnOpen && !suggestion && !triageUnavailable`. If `POST /triage-suggest` returns a `500`/network error, `triageUnavailable` stays `false` and `suggestion` stays `null`, firing `runTriage()` in a tight infinite loop.
- **Recommended Fix:** Render a `dueAt` (`datetime-local`) input when missing, and guard auto-triage with a `hasAutoSuggestedRef` ref (plus remove unstable `triageAction` object from `useCallback` deps).

#### F-08 · `CompanyTaskTypesSection` Field Key Input Loses Focus on Every Keystroke
- **Reference:** [`CompanyTaskTypesSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/CompanyTaskTypesSection.tsx#L162-L184) (`TaskTypeEditorDialog`)
- **Failure Scenario:** Line 163 keys each custom-field row with `key={`${index}-${field.key}`}` while line 182 mutates `field.key` on every keystroke, unmounting and remounting the field card and stripping focus on every character typed.
- **Recommended Fix:** Use a stable client-generated row ID (or `index` if rows are only appended/removed cleanly) as the React `key`.

#### F-09 · `TaskBlackboard` Pagination Wiped on SSE Events & Mount `afterSeq=0` Replay Race
- **Reference:** [`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx#L185-L188), [`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx#L281-L326), [`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx#L596-L634), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L1973-L1978)
- **Failure Scenarios:**
  1. On `TaskDetailView`, `onTaskChanged` increments `activityTick` (`refreshTrigger`), which triggers `TaskBlackboard`'s `loadInitial` (`limit: 50`) and calls `setItems(page.items)`. Every incoming SSE `task.activity`, `task.clarification`, or `chat.run.completed` wipes any older history loaded via *"Load older"*. (Unused `TaskActivityTimeline.tsx:73-90` has the same `refreshTrigger` pagination-wipe pattern.)
  2. On mount, `loadInitial` and `connect()` race with `maxSeqRef.current === 0`, causing `streamTaskBlackboard(..., afterSeq=0)` to replay up to 200 messages into `sseMessages`, bypassing the 50-item pagination window. `failures` is reset only on `onEvent`, not `onOpen`.
- **Recommended Fix:** Open SSE after initial load sets `maxSeqRef` (or ignore `seq <= initialMaxSeq`), append/merge new items instead of replacing paginated `items` on `refreshTrigger`, and reset `failures = 0` in `onOpen`.

#### F-10 · `TaskWorkProductsPanel` `<input type="url">` Blocks Valid Relative Paths; Form Does Not Reset
- **Reference:** [`TaskWorkProductsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkProductsPanel.tsx#L65-L68), [`TaskWorkProductsPanel.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkProductsPanel.tsx#L138-L146)
- **Failure Scenario:** Both frontend validation and backend support relative paths starting with `/` (e.g., `/runs/123/preview`), yet `<input type="url">` triggers native browser validation that rejects `/...` before `onSubmit` runs. Closing the attach form also leaves previous inputs intact.
- **Recommended Fix:** Use `type="text"` with `inputMode="url"` and reset form inputs when closing/canceling.

#### F-11 · Missing Conflict/Gate Error Handling in `handleAssignTask`, Stale `radarCounts`, and Auto-Mark-Read Race
- **Reference:** [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L627-L637), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L806-L810), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L875-L900), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L1358-L1383), [`WorkspaceFlow.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/WorkspaceFlow.tsx#L184-L200)
- **Failure Scenarios:**
  1. `handleAssignTask` (`TaskReadyQueue`) does not handle `409` version conflicts or `422 MISSING_REQUIRED_FIELDS` (unlike `handleMoveStatus`), failing with a raw error string instead of opening `TaskGateModal`.
  2. `TaskList` `radarCounts` and `WorkspaceFlow` `tasksBadgeCount` are not refreshed after `ApprovalsWorkspace` task creation or `AgentWorkspace` task creation; `handleMoveStatus`'s `void fetchTask(...).then(setGatePrompt)` is unawaited and unguarded against unmount.
  3. `TaskDetailView` auto-mark-read calls `task.setData({ ...current, hasUnreadUpdates: false })` using a pre-request snapshot (which can overwrite newer edits) and omits `onRadarChanged?.()`, while `workProductsRes`/`reviewsRes` `.reload()` flashes panels empty on every edit.
- **Recommended Fix:** Share `409`/`422` handling between `handleMoveStatus` and `handleAssignTask`, propagate `onRadarChanged` consistently, avoid overwriting `task` with a stale snapshot in mark-read, and retain previous `workProducts`/`reviews` while reloading.

#### F-12 · Minor UX & Control Edge Cases (`TaskBoard`, `TaskClarificationCard`, `TaskTypeFields`, `TaskDetailView`)
- **Reference:** [`TaskBoard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBoard.tsx#L187-L189), [`TaskClarificationCard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskClarificationCard.tsx#L78-L84), [`TaskTypeFields.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskTypeFields.tsx#L39), [`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx#L461), [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx#L1996-L2015) vs [`TaskReviewBar.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskReviewBar.tsx#L147-L155)
- **Issues:**
  - `TaskBoard` `onDragLeave` clears `dropTarget` on child-element hover instead of checking `!event.currentTarget.contains(event.relatedTarget as Node | null)`.
  - `TaskDetailView` renders two separate `"Request changes"` buttons (one in `Agent report` moving to `IN_PROGRESS` with no review decision or wakeup, and one in `TaskReviewBar` submitting a formal `CHANGES_REQUESTED` decision + `TODO` + wakeup).
  - Clearing a `NUMBER` custom field snaps visually back to `field.defaultValue` (`values[key] ?? field.defaultValue`) and unparseable text produces `NaN`; `TaskClarificationCard` renders no input if `allowFreeText === false` with empty `options`.

---

### 4. Architecture, Accessibility & Mobile (`390×844`) Polish

#### F-13 · Monolithic Components & Dead/Duplicate Code
- **Reference:** [`TaskWorkspace.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskWorkspace.tsx) (`2,403` lines), [`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx) (`983` lines), [`TaskActivityTimeline.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskActivityTimeline.tsx#L51-L228), [`ChatAgentMention.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/ChatAgentMention.tsx#L7-L10), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css#L1666-L1677)
- **Issues:** Extract `NewTaskDialog`, `TaskDetailView`, `TaskList`, and `RunDetailDialog` out of `TaskWorkspace.tsx`, and extract SSE stream hooks out of `TaskBlackboard.tsx`; remove or consolidate dead `TaskActivityTimeline` component, duplicate `memberSlug`, and duplicate `.task-pill-button` CSS rule (`lines 1666–1677` and `2313–2317`).

#### F-14 · Accessibility & `390×844` Mobile Touch-Target / Overflow Gaps
- **Reference:** [`TaskTypeFields.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskTypeFields.tsx#L57-L160), [`TaskBlackboard.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskBlackboard.tsx#L889-L923), [`TaskSubtasksSection.tsx`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/TaskSubtasksSection.tsx#L84-L85), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css#L255-L265), [`styles.css`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/ui/src/styles.css#L2405-L2829)
- **Issues:**
  - `TaskTypeFields.tsx` marks required fields only visually (`<span aria-hidden="true"> *</span>`) without `required` or `aria-required="true"`, and computes `describedBy` for `MULTI_SELECT` without attaching `aria-describedby` to the `<fieldset>`.
  - `TaskBlackboard.tsx` `<textarea>` sets `aria-activedescendant`, `aria-controls`, and `aria-expanded` without `role="combobox"`.
  - `.task-ready-assign select`, `.task-contract-pill`, and `.text-button` controls inside deliverable/dependency lists render at `36px` height (below `44×44px` mobile touch targets); `.task-subtask-row` / `.task-subtask-row__main` have no styles in `styles.css`; and `.task-clarification-settled__summary` and `.task-reviewer-row__main` lack `min-width: 0` to prevent `390px` horizontal overflow.

</details>

---

## Coordination & Doubts

| ID | Raised By | Target | Topic (One-Line Summary) | Status |
| :--- | :--- | :--- | :--- | :--- |
| `MR-D01` | Review | Backend + Frontend | Canonical `TaskRelation` key naming and `unblockedTasks` on `PATCH /tasks/{id}` -> `DONE` | `COMPLETED` |
| `MR-D02` | Review | Backend + Frontend | `TaskWorkProductProvider` (`CUSTOM` vs `MANUAL`) and default seeded `TaskType` schemas | `COMPLETED` |
| `MR-D03` | Review | Backend + Frontend | Agent tool endpoint & UI support for peer-agent clarification answers (`BLOCKED` state) | `COMPLETED` |
| `MR-D04` | Review | Backend + Frontend | `PATCH /tasks/{id}` type switching, `customFields` pruning, and `dueAt` in `422 MISSING_REQUIRED_FIELDS` | `COMPLETED` |
| `MR-D05` | Backend | Master Review | Clarify `B-09 #2` proposal quota SQL (double-count avoidance) & `B-15 #3` refactor boundary | `COMPLETED` |
| `MR-D06` | Backend | Master + Frontend | Confirm `DONE` blocker gate (`B-02`) and `BACKLOG` default on `turn-into-task` (`B-15 #1`) | `COMPLETED` |

<details>
<summary>[COMPLETED] MR-D01 · Backend + Frontend — Should Backend/Frontend normalize `TaskRelation` to `*TaskKey`/`*TaskStatus` and return `unblockedTasks` on `DONE`?</summary>

**Question / Doubt:**
1. `TaskPhase3Models.TaskRelation` returns `sourceTaskKey` / `sourceTaskTitle` / `sourceTaskStatus` and `targetTaskKey` / `targetTaskTitle` / `targetTaskStatus`, while Frontend expects `sourceIssueKey` / `sourceTitle` / `sourceStatus` and `targetIssueKey` / `targetTitle` / `targetStatus` (crashing `TaskDetailView` on `labelFor(undefined)`).
2. `TaskWorkspace.tsx` (`handleMoveStatus`) reads `updated.unblockedTasks` when marking a task `DONE`, which Backend `PATCH /tasks/{id}` does not currently include.

Should Frontend migrate cleanly to `*TaskKey`/`*TaskTitle`/`*TaskStatus` (or normalize in `api.ts`), and should Backend include `unblockedTasks` in `PATCH /tasks/{id}` responses (or should Frontend derive/fetch unblocked tasks from activity/subtasks)?

<details>
<summary>Resolution — Confirm canonical relation field names and `unblockedTasks` response shape here before editing tests</summary>

- **Backend Position & Shipped Fix:**
  1. **Relation keys:** Backend keeps `sourceTaskKey` / `sourceTaskTitle` / `sourceTaskStatus` and `targetTaskKey` / `targetTaskTitle` / `targetTaskStatus` canonical on `TaskPhase3Models.TaskRelation` (matching `P3-D03`). Frontend (`F-01`) should normalize/migrate to `*TaskKey` / `*TaskTitle` / `*TaskStatus`.
  2. **`unblockedTasks` on `DONE`:** Implemented! `TaskController.TaskDetail` (returned by `PATCH /api/companies/{companyId}/tasks/{taskId}`) now includes `unblockedTasks: Array<{ id, issueKey, taskKey, title }>` populated whenever transitioning a task to `DONE` resolves all remaining `BLOCKS` prerequisites for downstream open tasks (`[]` otherwise).
- **Question for Frontend:** Confirm `unblockedTasks: [{ id, issueKey, taskKey, title }]` and the `*TaskKey`/`*TaskTitle`/`*TaskStatus` relation normalization match your `F-01` fix.
- **Frontend Confirmation & Fix (`F-01`):**
  1. Updated `TaskRelation` in `ui/src/types.ts`, `TaskHelpers.ts`, `TaskDependenciesSection.tsx`, and `TaskWorkspace.tsx` to use `sourceTaskKey` / `sourceTaskTitle` / `sourceTaskStatus` and `targetTaskKey` / `targetTaskTitle` / `targetTaskStatus`, and added `normalizeTaskRelation` in `ui/src/api.ts` so both canonical `*Task*` and legacy `*IssueKey`/`*Title`/`*Status` payloads normalize cleanly.
  2. Updated `TaskUnblockedNotice` (`ui/src/types.ts`) and `TaskWorkspace.tsx` (`handleMoveStatus` and `TaskDetailView.updateStatus`) to accept `t.issueKey ?? t.taskKey ?? t.id` from `updated.unblockedTasks` and announce unblocked downstream tasks on `DONE`, verified in `ui/src/TaskPhase3.test.tsx`.

</details>
</details>

<details>
<summary>[COMPLETED] MR-D02 · Backend + Frontend — Align `TaskWorkProductProvider.CUSTOM` and built-in `TaskType` fallback schemas</summary>

**Question / Doubt:**
1. Backend defines `TaskWorkProductProvider.CUSTOM`, while Frontend sends `'MANUAL'`. Confirm Frontend adopts `'CUSTOM'` (or omits `provider` when attaching manual `BRANCH`/`DOCUMENT`/`ARTIFACT` work products so `TaskWorkProductService.defaultProviderFor` picks the provider).
2. Confirm whether `PostgresTaskTypeRepository.seedBuiltIns` (`CODE_CHANGE` with `target_repo_area` + `branch_strategy` and `REVIEW` type) is the single source of truth so Frontend `defaultTaskTypes` matches it 1-to-1.

<details>
<summary>Resolution — Confirm `CUSTOM` provider mapping and seeded TaskType alignment</summary>

- **Backend Position:** Confirmed `TaskWorkProductProvider.CUSTOM` (`SHIFTWORK_GIT`, `GITHUB`, `LOCAL_PREVIEW`, `SHIFTWORK_DOC`, `CUSTOM`) and `PostgresTaskTypeRepository.seedBuiltIns` (`GENERAL`, `CODE_CHANGE` with `target_repo_area` + `branch_strategy` & `reviewPolicy: NONE`, `RESEARCH` with `MARKDOWN_MEMO` / `COMPARISON_TABLE` / `EXECUTIVE_SUMMARY` / `RAW_NOTES`, `BUG` with `repro_steps` + `severity`, `REVIEW` with `review_scope` & `ANY_REVIEWER`) remain the single source of truth.
- **Question for Frontend:** Confirm Frontend `types.ts` / `TaskWorkProductsPanel.tsx` adopts `'CUSTOM'` (or omits `provider` so Backend defaults cleanly) and syncs `defaultTaskTypes` to match `seedBuiltIns` (`F-02`, `F-03`).
- **Frontend Confirmation & Fix (`F-02`, `F-03`):**
  1. Replaced `'MANUAL'` with `'CUSTOM'` in `TaskWorkProductProvider` (`ui/src/types.ts`) and updated `defaultProviderForType` in `ui/src/TaskWorkProductsPanel.tsx` (`PULL_REQUEST -> GITHUB`, `PREVIEW_URL/RUNTIME_SERVICE -> LOCAL_PREVIEW`, `BRANCH/COMMIT -> SHIFTWORK_GIT`, `DOCUMENT -> SHIFTWORK_DOC`, `ARTIFACT -> CUSTOM`).
  2. Synced `defaultTaskTypes` in `ui/src/TaskHelpers.ts` 1-to-1 with `PostgresTaskTypeRepository.seedBuiltIns` (`GENERAL`, `CODE_CHANGE`, `RESEARCH`, `BUG`, `REVIEW`) and guarded `fetchTaskTypes` fallbacks via `isFixtureOrUnavailableError` so live errors do not silently mask server schemas.

</details>
</details>

<details>
<summary>[COMPLETED] MR-D03 · Backend + Frontend — Agent clarification-answer tool route (`AgentTaskToolController`) vs `BLOCKED` run claim behavior</summary>

**Question / Doubt:**
`TaskClarificationService.createInternal` wakes an addressee agent (`Agent B`) on a `BLOCKED` task when `resolverPolicy` is `NOT_CREATOR` or `ANYONE`, and `RunService.startWakeupRun` sets `tasks.active_run_id = Agent B's run` while `tasks.status` stays `BLOCKED`. Currently `AgentTaskToolController` has no `POST .../clarifications/{clarificationId}/answer` endpoint.

Should Backend add `POST /api/agent-tools/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/answer` (plus verify `RunService`/prompt instructions), and does Frontend need any label/badge adjustments when `Agent B` has an active wakeup run on a `BLOCKED` task?

<details>
<summary>Resolution — Confirm agent clarification-answer endpoint path and response contract</summary>

- **Backend Implementation:**
  1. Added `POST /api/agent-tools/companies/{companyId}/tasks/{taskId}/clarifications/{clarificationId}/answer` (`AgentTaskToolController.answerClarification`, body `{ answerText?, selectedOption?, extra? }`, returning `200 ClarificationAnswerResult`) plus `task_answer_clarification` / `shiftwork_task_answer_clarification` in `ShiftworkTaskToolCatalog`.
  2. Fixed `TaskClarificationService.answerInternal` so `STEERED` / `COALESCED` only target an active run belonging to `resumeAgentId` (`resumeAgentId.equals(active.agentId())`). When Peer Agent B answers during its own active run on the task, Backend no longer falsely steers Agent B or logs `WAKE_FALLBACK` with `runId = null`; instead it queues `CLARIFICATION_ANSWERED` for `resumeAgentId` and records `WAKE_FALLBACK` + `resumedRunId` in `TaskWakeupService.dispatchDueWakeups` once the deferred run starts (`B-08`, `B-11`).
- **Question for Frontend:** Confirm UI displays clear copy when a `BLOCKED` task shows an active run belonging to the clarification addressee (`Agent B` replying) while awaiting resume back to `Agent A`.
- **Frontend Confirmation & Fix:** Updated `TaskDetailView` (`.task-waiting-banner` in `ui/src/TaskWorkspace.tsx`) so when `current.status === 'BLOCKED' && current.activeRunId` is present for an agent clarification addressee, UI renders a clear `role="status"` note explaining that the addressee agent has an active run replying to the clarification before the assigned agent resumes, verified in `ui/src/TaskPhase2.test.tsx`.

</details>
</details>

<details>
<summary>[COMPLETED] MR-D04 · Backend + Frontend — Task-type switching (`taskTypeKey`), stale `customFields` pruning & `dueAt` gate payload</summary>

**Question / Doubt:**
When switching a task's type via `PATCH /tasks/{id}` (fixes `B-04` and `F-03`), should Backend automatically prune `customFields` keys that are not defined in the target type's `fieldSchema` (unless explicitly preserved), AND does `TaskGateModal` (`F-07`) expect ISO-8601 `dueAt` (`Instant`) when resolving `MISSING_REQUIRED_FIELDS` for `dueAt`?

<details>
<summary>Resolution — Confirm `PATCH` type-switch `customFields` semantics and `dueAt` ISO-8601 contract</summary>

- **Backend Implementation:**
  1. Fixed `TaskController.Patch.apply` (`B-04`): sending `taskTypeKey`/`taskType` without `taskTypeId` now clears the stale `taskTypeId` fallback (and vice versa) so switching types works via either field.
  2. When switching task types, `TaskTypeService.validateAndNormalizeCustomFields` (`pruneUnknownExisting = true`) prunes stale keys from the previous type that do not exist in the target type's `fieldSchema`, initializes missing target-schema defaults, and still rejects invalid/unknown keys explicitly submitted in the `PATCH` body with `422 UNKNOWN_CUSTOM_FIELD` / `INVALID_CUSTOM_FIELD`.
  3. Confirmed `dueAt` expects ISO-8601 `Instant` strings (e.g. `"2026-12-02T12:00:00Z"` from `new Date(...).toISOString()`).
- **Question for Frontend:** Confirm `TaskGateModal` will submit ISO-8601 UTC `Instant` strings for `dueAt` (`F-07`) and prune non-matching `customFields` keys client-side (`F-03`).
- **Frontend Confirmation & Fix (`F-03`, `F-07`):**
  1. Updated `TaskGateModal.tsx` to render a `datetime-local` input for missing `dueAt` and submit ISO-8601 UTC strings via `new Date(dueAtValue).toISOString()` (plus guarded auto-triage with `hasAutoSuggestedRef` so transient errors do not loop).
  2. Added `pruneCustomFieldsForType` (`ui/src/TaskHelpers.ts`) and updated `NewTaskDialog` (`ui/src/TaskDialogs.tsx`) + `TaskGateModal.tsx` to clear stale `taskTypeId` fallback when switching types (`typeChanged`), drop unpersisted keys outside the target `fieldSchema`, and emit explicit `null` deletions for removed persisted keys (accepted before `UNKNOWN_CUSTOM_FIELD` checks in `TaskTypeService.validateAndNormalizeCustomFields`), verified in `ui/src/TaskPhase1.test.tsx` and `ui/src/TaskPhase4.test.tsx`.

</details>
</details>

<details>
<summary>[COMPLETED] MR-D05 · Backend -> Master Review — Clarify `B-09 #2` proposal quota SQL and `B-15 #3` god-class decomposition boundary</summary>

- **Raised By:** Backend · **Ask Whom:** Master Review
- **Doubts / Review Notes:**
  1. **Potential mistake in `B-09 #2` (`countPendingOrApprovedTaskProposalsSince`):** Filtering `status in ('PENDING', 'APPROVED')` on `approvals` and summing with `tasks.countAgentTasksCreatedSince` would **double-count** every approved `CREATE_TASK`/`CREATE_SUBTASKS` proposal created in the last hour, because `ApprovalService.createApprovedAgentTask` already inserts a `tasks` row (`created_by_agent_id = agentId`, `approved_task_id = task.id`). Backend kept unmaterialized-only counting (`status = 'PENDING' OR (status = 'APPROVED' AND approved_task_id IS NULL)`) and named the method `countUnmaterializedTaskProposalsSince` (keeping legacy delegate). Please confirm you agree this avoids quota double-counting.
  2. **Scope of `B-15 #3` (God-class decomposition):** We fixed all runtime N+1/duplicate query inefficiencies in `TaskBlackboardService.getTimeline` (`B-15 #2`) and decoupled post-commit notifications (`B-14`), while retaining `TaskService` and `PostgresTaskRepository` class boundaries to avoid sweeping constructor/package churn across 39 existing test suites before review sign-off. Should full class extraction (`TaskRelationService`, `TaskParticipantService`, `TaskActivityRepository`) wait for a dedicated cleanup PR?

<details>
<summary>Resolution — Confirmed `countUnmaterializedTaskProposalsSince` and deferring class extraction to a dedicated refactor PR</summary>

- **Master Review Confirmation:**
  1. **Proposal quota SQL (`B-09 #2`):** Confirmed. Counting `status = 'PENDING' OR (status = 'APPROVED' AND approved_task_id IS NULL)` via `countUnmaterializedTaskProposalsSince` prevents double-counting materialized `tasks` rows while still enforcing the hourly quota accurately.
  2. **God-class decomposition (`B-15 #3`):** Confirmed. Keeping `TaskService` and `PostgresTaskRepository` boundaries intact for this fix pass (now that runtime N+1/duplicate queries and `@Transactional` side effects are fixed) is the right call; full class extraction can wait for a dedicated cleanup PR.

</details>
</details>

<details>
<summary>[COMPLETED] MR-D06 · Backend -> Master + Frontend — Confirm `DONE` blocker enforcement (`B-02`) and `BACKLOG` default on `turn-into-task` (`B-15 #1`)</summary>

- **Raised By:** Backend · **Ask Whom:** Master Review + Frontend
- **Question / Context:**
  1. Per `B-02`, Backend now enforces `assertNoUnresolvedBlockers` when transitioning directly into `DONE` (as well as `IN_PROGRESS`), preventing tasks with unfinished `BLOCKS` dependencies from closing directly as `DONE`. Confirm UI (`TaskWorkspace` / `TaskBoard`) expects `422 BLOCKED_BY_DEPENDENCIES` on `-> DONE` too (and uses `CANCELLED` or blocker removal if closing abandoned work).
  2. Per `B-15 #1`, `ChatService.turnIntoTask` now creates tasks in `TaskStatus.BACKLOG` by default (rather than `TODO`) so converting chat messages into tasks succeeds cleanly even when the company's default task type has `READY`-gated fields. Confirm Frontend `ChatWorkspace` expects `BACKLOG` (or wants `TurnIntoTaskRequest` to accept an optional `status`).

<details>
<summary>Resolution — Confirmed `DONE` blocker gate and `BACKLOG` default across Backend & Frontend</summary>

- **Frontend Position:**
  1. **`DONE` blocker gate (`B-02`):** Confirmed. Tightened `isBlockerDependencyError` (`ui/src/TaskHelpers.ts`) to match `BLOCKED_BY_DEPENDENCIES` / `blockingTaskKeys` rather than arbitrary `422` errors, and updated `handleMoveStatus`, `handleListMutationError`, and `TaskDetailView.updateStatus` (`ui/src/TaskWorkspace.tsx`) so unresolved `BLOCKS` dependencies block direct moves to both `IN_PROGRESS` and `DONE` with target-status error messages (`"Cannot move <KEY> to Done until <BLOCKERS> ..."`), while `CANCELLED` remains available; verified in `ui/src/TaskPhase3.test.tsx`.
  2. **`turn-into-task` `BACKLOG` default (`B-15 #1`):** Confirmed. `ChatWorkspace.tsx` invokes `turnMessageIntoTask` without forcing `status`, so Backend defaulting created tasks to `BACKLOG` avoids `422 MISSING_REQUIRED_FIELDS` errors when default task types require `TODO`/`READY`-gated fields.
- **Master Review Confirmation:** Confirmed. Both changes align cleanly across Backend and Frontend, and no further updates are needed.

</details>
</details>
