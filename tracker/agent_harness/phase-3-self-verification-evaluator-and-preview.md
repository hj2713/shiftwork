# Phase 3: Headless Self-Verification, Independent Evaluator & Live HTML Preview

- **Master Overview:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md)
- **Previous Phase:** [`phase-2-universal-acp-and-spill-store.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-2-universal-acp-and-spill-store.md)
- **Next Phase:** [`phase-4-super-agent-router-threads-and-async.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-4-super-agent-router-threads-and-async.md)
- **Decisions & Requirements:** `D-131`, `D-133` | `RUN-03`, `RUN-04`, `RUN-06`, `RUN-07`

---

## Goal of Phase 3

Ensure Shiftwork agents **prove** their web/app deliverables actually work in a real headless browser—checked by a **separate, unbiased Evaluator** against frozen pass/fail criteria—and let humans preview the live HTML/site safely inside Shiftwork alongside code diffs and Approve & Merge controls.

> **Illustrative Acceptance Test Prompt Only:** As a concrete real-world benchmark to test Phase 3 end-to-end, a human user should be able to open Shiftwork and submit a prompt like *"Research and build Sam Altman's personal HTML portfolio site"* and get a verified, multi-section, visually clean live preview. **This is strictly a user test scenario**—all Shiftwork harness capabilities, verification tools, and UI previews built in Phase 3 must be 100% general-purpose for *any* website, dashboard, or software deliverable.

---

## Feature 3.1: `verify_web_preview` Real-Browser Verification Tool

- **What users get:** Instead of blindly declaring victory right after saving HTML/CSS/JS files, agents open their generated site/app in a real browser engine to verify layout, responsiveness on desktop and mobile, zero console/network crashes, and real visual screenshots.
- **Why this design:** Agents frequently assume code compiles or renders cleanly when they write files, leaving broken image links, overlapping mobile grids, or runtime JS exceptions for the user to discover. Real browser telemetry catches visual and runtime bugs while the agent still has the worktree open to fix them.

