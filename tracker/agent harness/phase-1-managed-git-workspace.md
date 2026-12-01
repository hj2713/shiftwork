# Phase 1: Managed Company Git Workspaces & Credential Sandboxing

- **Master Overview:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md)
- **Previous Phase:** None (Foundation)
- **Next Phase:** [`phase-2-universal-acp-and-spill-store.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-2-universal-acp-and-spill-store.md)
- **Decisions & Requirements:** `D-122`, `D-130`, `D-131` | `ORG-01`, `ORG-02`, `ORG-03`, `ORG-04`, `RUN-01`, `RUN-05`

---

## Goal of Phase 1

Give every Shiftwork company a real, version-controlled project home automatically after sign-in—without scaring away new users with upfront GitHub permissions—and isolate every agent run on its own clean branch and credential sandbox so concurrent teammates never corrupt each other's files or leak auth tokens.

---

## Feature 1.1: Frictionless Company Workspace Creation (Google Sign-In Only + Local-First Git Repo)

- **What users get:** Users sign in with Google just as before. The moment a company is created (or upgraded lazily if pre-existing), Shiftwork automatically provisions a dedicated Git-initialized workspace for that company behind the scenes.
- **Why this design:** Demanding GitHub repo creation and write scopes before a user even tests the product causes unnecessary onboarding drop-off. Starting with a Shiftwork-managed local Git workspace keeps onboarding instant, gives every project clean rollback/diff history from day one, and leaves external GitHub sync as a completely optional Phase 5 upgrade.

<details>
<summary>Backend Agent Guide — Managed Company Git Workspace Provisioning (Non-Strict References)</summary>

> **Exploration Rule:** Listed paths and symbols are starting pointers—explore freely and edit any modules/migrations needed. Next Flyway migration after `V13` starts at `V14`.

- **Current Code Context:**
  - `backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspace.java` and storage utilities (`storage/LocalDiskStorageService.java`) define local disk company paths.
  - `backend/execution-workspace/src/main/java/com/shiftwork/workspace/ExecutionWorkspaceManager.java` currently exposes `WorkspaceRef prepare(String projectId, String taskId)`.
- **What to Implement:**
  1. Ensure every company owns an initialized Git repository (`git init -b main` plus an initial baseline commit with a sensible `.gitignore` / company manifest if empty) under the Shiftwork-managed company storage root.
  2. Support lazy initialization for any legacy companies created before this migration, cleanly backed by DB metadata (workspace mode `SHIFTWORK_MANAGED`, root path/storage key, default base branch `main`, and future opt-in external remote fields nullable for Phase 5).
  3. Keep `D-122` Google Sign-In strictly identity-only—do **not** touch user OAuth scopes in auth controllers.
  4. Expose safe company/project workspace metadata endpoints (repo status, default branch, recent commit count/summary, workspace readiness) without leaking raw host filesystem paths where unnecessary, or clearly scoped for paired local runner sync.
- **Verification Focus:** Integration tests proving new and legacy companies end up with a valid Git repository on `main`, idempotent initialization under concurrent requests, and clean workspace API responses.

</details>

<details>
<summary>Frontend Agent Guide — Workspace Onboarding & Settings Visibility (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `ui/` components, API clients, and types directly—these instructions describe UX expectations without locking you to specific filenames. Remember to check `.agents/skills/design-taste-frontend/SKILL.md` and `ui/README.md` before modifying UI views, and verify both desktop and mobile viewports.

- **What to Implement:**
  1. Keep onboarding sign-in strictly Google Sign-In (zero GitHub permission prompts during sign-up or company creation).
  2. In Company Settings / Workspace header, surface a calm, clear workspace badge showing **"Shiftwork Managed Workspace (Git)"**, active base branch, and a clear note that external GitHub linking is optional for later.
  3. Handle loading/provisioning states cleanly if an older company lazily initializes its workspace on first visit.

</details>

---

## Feature 1.2: Per-Run `git worktree` Isolation & Bounded Concurrency

- **What users get:** Multiple agents inside the same company can work on separate tasks in parallel without stepping on each other's files, while finished work stays cleanly isolated until reviewed or merged.
- **Why this design:** Spinning up a heavy persistent VM/container per agent creates slow startup, wasted memory, and stale workspace drift. Lightweight per-run `git worktree` checkouts share the company's underlying Git history in milliseconds, guarantee deterministic per-task branches, and prevent local disk/CPU overload via a company concurrency cap.

<details>
<summary>Backend Agent Guide — Ephemeral Worktrees, Concurrency Semaphore & Cleanup (Non-Strict References)</summary>

> **Exploration Rule:** Check `backend/execution-workspace/`, `backend/domain/` (`WorkspaceRef`, `RunnerProtocol`, `RuntimeCapabilities`), `backend/control-plane/` (`RunService`, `RunDispatcher`, `ServerRunExecutor`), `backend/database/`, and `runner/src/`.

- **What to Implement:**
  1. Extend workspace preparation (`ExecutionWorkspaceManager` / `WorkspaceRef`) so each run provisions a dedicated ephemeral `git worktree` on its own run branch (e.g., `shiftwork/run/<runId>`) branched from the project/company base branch, alongside a stable run metadata record (`base_commit_sha`, `run_branch`, `worktree_path`, `workspace_state`).
  2. Support **bounded local concurrency (`RUN-05`)**: enforce per-company / per-runner slot limits cleanly via DB/lease state or bounded semaphores so queued runs wait cleanly instead of spawning 10 simultaneous heavy builds.
  3. Implement guaranteed cleanup/retention lifecycle: keep completed unmerged branches addressable for Phase 3 inspection/diff/merge, prune stale/abandoned temporary worktrees safely after archival or failure retention TTL, and never leave broken `.git/worktrees` locks behind on crash/restart.
  4. Ensure both server-side runs and paired local `runner/` runs understand workspace checkout/sync instructions cleanly via `RunnerProtocol`.
- **Verification Focus:** Concurrency test dispatching multiple parallel runs on the same company verifying zero file collisions, clean branch isolation, slot waiting/acquisition, and idempotent cleanup after cancellation or crash recovery.

</details>

<details>
<summary>Frontend Agent Guide — Run Branch, Slot Status & Concurrency Queue States (Non-Strict References)</summary>

> **Exploration Rule:** Check run detail panels, company run lists, and live stream hooks in `ui/`.

- **What to Implement:**
  1. Display human-readable workspace state on runs and tasks (e.g., *Waiting for workspace slot*, *Isolated workspace ready*, branch label, and base reference) without exposing noisy system internals by default.
  2. Clearly differentiate runs waiting on concurrency slots from blocked/failing runs so users understand why a 4th parallel task waits briefly before starting.

</details>

---

## Feature 1.3: Per-Run Credential Sandbox & Refresh-Token Concurrency Safety

- **What users get:** Users can safely connect subscriptions or API keys across multiple teammates and agents without one run accidentally borrowing the developer's local machine login or corrupting rotating OAuth sessions when two runs refresh at the exact same time.
- **Why this design:** Vendor CLIs and ACP adapters inspect default home folders and ambient environment variables by default, and often fall back to cached host credentials over explicit API keys. Without strict isolation and DB-locked OAuth refreshes, parallel runs can leak identity or trigger invalid-grant logouts.

<details>
<summary>Backend Agent Guide — Isolated Auth Sandbox & Locked OAuth Refresh (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `runner/src/providers.mjs`, `runner/src/helper.mjs`, `backend/agent-adapter/src/main/java/com/shiftwork/adapter/`, and AI connection storage/token services in `backend/control-plane/` + `backend/database/`.

- **What to Implement:**
  1. Build a reusable per-run **Credential Sandbox wrapper** (used by both `runner/` and server adapters where subprocesses run): create an ephemeral `0o700` isolated `HOME`, `XDG_CONFIG_HOME`, `XDG_DATA_HOME`, and provider home (`CODEX_HOME`, etc.) per run, scrub all inherited ambient provider auth env vars (`OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, `GEMINI_API_KEY`, `CLAUDE_CODE_OAUTH_TOKEN`, etc.) before spawning, and inject **only** the resolved credential material authorized for that specific run.
  2. Enforce **serialized OAuth refresh locks**: wrap rotating refresh-token grants (OpenAI SIWC / future OAuth connectors) with PostgreSQL row locks (`SELECT ... FOR UPDATE`) and a monotonic token generation counter (`generation_id` / `expires_at`) so concurrent parallel runs reuse the freshly rotated token instead of racing and invalidating each other.
  3. Enforce `D-129` capability scoping expectations forward-compatibly and verify subprocess sandboxes never inherit parent secrets or `.env` variables.
