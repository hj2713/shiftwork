# Master Code & Architecture Review — Agent Harness (Phases 1 & 2)

- **Scope Reviewed:** Phase 1 ([`phase-1-managed-git-workspace.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-1-managed-git-workspace.md)) and Phase 2 ([`phase-2-universal-acp-and-spill-store.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-2-universal-acp-and-spill-store.md))
- **Master Architecture Reference:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md) | [`007-coding-harness-workspaces-and-verification.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/docs/doubts/choices/007-coding-harness-workspaces-and-verification.md)
- **Review Verdict:** **READY FOR PHASE 3 (1 MINOR HARDENING FIX + REAL-PROVIDER SMOKE TEST REMAINING)**

---

## Executive Summary (For Project Owner)

> **Post-Follow-Up Verification Update:** Both Backend and Frontend agents completed their fixes for `B-01`–`B-13`, `F-01`–`F-11`, and `REV-C01`–`REV-C05`. Re-inspection of the updated source code and fresh test runs confirm `17/17` runner tests pass, `123/123` UI tests (16 files) and `tsc --noEmit && vite build` pass, and all Phase 2 doubts (`P2-D01`–`P2-D04`) are resolved. One minor non-blocking validation mismatch (`REV-C06`: `/api/approvals/{approvalId}/decide` skipping `selectedOptionId` validation when `companyId` is omitted from the route, plus an optional 1-call `GET /approvals/{approvalId}` upgrade in `RunApprovals.tsx`) and live Spring Boot + real-provider browser verification remain tracked below before final release sign-off. Backend Gradle suites could not run inside this sandbox (`~/.gradle` lock restriction) and rely on Backend's reported execution outside the sandbox.

Initial review findings (kept collapsed below for audit history) had previously identified the following release-blocking breaks before both agents resolved them:

1. **API-key and subscription runs are not yet on the same ACP path (`D-132` violation):** The backend built `AcpHostAdapter`, but never wired it into server execution (`ServerRunExecutor` still uses single-turn HTTP API calls without worktree edits, `shiftwork-mcp`, or spills).
2. **Local subscription ACP runs break on real devices:** A function-signature bug in the runner's ACP host drops sandboxed Codex `auth.json`, Claude/Antigravity CLI credentials are not staged into the `0o700` sandbox, and the runner's provider detector never advertises Claude/Antigravity capabilities to claim jobs.
3. **Paired-runner Git edits never reach the server:** Local runners create `shiftwork/run/<runId>` locally and delete the worktree on completion without uploading the commits/bundle back to the company repository—so Phase 3 diffs, previews, and **Approve & Merge** will fail on every runner-executed task.
4. **Frontend Phase 2 checkpoint is still on pre-ACP contracts (`P2-D01`–`P2-D04`):** The UI does not yet support selecting ACP engines (`engineId`), connecting paired-runner Claude/Antigravity subscriptions, showing live ACP phases/step updates, opening the Spill-Store **"View full log"** drawer, or handling `TOOL_PERMISSION` approvals and `selectedOptionId`.
5. **Cross-team state & SSE mismatches:** Run failures overwrite `workspace_state` to `FAILED` (causing the UI to hide run error messages and claim workspace setup failed), and the UI closes SSE streams prematurely on `run.status` before `run.completed` arrives.

Use the collapsed agent sections below to inspect every finding and fix them in coordination.

---

## Backend Agent Review (Java + Node `runner/`)

<details>
<summary>[COMPLETED — Phases 1 &amp; 2 Archive] Backend Agent — B-01..B-13 Resolved (Click to Expand)</summary>

> **Review Scope:** `backend/execution-workspace/**`, `backend/agent-adapter/**`, `backend/control-plane/**`, `backend/database/**`, `backend/domain/**`, `runner/src/**`.
> **Status:** **ALL ITEMS (`B-01`–`B-13`) COMPLETED.** Kept collapsed below as Phase 1 & 2 audit history so future Phase 3 reviews do not confuse these resolved findings with new work. See `REV-C06 [OPEN]` below for the single remaining minor non-company-route `selectedOptionId` guard & pre-release live smoke test.

### [COMPLETED] B-01 [CRITICAL] `acp-host.mjs` breaks `LOCAL_CHATGPT_SUBSCRIPTION` via wrong `createRunSandbox(...)` call signature & fails to stage Claude/Antigravity credentials
- **References:**
  - `runner/src/acp-host.mjs` lines `161-177`
  - `runner/src/sandbox.mjs` lines `74-116`
- **Issue:**
  1. `createRunSandbox` in `sandbox.mjs` accepts a **single destructured options object**: `createRunSandbox({ authKind, sourceEnv = process.env, authorizedOverrides = {} } = {})`.
  2. `acp-host.mjs:161` calls it with **two positional arguments**: `createRunSandbox(env, { runId: run.runId, provider: run.provider })`.
  3. Because of this mismatch, `authKind` resolves to `env.authKind` (`undefined`) and `sourceEnv` falls back to `process.env` instead of the injected `env`. The `if (authKind === 'LOCAL_CHATGPT_SUBSCRIPTION' && sourceEnv.CODEX_HOME)` check (`sandbox.mjs:91`) is **always false**, so `auth.json` and `config.toml` are never copied into `sandbox.codexHome`, while `sandbox.env.CODEX_HOME` points to an empty directory.
  4. Furthermore, neither `sandbox.mjs` nor `acp-host.mjs` stages local OAuth credentials for `LOCAL_CLAUDE_SUBSCRIPTION` (`CLAUDE_CONFIG_DIR` / `~/.claude`) or `LOCAL_ANTIGRAVITY_SUBSCRIPTION` (`~/.gemini` / `~/.config`), even though `sandbox.env` overrides `HOME`, `XDG_CONFIG_HOME`, `XDG_DATA_HOME`, and `CLAUDE_CONFIG_DIR` with empty temp folders.
  5. For `LOCAL_API_KEY`, `acp-host.mjs:163-169` forwards `OPENAI_API_KEY` but omits `CODEX_API_KEY` (which `codex-acp` / Codex CLI accepts/expects when `CODEX_HOME` is empty).
- **Consequence / System Impact:** Every real paired-runner `LOCAL_CHATGPT_SUBSCRIPTION`, `LOCAL_CLAUDE_SUBSCRIPTION`, and `LOCAL_ANTIGRAVITY_SUBSCRIPTION` ACP run will fail immediately with auth errors once run against actual vendor binaries instead of `mock-acp-agent.mjs`.
- **Expected Fix:** Pass `{ authKind: run.authKind, sourceEnv: env, authorizedOverrides: ... }` to `createRunSandbox(...)`, forward `CODEX_API_KEY` alongside `OPENAI_API_KEY` for API-key Codex runs, and add explicit authorized file staging (matching `CredentialSandbox.copyAuthorizedState`) for Claude and Antigravity local subscription directories when those auth kinds are active.

---

### [COMPLETED] B-02 [CRITICAL] `AcpHostAdapter` and `shiftwork-mcp` are completely unwired from `ServerRunExecutor` & `AdapterConfiguration`
- **References:**
  - `backend/control-plane/src/main/java/com/shiftwork/config/AdapterConfiguration.java` lines `71-74`
  - `backend/control-plane/src/main/java/com/shiftwork/run/ServerRunExecutor.java` lines `149-160`, `249-295`
  - `backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpHostAdapter.java` lines `39-83`, `142-197`, `374-404`
- **Issue:**
  - `AcpHostAdapter` is never registered as a Spring bean in `AdapterConfiguration` and has zero call sites in `backend/control-plane/`.
  - `ServerRunExecutor.executeWithCloudAdapter` still dispatches `SERVER_API_KEY` and `CLOUD_SIWC_OAUTH` through `ApiKeyAdapterDispatcher` / `OpenAiSiwcOAuthAdapter` (single-turn HTTP `/responses` or `/messages` calls with zero workspace/shell tools, zero `shiftwork-mcp`, zero Spill-Store, and zero `AWAITING_APPROVAL` hooks).
  - Likewise, `executeLocalCli` still delegates to `CodexCliAdapter` / `ClaudeCliAdapter` / `AntigravityCliAdapter` (`--tools ""`, read-only sandbox) instead of `AcpHostAdapter`.
  - `ServerRunExecutor.executeWithAdapter` (`lines 284-295`) does not pass `engineId`, `worktreePath`, `mcpBridgeCommand`, `mcpBridgeUrl`, `mcpBridgeToken`, `resumeSessionId`, or `ExecutionHooks` (`SpillRecorder`, `PermissionEscalationHandler`, `SessionRecorder`).
- **Consequence / System Impact:** Violates `D-132` and Phase 2 Exit Criterion #1 (*"both an API-key configuration and a local paired subscription via the exact same ACP + `shiftwork-mcp` path"*). Server API-key agents cannot edit files in their provisioned `git worktree` or use `shiftwork-mcp` tools at all.
- **Expected Fix:** Wire `AcpHostAdapter` cleanly into `AdapterConfiguration` and `ServerRunExecutor` (for `SERVER_API_KEY`, `CLOUD_SIWC_OAUTH`, and local-dev runs where ACP binary is present, using `ToolGrantService.mintAgentRunToken`, `RunSpillService`, `RunService` session/approval hooks, and `worktreeRootPath`), keeping explicit policy-enforced fallback only if configured/required.

---

### [COMPLETED] B-03 [CRITICAL] Paired Local Runner worktree commits are never synced back to the server repository
- **References:**
  - `runner/src/workspace.mjs` lines `104-198`
  - `runner/src/worker.mjs` lines `141-149`
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunnerWorkspaceController.java` lines `22-41`
  - `backend/control-plane/src/main/java/com/shiftwork/task/TaskWorkProductService.java` lines `321`, `341`, `395`
- **Issue:**
  1. `RunnerWorkspaceController` only provides `GET /api/runner/companies/{companyId}/workspace` and `/bundle` (server -> runner). There is no endpoint for the runner to upload the resulting Git bundle or commits on `shiftwork/run/<runId>` back to the server's company repository (`GitExecutionWorkspaceManager`).
  2. In `worker.mjs:141-149`, after reporting `headCommitSha` in `/complete`, `workspace.cleanup({ removeWorktree: true, preserveBranch: true })` deletes the runner's local worktree while leaving `shiftwork/run/<runId>` stranded on the user's device.
  3. Additionally, if an agent modifies files in `workDir` without creating a Git commit, `workspace.mjs:136-137` reports `hasChanges: true` with `headCommitSha === baseCommitSha`, and `workspace.cleanup` then deletes the worktree—permanently losing the uncommitted edits.
- **Consequence / System Impact:** Diff inspection (`inspectBranchDiff`), **Approve & Merge** (`mergeRunBranch`), and Phase 3's **Evaluator + Live Preview** on the server will fail with `"Run branch was not found in repository"` for every run executed on a paired local runner, or lose uncommitted changes completely.
- **Expected Fix:** Before cleanup (on both server worktrees and paired local runners), deterministically auto-commit/checkpoint any uncommitted working tree changes onto `shiftwork/run/<runId>` (respecting `.gitignore` + secret redaction checks) if dirty, and add a runner-to-server bundle upload endpoint (`POST /api/runner/runs/{runId}/workspace/bundle`) called before `/complete` so the server's company repo imports `refs/heads/shiftwork/run/<runId>` atomically (verifying tenant + branch name + commit ancestry).

---

### [COMPLETED] B-04 [CRITICAL] Runner `detectProviders()` never detects `claude` / `agy` / `gemini` CLIs, blocking real paired-runner Claude & Antigravity claims and verification
- **References:**
  - `runner/src/providers.mjs` lines `33-44`
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresConnectionRepository.java` lines `73-83`
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java` lines `281-282`, `328-329`
- **Issue:**
  - `PostgresConnectionRepository.findOnlineRunner` and `PostgresTaskRunRepository.claimOne` require `runner.supported_providers @> [provider]` AND `runner.capabilities_json->'supportedAuthKinds' @> [auth_kind]`.
  - However, `detectProviders()` in `runner/src/providers.mjs:33-44` **only** checks API-key env vars and `codex login status`. It never probes `claude` (`LOCAL_CLAUDE_SUBSCRIPTION` / `ANTHROPIC`) or `agy`/`gemini` (`LOCAL_ANTIGRAVITY_SUBSCRIPTION` / `GEMINI`), nor ACP engine availability.
- **Consequence / System Impact:** A real Shiftwork local runner started with `node runner/src/cli.mjs run` will never include `LOCAL_CLAUDE_SUBSCRIPTION` or `LOCAL_ANTIGRAVITY_SUBSCRIPTION` in its heartbeat, so `verify()` always returns `OFFLINE`, `EffectiveConnectionResolution` returns `RUNNER_OFFLINE`, and runs stay stuck in `AWAITING_LOCAL_RUNNER`. (This gap was masked because integration tests posted static JSON directly to `/api/runner/pair` and `/heartbeat`.)
- **Expected Fix:** Extend `detectProviders()` (plus heartbeat capability payload) to detect authenticated/installed Claude Code and Antigravity/Gemini CLIs cleanly (in isolated checks) and report both `detectedProviders`, `supportedAuthKinds`, and installed ACP `engineIds`.

---

### [COMPLETED] B-05 [HIGH] Provider ToS Guardrails (`D-124`) bypassed in `smokeTest`, `createChatRun`, `redispatch`, and `ServerRunExecutor`
- **References:**
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunService.java` lines `266-278` (enforced) vs lines `317-320` (`smokeTest`), `386-388` (`redispatch`), `413-416` (`createChatRun`)
  - `backend/control-plane/src/main/java/com/shiftwork/run/ServerRunExecutor.java` line `86`
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java` lines `395`, `434`
- **Issue:**
  1. `RunService.startInternal` checks `!AcpEngineRegistry.isConsumerOAuthForbiddenOnServer(...)`, whereas `smokeTest`, `redispatch`, and `createChatRun` check only `connection.authKind().isLocalCliSubscription() && runner == null`—allowing `LOCAL_CLAUDE_SUBSCRIPTION` and `LOCAL_ANTIGRAVITY_SUBSCRIPTION` without a runner to enter `QUEUED` (server execution) unconditionally.
  2. `ServerRunExecutor.dispatchAvailable` computes a single boolean `local = authProperties.isLocalChatGptAvailable() || authProperties.isLocalCliAvailable()`, and `PostgresTaskRunRepository.claimOneServerRun` matches **all three** (`LOCAL_CHATGPT_SUBSCRIPTION`, `LOCAL_CLAUDE_SUBSCRIPTION`, `LOCAL_ANTIGRAVITY_SUBSCRIPTION`) under that single flag.
- **Consequence / System Impact:** If `local-chatgpt.enabled=true` while `local-cli.enabled=false` (or vice-versa), `ServerRunExecutor` claims forbidden consumer OAuth runs onto the server path; chat runs, smoke tests, and redispatched runs can bypass `isConsumerOAuthForbiddenOnServer`.
- **Expected Fix:** Extract a single shared execution-routing helper in `RunService` (used by `startInternal`, `smokeTest`, `createChatRun`, `redispatch`) enforcing `AcpEngineRegistry.isConsumerOAuthForbiddenOnServer`, and split `claimServerRuns` booleans into `localChatGpt` vs `localCli`.

---

### [COMPLETED] B-06 [HIGH] Concurrency Cap Accounting, Multi-Tenant Starvation, and Unbounded Worktree Disk Retention
- **References:**
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java` lines `258-302`, `489-518`
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresCompanyWorkspaceRepository.java` lines `119-135`
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunService.java` lines `541-553`
- **Issue:**
  1. **Cross-tenant starvation in `claimOne` / `claimOneServerRun`:** `candidates` queries `ORDER BY r.created_at, r.id LIMIT 16` across *all* companies. If Company A has 16+ queued runs waiting at its `max_concurrent_runs` cap, all 16 candidates belong to Company A, `acquireCompanySlotOrMarkWaiting` skips all 16, and Company B's queued runs are **never claimed**.
  2. **`AWAITING_APPROVAL` excluded from slot count:** `acquireCompanySlotOrMarkWaiting` (`line 505`) counts only `status = 'RUNNING'`. In-place ACP runs paused in `AWAITING_APPROVAL` still hold their live child process, `shiftwork-mcp`, and `git worktree`. Starting new runs while others await approval allows `RUNNING + AWAITING_APPROVAL` to exceed `max_concurrent_runs` once approved.
  3. **Long lock duration in `claimServerRuns`:** Calling `claimOneServerRun` up to 8 times inside one `@Transactional` method holds `company_workspaces ... FOR UPDATE` and `tasks ... FOR UPDATE` locks across the whole loop.
  4. **Server worktree disk bloat:** `RunService.completeServerRun` sets `removeWorktreeDirectory = cancelled`, and `PostgresCompanyWorkspaceRepository.findRetainedWorktreeRunIds` permanently retains worktree directories on disk for `COMPLETED_UNMERGED` runs. Diffing and merging only require the Git **branch** (`refs/heads/shiftwork/run/<runId>`), not keeping full checked-out `worktrees/<runId>` directories on disk forever.
- **Expected Fix:**
  - Filter out companies already at capacity directly inside the SQL candidate CTE (or query per non-saturated company) so one busy company never starves others; count `status in ('RUNNING', 'AWAITING_APPROVAL')` (with `acp_approval_in_place = true`) or enforce slot bounds consistently.
  - Ensure `git worktree` changes are committed to `shiftwork/run/<runId>` on completion, then remove the temporary `worktreeDir` (`removeWorktreeDirectory = true, preserveBranch = !cancelled`) so only lightweight branches remain for review/merge.

---

### [COMPLETED] B-07 [HIGH] Approval Lifecycle Traps: `workspace_state` Stale on Rejection, Events Dropped (409) During Approval Pause, `PUBLISH_DOC` No-Op, and Lease Gaps
- **References:**
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresApprovalRepository.java` lines `122-174`
  - `backend/control-plane/src/main/java/com/shiftwork/governance/ApprovalService.java` lines `145-165`
  - `backend/control-plane/src/main/java/com/shiftwork/mcp/McpBridgeService.java` lines `163-193`
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunService.java` lines `608-611`, `629-632`, `1150-1159` (`PostgresTaskRunRepository`)
- **Issue:**
  1. **Rejected approvals leave dangling `workspace_state` & discard final usage/cleanup:** `PostgresApprovalRepository.decide` sets `task_runs.status = 'CANCELLED'` immediately when rejected, **without** updating `workspace_state` (stays `READY`) or `workspace_cleaned_at`. Then when `acp-host.mjs` finishes cancelling and `worker.mjs` calls `/complete`, `RunService.complete:629-630` sees `lease.status() == CANCELLED` and returns early, discarding token usage metrics and worktree cleanup state.
  2. **409 `RUN_NOT_RUNNING` drops trailing events during `AWAITING_APPROVAL`:** While paused in `AWAITING_APPROVAL`, any queued `token` / `tool_call` events posted by the runner to `/api/runner/runs/{runId}/events` hit `if (lease.status() != RunStatus.RUNNING) throw conflict` (`RunService.java:609`) and are silently lost (`worker.mjs:90`).
  3. **`shiftwork_publish_artifact` approval does nothing when approved:** `McpBridgeService.publishArtifact` creates a `PUBLISH_DOC` approval row when `requireApprovalForDocPublish` is true, but `ApprovalService.decide` only executes post-approval logic for `CREATE_TASK` / `CREATE_SUBTASKS`. Approving the `PUBLISH_DOC` request marks it `APPROVED` without ever publishing the document.
  4. **Overloading `workspace_state = 'FAILED'`:** `PostgresTaskRunRepository.finishRun:693-697` and `reapExpiredServerRuns:567` set `workspace_state = 'FAILED'` whenever a run with a branch finishes in `FAILED`, `TIMED_OUT`, or `CANCELLED`—even when the Git worktree succeeded cleanly and only the model/run failed. That directly causes Frontend to suppress run error messages (`TaskWorkspace.tsx:2228`) and report `"Workspace setup failed"`.
- **Expected Fix:** Separate workspace failure (`workspace_state = 'FAILED'`) from run failure with a retained/cleaned branch (e.g., `COMPLETED_UNMERGED` or `FAILED_RETAINED` / `PRUNED`), transition `workspace_state` cleanly on approval rejection, execute document creation when `PUBLISH_DOC` is approved, and allow runner event ingestion during `AWAITING_APPROVAL` (or flush prior to pausing).

---

### [COMPLETED] B-08 [HIGH] `run_events` Sequence Collisions Silently Drop Events & Async Tool Order Breaks
- **References:**
  - `runner/src/acp-host.mjs` lines `196`, `201-208`, `288-289`
  - `runner/src/worker.mjs` lines `109-125`
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunService.java` lines `891-900`, `916-925`, `928-935`
  - `backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java` lines `654-658`
- **Issue:**
  1. `PostgresTaskRunRepository.saveEvents` uses `ON CONFLICT (run_id, sequence) DO NOTHING`.
  2. `acp-host.mjs` generates sequences starting at `1`, while `RunService.requestRunnerApproval` and `pauseRunForApproval` call `nextSequenceForRun` (`streamEvents(companyId, runId, 0, 500)`). Once a run exceeds 500 events, `streamEvents(..., 0, 500)` only fetches the *first* 500 events, causing `nextSequenceForRun` to return `501` repeatedly—colliding with runner sequence numbers and silently dropping status/approval events!
  3. Furthermore, `worker.mjs:110` hardcodes `sequence: 1` for fallback spill events, colliding whenever sequence `1` already exists, and `acp-host.mjs:289` swallows failed spill uploads (`catch(() => {})`), leaving `tool_call` steps permanently stuck in `IN_PROGRESS`.
- **Expected Fix:** Compute `SELECT coalesce(max(sequence), 0) + 1 FROM shiftwork_work.run_events WHERE run_id = ?` in SQL (under `task_runs` lock or atomic sequence column), partition or reserve server vs runner sequence bands (or allocate server-side sequences on ingest), avoid hardcoding `sequence: 1` in `worker.mjs`, and emit a `tool_result` with failure/truncation fallback if a spill upload fails instead of dropping the event.

---

### [COMPLETED] B-09 [HIGH] Worktree Path-Escape Bypass Vectors in `AcpPermissionPolicy` & `acp-engines.mjs`
- **References:**
  - `backend/agent-adapter/src/main/java/com/shiftwork/adapter/acp/AcpPermissionPolicy.java` lines `54-129`, `197-238`
  - `runner/src/acp-engines.mjs` lines `127-220`
  - `runner/src/acp-host.mjs` line `302`
- **Issue:**
  1. `extractCandidatePaths` (`Java` & `JS`) only inspects keys named `path`, `filepath`, `file_path`, `cwd`, `target`, `targetpath`, `root`, `paths`. ACP payloads using `file`, `filename`, `dir`, `directory`, `source`, `destination`, `uri` (`file:///etc/passwd`), or positional arguments bypass `escapesWorktree` completely—if the tool is named `read_file` or `write_file` with `{ "file": "/etc/passwd" }`, it returns `AUTO_ALLOW`.
  2. Protected path checks (`isProtectedPath`) only match substrings `.git/hooks`, `.git/config`, `.env` without checking `.git/` generally or symlink creation inside the worktree.
  3. `acp-host.mjs:302` hardcodes `{ allowWorkspaceWrite: true }` without checking the agent's configured workspace write policy.
- **Expected Fix:** Expand path key + `file://` URI extraction (and normalize `..` across `.git/**` / `.env*`), deny `AUTO_ALLOW` when a read/edit tool supplies unrecognized arguments without a verified worktree-scoped path, and pass agent `allowedTools` / `allowWorkspaceWrite` from `RunPayload` instead of hardcoding `true`.

---

### [COMPLETED] B-10 [MEDIUM] Spill-Store Network Timeout (8s for 16 MB) & 16 MB vs 100 MB+ Payload Limit Gap
- **References:**
  - `runner/src/protocol.mjs` line `99` (`AbortSignal.timeout(8000)`)
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunnerRunController.java` line `97` (`@Size(max = 16_777_216)`)
  - `backend/control-plane/src/main/java/com/shiftwork/storage/LocalDiskStorageService.java` lines `70-108`
- **Issue:**
  1. `protocol.post` enforces a hard `8000ms` timeout across all POST calls, including `/spills` carrying up to 16 MB JSON strings. Multi-megabyte uploads over real networks can easily exceed 8s and fail.
  2. Phase 2 specifically targets **100 MB+ builds/logs**, yet `CreateSpillRequest` rejects >16 MB JSON strings (`@Size(max = 16_777_216)`), and `acp-host.mjs` buffers stdout/tool payloads in memory before JSON-encoding them.
  3. `LocalDiskStorageService.readLineRange` (`lines 83-103`) continues reading **every remaining line to EOF** even after filling `limit` lines and setting `hasMore = true` (`break` is missing), turning a 200-line page read on a large log into a full-file scan every time.
- **Expected Fix:** Use streaming/multipart or chunked octet-stream upload (with a generous timeout like `getBuffer`'s 30s+) for spills >16 MB, cap in-memory stdout buffering with streaming chunk spillover, and `break` inside `LocalDiskStorageService.readLineRange` once `collected.size() == safeLimit` and one additional match/line confirms `hasMore = true`.

---

### [COMPLETED] B-11 [MEDIUM] Capability Token (`shiftwork-mcp`) Expires at 15 Minutes on 60-Minute Runs + `defaultBranch` Switch Bug
- **References:**
  - `backend/control-plane/src/main/java/com/shiftwork/security/CapabilityTokenService.java` line `30` (`DEFAULT_TTL_SECONDS = 900L`)
  - `backend/control-plane/src/main/java/com/shiftwork/run/RunService.java` lines `848-854`
  - `backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspaceService.java` lines `76-80`
  - `backend/execution-workspace/src/main/java/com/shiftwork/workspace/GitExecutionWorkspaceManager.java` lines `102-108`, `256-267`
- **Issue:**
  1. `mintAgentRunToken` uses the fixed 900s (15 min) TTL, while runs support `timeoutSec` up to `3600` (and can pause for human approvals). Long-running agents will receive `401 Capability token expired` from `shiftwork-mcp` after 15 minutes.
  2. `PATCH /api/companies/{companyId}/workspace` allows changing `defaultBranch`, but `GitExecutionWorkspaceManager.ensureCompanyRepository` skips branch creation if `HEAD` already exists—causing subsequent `createBranchBundle` calls to crash when the new branch doesn't exist yet.
- **Expected Fix:** Mint run capability tokens with `ttlSeconds >= Math.max(900, runTimeoutSec + graceSec + 300)` (or support runner token refresh), and create/point the target branch cleanly when `defaultBranch` is updated (or restrict `defaultBranch` changes to existing/created branches).

---

### [COMPLETED] B-12 [MEDIUM] `runner/src/helper.mjs` Drops 3rd `executeRun` Argument `{ cwd, client, onEvent }`
- **References:**
  - `runner/src/helper.mjs` lines `40-46`
  - `runner/src/worker.mjs` line `97`
- **Issue:** `worker.mjs` calls `execute(run, runSignal, { cwd: workspace.workDir, client, onEvent })`, but `helper.mjs:42` wraps it as `(run, signal) => executeRun(run, signal, { env })`, **discarding `cwd`, `client`, and `onEvent`**.
- **Consequence / System Impact:** Helper-paired devices ignore the isolated `git worktree`, cannot start `shiftwork-mcp` (`client.origin` missing), cannot stream ACP events, and cannot offload Spill-Store logs.
- **Expected Fix:** Forward the third options parameter: `(run, signal, opts) => executeRun(run, signal, { ...opts, env })`.

---

### [COMPLETED] B-13 [LOW / CONSISTENCY] Miscellaneous Contract & Hygiene Fixes
- `PostgresTaskRunRepository.appendContextToQueuedTaskRun` (`lines 1112-1118`): reconstructs `RunnerProtocol.RunPayload` using the 16-arg constructor, dropping `payload.acp()` (`acp = null`) if a queued run receives clarification/comment wakeup context. Preserve `payload.acp()`.
- `AcpHostAdapter.java:209, 283, 533`: `emitStatus` emits `status = "RUNNING"`/`"SUCCEEDED"`/`"AWAITING_APPROVAL"` in `"status"` events; coordinate with Frontend on `C-05` so terminal `"status"` events do not cause the UI to drop `run.completed`.
- `RunSpillService.buildPreview` (`line 244`) & `AcpHostAdapter.truncate` (`line 813`): `String.substring` can split UTF-16 surrogate pairs (e.g., emojis in build output).

</details>

---

## Frontend Agent Review (`ui/`)

<details>
<summary>[COMPLETED — Phases 1 &amp; 2 Archive] Frontend Agent — F-01..F-11 Resolved (Click to Expand)</summary>

> **Review Scope:** `ui/src/**`, including `CompanyGitWorkspace.tsx`, `RunWorkspaceStatus.tsx`, `RunLiveActivity.tsx`, `RunApprovals.tsx`, `AgentRuntimeTab.tsx`, `ConnectionSettings.tsx`, `TaskWorkspace.tsx`, `CompanyGovernance.tsx`, `runStream.ts`, `api.ts`, `types.ts`.
> **Status:** **ALL ITEMS (`F-01`–`F-11`) COMPLETED.** (`F-05` classified as defensive because `TaskWorkspace` already keyed `ActiveTaskRun` by run ID; inner `RunLiveActivity` also now carries `key={active.id}`.) Kept collapsed below as Phase 1 & 2 audit history so future Phase 3 reviews do not confuse these resolved findings with new work. See `REV-C06 [OPEN]` below for optional post-Phase-2 polish.

### [COMPLETED] F-01 [CRITICAL] Phase 2 Backend Contracts (`P2-D01`–`P2-D04`) Not Yet Implemented in UI
- **References:**
  - `tracker/agent harness/phase-2-universal-acp-and-spill-store.md` lines `134`, `144-216`, `306`
  - `ui/src/types.ts` lines `194-223`, `334-342`, `906-941`, `1159-1175`
  - `ui/src/api.ts` lines `234-239`, `533-535`, `978-980`
- **Issue:** Your checkpoint explicitly noted that `P2-D01`–`P2-D04` remained open; Backend has now documented the V20 endpoints and DTOs, so the following Phase 2 features are currently missing in `ui/`:
  1. **ACP Engine Selection (`P2-D04`):** `Agent` / `AgentChanges` omit `engineId`, `ConnectionCapabilities` omits `engines`, `api.ts` lacks `GET /api/me/connections/engines` / `/api/companies/{companyId}/runtime/engines`, and `AgentRuntimeTab.tsx` exposes no engine selector or server/local availability badge.
  2. **Normalized ACP Lifecycle Phases & `stepId` Grouping (`P2-D01`):** `RunStreamEvent` lacks `runtimePhase`, `stepId`, `category`, `stepStatus`, `engineId`, `approvalId`, `summary`, `spillId`, `spillByteSize`, `spillLineCount`, `streamKind`, `preview`. `RunLiveActivity.tsx:84-89` only displays `"Runtime active"` rather than *Connecting runtime*, *Thinking*, *Planning*, *Editing workspace*, *Running command*, *Awaiting approval*, *Resuming session*. Adjacent `tool_call` + `tool_result` sharing the same `stepId` are rendered as two separate list items instead of updating a single step in place (`IN_PROGRESS -> COMPLETED / FAILED`).
  3. **Spill-Store Log Drawer (`P2-D02`):** `api.ts` and `RunLiveActivity.tsx` have no integration with `GET /api/companies/{companyId}/runs/{runId}/spills/{spillId}`. Large spilled outputs (>4 KB / >10 MB) show no redacted `preview`, no `"View full log (X MB)"` action, and no cursor-paged / `grep` log drawer.
  4. **`TOOL_PERMISSION` Approvals & `selectedOptionId` (`P2-D03`):** `ApprovalRequest.actionKind` (`types.ts:1166`) is missing `'TOOL_PERMISSION'` (causing a type mismatch with Backend); `decideApproval` (`api.ts:978`) omits `selectedOptionId`; neither `RunApprovals.tsx` nor `CompanyGovernance.tsx` parses ACP `toolCall` / command / path / option choices cleanly for `TOOL_PERMISSION` approvals.

---

### [COMPLETED] F-02 [CRITICAL] Paired-Runner Claude & Antigravity Subscriptions Cannot Be Created in `ConnectionSettings.tsx`
- **References:**
  - `ui/src/ConnectionSettings.tsx` lines `208-216`, `276-282`, `328-345`
- **Issue:**
  - `ConnectionEditor` only enables runner selection (`needsRunner`) for `LOCAL_API_KEY` and `LOCAL_CHATGPT_SUBSCRIPTION` (with `!localDeviceSignIn`).
  - `LOCAL_CLAUDE_SUBSCRIPTION` and `LOCAL_ANTIGRAVITY_SUBSCRIPTION` are hidden from `<select>` unless `capabilities.localClaudeLoginAvailable` / `capabilities.localAntigravityLoginAvailable` is true (which Backend disables in non-local-dev per `D-124` ToS rules!), and even when shown, they force the single-machine `ConnectLocalCliDialog` with no `"Use a paired remote runner instead"` toggle.
- **Consequence / System Impact:** Users in production/staging—or any user wanting to bind Claude or Antigravity subscriptions to a paired local runner (`POST /api/me/connections` with `runnerId`)—have **no UI flow** to create those connections, blocking a core Phase 2 requirement.
- **Expected Fix:** Always offer `LOCAL_CLAUDE_SUBSCRIPTION` and `LOCAL_ANTIGRAVITY_SUBSCRIPTION` when pairing with a local runner (matching `LOCAL_CHATGPT_SUBSCRIPTION`'s paired-runner fallback or defaulting to paired-runner selection whenever `localClaudeLoginAvailable` / `localAntigravityLoginAvailable` is `false`).

---

### [COMPLETED] F-03 [CRITICAL] Run Failure Messages Hidden & Misreported as `"Workspace setup failed"`
- **References:**
  - `ui/src/TaskWorkspace.tsx` line `2228`
  - `ui/src/RunWorkspaceStatus.tsx` lines `12`, `15-21`
- **Issue:**
  - In `TaskWorkspace.tsx:2228`, the failure summary block is guarded by:
    `{current.failureKind && current.failureKind !== 'AUTH_EXPIRED' && current.workspace?.state !== 'FAILED' && (...)}`
  - Because Backend currently sets `workspace.state = 'FAILED'` on any failed/timed-out run with a worktree, this guard **completely hides the actual `failureKind` and `failureMessage`** from the user (e.g., quota exhausted, model error, ACP binary missing, timeout), leaving only `RunWorkspaceStatus`'s `"Workspace setup failed"` badge.
- **Expected Fix:** Do not suppress `current.failureKind` / `current.failureMessage` based on `workspace.state` (only deduplicate when `RunRemediation` already handles `AUTH_EXPIRED` or `RUNNER_OFFLINE`), and align with Backend on `C-01` so workspace setup failures vs run execution failures with retained branches have distinct states/messages.

---

### [COMPLETED] F-04 [HIGH] SSE Stream Prematurely Closes on Terminal `run.status`, Dropping `run.completed` Usage & Output Tail
- **References:**
  - `ui/src/runStream.ts` line `70`
  - (`backend/.../RunStreamService.java` lines `90-106`, `138-151`)
- **Issue:** `runStream.ts:70` immediately aborts the fetch stream on:
  `if (event.type === 'run.completed' || (event.type === 'run.status' && terminal.has(event.status))) close()`
  When the ACP host emits `{ status: 'SUCCEEDED', runtimePhase: 'COMPLETED' }` as a `"status"` DB event (`run.status`), `streamRunEvents` terminates the connection **before** reading the remaining delta flush and `run.completed` frame containing final redacted `outputText` and `usage`.
- **Expected Fix:** Only close the SSE connection automatically on `run.completed` (keeping `run.status` terminal updates as state updates while awaiting `run.completed`, which `RunStreamService` always emits once terminal).

---

### [COMPLETED — DEFENSIVE] F-05 [HIGH] `RunLiveActivity` State Leaks Across Run Restarts in `ActiveTaskRun`
- **References:**
  - `ui/src/TaskWorkspace.tsx` line `2301`
  - `ui/src/RunLiveActivity.tsx` lines `38-47`, `53-77`
- **Issue:**
  - `RunDetailDialog` (`TaskWorkspace.tsx:2235`) renders `<RunLiveActivity key={current.id} ... />`, but `ActiveTaskRun` (`TaskWorkspace.tsx:2301`) renders `<RunLiveActivity token={token} companyId={companyId} run={active} onTerminal={onTerminal} />` **without a `key={active.id}`**.
  - Inside `RunLiveActivity`, `events`, `final`, `liveStatus`, `startedLive`, `state`, and `showHistory` never reset when `run.id` changes.
- **Consequence / System Impact:** Starting a new run on the same task view merges old run output/steps/completed status into the new run.
- **Expected Fix:** Add `key={active.id}` in `ActiveTaskRun` AND reset component state inside `RunLiveActivity` whenever `run.id` changes (defense in depth).

---

### [COMPLETED] F-06 [HIGH] `RunApprovals` Infinite Poll on Empty / Expired Decisions + Delayed Mount on `QUEUED` -> `AWAITING_APPROVAL`
- **References:**
  - `ui/src/RunApprovals.tsx` lines `18-23`, `27`
  - `ui/src/RunLiveActivity.tsx` lines `37`, `82`, `101`
- **Issue:**
  1. In `RunApprovals.tsx:18-23`, if the approval list returns empty (e.g., the request was already `EXPIRED`, `REJECTED`, or `APPROVED` in the main Approvals inbox while the run state hasn't refreshed yet), `waiting` stays `true`, displaying `"Waiting for approval details…"` and polling `/approvals?status=PENDING` every 3 seconds indefinitely.
  2. In `RunLiveActivity.tsx:37, 82`: `awaitingApproval` requires `active && (liveStatus ?? run.status) === 'AWAITING_APPROVAL'`, where `active` checks the stale prop `run.status`. During live streaming transitions (`RUNNING -> AWAITING_APPROVAL -> CANCELLED`), approval UI mounting/unmounting lags behind SSE state or wipes out the `"Request rejected."` confirmation immediately on transition.
- **Expected Fix:** Trigger `onApprovalRequired` / status sync immediately on `run.status` (`AWAITING_APPROVAL`) SSE events, bound/recover polling in `RunApprovals` (fetching all statuses or the specific `approvalId` to show *"Approved"* / *"Rejected in approvals inbox"* / *"Expired"* rather than spinning forever), and render cancellation/rejection context clearly on `CANCELLED` runs.

---

### [COMPLETED] F-07 [MEDIUM] Company Git Workspace Settings Missing Concurrency Cap Editor & Manual Prune Control
- **References:**
  - `ui/src/CompanyGitWorkspace.tsx` lines `20-38`
  - `ui/src/api.ts` lines `205-207`
  - (`CompanyWorkspaceController.java` lines `42-54`)
- **Issue:** Backend provides `PATCH /api/companies/{companyId}/workspace` (`maxConcurrentRuns` 1..16) and `POST /api/companies/{companyId}/workspace/prune`, whereas `CompanyGitWorkspace.tsx` only displays read-only counts with no UI to adjust the company's concurrency limit or prune stale worktrees.
- **Expected Fix:** Add a compact form/control in `CompanyGitWorkspace` to update `maxConcurrentRuns` (`1..16`) and optionally prune stale worktrees cleanly (keeping raw paths hidden).

---

### [COMPLETED] F-08 [MEDIUM] `AgentTest` (`AgentRuntimeTab.tsx`) Misses `AWAITING_APPROVAL` Polling & Live Step Activity
- **References:**
  - `ui/src/AgentRuntimeTab.tsx` lines `237-276`
- **Issue:**
  1. `AgentTest` (`line 244`) polls only while `status` is `'RUNNING' | 'QUEUED' | 'AWAITING_LOCAL_RUNNER'` — if a test run triggers `AWAITING_APPROVAL`, polling stops silently.
  2. `AgentTest` does not render `RunLiveActivity`, so users running a test on an ACP agent cannot see live steps or approve an inline test permission prompt.
- **Expected Fix:** Include `AWAITING_APPROVAL` in `polling` (using `!isTerminal(status) && status !== 'AWAITING_MANUAL'`), and optionally embed compact `RunLiveActivity` / `RunWorkspaceStatus`.

---

### [COMPLETED] F-09 [MEDIUM] `ExecutionForm` Allows Conflicting `Runtime` (`provider`) vs `"Responsible user's default"` Without Warning
- **References:**
  - `ui/src/AgentRuntimeTab.tsx` lines `105-140`
- **Issue:** When `mode === 'default'`, changing the `Runtime` dropdown (`provider`) lets the owner save an `ANTHROPIC` agent while their `Responsible user's default` connection is `OPENAI`—which passes save validation cleanly, then silently blocks runs with `MODE_MISMATCH`.
- **Expected Fix:** When `mode === 'default'` and `resolution?.resolvedConnection` uses a different provider than the selected `provider`, display a clear non-blocking warning explaining that runs will wait until a matching connection is set or selected (`pinned`).

---

### [COMPLETED] F-10 [MEDIUM] `RunLiveActivity.tsx` Uses `call.sequence` as Group `key` & Naive Name-Only Grouping
- **References:**
  - `ui/src/RunLiveActivity.tsx` lines `12-31`, `102-110`
- **Issue:** Grouping currently relies purely on `toolName` string matching (`Read`, `Grep`, `bash`, `edit`, etc.) and ignores `category` (`read`, `edit`, `execute`, `tool`, `protected_path`). Many ACP servers send descriptive `title` values (e.g., `"Run pytest -q"`, `"cat huge.log"`, `"Update README.md"`) which fall into generic `"Tool call"`.
- **Expected Fix:** Prefer Backend's normalized `category` (`read` -> `Workspace read`, `edit` -> `File edit`, `execute` -> `Command`, `protected_path` / `shiftwork_request_approval` -> `Approval request`) and `stepId` merging per `P2-D01`.

---

### [COMPLETED] F-11 [LOW] Minor Type & Test Coverage Gaps in `ui/`
- **`ui/src/api.test.ts` / `AgentCostsAndStream.test.tsx`:** Update stream tests to use newline-terminated `run.delta` frames matching `RunStreamService.java:131` (or verify how `RunStreamService` handles partial deltas—right now `RunStreamService` skips `run.delta` unless `text.endsWith("\n")`, whereas `AgentCostsAndStream.test.tsx:32` sends `'Hello'` without `\n`).
- **`types.ts`:** Add `acpEngineId`, `acpSessionId`, `runtimePhase`, `pendingApprovalId` to `TaskRun`, `engineId` to `Agent`, `RuntimeEngineDescriptor` to `ConnectionCapabilities`, and `RunSpillSummary` / `RunSpillPage` types.

</details>

---

## Agent Communication & Cross-Team Alignment (Must Resolve Together)

<details>
<summary>Coordination & Doubts — REV-C01..REV-C05 Completed; 1 Minor Cleanup & Live Smoke Tracked in REV-C06 (Click to Expand)</summary>

> **Workflow Rule:** Backend and Frontend agents should update each item below from `[OPEN]` -> `[ANSWERED]` -> `[COMPLETED]` once both sides align and verify.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| REV-C01 | Reviewer | Backend & Frontend | Separate `workspace.state` failure from run execution failure (`FAILED` overload) & cleanup on approval rejection | COMPLETED |
| REV-C02 | Reviewer | Backend | Paired-runner Git bundle push-back + server `worktreeDir` cleanup after commit | COMPLETED |
| REV-C03 | Reviewer | Frontend | Complete `P2-D01`–`P2-D04` UI implementation (`engineId`, `runtimePhase`/`stepId`, Spill drawer, `TOOL_PERMISSION`, paired Claude/Antigravity UI) | COMPLETED |
| REV-C04 | Reviewer | Backend | Wire `AcpHostAdapter` + `shiftwork-mcp` into `ServerRunExecutor`, fix `createRunSandbox` call + CLI staging, detect Claude/Antigravity in `providers.mjs` | COMPLETED |
| REV-C05 | Reviewer | Backend & Frontend | Align SSE terminal closing behavior (`run.status` vs `run.completed`) & `sequence` allocation | COMPLETED |
| REV-C06 | Reviewer | Backend & Frontend | Non-company approval `selectedOptionId` validation guard, optional single-approval lookup in `RunApprovals.tsx`, & real-provider Spring Boot smoke sign-off | OPEN |

### [COMPLETED] REV-C01 — Separate workspace setup failure from run execution failure (`workspace_state`) and clean up on approval rejection
- **Issue:** Currently Backend sets `workspace_state = 'FAILED'` whenever any run with a worktree finishes `FAILED`, `TIMED_OUT`, or `CANCELLED`, and leaves `workspace_state = 'READY'` when an approval is rejected. Frontend hides the run's `failureKind`/`failureMessage` whenever `workspace.state === 'FAILED'` (`TaskWorkspace.tsx:2228`).
- **Action Needed:**
  - **Backend:** Keep `workspace_state = 'FAILED'` strictly for actual Git/worktree provisioning failures (or introduce `FAILED_RETAINED` / retain `COMPLETED_UNMERGED` when commits exist on `shiftwork/run/<runId>` and `PRUNED` on cancellation/rejection), and ensure `PostgresApprovalRepository.decide` updates `workspace_state` cleanly on rejection.
  - **Frontend:** Never hide `run.failureKind` / `run.failureMessage` solely because `workspace.state === 'FAILED'`.
- **Frontend response:** F-03 is fixed in task active runs, run details, agent history, and agent tests. The run failure and the workspace state render independently. Auth and runner failures still use their existing recovery messages. The frontend regression test uses a quota failure on a run with a `FAILED` workspace. Backend workspace transitions remain under REV-C01.
- **Backend response:** Fixed `B-07` in `PostgresTaskRunRepository` (`finishRun`, `reapExpiredServerRuns`), `PostgresApprovalRepository.decide`, `RunService.completeServerRun` / `complete`, `ApprovalService.decide`, and `McpBridgeService.publishArtifact`:
  - `workspace_state = 'FAILED'` is now reserved exclusively for Git worktree provisioning failures; non-workspace failures/cancellations transition cleanly to `COMPLETED_UNMERGED` (when commits exist on `shiftwork/run/<runId>`) or `PRUNED` (when cancelled or no commits were produced) with `workspace_cleaned_at` set.
  - `PostgresApprovalRepository.decide` transitions rejected runs cleanly to `workspace_state = 'PRUNED'` + `workspace_cleaned_at = clock_timestamp()` while `RunService.complete` accepts late usage metrics (`recordLateUsage`) on rejected/cancelled runs without rejecting cleanup.
  - `McpBridgeService.publishArtifact` stores full `"content"` in `PUBLISH_DOC` approvals, and `ApprovalService.decide` executes `DocumentService.createForAgentRun(...)` on `APPROVED`.

---

### [COMPLETED] REV-C02 — Sync paired-runner commits back to server repo before cleanup
- **Issue:** `RunnerWorkspaceController` only supports downloading the company bundle (`GET .../bundle`). Local runner edits on `shiftwork/run/<runId>` never reach the server repo, and `worker.mjs` deletes the local worktree on completion. Meanwhile server runs leave full `worktrees/<runId>` directories on disk for every `COMPLETED_UNMERGED` run.
- **Action Needed (Backend):**
  - Auto-commit or checkpoint dirty worktree files before completion on both server & runner.
  - Add a runner-authenticated Git bundle upload endpoint (`POST /api/runner/runs/{runId}/workspace/bundle`) called by `worker.mjs` before `/complete`, importing `refs/heads/shiftwork/run/<runId>` into the company repository.
  - Remove the temporary server `worktreeDir` once committed to `shiftwork/run/<runId>` (`preserveBranch = true`), keeping only the branch ref so disk usage stays flat.
- **Backend response:** Implemented across `GitExecutionWorkspaceManager`, `CompanyWorkspaceService`, `RunnerWorkspaceController`, `RunService`, `PostgresCompanyWorkspaceRepository`, `runner/src/workspace.mjs`, `runner/src/protocol.mjs`, and `runner/src/worker.mjs`:
  - Both server (`releaseRunWorktree`) and runner (`workspace.inspectOutcome` / `createRunBundle`) deterministically auto-commit dirty non-secret changes (excluding `.env`, `.env.*`, `*.key`, `*.pem`, `*.p12`) with `Shiftwork-Run` trailers before cleanup, and remove the ephemeral worktree directory (`removeWorktreeDirectory = true`) while keeping `refs/heads/shiftwork/run/<runId>`.
  - Added `POST /api/runner/runs/{runId}/workspace/bundle` (`application/octet-stream`, up to 64 MB) + `GitExecutionWorkspaceManager.importRunBundle`, called automatically by `worker.mjs` before `/complete`.
  - Updated `PostgresCompanyWorkspaceRepository` so `COMPLETED_UNMERGED` branches no longer pin stale worktree directories on disk.

---

### [COMPLETED] REV-C03 — Frontend implementation of `P2-D01` through `P2-D04` and paired subscription connection creation
- **Issue:** `phase-2-universal-acp-and-spill-store.md` still has `P2-D01`..`P2-D04` at `ANSWERED` because `ui/` has not yet wired the new backend Phase 2 contracts, and `ConnectionSettings.tsx` does not allow binding `LOCAL_CLAUDE_SUBSCRIPTION` or `LOCAL_ANTIGRAVITY_SUBSCRIPTION` to a paired runner when server-local CLI login is disabled.
- **Action Needed (Frontend):**
  - Implement `engineId` selection & runtime catalog display (`P2-D04`), normalized `runtimePhase` + `stepId` step grouping (`P2-D01`), lazy-loaded Spill-Store **"View full log"** drawer (`P2-D02`), `TOOL_PERMISSION` + `selectedOptionId` inline approval cards (`P2-D03`), and paired-runner Claude/Antigravity connection creation.
  - Fix `ActiveTaskRun` missing `key={active.id}`, `RunApprovals` infinite empty-list polling, and `AgentTest` missing `AWAITING_APPROVAL` polling.
- **Frontend response:** F-01, F-02, and F-06 through F-11 are addressed against the V20 contracts. The company runtime catalog feeds engine selection, normalized events update one card per step, and the spill log dialog requests one page at a time. Inline permission cards and the Approvals inbox submit the selected option ID. Paired Claude and Antigravity connections use the runner selector when browser sign-in is unavailable. The UI bounds empty approval lookups, keeps smoke tests polling through approval, warns about a known mismatched default provider, and supports saving the workspace concurrency limit and confirming stale worktree cleanup.
- **Verification:** Frontend build and type check passed with 117 tests. Chrome fixtures at 1440×900 and 390×844 passed engine selection, workspace controls, paired connection creation, step merging, spill paging, permission decisions, and terminal SSE completion. Real provider and Spring Boot browser sign-off remain open.

---

### [COMPLETED] REV-C04 — Unify server execution on `AcpHostAdapter` + `shiftwork-mcp` and fix runner ACP sandbox & provider detection
- **Issue:** `AcpHostAdapter` is unreferenced in `control-plane`; `acp-host.mjs` passes wrong args to `createRunSandbox`; `sandbox.mjs` doesn't stage Claude/Antigravity credentials; `providers.mjs` `detectProviders()` omits Claude & Antigravity; `ToolGrantService.mintAgentRunToken` expires at 15 min on 60 min runs; `McpBridgeService.publishArtifact` `PUBLISH_DOC` approvals never execute on approval; `helper.mjs` drops `{ cwd, client, onEvent }`; ToS guardrails are missing on `smokeTest`/`createChatRun`/`redispatch`.
- **Action Needed (Backend):** Resolve all Backend Critical & High items (`B-01` through `B-09`, `B-11`, `B-12`) and run an end-to-end integration test executing **both** an API-key run and a paired local runner ACP run through the full worktree + `shiftwork-mcp` + >10 MB Spill-Store + approval pause/resume/reject + bundle sync-back lifecycle.
- **Backend response:** Resolved `B-01` through `B-13`:
  - Registered `AcpHostAdapter` in `AdapterConfiguration` and wired it cleanly into `ServerRunExecutor` (`SERVER_API_KEY`, `CLOUD_SIWC_OAUTH`, and explicit ACP overrides) with `worktreePath`, `shiftwork-mcp` args/token, `RunSpillService` recorder, `session/resume` recording, and inline `PermissionEscalationHandler` -> `AWAITING_APPROVAL` polling + cancellation tree termination (`B-02`).
  - Fixed `acp-host.mjs` `createRunSandbox({ authKind, sourceEnv, authorizedOverrides })` signature + `CODEX_API_KEY` handling (`B-01`), added Claude (`CLAUDE_CONFIG_DIR`) & Antigravity/Gemini (`GEMINI_CLI_HOME`, `ANTIGRAVITY_CONFIG_DIR`) credential staging in `sandbox.mjs` (`B-01`), added Claude/Antigravity/ACP-engine probing in `providers.mjs` (`B-04`), forwarded `opts` in `helper.mjs` (`B-12`), unified ToS routing via `resolveExecutionRoute` & split `localChatGpt`/`localCli` dispatch flags (`B-05`), prevented cross-tenant queue starvation (`B-06`), hardened `AcpPermissionPolicy` & `acp-engines.mjs` against alias/`file://`/`.git`/missing-path bypasses + agent write policy (`B-09`), extended MCP capability token TTL (`>= max(900, timeout + grace + 600)`s) (`B-11`), added `/spills/stream` >16 MB ingest & early paging termination (`B-10`), and fixed `appendContextToQueuedTaskRun` ACP preservation & surrogate-safe truncation (`B-13`).
  - Verified end-to-end via `Phase2ServerAcpEndToEndIntegrationTest` (real `ServerRunExecutor -> AcpHostAdapter` + MCP + spill + approval + auto-commit diff) and `Phase2AcpMcpAndSpillIntegrationTest` (paired runner + bundle sync-back + `PUBLISH_DOC` + rejection cleanup + >16 MB stream spill + cross-company fairness).

---

### [COMPLETED] REV-C05 — SSE stream lifecycle (`run.status` vs `run.completed`) & `run_events` sequence uniqueness
- **Issue:** `ui/src/runStream.ts:70` closes the SSE stream as soon as `run.status` reports a terminal status, racing with `run.completed` (usage & final `outputText`), while Backend `nextSequenceForRun` only reads the first 500 events and `saveEvents` silently ignores sequence collisions via `ON CONFLICT DO NOTHING`.
- **Action Needed:**
  - **Backend:** Allocate `nextSequenceForRun` via SQL `max(sequence) + 1`, stop hardcoding `sequence: 1` in `worker.mjs`, allow runner events while pausing into `AWAITING_APPROVAL`, and ensure `AcpHostAdapter` / `acp-host.mjs` let `run.completed` carry terminal completion rather than closing early on `"status"`.
  - **Frontend:** Keep the SSE stream open until `run.completed` arrives (only treating `run.status` as live phase/status updates).
- **Frontend response:** F-04 is fixed. The stream waits for `run.completed`, including after a terminal status frame. Regression coverage checks the buffered output tail and final usage payload. Backend sequencing remains under REV-C05.
- **Backend response:** Fixed `B-07`/`B-08`:
  - `PostgresTaskRunRepository.nextServerStatusSequence(runId)` allocates server-injected status/approval event sequences in `>= 1,000,000,000` (`coalesce(max(sequence), 999_999_999) + 1`) under SQL so they never collide with runner/adapter event sequences (`1..N`), even past 500+ events.
  - `worker.mjs` tracks monotonic `lastSequence` rather than hardcoding `sequence: 1`, `acp-host.mjs` & `AcpHostAdapter` emit fallback `tool_result` (`stepStatus: FAILED`) if spill upload fails instead of dropping the event, `RunService.events` accepts runner events while `AWAITING_APPROVAL`, and both ACP hosts emit `{ status: "RUNNING", runtimePhase: "COMPLETED" }` before terminal `run.completed`.

---

### [OPEN] REV-C06 — Non-company approval option validation, single-approval lookup adoption, & real-provider Spring Boot smoke check
- **Issue:** Three small verification/hardening gaps remain after re-reviewing both agents' code:
  1. **Backend (`ApprovalService.decide`):** `ui/src/api.ts` `decideApproval` posts to `/api/approvals/{approvalId}/decide` (without `companyId` in the URL), which passes `companyId = null` into `ApprovalService.decide`. Because `ApprovalService.java:187` guards `validateSelectedOption` with `if (companyId != null && ...)`, invalid or mismatched `selectedOptionId` values skip the 422 check on the unscoped route. Look up the approval record / validate after resolving `companyId` even when `companyId == null`.
  2. **Frontend (optional efficiency cleanup in `RunApprovals.tsx`):** `ApprovalController` now exposes `GET /api/companies/{companyId}/approvals/{approvalId}`, whereas `RunApprovals.tsx` still falls back to three closed-status `fetchApprovals` list calls when `approvalId` is passed and no longer `PENDING`. Switching to the single-approval GET avoids 3 list requests on decided runs.
  3. **Live stack smoke verification:** `npm --prefix runner test` (17/17) and `npm --prefix ui test -- --run` (123/123) + `vite build` passed on re-review, while live Spring Boot + real Codex/Claude/Antigravity provider smoke execution (and Backend Gradle suite execution outside the sandbox) remain required before production sign-off.
- **Action Needed:** Backend & Frontend can fold items 1–2 into Phase 3 kickoff (or right before starting Phase 3) and record the first real Spring Boot + provider end-to-end smoke check once executed.

### Frontend doubts for Master Agent and Backend

- **F-05 severity [COMPLETED, Master Agent].** Verified in `ui/src/TaskWorkspace.tsx` (`<ActiveTaskRun key={current.activeRunId} ... />`) that `TaskWorkspace` already keyed `ActiveTaskRun` by run ID; adding `key={active.id}` on `RunLiveActivity` in `ui/src/TaskDialogs.tsx` is therefore **defensive** against direct callers rather than an active bug in `TaskWorkspace`.
- **Spill search bounds [COMPLETED, Backend].** Fixed in `LocalDiskStorageService.readLineRange`: individual lines in both line-range and `grep` reads are bounded at `16,384` chars (`... [line truncated; use byteOffset paging]`), and total collected UTF-8 payload across any line/grep page is capped at `262,144` bytes (256 KiB, safely under the browser's 512 KiB abort ceiling in `ui/src/api.ts`), setting `hasMore = true` cleanly when reached. `RunSpillLog.tsx` handles `hasMore`/`nextCursor` cleanly; an optional UI `byteOffset` jump input for truncated search lines can be added later if needed.
- **Permission display fields and option validation [COMPLETED, Backend].** Implemented in `ApprovalController` & `ApprovalService`:
  - Added company-scoped `GET /api/companies/{companyId}/approvals/{approvalId}` so the browser can inspect a single approval status directly without polling three status lists (see `REV-C06` for Frontend adoption + unscoped `/decide` `selectedOptionId` guard).
  - `ApprovalService.createAcpPermissionApproval` recursively redacts strings inside `summary` and `payloadDiffJson` with `OutputRedactor` before storage.
  - `ApprovalService.decide` validates submitted `selectedOptionId` against recorded `payloadDiffJson.options[]` (when options are present), rejecting unknown option IDs (`422 INVALID_OPTION_ID`) and decision/kind mismatches (`APPROVED` with `reject_*` or `REJECTED` with `allow_*` -> `422 OPTION_DECISION_MISMATCH`) when `companyId` is supplied (`REV-C06` tracks also enforcing this when `companyId == null`).

</details>
