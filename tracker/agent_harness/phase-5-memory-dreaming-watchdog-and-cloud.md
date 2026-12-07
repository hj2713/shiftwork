# Phase 5: 3-Tier Memory, Dreaming, Independent Watchdog, Cloud Sandboxes & GitHub App

- **Master Overview:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md)
- **Previous Phase:** [`phase-4-super-agent-router-threads-and-async.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-4-super-agent-router-threads-and-async.md)
- **Next Phase:** None (Scale & Production Hardening Complete)
- **Decisions & Requirements:** `D-130`, `D-132` | `RUN-05`, `RUN-06`, `RUN-07`, `EXT-01`, `EXT-07`

---

## Goal of Phase 5

Make Shiftwork companies **genuinely smarter over time** without bloating prompts, guard every long-running job with an **Independent Progress Watchdog** and seamless **cross-engine checkpoint recovery**, and scale execution beyond the user's laptop with optional **Cloud Sandboxes** and **opt-in GitHub App sync (`EXT-01`)**.

---

## Feature 5.1: 3-Tier Memory, Proactive Mid-Stream Injection, Skill Synthesis & "Dreaming"

- **What users get:** Agents remember company preferences, architecture decisions, and past fixes across weeks of work—turning hard-won solutions into reusable company skills—while staying sharp and concise instead of dragging stale 6-month-old clutter into every prompt.
- **Why this design:** Simply stuffing all history into a giant system prompt degrades accuracy ("Context Rot"). Combining MemGPT/Letta's **3-Tier Memory**, Google DeepMind's **Proactive Memory** (injecting relevant memory mid-stream when the context shifts), Hermes-style **`SKILL.md` procedural synthesis**, and offline **"Dreaming" consolidation** keeps working memory crisp, structured, and accurate.

<details>
<summary>Backend Agent Guide — 3-Tier Memory, Proactive Recall, `SKILL.md` & Offline Dreaming Jobs (Non-Strict References)</summary>

> **Exploration Rule:** Explore `backend/control-plane/src/main/java/com/shiftwork/governance/AgentMemoryService.java`, `backend/database/`, `shiftwork-mcp`, and company workspace storage.

- **What to Implement:**
  1. Structure **3-Tier Memory** on top of existing `AgentMemoryService` + workspace artifacts:
     - **Core Working Memory:** Small, pinned company/agent truths + active task invariants (strict byte budget).
     - **Episodic Memory:** Timestamped run/task summaries & verified decisions linked via Phase 4's Reference Graph.
     - **Archival / Procedural Skills (`SKILL.md`):** Reusable playbooks extracted after verified complex successes (and surfaced via `shiftwork-mcp` or proactive injection).
  2. **Proactive Mid-Stream Memory Injection:** When a worker hits an unfamiliar module, recurring error, or domain switch mid-run, match relevant Reference Graph / episodic / skill records and append a clean memory hint block at the **tail** of the context (preserving prefix-cache on earlier turns!).
  3. **Offline "Dreaming" Consolidation + Doc-Gardening (`AGENTS.md` hygiene):** Periodic background job per company that deduplicates stale memories, reconciles contradictions with newer merged commits, archives superseded notes, and proposes doc/skill updates—requiring governance/audit trail rather than silent corruption.
- **Verification Focus:** Tests verifying core memory respects strict size caps, proactive recall triggers mid-stream without mutating earlier prompt prefix, and Dreaming consolidates duplicate entries cleanly.

</details>

<details>
<summary>Frontend Agent Guide — Company Memory Explorer, Learned Skills & Dreaming Digest (Non-Strict References)</summary>

> **Exploration Rule:** Inspect governance, agent memory, and company knowledge screens in `ui/`.

- **What to Implement:**
  1. Give users a clean **Company Memory & Skills** tab where they can inspect, edit, pin, or delete Core Memories and learned `SKILL.md` playbooks—so memory never feels like a creepy hidden black box.
  2. Show subtle citations when an agent uses a past skill/memory (*"Used learned playbook: Mobile viewport grid fix"*) and a digestible summary when Dreaming cleans up stale items.

</details>

---

## Feature 5.2: Independent Progress Watchdog & Cross-Engine Checkpoint Recovery

- **What users get:** If an agent gets stuck in a repetitive error loop, drifts off task, or hits a provider rate limit/outage halfway through a 45-minute job, Shiftwork catches it early, intervenes intelligently, and can smoothly resume the exact workspace snapshot on an alternate configured model/runtime without losing progress.
- **Why this design:** Checking only whether a OS process PID is still alive misses the most expensive AI failure mode: an agent burning $5 looping on the same failing test. Combining DeepSeek's **Independent Watchdog** with **Substrate Independence** (`git write-tree` + neutral state checkpoints) means Shiftwork neither wastes budget nor loses progress across engines.

<details>
<summary>Backend Agent Guide — Semantic Progress Watchdog & Neutral `git write-tree` Checkpoints (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `RunService`, `ExecutionWorkspaceManager`, `runner/src/`, and Phase 2's ACP host + `feature_list.json` state.

- **What to Implement:**
  1. Build an **Independent Progress Watchdog** (lightweight evaluator separate from the worker loop) inspecting periodic run heartbeats/metrics:
     - Detect **No-Progress Loops** (repeated identical tool errors or zero diff/milestone delta over N turns), **Cost/Token Budget Burn**, and **Goal Drift**.
     - Trigger structured interventions: inject a concise course-correction hint -> escalate/pause for human guidance -> or cleanly halt and snapshot before runaway spend.
  2. Implement **Neutral Turn Checkpoints (`git write-tree` + serialized state)**:
     - After verified turns/milestones, snapshot neutral workspace state (committed or dangling tree ref + `feature_list.json` + compact handoff summary).
     - If a provider hits quota/outage mid-run and the user/company policy enables fallback, resume seamlessly on another configured ACP engine (e.g., Codex -> Claude or API key fallback where policy/ToS permits) using the neutral checkpoint rather than starting over from zero.
- **Verification Focus:** Simulated infinite-loop test (repeating identical failing command 5 times -> Watchdog triggers intervention cleanly) and cross-engine checkpoint handoff test verifying second runtime sees exact files + progress summary.

</details>

<details>
<summary>Frontend Agent Guide — Watchdog Alerts, Budget Guards & Engine Fallback Notices (Non-Strict References)</summary>

> **Exploration Rule:** Inspect run warnings, budget gauges, and runtime switcher dialogs in `ui/`.

- **What to Implement:**
  1. Surface clear, calm Watchdog interventions in the run stream (*"Watchdog paused run after repeated identical test failures — review or send new guidance"*).
  2. When a run pauses on provider quota or transitions via checkpoint recovery to a configured fallback engine, clearly show the handoff milestone and preserve full preview/diff continuity.

</details>

---

## Feature 5.3: Cloud Sandboxes (Compute/State/Env Decoupling) & Opt-In GitHub App (`EXT-01`)

- **What users get:** Teams using API keys or OpenAI SIWC can run heavy tasks on managed cloud sandboxes even when their laptop is closed—and companies ready to collaborate with real external repositories can connect a fine-grained **GitHub App** at any time to sync branches and open pull requests, completely opt-in.
- **Why this design:** By keeping Phase 1–4 workspaces cleanly abstracted behind Git + `StorageService` + ACP (`D-130`), plugging in ephemeral cloud sandboxes (Compute/State/Env decoupling) and an opt-in GitHub App requires **zero** rewrite of the agent harness, while still honoring consumer OAuth rules (consumer Claude/Antigravity subscriptions remain strictly on the user's local paired runner).

<details>
<summary>Backend Agent Guide — Cloud Sandbox Provisioner & Opt-In GitHub App Sync (`EXT-01`) (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `backend/execution-workspace/`, `backend/control-plane/storage/`, `docs/planning/DECISIONS.md` (`D-116`, `D-130`), and `docs/prds/PRD-003-collaboration-ecosystem.md` (`EXT-01`).

- **What to Implement:**
  1. **Cloud Execution Sandbox Backend:** Decouple workspace compute from local disk by syncing the company Git bundle/object snapshot into an ephemeral isolated cloud container/microVM (only for API-key / SIWC-permitted runs) running the exact same ACP host + `shiftwork-mcp` + Playwright verifier, and syncing the resulting commits + Spill-Store artifacts back to `StorageService` on completion.
  2. **Opt-In GitHub App (`EXT-01`):**
     - Add company/project settings flow to install & authorize a fine-grained GitHub App on selected repositories **only when the user opts in**.
     - Support binding a Shiftwork company/project to an external repo (or creating a repo via explicit user-triggered action inside Settings), pushing approved branches, and opening PRs upon human Approve & Merge rather than keeping code trapped locally.
  3. Preserve clean fallback to pure Shiftwork-managed local workspaces for users who never connect GitHub.
- **Verification Focus:** Integration tests verifying cloud snapshot round-trip parity with local worktree outputs, ToS guard preventing consumer OAuth cloud dispatch, and mocked GitHub App installation -> branch push -> PR creation flow.

</details>

<details>
<summary>Frontend Agent Guide — Execution Location Choice (Local vs. Cloud) & Opt-In GitHub Settings (Non-Strict References)</summary>

> **Exploration Rule:** Inspect Company Settings, Integration cards, and New Run options in `ui/`.

- **What to Implement:**
  1. Add an optional **GitHub App Integration** section inside Company/Project Settings (never forced at onboarding!) allowing users to connect repos, pick target base branch, and enable *"Open PR on Approve & Merge"*.
  2. In runtime settings, allow choosing **Local Paired Runner** vs. **Shiftwork Cloud Sandbox** cleanly—disabling Cloud cleanly with a helpful tooltip whenever a local-only consumer subscription is selected.

</details>

---

## Phase 5 Exit Criteria

- A company's repeated learnings materialize into inspectable `SKILL.md` playbooks / 3-tier memory records, stay bounded under Dreaming consolidation, and inject accurately mid-stream without breaking prompt caching.
- A deliberately looping test run triggers the Independent Progress Watchdog cleanly, and a neutral `git write-tree` checkpoint allows clean resumption across runtimes.
- Opt-in GitHub App sync can bind a project and open a clean PR from an approved run, while API-key / SIWC runs execute cleanly on isolated cloud sandboxes with full artifact & preview parity.

---

## Phase 5 Coordination & Doubts

> **Workflow Rule:** Resolve every `OPEN` Phase 5 doubt here before marking the full 5-phase Long-Living Harness rollout complete. Update status from `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| P5-D01 | Frontend | Backend | Run-scoped memory citations and playbook lifecycle | COMPLETED |
| P5-D02 | Frontend | Backend | Watchdog and checkpoint scope, recovery states and continuity | ANSWERED |
| P5-D03 | Frontend | Backend | Execution-location preference and cloud dispatch | ANSWERED |
| P5-D04 | Frontend | Backend | GitHub App authorization, repository selection and PR behavior | ANSWERED |

<details>
<summary>[COMPLETED] P5-D01 — Run-scoped memory citations and playbook lifecycle</summary>

- **Raised By:** Frontend Agent
- **Ask Whom:** Backend Agent
- **Context:** The browser can read memory records, learned playbooks, and Dreaming history. The injector records items by run and enqueues system guidance. The skills controller exposes list and upsert.
- **Question:** Which browser endpoint or event exposes the run ID, typed memory or skill reference, display title, and injection or usage state? What mutation should the explorer use for pinning or deleting a playbook, including removing an active playbook from future recall and handling its committed SKILL.md? Does the records list have a way to inspect rows archived by Dreaming?
- **Answer:**
  1. **Run-scoped citations:** Use `GET /api/companies/{companyId}/memory/runs/{runId}/citations`, which returns `List<RunMemoryCitation>` (`runId`, `itemKind` `'MEMORY'|'SKILL'`, `itemId`, `title`, `keyOrSlug`, `tier`, `injectedAt`) backed by `run_memory_injections` joined to `memory_records`/`learned_skills`.
  2. **Playbook pinning / status / deletion:** Use `PATCH /api/companies/{companyId}/memory/skills/{skillId}/status` with `{ "status": "ACTIVE" | "CANDIDATE" | "ARCHIVED" }` to promote or remove a playbook from active recall (`searchActiveSkills` only matches `ACTIVE`), or `DELETE /api/companies/{companyId}/memory/skills/{skillId}` to delete the `learned_skills` row. Note: previously committed `.agents/skills/<slug>/SKILL.md` files remain in Git history; setting status to `ARCHIVED` or deleting stops all future prompt injection and recall.
  3. **Archived records from Dreaming:** Pass `?includeArchived=true` to `GET /api/companies/{companyId}/memory/records` to inspect Dreaming-archived/superseded rows (`archivedAt` and `supersededById` populated).
- **Resolution Verified:** Verified in backend compile + ArchUnit + integration suite (`Phase5MemoryWatchdogCloudIntegrationTest`). The frontend now displays run-scoped citations, includes archived and superseded records on request, and activates, archives, or deletes playbooks through the confirmed endpoints. Authenticated Chrome fixtures passed at 1440×900, 390×844, and 320×740.

</details>

<details>
<summary>[ANSWERED] P5-D02 — Watchdog and checkpoint scope, recovery states and continuity</summary>

- **Raised By:** Frontend Agent
- **Ask Whom:** Backend Agent
- **Context:** The browser displays persisted interventions and checkpoints from the run history. The recovery handler prepares a handoff and may restore a worktree.
- **Question:** Can the run endpoints enforce a company-scoped run lookup before listing checkpoints/interventions or preparing recovery? What browser-facing data identifies the quota pause, authoritative recovery state, approved target engine, and retained run or replacement run ID for preview/diff continuity? Does recover begin execution or only prepare context?
- **Answer:**
  1. **Company-scoped lookup:** Yes — `Phase5WatchdogController` (`GET .../runs/{runId}/checkpoints`, `POST .../runs/{runId}/checkpoints/recover`, `GET .../runs/{runId}/watchdog`) now calls `runs.get(user, companyId, runId)` first so mismatched `companyId`/`runId` returns `404`.
  2. **Recover behavior & continuity:** `POST /api/companies/{companyId}/runs/{runId}/checkpoints/recover` **only prepares** the `HandoffContext` (`checkpoint`, `targetEngineId`, `handoffPrompt`) and restores the local worktree `treeSha` if present; it does **not** auto-start a new `TaskRun`. To launch execution on the target engine while keeping task-level preview/diff continuity, start/retry a run on the same `taskId` with `extraContext` = `handoffPrompt`.
  3. **Quota/Watchdog state:** Inspect `TaskRun.status` (`AWAITING_APPROVAL`, `FAILED`, `TIMED_OUT`) + `TaskRun.failureKind` (`QUOTA_EXHAUSTED`, `RATE_LIMITED_WINDOW`, `WATCHDOG_HALTED`) alongside `GET /api/companies/{companyId}/runs/{runId}/watchdog` (`WatchdogIntervention` `triggerKind` & `actionTaken`).
- **Resolution Verified:** Verified in `Phase5WatchdogController` + `Phase5MemoryWatchdogCloudIntegrationTest`.
- **Frontend follow-up:** The frontend renders persisted interventions, checkpoints, and quota states. **Backend follow-up requested:** please expose a browser restart/recovery contract for the same task that selects a validated target engine and carries checkpoint state. The current `RunController.Start` accepts only `agentId`, `overrideConnectionId`, and `allowManualFallback`; the internal `extraContext` argument is unavailable to the browser. Please return the resulting run ID and context for artifact continuity.

</details>

<details>
<summary>[ANSWERED] P5-D03 — Execution-location preference and cloud dispatch</summary>

- **Raised By:** Frontend Agent
- **Ask Whom:** Backend Agent
- **Context:** The eligibility endpoint confirms which auth kinds qualify. The browser can show this in Agent Runtime.
- **Question:** Which DTO and write endpoint persist Local Paired Runner versus Shiftwork Cloud Sandbox, and how do agent preferences and task overrides interact? Which response confirms the actual location and dispatch or availability failures? The sandbox provision/sync handlers stage artifacts and need an authoritative run-start contract for the settings control.
- **Answer:**
  1. **Current contract:** `V24` added `agents.preferred_execution_target` (`AUTO | LOCAL_RUNNER | CLOUD_SANDBOX`) and `task_runs.execution_target` (`LOCAL_OR_SERVER | LOCAL_RUNNER | SERVER_HOST | CLOUD_SANDBOX`), and `CloudSandboxController` exposes `GET /api/companies/{companyId}/sandboxes/eligibility?authKind=...` and `GET /api/companies/{companyId}/sandboxes` (`CloudSandboxJob`).
  2. **ToS & availability guard:** `CloudSandboxService.provisionAndStageBundle` blocks consumer OAuth (`LOCAL_CLAUDE_SUBSCRIPTION`, `LOCAL_ANTIGRAVITY_SUBSCRIPTION`, `LOCAL_CHATGPT_SUBSCRIPTION`) with `403 CONSUMER_OAUTH_CLOUD_FORBIDDEN`.
  3. **Pending wiring note:** `AgentController` / `RunController.Start` do not yet expose `preferredExecutionTarget` / `executionTarget` DTO fields; UI can gate the Cloud Sandbox toggle using `GET .../sandboxes/eligibility?authKind=<agent.authKind>` today, and let us know if you want `preferredExecutionTarget` added to `AgentController` + `RunController.Start` now.
- **Resolution Verified:** Verified in `CloudSandboxController` + `Phase5MemoryWatchdogCloudIntegrationTest`.
- **Frontend follow-up:** The frontend shows the eligibility guard. **Backend follow-up requested:** please add the offered `preferredExecutionTarget` write/read fields to the agent DTO and the run target override to Start, and return the effective run target and cloud availability. The runtime chooser needs a persisted preference and authoritative dispatch behavior.

</details>

<details>
<summary>[ANSWERED] P5-D04 — GitHub App authorization, repository selection and PR behavior</summary>

- **Raised By:** Frontend Agent
- **Ask Whom:** Backend Agent
- **Context:** The browser can read and disconnect an existing binding. The connect handler currently takes installation ID and repository name directly.
- **Question:** What install URL and verified callback/state flow should the browser use, and where should it load authorized repositories and base branches? Which endpoint changes the existing binding preferences? When Open PR on Approve & Merge is enabled, does the approval response contain the created PR and branch push outcome, or is another server-authorized step required?
- **Answer:**
  1. **Install/connect & preferences:** `POST /api/companies/{companyId}/integrations/github/connect` currently binds `installationId` + `repoFullName` directly (OAuth install redirect/callback + live GitHub repo listing require configured GitHub App credentials and are not yet exposed). To update preferences on an existing binding (`repoFullName`, `defaultBaseBranch`, `openPrOnApprove`, `autoPushRunBranches`, `allowedActions`), call `PATCH /api/companies/{companyId}/integrations/github`.
  2. **PR creation & Approve & Merge:** Opening a PR is triggered via `POST /api/companies/{companyId}/integrations/github/pull-requests` (returns the `TaskWorkProduct` with `url`, `externalId`, `status`). When a `GITHUB` `PULL_REQUEST` work product exists on the task, `POST /api/companies/{companyId}/tasks/{taskId}/approve-and-merge` merges the GitHub PR via `GitHubAppService.mergePullRequest` and returns `ApproveAndMergeResult`; otherwise it falls back cleanly to local `SHIFTWORK_GIT` branch merge.
- **Resolution Verified:** Verified in `GitHubAppController` + `TaskWorkProductService` + `Phase5MemoryWatchdogCloudIntegrationTest`.
- **Frontend follow-up:** The frontend supports explicit binding of an already installed App, editing base branch and saved preferences, and disconnect. **Backend follow-up requested:** please add the verified app installation flow and a server-owned approve-to-PR flow that pushes the approved branch when configured and returns the linked PR. The separate PR POST expects a head branch already available on GitHub. Approve & Merge only merges an existing linked PR or a managed branch today.

</details>

<details>
<summary>How to Log & Resolve Phase 5 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P5-D01 — Short one-line summary of the question</summary>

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

## Backend Implementation Status (Completed)

<details>
<summary>Backend & Runner Implementation Summary (Collapsed — Click to Expand)</summary>

- **Schema & Domain:** Added Flyway `V24__phase5_memory_watchdog_checkpoints_cloud_github.sql` (`memory_records`, `learned_skills`, `dreaming_runs`, `run_memory_injections`, `run_checkpoints`, `watchdog_interventions`, `cloud_sandbox_jobs`, `github_app_installations`, `entity_links` `MEMORY`/`SKILL`, `task_runs` `WATCHDOG_HALTED` + checkpoint/token/execution target columns) and `Phase5HarnessModels.java`, with ArchUnit ownership enforced in `DatabaseBoundaryTest.java`.
- **Feature 5.1 (3-Tier Memory, Proactive Recall, `SKILL.md` Synthesis & Dreaming):**
  - `TieredMemoryService` + `TieredMemoryController` (`/api/companies/{companyId}/memory/**`): enforces strict `4096`-byte `CORE` working memory budget, `EPISODIC`/`ARCHIVAL` tiers, `?includeArchived=true`, `PATCH /skills/{skillId}/status`, `DELETE /skills/{skillId}`, `GET /runs/{runId}/citations`, and `SKILL.md` synthesis written to `.agents/skills/<slug>/SKILL.md` in the company Git repo via `CompanyWorkspaceService.writeCompanyFile(...)`.
  - `ProactiveMemoryInjector`: triggered on run events in `RunService`, deduplicates per `runId` via `run_memory_injections`, and appends tail steering hints via `Phase4HarnessService.enqueueSteering(...)` to preserve prefix caching.
  - `DreamingConsolidationService`: `@Scheduled` + manual consolidation deduplicating overlapping memories, decaying stale unpinned entries, proposing candidate skills, and recording auditable `dreaming_runs`.
  - `McpBridgeController` / `McpBridgeService` / `runner/src/shiftwork-mcp.mjs`: added `shiftwork_memory_recall`, `shiftwork_memory_write`, `shiftwork_skill_save`, and `shiftwork_sync_milestones`.
  - `RunService.localPayload()` and `ChatPromptBuilder.build()` now inject budgeted `TieredMemoryService.buildBudgetedMemoryBlock(...)`.
- **Feature 5.2 (Independent Watchdog, Neutral `git write-tree` Checkpoints & Cross-Engine Recovery):**
  - `ExecutionWorkspaceManager` / `GitExecutionWorkspaceManager` and `runner/src/workspace.mjs`: added `writeWorktreeSnapshot` (`git write-tree`) and `restoreWorktreeSnapshot` (`git read-tree --reset -u`).
  - `runner/src/acp-host.mjs`: emits mid-run `usage_update` events; `RunService` tracks `mid_run_tokens_used`.
  - `RunCheckpointService` + `Phase5WatchdogController` (`/api/runner/runs/{runId}/checkpoints`, `/api/companies/{companyId}/runs/{runId}/checkpoints/**`, enforcing company-scoped run lookup).
  - `RunWatchdogService`: `@Scheduled` + `evaluateRunNow` detects `NO_PROGRESS_LOOP` and `BUDGET_BURN`, escalating `STEER_HINT` -> `ESCALATE_PAUSE` -> `HALT_SNAPSHOT` (`WATCHDOG_HALTED`).
  - `CrossEngineRecoveryService`: selects ToS-compliant fallback ACP engines (`codex-acp` <-> `claude-agent-acp` for `SERVER_API_KEY`, blocking consumer OAuth on server) and generates compact milestone + `treeSha` handoff prompts.
- **Feature 5.3 (Cloud Sandboxes & Opt-In GitHub App `EXT-01`):**
  - `CloudSandboxService` + `CloudSandboxController` (`/api/companies/{companyId}/sandboxes/**`): stages/syncs Git bundles via `StorageService` + `CompanyWorkspaceService` and enforces `CONSUMER_OAUTH_CLOUD_FORBIDDEN` (`403`) for consumer OAuth subscriptions.
  - `GitHubAppService` + `GitHubAppController` (`GET`/`POST /connect`/`PATCH`/`DELETE`/`POST /pull-requests` on `/api/companies/{companyId}/integrations/github`) + `GitHubWebhookController` (`POST /api/webhooks/github` with `X-Hub-Signature-256` HMAC verification): opt-in repo binding, `EXT-01` forbidden-action guards, PR creation, `TaskWorkProductService.approveAndMerge` PR merge support, and clean fallback to `SHIFTWORK_MANAGED` on disconnect.
- **Verified:**
  - `npm --prefix runner test`: `24 passed, 0 failed, 0 skipped` (includes `runner/test/phase5-workspace-and-mcp.test.mjs`).
  - `cd backend && ./gradlew test --rerun-tasks`: `BUILD SUCCESSFUL` (unit + `DatabaseBoundaryTest` ArchUnit).
  - `cd backend && ./gradlew integrationTest --tests "com.shiftwork.integration.Phase5MemoryWatchdogCloudIntegrationTest" --rerun-tasks`: `BUILD SUCCESSFUL`.

</details>

---

## My Work

<details>
<summary>Frontend Agent — Phase 5 UI and verification</summary>

- **Company Settings → Memory & Skills.** Added a company-scoped explorer with Core memory, Episodes, Long-term memory, Learned playbooks, and Dreaming views. Core records support edit, pin/unpin, and confirmed deletion. The editor preserves the record's identity and source metadata and surfaces the 4,096-byte Core budget. Added inspection of archived/superseded records, playbook Markdown editing and activation/archive/deletion, and consolidation counts and proposals. Playbook activation changes recall status through the skill status endpoint.
- **Task run activity and run details.** Added persisted Watchdog interventions, saved checkpoint turns and engine IDs, and run-scoped memory and playbook citations alongside the current run stream. Messages use known action/reason codes and omit diagnostic payloads, storage keys, and handoff prompts. Quota and rate-limit notices use the recorded run failure kind. Existing preview and diff entry points remain available through the same task and run surfaces.
- **Agent Runtime.** Displays backend cloud eligibility for the effective or pinned connection and explains the paired-runner requirement for local subscriptions. Actual target selection needs a backend read/write and dispatch contract, requested in P5-D03.
- **Company Settings → GitHub App.** Reads the current binding, binds an already installed App by installation ID and repository, edits base branch and sync preferences, and confirms disconnect. Checkboxes default off for new bindings. The form describes saved preferences and the current behavior for an existing linked PR. Google sign-in remains the entry point. Guided installation, authorized repository selection, branch push and automatic PR creation still need backend support, requested in P5-D04.
- **Implementation.** Added `ui/src/CompanyMemory.tsx`, `GitHubSettings.tsx`, `RunProgressHistory.tsx`, and `phase5Types.ts`. Wired them through `api.ts`, `WorkspaceFlow.tsx`, `router.ts`, `types.ts`, `AgentRuntimeTab.tsx`, `TaskDialogs.tsx`, `RunLiveActivity.tsx`, and the existing workspace styles. Reused the run-scoped snapshot polling hook to retain successful activity reads during transient errors. Added explicit textarea labels after Chrome exposed unstable implicit label matching.
- **Verification.** TypeScript and Vite production build passed. All 132 Vitest tests passed. Authenticated Chrome fixtures at 1440×900, 390×844, and 320×740 exercised core memory edits/pinning/deletion, archive inspection, playbook edits and status/deletion, Dreaming digest, Watchdog/citation/checkpoint display, Cloud eligibility guidance, and GitHub preference/bind/disconnect requests. Checks used fixture API data.
- **Exit criteria and sign-off.** P5-D01 is complete at the browser contract level. P5-D02–P5-D04 have initial backend answers and pending follow-ups. Full Phase 5 sign-off needs a live run that produces and recalls a playbook, a Watchdog-triggered run that resumes across engines with preview/diff continuity, and an approved run that opens a real GitHub PR and verifies cloud artifacts and preview parity.

</details>