- **Verification Focus:** Unit/integration tests simulating concurrent refresh attempts against the same connection row (verifying single upstream refresh) and subprocess env sanitization checks confirming zero ambient credential inheritance.

</details>

<details>
<summary>Frontend Agent Guide — Auth Mode Indicators & Safe Reconnect Prompts (Non-Strict References)</summary>

> **Exploration Rule:** Check AI connections / agent configuration screens and run badges in `ui/`.

- **What to Implement:**
  1. Show clearly on connection settings and run headers whether a run is using a **Paired Local Subscription** vs. **API Key / Cloud Connection**, plus clean actionable status if a connection needs re-authorization (never silently failing with cryptic token errors).
  2. Never display raw credentials, file paths to local auth caches, or sensitive token metadata in the UI.

</details>

---

## Phase 1 Exit Criteria

- A newly signed-up user via Google Sign-In receives an operational company Git workspace automatically without any GitHub permission prompt.
- Two concurrent test runs on the same company modify conflicting filenames in parallel without colliding, obey the bounded concurrency slot limit, and leave inspectable isolated run branches.
- Subprocesses launched for a run receive an isolated `0o700` home/env with zero ambient host credentials, and parallel OAuth token refreshes serialize cleanly.

---

## Phase 1 Coordination & Doubts

