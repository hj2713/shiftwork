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