<details>
<summary>Backend Agent Guide — Headless Browser Runner & `verify_web_preview` MCP Tool (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `runner/`, `shiftwork-mcp` (built in Phase 2), `backend/control-plane/` storage/artifact services, and Playwright / Chromium availability on runner & server environments.

- **What to Implement:**
  1. Add `verify_web_preview` to `shiftwork-mcp` (callable inside the isolated run worktree):
     - Serve the generated entry artifact (e.g., `index.html`, built `dist/`, or scoped project dev server command bound to loopback on an ephemeral port inside the run's isolated process group).
     - Launch headless Chromium/Playwright against specified routes at both **desktop** (e.g., `1440x900`) and **mobile** (e.g., `390x844`) viewports.
     - Capture and return structured pass/fail telemetry: HTTP status, console errors, uncaught page errors, failed network/asset loads, horizontal overflow / broken image metrics, and screenshot artifact handles stored via `StorageService`.
  2. Enforce process-group cleanup so temporary preview servers always shut down cleanly after inspection.
  3. Attach verification screenshot artifacts and structured checks to the run's verification summary so the UI and Evaluator can inspect them directly.
- **Verification Focus:** Integration tests running `verify_web_preview` against both a broken HTML fixture (deliberate console error + broken image + overflow -> must fail cleanly with actionable diagnostics) and a clean responsive fixture (must pass with desktop & mobile screenshots captured).

</details>

<details>
<summary>Frontend Agent Guide — Verification Scorecard & Screenshot Evidence Strip (Non-Strict References)</summary>

> **Exploration Rule:** Inspect run review / deliverable drawers in `ui/`. Remember to check `.agents/skills/design-taste-frontend/SKILL.md` for visual rigor and desktop/mobile layout verification.

- **What to Implement:**
  1. Display a clear **Verification Evidence** section on completed/in-review runs showing: desktop & mobile screenshot thumbnails (click to expand), console/page-error count, broken asset count, and pass/fail status per check.
  2. Clearly badge *Verified in real browser* vs. *Unverified / Failed verification* so humans never confuse untested edits with verified deliverables.

</details>

---

## Feature 3.2: Fresh-Context Independent Evaluator & Frozen Sprint Contracts

- **What users get:** Before an agent hands back complex web or product work, a second **fresh-context Evaluator**—which didn't write the code and doesn't fall for "I tried hard so it's fine" bias—grades the actual running result against the task's agreed acceptance checklist and sends concrete bug reports back to the builder if anything fails.
- **Why this design:** Frontier harness research (Anthropic's Planner-Generator-Evaluator pattern, Google DeepMind VeriHarness, Opera) proves that the same context window that wrote code systematically over-rates its own broken UI. Separating **Build** from **Fresh-Context Critique** against a **Frozen Sprint Contract** catches subtle defects automatically—and bounding the fix loop (e.g., max 2–3 critique rounds) keeps time and cost predictable.

<details>
<summary>Backend Agent Guide — Contract Freezing, Fresh-Context Evaluator Loop & Bounded Retries (Non-Strict References)</summary>

> **Exploration Rule:** Explore `backend/control-plane/` (`RunService`, `TaskService`, approval/revision workflows in `V13`), `backend/domain/`, and ACP orchestration from Phase 2.

- **What to Implement:**
  1. **Frozen Sprint Contract:** Before implementation begins on non-trivial deliverables (or on task start when contract mode is active), generate/freeze a structured checklist (`acceptance_criteria.json` / DB record) covering functional behavior, responsive layout, zero console errors, and prompt requirements—locked so the builder cannot water down test criteria mid-run.
  2. **Fresh-Context Evaluator Run/Sub-stage:** When the builder finishes and passes basic self-checks, launch an isolated **Evaluator** ACP session (read-only access to the run's `git worktree` + `verify_web_preview` + frozen contract + `git diff`, **without** the builder's conversational excuse history).
  3. **Bounded Revision Loop:** If the Evaluator returns structured failures (`FAIL` with exact reproduction notes & viewport findings), automatically re-prompt the builder up to a configured retry cap (e.g., max 2–3 evaluation cycles); if still failing or passed, attach the final evaluation scorecard for human review.
- **Verification Focus:** Automated test verifying the Evaluator spawns with clean context (not reusing the builder session ID), respects the retry ceiling, and preserves structured failure feedback on the run record.

</details>

<details>
<summary>Frontend Agent Guide — Acceptance Checklist & Critique Round Visibility (Non-Strict References)</summary>

> **Exploration Rule:** Inspect task review, run history, and revision displays in `ui/`.

- **What to Implement:**
  1. Surface the agreed acceptance checklist alongside Evaluator pass/fail verdicts per round (e.g., *Attempt 1: Failed mobile navigation check -> Fixed in Attempt 2: Passed*).
  2. Keep the timeline crisp—collapse detailed round logs unless the user expands them, highlighting only the actionable verdict and evidence by default.

</details>

---

## Feature 3.3: Sandboxed Live HTML Preview, Diff Inspection & Approve & Merge Gate

- **What users get:** Users open a finished task and immediately interact with the **live rendered web page or app** right inside Shiftwork—toggle desktop/mobile views, switch over to inspect exact file diffs, and click **Approve & Merge** (merging the run's branch into the company's main branch) or **Request Changes**.
- **Why this design:** Reading raw HTML diff text does not tell a founder or reviewer whether a website looks great, while naively embedding agent-generated HTML/JS directly inside Shiftwork's origin would create a severe XSS cookie/session-theft vulnerability. Strictly sandboxed preview isolation + git merge gating makes visual review both safe and effortless.

<details>
<summary>Backend Agent Guide — Authenticated Sandboxed Preview Endpoint, Diff API & Safe Merge (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `backend/control-plane/`, `backend/execution-workspace/`, and existing approval/task revision endpoints in the codebase.

- **What to Implement:**
  1. Expose an authenticated preview serving route scoped strictly to `(company_id, run_id)` artifacts inside the run's `git worktree` / published snapshot:
     - Enforce strict CSP & `Content-Type` headers, prevent path traversal (`..`), and serve under sandboxed isolation (dedicated preview origin/subdomain if configured, or strict CSP + no credentials/same-origin access).
  2. Expose structured **Run Diff API** (`git diff <base_commit_sha>..HEAD` summary + per-file hunks, bounded cleanly for huge generated files via Spill-Store awareness).
  3. Implement **Approve & Merge / Reject & Discard** actions (`RUN-04` / `D-131`):
     - On Approve & Merge: verify target base branch cleanliness, cleanly merge/squash-or-ff the run branch (`shiftwork/run/<runId>`) into the target company branch, record the resulting commit SHA, and mark the run workspace merged/cleanable.
     - On Request Changes: keep the run branch/worktree addressable for follow-up revision runs.
- **Verification Focus:** Security tests for path traversal and strict sandbox headers; git merge conflict handling tests; end-to-end run -> verify -> preview -> merge test using a representative static HTML prompt.

</details>

<details>
<summary>Frontend Agent Guide — Split/Tabbed Live Preview (`iframe sandbox`) + Diff + Merge Controls (Non-Strict References)</summary>

> **Exploration Rule:** Inspect review panels, code diff components, and modal/drawer views in `ui/`. Check modern browser iframe sandbox best practices (no `allow-same-origin` combined with `allow-scripts`).

- **What to Implement:**
  1. Build a **Deliverable Review Workbench** on task/run review:
     - **Live Preview Tab:** `<iframe sandbox="allow-scripts">` (never combining `allow-scripts` and `allow-same-origin`!) with **Desktop / Mobile** viewport width toggles and a safe "Reload preview" button.
     - **Changes / Diff Tab:** Clean file tree + unified diff viewer showing what changed.
     - **Evidence Tab:** Headless browser screenshots + Evaluator scorecard.
  2. Wire explicit **Approve & Merge** and **Request Changes** controls with clear feedback on merge commit status or conflicts.
  3. Verify the review workbench itself cleanly on both desktop and mobile viewports (so the preview toggle doesn't break mobile layouts).

</details>

---

## Phase 3 Exit Criteria

- Running an illustrative user prompt such as *"Research and build Sam Altman's personal HTML portfolio site"* in Shiftwork produces real multi-file HTML/CSS/JS inside the company's isolated worktree without any hardcoded templates.
- The builder runs `verify_web_preview`, and a fresh-context Independent Evaluator verifies desktop/mobile screenshots and zero console/asset errors against frozen acceptance criteria.
- A human opens the Deliverable Review Workbench inside Shiftwork, interacts with the live HTML inside a strictly sandboxed preview frame, inspects the diff, and clicks **Approve & Merge** to commit the work cleanly onto the company's `main` branch.

---

## Phase 3 Coordination & Doubts

> **Workflow Rule:** Resolve every `OPEN` Phase 3 doubt here before closing Phase 3 or starting Phase 4. Mark resolved entries `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P3-D01 (Example)* | *Backend / Frontend* | *Frontend / Backend / Human* | *Preview iframe asset URL rewriting & merge conflict UX* | *TEMPLATE* |

<details>
<summary>How to Log & Resolve Phase 3 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P3-D01 — Short one-line summary of the question</summary>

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
<summary>Backend Agent — Phase 3 Implementation Summary (For Master Review)</summary>

### 1. Flyway Schema (`V22`) & Domain / Repository Layer
- Added [`V22__self_verification_evaluator_and_preview.sql`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/resources/db/migration/V22__self_verification_evaluator_and_preview.sql): `run_sprint_contracts`, `run_verifications`, `run_verification_artifacts`, `run_evaluations`, plus `verification_status`, `evaluation_status`, and `evaluation_rounds` on `task_runs`.
- Added [`VerificationModels.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/domain/src/main/java/com/shiftwork/domain/VerificationModels.java), [`VerificationRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/repository/VerificationRepository.java), and [`PostgresVerificationRepository.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/database/src/main/java/com/shiftwork/database/postgres/PostgresVerificationRepository.java), and updated [`DatabaseBoundaryTest.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java).

### 2. `verify_web_preview` MCP Tool & Headless Chromium CDP Runner
- Implemented [`web-preview-verifier.mjs`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/runner/src/web-preview-verifier.mjs) using Node's native `WebSocket` + loopback HTTP server against headless Chromium (`chrome-headless-shell` / Chrome) with zero external npm dependencies, detached process-group cleanup, desktop (`1440x900`) & mobile (`390x844`) viewport checks, console/page/asset/broken-image/overflow telemetry, and PNG screenshots.
- Wired `verify_web_preview` into [`shiftwork-mcp.mjs`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/runner/src/shiftwork-mcp.mjs), [`McpBridgeController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/mcp/McpBridgeController.java), [`McpBridgeService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/mcp/McpBridgeService.java), [`RunVerificationService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunVerificationService.java), and [`RunVerificationController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunVerificationController.java).

### 3. Frozen Sprint Contracts & Fresh-Context Independent Evaluator Loop
- Implemented [`IndependentEvaluatorService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/IndependentEvaluatorService.java) and wired it into [`ServerRunExecutor.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/ServerRunExecutor.java) + [`application.yml`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/resources/application.yml) (`shiftwork.evaluator.enabled`, `shiftwork.evaluator.max-rounds: 2`).

### 4. Sandboxed Live Preview, Run Diff API & Unified Approve & Merge
- Added `readRunFile(...)` snapshot reading in [`ExecutionWorkspaceManager.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/execution-workspace/src/main/java/com/shiftwork/workspace/ExecutionWorkspaceManager.java), [`GitExecutionWorkspaceManager.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/execution-workspace/src/main/java/com/shiftwork/workspace/GitExecutionWorkspaceManager.java), and [`CompanyWorkspaceService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/company/CompanyWorkspaceService.java).
- Added HMAC `previewToken` minting/verification and sandboxed serving (`POST .../preview-session`, `GET /api/preview/runs/{runId}/t/{token}/**`, `GET .../diff`) in [`CapabilityTokenService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/security/CapabilityTokenService.java), [`RunPreviewService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunPreviewService.java), [`RunPreviewController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/run/RunPreviewController.java), and [`AuthSecurityConfiguration.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/auth/AuthSecurityConfiguration.java).
- Added unified `POST .../approve-and-merge` and `POST .../request-changes` in [`TaskWorkProductService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskWorkProductService.java), [`TaskService.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskService.java), and [`TaskController.java`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/backend/control-plane/src/main/java/com/shiftwork/task/TaskController.java).

### 5. Verification
- Runner tests (`npm --prefix runner test`): `20/20` passed (`0` failures, `0` skips), including real headless Chromium `verify_web_preview` broken & clean responsive fixture tests.
- Backend unit & ArchUnit (`./gradlew test --rerun-tasks`): passed cleanly.
- Backend Phase 3 PostgreSQL integration (`Phase3VerificationEvaluatorAndPreviewIntegrationTest`): passed (`1/1`), plus Phase 1 & Phase 2 regression integration tests (`Phase1WorkspaceAndSandboxIntegrationTest`, `Phase2AcpMcpAndSpillIntegrationTest`, `Phase2ServerAcpEndToEndIntegrationTest`): all passed (`3/3` suites).

</details>

<details>
<summary>Frontend Agent — Phase 3 Implementation Summary (For Master Review)</summary>

### Work delivered

- **Review entry points.** Added **Review deliverable** to a task's managed Git branch in [TaskWorkProductsPanel.tsx](../../ui/src/TaskWorkProductsPanel.tsx) and to completed managed runs in [TaskDialogs.tsx](../../ui/src/TaskDialogs.tsx). Both open the same [workbench](../../ui/src/DeliverableReview.tsx) with the selected company, task, and run.
- **Live preview.** The authenticated session endpoint issues an expiring capability URL. The workbench checks that the URL targets the selected run, then loads it in an iframe with `sandbox="allow-scripts"` and `referrerPolicy="no-referrer"`. The user's Supabase bearer token stays on the session API request. Desktop and Mobile change the frame width. Reload creates a fresh session, and expiry removes the frame until the user reloads.
- **Changes.** Reused the work-product diff endpoint so the patch belongs to the exact branch product under review. The view shows file paths, additions and deletions, the commit range, and the bounded unified diff. It renders the patch as text inside a scrollable region so long lines stay within the workbench.
- **Evidence.** [DeliverableEvidence.tsx](../../ui/src/DeliverableEvidence.tsx) loads the verification summary on demand. It shows the server's verification status, per-viewport verdicts, and error counts. Screenshot thumbnails expand into a dialog and use authenticated PNG reads with an 8 MiB cap per image. The frozen acceptance checklist, evaluator verdicts, and finding titles stay visible, with criterion evidence and reproduction steps available on expansion.
- **Review actions.** [api.ts](../../ui/src/api.ts) connects **Approve & Merge** and **Request changes** to the dedicated task endpoints. Merge submits the selected work-product ID, reviewed commit SHA, and run contract version. The UI shows the merge commit or actionable conflict and stale-state feedback. I passed `markTaskDone: false` to keep marking the task Done explicit in the existing task workflow. Change requests submit the reviewer's note and leave the branch available for revision.

### Verification and remaining checks

- The TypeScript and Vite production build passed. All 127 Vitest tests passed with `npm --prefix ui test -- --maxWorkers=2` after the initial parallel run timed out.
- Chrome fixtures at `1440×900`, `390×844`, and `320×740` covered both entry points, interactive preview and relative CSS, viewport switching and session renewal, diff inspection, authenticated screenshot expansion, evaluator rounds, change requests, and merge conflict and success feedback. The fixture initially injected its sign-in setup into the preview frame, where Chrome denied access to local storage. Restricting that setup to the top-level app let the fixture exercise the preview with the sandbox intact.
- Backend reports a passing Phase 3 PostgreSQL integration test. Frontend sign-off still needs a signed-in browser run against Spring Boot that produces verification evidence, renders the published app, and merges the inspected commit. That pass should also confirm framing headers and the behavior of root-relative assets in built apps.

</details>