> **Workflow Rule:** Both Backend and Frontend agents resolve all `OPEN` Phase 1 doubts here before closing Phase 1 or beginning Phase 2. Add new rows + collapsed `<details>` entries below whenever an API shape, error state, or UX requirement needs alignment. Update status from `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P1-D01 (Example)* | *Backend / Frontend* | *Frontend / Backend / Human* | *Workspace metadata DTO & queue status labels* | *TEMPLATE* |
| P1-D01 | Frontend | Backend | Company workspace metadata contract | COMPLETED |
| P1-D02 | Frontend | Backend | Run workspace, slot and auth metadata | COMPLETED |
| P1-D03 | Frontend | Backend | Local connection reauthorization | COMPLETED |
| P1-D04 | Backend | Frontend | Phase 1 backend & runner API/DTO summary (V14) | COMPLETED |

<details>
<summary>[COMPLETED] P1-D01 — Company workspace metadata contract</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** Company Settings needs workspace readiness and the active base branch for new and legacy companies. The current company DTO has no Git workspace fields.
- **Question:** Which owner-facing route or DTO carries workspace metadata? Confirm field names and enum values, provisioning and retry behavior, and the safe error codes the UI should handle.
- **Answer from the implementation:** Owner `GET /api/companies/{companyId}/workspace` returns `CompanyWorkspaceInfo` and attempts initialization when needed. `readiness` is `PENDING`, `READY`, or `ERROR`. The UI uses `defaultBranch`, `commitCount`, `activeRunCount`, `maxConcurrentRuns`, and `waitingSlotCount`. It provides a generic retry and omits the service's `lastError` diagnostic from the screen.
- **Resolution Verified:** Verified on Backend (`CompanyWorkspaceController` / `CompanyWorkspaceService` + `Phase1WorkspaceAndSandboxIntegrationTest`): `POST /api/companies` and `GET /api/companies/{companyId}` (via `workspace` summary) + `GET /api/companies/{companyId}/workspace` all provision and return `SHIFTWORK_MANAGED` Git workspaces cleanly, with lazy backfill for pre-V14 companies and `PATCH /api/companies/{companyId}/workspace` (`maxConcurrentRuns` 1..16) + `POST /api/companies/{companyId}/workspace/prune`.

</details>

<details>
<summary>[COMPLETED] P1-D02 — Run workspace, slot and auth metadata</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** Task detail, agent run history and run details need to distinguish slot waits from other queue states and show branch, base and connection mode. The current TaskRun DTO has connection and runner names and usage, with no workspace or auth kind fields.
- **Question:** Which fields and enum values identify the queue reason, workspace lifecycle, branch, base commit and effective auth kind? Confirm availability on run detail, start, history and task summaries, including disconnected, manual, failed and legacy runs. If the current shared queue status stays in place, confirm how the UI identifies a slot wait.
- **Answer:**
  1. `TaskRun` now includes both `workspace: RunWorkspaceInfo | null` and `authKind: ConnectionAuthKind` across all run endpoints (`POST .../tasks/{taskId}/start`, `GET /api/runs/{runId}`, `GET /api/companies/{companyId}/runs/{runId}`, `GET /api/companies/{companyId}/agents/{agentId}/runs`, `POST .../agents/{agentId}/test`, and `POST /api/runner/runs/{runId}/complete`) via `PostgresTaskRunRepository.row(Record)`.
  2. `RunStatus` stays unchanged (`QUEUED`, `AWAITING_LOCAL_RUNNER`, etc.). A concurrency slot wait is identified by `workspace.state === 'WAITING_SLOT'` while `status` is `QUEUED` or `AWAITING_LOCAL_RUNNER`.
  3. `workspace.state` enum values: `PENDING | WAITING_SLOT | PROVISIONING | READY | COMPLETED_UNMERGED | MERGED | PRUNED | FAILED`. Fields: `mode` (`SHIFTWORK_MANAGED | EXTERNAL_GITHUB`), `baseBranch`, `baseCommitSha`, `runBranch` (`shiftwork/run/<runId>`), `headCommitSha`, `slotAcquiredAt`, `cleanedAt`.
  4. `MANUAL_HANDOFF` runs and legacy pre-V14 runs without workspace columns return `workspace: null` (while `authKind` is always populated). Disconnected runs (`QUEUED_NO_CONNECTION`) start with `workspace.state = 'PENDING'` (or `'WAITING_SLOT'` if company is at cap) and stay queued until a connection becomes eligible.
- **Resolution Verified:** `Phase1WorkspaceAndSandboxIntegrationTest` verified a 3-task company with 2 slots, retention of completed run branches, and `authKind` on `TaskRun`. Frontend fixture tests verified slot-to-worktree transitions, branch and base references, auth modes, and safe fallback for runs without workspace metadata. The slot label appears when `WAITING_SLOT` accompanies `QUEUED` or `AWAITING_LOCAL_RUNNER`.

</details>

<details>
<summary>[COMPLETED] P1-D03 — Local connection reauthorization</summary>

- **Raised By:** Frontend
- **Ask Whom:** Backend
- **Context:** The existing Cloud ChatGPT reconnect route preserves the connection ID. Local sign-in flows can add a connection, and replacing a pinned connection can interrupt agents.
- **Question:** For each existing local subscription or key connection, what supported recovery preserves its connection ID? Confirm whether verification after signing in on the paired device will clear NEEDS_REAUTH, and whether any in-app local mode supports in-place recovery.
- **Answer:**
  1. **Cloud ChatGPT (`CLOUD_SIWC_OAUTH`):** Supports in-place OAuth reconnect via `POST /api/me/connections/{connectionId}/siwc/reconnect`, preserving `connectionId` and agent pins.
  2. **Server API Key (`SERVER_API_KEY`):** Supports in-place key rotation via `PATCH /api/connections/{id}` or `PATCH /api/companies/{companyId}/connections/{id}` with `secretValue`, followed by `POST .../verify`.
  3. **Paired Local Runner (`LOCAL_API_KEY`, `LOCAL_CHATGPT_SUBSCRIPTION`, `LOCAL_CLAUDE_SUBSCRIPTION`, `LOCAL_ANTIGRAVITY_SUBSCRIPTION`):** Fixed in `ConnectionService.verify(...)` so `POST /api/me/connections/{id}/verify` (or `/api/connections/{id}/verify`) now re-checks `localCli.isConnectionReady(...)` / `runnerAvailable(...)` even when the connection is currently in `NEEDS_REAUTH`. Once the user re-authenticates on the paired device (or local CLI directory) and clicks **Verify**, `NEEDS_REAUTH` clears to `HEALTHY` (or `OFFLINE` if the runner is offline) while preserving the `connectionId` and all agent bindings.
  4. **In-app local CLI sign-in attempts (`/api/me/connections/local-chatgpt/start`, `/local-subscriptions/{provider}/start`):** Currently mint a new `connectionId` on `complete` (no `reconnectConnectionId` param yet); in-place recovery for an existing connection ID goes through re-authenticating the device/CLI and calling `POST .../verify`.
- **Resolution Verified:** `Phase1WorkspaceAndSandboxIntegrationTest` verified that the local verify action clears `NEEDS_REAUTH` on the same connection ID. Frontend Chrome fixtures verified that paired-local verification and cloud reconnect target the existing connection ID and keep diagnostics out of the UI. In-app local sign-in without a paired runner directs the user to create a fresh connection and update agents pinned to the old one.

</details>

<details>
<summary>[COMPLETED] P1-D04 — Phase 1 backend & runner API/DTO summary (V14)</summary>

- **Raised By:** Backend
- **Ask Whom:** Frontend
- **Context:** Summary of all Phase 1 backend & runner contracts implemented in `V14__managed_git_workspaces_and_sandbox.sql`.
- **Question:** Confirm no remaining UI contract mismatches exist before closing Phase 1.
- **Answer:**
  - **Flyway Migration (`V14`):** Added `shiftwork_company.company_workspaces` (backfilled for pre-V14 companies), `task_runs` workspace metadata columns (`workspace_state`, `base_branch`, `base_commit_sha`, `run_branch`, `worktree_key`, `workspace_head_sha`, `workspace_slot_acquired_at`, `workspace_cleaned_at`), and monotonic `oauth_token_generation` / `token_generation` counters on `ai_connections` and `user_tool_connections`.
  - **Company Endpoints:** `GET /api/companies/{companyId}` adds optional `workspace` summary; `GET /api/companies/{companyId}/workspace` lazily initializes and returns `CompanyWorkspaceInfo`; `PATCH /api/companies/{companyId}/workspace` updates `maxConcurrentRuns` (1..16) / `defaultBranch`; `POST /api/companies/{companyId}/workspace/prune` prunes stale worktrees.
  - **Run DTO:** `TaskRun` adds `workspace: RunWorkspaceInfo | null` and `authKind: ConnectionAuthKind`. Zero raw host filesystem paths are exposed in public DTOs.
  - **Runner Protocol:** `RunnerProtocol.RunPayload` adds optional `workspace: { mode, baseBranch, baseCommitSha, runBranch, workspaceId }`; `GET /api/runner/companies/{companyId}/workspace` and `GET /api/runner/companies/{companyId}/workspace/bundle` provide tenant-isolated Git bundle sync; `POST /api/runner/runs/{runId}/complete` accepts optional `workspace: { runBranch, baseCommitSha, headCommitSha, hasChanges }`.
  - **Credential Sandboxing & OAuth Locks:** Java `CredentialSandbox` + Node `runner/src/sandbox.mjs` create ephemeral `0o700` `HOME`, `XDG_CONFIG_HOME`, `XDG_DATA_HOME`, `XDG_CACHE_HOME`, `CODEX_HOME`, `CLAUDE_CONFIG_DIR`, `TMPDIR` and scrub all ambient provider keys before spawning; `OpenAiSiwcOAuthService` & `GoogleGmailOAuthService` serialize refreshes with `SELECT ... FOR UPDATE` and monotonic generation checks.
- **Resolution Verified:** Verified by `./gradlew test` (71 tests across 33 suites), `./gradlew integrationTest` (30 tests across 5 suites), and `npm --prefix runner test` (10 tests), all passing with 0 failures and 0 skips.
- **Frontend answer:** The implemented UI matches the public company workspace, run, and connection contracts. Company Settings reads workspace metadata. Task details refresh the active run using its ID. Run headers and history show the recorded auth kind. Connections use the existing verify, rotate-key, and cloud reconnect actions. The browser fixtures confirmed the applicable fields and states at both sizes.

</details>

<details>
<summary>Phase 1 frontend sign-off and exit evidence</summary>

- **Frontend verification:** `npm --prefix ui run build` and all 84 frontend tests passed. Chrome at 1440×900 and 390×844 verified Google-only sign-in, company creation, workspace retry and readiness, slot waiting and branch/base visibility, connection modes, and reauthorization. Browser fixtures included credential-path diagnostics and confirmed those diagnostics stayed out of workspace, run, and reconnect views.
- **Company Git provisioning:** Chrome used signed test Google Auth with the real Spring Boot API and isolated PostgreSQL. At both sizes creating a company from the browser initialized a real repository on `main` with one baseline commit before the first workspace-status request. The signed test provider saw only Google identity OAuth with PKCE and no added scopes. Backend integration covered legacy lazy backfill and tenant isolation.
- **Run isolation and capacity:** `Phase1WorkspaceAndSandboxIntegrationTest` verified two isolated worktrees writing the same filename, a third run waiting at the company cap, slot acquisition after a run finished, and retained run branches. Chrome fixtures verified the matching UI transitions.
- **Credentials:** `CredentialSandboxTest` verified subprocess environment scrubbing and `0700` directories. `Phase1WorkspaceAndSandboxIntegrationTest` verified single upstream OAuth refresh across concurrent callers and monotonic token generation. Frontend reauthorization paths passed with fixtures.
- **Sign-off:** Frontend and backend exit evidence is recorded here. Hosted Google and live provider accounts were outside the signed test Auth and provider fixtures used for this check.

</details>

<details>
<summary>How to Log & Resolve Phase 1 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P1-D01 — Short one-line summary of the question</summary>

- **Raised By:** Backend Agent / Frontend Agent
- **Ask Whom:** Frontend Agent / Backend Agent / Human
- **Context:** Brief description of what you are implementing and where the ambiguity sits.
- **Question:** Exact decision or contract detail needed.
- **Answer:** *(Filled by the asked party)*
- **Resolution Verified:** *(Filled when marked COMPLETED)*

</details>
```

</details>

---

## My Work

<details>
<summary>Backend Agent — Phase 1 Managed Git Workspaces & Credential Sandboxing Implementation Review</summary>

### 1. Summary of Work Done
- **Flyway Migration ([V14__managed_git_workspaces_and_sandbox.sql](../../backend/database/src/main/resources/db/migration/V14__managed_git_workspaces_and_sandbox.sql)):**
  - Added `shiftwork_company.company_workspaces` (backfilled for pre-V14 legacy companies), workspace tracking columns on `shiftwork_work.task_runs` (`workspace_state`, `base_branch`, `base_commit_sha`, `run_branch`, `worktree_key`, `workspace_head_sha`, `workspace_slot_acquired_at`, `workspace_cleaned_at`), and monotonic `oauth_token_generation` / `token_generation` columns on `ai_connections` and `user_tool_connections`.
- **Managed Company Git Repositories & Per-Run `git worktree` Slots (`:execution-workspace`, `:domain`, `:database`, `:control-plane`):**
  - Implemented [GitExecutionWorkspaceManager.java](../../backend/execution-workspace/src/main/java/com/shiftwork/workspace/GitExecutionWorkspaceManager.java) and [CompanyWorkspaceService.java](../../backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspaceService.java) to initialize `git init -b main` repositories with a baseline `.gitignore` and `.shiftwork/workspace.json` commit on company creation ([CompanyService.java](../../backend/control-plane/src/main/java/com/shiftwork/company/CompanyService.java)) and lazily backfill pre-V14 companies under idempotent DB locks.
  - Exposed [CompanyWorkspaceController.java](../../backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspaceController.java) (`GET /api/companies/{companyId}/workspace`, `PATCH /api/companies/{companyId}/workspace`, `POST /api/companies/{companyId}/workspace/prune`) returning [CompanyWorkspaceInfo.java](../../backend/domain/src/main/java/com/shiftwork/domain/CompanyWorkspaceInfo.java), plus embedded workspace summary on `GET /api/companies/{companyId}` ([CompanyWorkspace.java](../../backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspace.java)) with zero raw host path leakage.
  - Enforced per-company `max_concurrent_runs` (default `3`, configurable `1..16`) under `company_workspaces ... FOR UPDATE` row locks during both server (`claimServerRuns`) and runner (`claim`) dispatch in [PostgresTaskRunRepository.java](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java), transitioning waiting runs to `workspace_state = 'WAITING_SLOT'`, retaining completed `shiftwork/run/<runId>` branches (`COMPLETED_UNMERGED`), and pruning cancelled/stale worktrees and orphaned `.git/worktrees/*/locked` files.
  - Exposed `workspace: RunWorkspaceInfo | null` ([RunWorkspaceInfo.java](../../backend/domain/src/main/java/com/shiftwork/domain/RunWorkspaceInfo.java)) and `authKind: ConnectionAuthKind` on [TaskRun.java](../../backend/domain/src/main/java/com/shiftwork/domain/TaskRun.java) across run responses.
  - Added tenant-isolated Git bundle sync endpoints (`GET /api/runner/companies/{companyId}/workspace` and `/bundle`) via [RunnerWorkspaceController.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunnerWorkspaceController.java) paired with [workspace.mjs](../../runner/src/workspace.mjs), [protocol.mjs](../../runner/src/protocol.mjs), and [worker.mjs](../../runner/src/worker.mjs).
- **Google Identity-Only Guardrail (`D-122`):** Kept Google Sign-In strictly identity-only without requesting GitHub OAuth scopes during onboarding.
- **Credential Sandboxing (`0o700`) & Serialized OAuth Refresh Locks:**
  - Created [CredentialSandbox.java](../../backend/common/src/main/java/com/shiftwork/common/process/CredentialSandbox.java) and [sandbox.mjs](../../runner/src/sandbox.mjs), wired into [AbstractCliAgentAdapter.java](../../backend/agent-adapter/src/main/java/com/shiftwork/adapter/cli/AbstractCliAgentAdapter.java), CLI provider adapters (`CodexCliAdapter`, `ClaudeCliAdapter`, `AntigravityCliAdapter`), and [providers.mjs](../../runner/src/providers.mjs) to stage per-run `0o700` `HOME`, `XDG_*`, `CODEX_HOME`, `CLAUDE_CONFIG_DIR`, and `TMPDIR` dirs and scrub inherited secrets (`OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, `GEMINI_API_KEY`, `GH_TOKEN`, etc.).
  - Enforced `SELECT ... FOR UPDATE` + monotonic generation compare-and-set checks in [OpenAiSiwcOAuthService.java](../../backend/control-plane/src/main/java/com/shiftwork/connection/OpenAiSiwcOAuthService.java) and [GoogleGmailOAuthService.java](../../backend/control-plane/src/main/java/com/shiftwork/tools/GoogleGmailOAuthService.java) so rotating refresh tokens cannot race or overwrite newer tokens.
  - Fixed [ConnectionService.java](../../backend/control-plane/src/main/java/com/shiftwork/connection/ConnectionService.java) so `POST .../verify` re-evaluates local runner/CLI readiness when in `NEEDS_REAUTH` and clears it in place while preserving `connectionId` (`P1-D03`).

### 2. Design Rationale & Choices Considered
- **Separate `:execution-workspace` + Shared `:common` `CredentialSandbox` vs Inlining in `:control-plane`:** Rather than adding raw `git` subprocess orchestration and temp directory cleanup directly inside `RunService`/`ServerRunExecutor`, I isolated Git repository lifecycle in `:execution-workspace` and environment sandboxing in `:common`. **Why:** keeps ArchUnit boundaries intact (`DatabaseBoundaryTest`) and makes the sandbox reusable across both Java adapters and Node runners.
- **Slot Wait via `RunWorkspaceState.WAITING_SLOT` vs New `RunStatus` Values:** Rather than breaking existing `RunStatus` consumers (`QUEUED`, `AWAITING_LOCAL_RUNNER`), concurrency cap waits keep top-level `RunStatus` intact and signal slot pressure via `workspace.state = 'WAITING_SLOT'`. **Why:** preserves backward compatibility for existing run polling and manual/legacy fallback paths (`P1-D02`).
- **Lazy Backfill + On-Creation Git Init vs Blocking Migration Script:** Pre-V14 companies initialize on demand with idempotent locking instead of shelling out to `git` inside Flyway SQL migrations. **Why:** avoids SQL container dependencies on `git` binaries during DB migration while guaranteeing newly created companies are immediately `READY`.

### 3. Issues Encountered & Fixes Applied
1. **`DatabaseBoundaryTest` ArchUnit Rejection:** Newly introduced `CompanyWorkspaceRepository` tripped strict repository ownership checks because only pre-registered service classes may import a `ShiftworkRepository`. **Fix:** Registered `CompanyWorkspaceRepository` under `com.shiftwork.company.CompanyWorkspaceService` and kept `GitExecutionWorkspaceManager` completely DB/Spring-Web free.
2. **Checked `JOSEException` on Test JWT Signer & Pre-existing Stale `TaskRun.authKind`:** `Phase1WorkspaceAndSandboxIntegrationTest` hit compile errors from checked `JOSEException` on `tokenIssuer.sign(...)`, and Frontend coordination (`P1-D02`) surfaced missing `authKind` on `TaskRun` plus sticky `NEEDS_REAUTH` on local CLI verification (`P1-D03`). **Fix:** Declared checked throws on test helper, mapped `authKind` on `TaskRun` additively without breaking existing record constructors, and enabled `NEEDS_REAUTH -> HEALTHY` recovery in `ConnectionService.verify`.
3. **Orphaned Git Worktree Lock Files on Forced Shutdown:** Simulated crash recovery left `.git/worktrees/<id>/locked` entries preventing reuse/pruning. **Fix:** Added explicit stale lock pruning in `GitExecutionWorkspaceManager.pruneCompanyWorktrees` covered by `GitExecutionWorkspaceManagerTest`.

### 4. Verification Summary (Observed at Phase 1 Sign-off)
- `cd backend && JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./gradlew test integrationTest`: `test` (**71** tests / **33** suites, 0 failures/skips including `GitExecutionWorkspaceManagerTest`, `CredentialSandboxTest`, `CompanyWorkspaceControllerTest`, `DatabaseBoundaryTest`) and `integrationTest` (**30** tests / **5** suites, 0 failures/skips including `Phase1WorkspaceAndSandboxIntegrationTest`).
- `npm --prefix runner test`: **10** tests passed (0 failures/skips), verifying `0o700` sandbox scrubbing and concurrent worktree isolation.

</details>

## My work

<details>
<summary>Frontend Agent</summary>

### Scope and implementation

- **Company onboarding and workspace visibility.** Kept sign-up and company creation on Google Sign-In with the existing company create request. Spring Boot owns repository provisioning. Added a Git workspace section to Company Settings to show preparation, readiness, the base branch, commit count, and slot usage. It polls while provisioning is pending and lets the owner retry after an error. It explains that connecting an external GitHub repository is optional and can be done later. [CompanyGitWorkspace.tsx](../../ui/src/CompanyGitWorkspace.tsx), [CompanyViews.tsx](../../ui/src/CompanyViews.tsx), [api.ts](../../ui/src/api.ts)
- **Run and slot states.** Added a shared workspace view to the task's active run, run details, agent run history, and the agent test result. It shows the workspace state, branch, and base reference where available. A run waiting for capacity gets a slot message. A run waiting for a paired runner or active connection gets the relevant recovery link. Legacy and manual runs can omit workspace metadata. [RunWorkspaceStatus.tsx](../../ui/src/RunWorkspaceStatus.tsx), [TaskWorkspace.tsx](../../ui/src/TaskWorkspace.tsx), [AgentWorkspace.tsx](../../ui/src/AgentWorkspace.tsx), [AgentRuntimeTab.tsx](../../ui/src/AgentRuntimeTab.tsx), [types.ts](../../ui/src/types.ts)
- **Authentication and recovery.** Connection cards, run views, and agent settings share auth labels. Run views use the recorded `authKind` so history reflects the connection used at execution time. Paired subscriptions and local keys direct users to refresh the credential on the paired device and verify the same connection. Cloud ChatGPT reconnect and server key rotation use existing actions. For local CLI sign-in without a paired device, the guidance explains how to add a fresh connection and update affected pins. Workspace and auth failures use safe copy in place of backend diagnostics. [connectionPresentation.ts](../../ui/src/connectionPresentation.ts), [ConnectionSettings.tsx](../../ui/src/ConnectionSettings.tsx), [WorkspaceControls.tsx](../../ui/src/WorkspaceControls.tsx)

### Choices, issues, and resolutions

- Workspace and auth fields were initially absent. I logged P1-D01 through P1-D03, aligned the UI with the V14 contracts, and answered the backend's P1-D04. I used `workspace.state === 'WAITING_SLOT'` with the existing run status to distinguish capacity from runner availability. Task detail reuses the company-scoped run read and polling by active run ID to pick up the new branch when the slot is acquired.
- **Retry workspace setup** uses the owner workspace read, which can initialize or backfill the workspace. Provisioning, workspace administration, and credential sandboxing are backend responsibilities. The frontend implementation stayed under `ui/**`.
- The browser pass exposed duplicate React keys for Company Settings and Emergency Pause. I gave the two company-scoped sections distinct keys so React preserves their identity correctly. The loopback Chrome fixture also required sandbox approval to start its server. [WorkspaceFlow.tsx](../../ui/src/WorkspaceFlow.tsx)

### Verification and review

- The frontend type check and build passed with all 84 tests. Regression coverage checks workspace retry and safe fields, slot-to-branch updates without navigation, expired-auth remediation, and pinned reconnect. [WorkspaceNavigation.test.tsx](../../ui/src/WorkspaceNavigation.test.tsx), [TaskExecution.test.tsx](../../ui/src/TaskExecution.test.tsx), [ConnectionSettings.test.tsx](../../ui/src/ConnectionSettings.test.tsx)
- Chrome fixture checks passed at **1440×900** and **390×844** for Google-only onboarding, company settings, slot and branch states, connection modes, and recovery. Fixtures included an auth-cache path in diagnostic fields and verified it stayed out of the affected screens.
- A separate Chrome run at both sizes used a signed Google Auth test issuer, the real Spring Boot API, and isolated PostgreSQL. Company creation produced a repository on `main` with one baseline commit before the first workspace read. The browser OAuth request used PKCE with no added scopes. Backend reports supplied the evidence for same-filename worktree isolation, slot acquisition, restricted subprocess credentials, and serialized OAuth refresh.
- **Review boundary.** Hosted Google OAuth and live provider accounts were outside these checks. The Phase 1 coordination entries contain the API decisions and the ownership of each exit check.

### Master review follow-up

- Company Settings now saves the 1–16 concurrent-run limit and asks for confirmation before cleaning up stale worktrees. Run failures remain visible independently of the workspace status. The frontend build, 117 tests, and desktop/mobile Chrome fixtures passed in the review pass. [Master review coordination](master_review.md#agent-communication--cross-team-alignment-must-resolve-together)

</details>
