# Phase 2: Universal ACP Runtime, `shiftwork-mcp` & Large-Output Spill-Store

- **Master Overview:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md)
- **Previous Phase:** [`phase-1-managed-git-workspace.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-1-managed-git-workspace.md)
- **Next Phase:** [`phase-3-self-verification-evaluator-and-preview.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-3-self-verification-evaluator-and-preview.md)
- **Decisions & Requirements:** `D-124`, `D-129`, `D-132` | `RUN-03`, `RUN-04`, `RUN-06`, `RUN-07`, `EXT-05`, `EXT-07`, `EXT-08`

---

## Goal of Phase 2

Replace fragile bespoke loops and vendor-specific CLI parsing with **one Universal ACP (Agent Client Protocol) client** inside Shiftwork's harness so **both API keys and provider subscriptions** execute on native Codex, Claude Code, Antigravity/Gemini (and future ACP agents like Hermes or OpenClaw), share identical Shiftwork company tools through **`shiftwork-mcp`**, stream structured steps live, and offload massive tool outputs (100 MB+ builds/logs) into a **Spill-Store** without crashing or rotting the AI's context window.

---

## Feature 2.1: Universal ACP Host Engine (Subscriptions + API Keys) & Hygiene Guards

- **What users get:** Users choose Codex, Claude, Antigravity/Gemini (or compatible future agents) using either their subscription or an API key, and get identical Shiftwork autonomy, permissions, streaming progress, and session recovery—no "weak agent for API keys vs. strong agent for subscriptions" gap.
- **Why this design:** Maintaining a separate TypeScript loop (e.g., Pi Agent) for API keys while streaming vendor CLIs for subscriptions creates prompt/behavior divergence and double maintenance. Speaking **ACP** natively across all vendor runtimes gives Shiftwork best-in-class coding agents everywhere, keeps local consumer subscriptions compliant on the user's paired runner, and makes future engines plug-and-play.

<details>
<summary>Backend Agent Guide — ACP Client Host, Runtime Routing, Session Resume & Process Hygiene (Non-Strict References)</summary>

> **Exploration Rule:** Explore `runner/src/` (`worker.mjs`, `providers.mjs`), `backend/agent-adapter/`, `backend/control-plane/` (`RunService`, `ServerRunExecutor`, `RunDispatcher`, `RunStreamService`), `backend/domain/` (`RuntimeCapabilities`, `AgentSettings`, `RunnerProtocol`), and upstream ACP SDK/specs (`@agentclientprotocol/sdk`, `@agentclientprotocol/codex-acp`, `@agentclientprotocol/claude-agent-acp`, `agy acp` / `gemini --acp`).

- **What to Implement:**
  1. **Unified ACP Host Client (in `runner/` and server execution path where applicable):** Spawn the configured ACP agent inside Phase 1's isolated `git worktree` and `0o700` credential sandbox:
     - Codex (`@agentclientprotocol/codex-acp` or `codex app-server`): wire `CODEX_API_KEY` / `OPENAI_API_KEY` for API-key runs, or isolated `$CODEX_HOME/auth.json` for ChatGPT/SIWC subscriptions.
     - Claude (`@agentclientprotocol/claude-agent-acp`): wire `ANTHROPIC_API_KEY` for API keys, or isolated local Claude Code OAuth on the paired local runner.
     - Antigravity / Gemini (`agy acp` / `gemini --acp`): wire `GEMINI_API_KEY` for API keys, or isolated local Google OAuth on the paired local runner.
     - Keep adapter registration data-driven/extensible so future ACP targets (`hermes acp`, `openclaw acp`, `opencode acp`) drop cleanly into the same registry.
  2. **Provider ToS Guardrails:** Enforce routing checks so consumer Claude/Antigravity OAuth runs only target paired local runners (`AI-CONNECTIONS.md`), while API keys and OpenAI SIWC can run locally or server-side.
  3. **Process-Group & Payload Safety:** Spawn child processes in detached process groups (`PGID`) so timeout/cancellation terminates entire build/test subtrees without orphaned processes; never pass huge prompts on CLI argv (`E2BIG`)—stream cleanly over ACP JSON-RPC stdio; enforce prompt **prefix-cache discipline** (keep system rules & immutable prefix static; append volatile workspace updates at the end).
  4. **Session Continuity (`session/resume` + Git Checkpoints):** Prefer ACP `session/resume` over heavy `session/load` replay where supported, combined with lightweight Git tree checkpoints so runs survive runner restarts cleanly.
- **Verification Focus:** Adapter contract tests across mocked/real ACP stdio streams verifying init -> prompt -> tool permission callbacks -> incremental event mapping -> clean PGID cancel, plus provider routing ToS guard tests.

</details>

<details>
<summary>Frontend Agent Guide — Unified Runtime Selector & ACP Execution Status (Non-Strict References)</summary>

> **Exploration Rule:** Inspect agent settings, runtime selector controls, and run streaming UI in `ui/`.

- **What to Implement:**
  1. Unify agent runtime selection UX so users pick provider/engine + auth connection (API key vs. paired local subscription) cleanly without confusing technical differences like "TS Core vs. Raw CLI".
  2. Show live run lifecycle states cleanly (*Connecting runtime*, *Thinking*, *Editing workspace*, *Running command*, *Awaiting approval*, *Resuming session*).
  3. Surface clear remediation cards when a paired local runner is offline for a local-subscription agent.

</details>

---

## Feature 2.2: `shiftwork-mcp` Bridge & Capability-Scoped Tool Governance

- **What users get:** No matter which coding agent a user runs, the agent automatically understands Shiftwork company context: it can report structured progress, update subtasks, request human approval before risky actions, and safely call personal tools (like scoped Gmail read-only via existing Phase 2 tokens) under Shiftwork's permissions.
- **Why this design:** ACP standardizes the chat/file/terminal channel, **not** Shiftwork's business tools. Delivering company tools through one standard **MCP server (`shiftwork-mcp`)** attached to every ACP session keeps Shiftwork's governance, capability bitmasks (`D-129`), and audit trail unified across every vendor without re-writing custom tool schemas per agent.

<details>
<summary>Backend Agent Guide — `shiftwork-mcp` Server & Capability-Verified Tool Calls (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `backend/tool-adapter/`, `backend/control-plane/` capability token & approval services (`D-129`), `AgentRuntimeAdapter.ToolPermission`, and `runner/src/`.

- **What to Implement:**
  1. Stand up `shiftwork-mcp` (invocable as a scoped stdio MCP bridge passed into ACP `session/new` / `mcpServers` config, backed by authenticated control-plane tool endpoints + short-lived HMAC capability tokens).
  2. Expose essential governed Shiftwork tools first:
     - `shiftwork_task_status` / `shiftwork_create_subtask`
     - `shiftwork_request_approval` (pauses run cleanly until human approves/rejects)
     - `shiftwork_publish_artifact`
     - `shiftwork_spill_read` (covered in Feature 2.3)
     - Existing capability-scoped personal tools (e.g., Gmail read-only where `(company_id, owner_user_id, agent_id)` grant permits it, enforcing `D-129` bitmask).
  3. Intercept ACP `session/request_permission` callbacks inside Shiftwork's permission policy: auto-allow safe workspace-scoped operations permitted by the agent's policy, block unsafe host escape paths outside the assigned `git worktree`, and route sensitive operations through Shiftwork approval gates.
- **Verification Focus:** End-to-end tool call tests verifying capability-denied calls fail deterministically, worktree path escape attempts are rejected, and approval-gated calls pause and resume cleanly.

</details>

<details>
<summary>Frontend Agent Guide — Approval Cards & Scoped Tool Activity (Non-Strict References)</summary>

> **Exploration Rule:** Check live run trace, tool call badges, and approval UI in `ui/`.

- **What to Implement:**
  1. Render Shiftwork MCP tool invocations clearly in the run timeline (distinguishing workspace actions, Shiftwork governance actions, approval requests, and connected personal tool reads).
  2. When a run triggers `shiftwork_request_approval` or an ACP permission escalation, show an immediate inline Approve / Reject card with the plain-English action summary and consequences.

</details>

---

## Feature 2.3: Large-Output Spill-Store & Normalized Live Event Stream

- **What users get:** Long test suites, build logs, or multi-megabyte scrapes never blow up agent memory, freeze the browser tab, or truncate silently—the agent receives a crisp summary with exact search/slice access to the full log, and users can inspect full outputs on demand.
- **Why this design:** ACP terminal output caps bytes cleanly via `outputByteLimit`, raw `stdio` lacks backpressure, and storing 100 MB traces directly in database event rows or model prompts causes "Context Rot" and DB lag. Offloading oversized outputs to Shiftwork's storage layer (inspired by DeepSeek Harness Spill-Store) preserves every byte while keeping prompts and live UI snappy.

<details>
<summary>Backend Agent Guide — Spill-Store Pipeline, Compact Summaries & Lean Run Events (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `StorageService` / `LocalDiskStorageService`, `PostgresTaskRunRepository`, `RunStreamController`, `RunStreamService`, and `RunService`.

- **What to Implement:**
  1. Add a **Spill-Store threshold filter** (e.g., inline cap around `4 KB` / configurable line threshold) in the harness event/tool-output pipeline:
     - Small outputs stay inline for fast reading.
     - Oversized stdout/stderr/file-search payloads stream directly to company/run storage objects via `StorageService` (with `spill_id`, `byte_size`, `line_count`, head/tail preview, and SHA/content hash), returning a concise bounded summary + `spill_id` locator to the ACP agent.
  2. Provide `shiftwork_spill_read` (offset/line-range + regex/grep filtering, bounded slice size) inside `shiftwork-mcp` so the agent inspects only the relevant error lines when needed (SWE-agent ACI principle).
  3. Normalize ACP `session/update` notifications into Shiftwork's `RunStreamService` SSE/DB events so `run_events` stays compact and queryable without multi-megabyte JSON blobs.
  4. Expose an authenticated backend endpoint to fetch paged/chunked spill artifacts for the UI inspector.
- **Verification Focus:** Stress test feeding >10 MB noisy stdout through a tool run; verify Postgres `run_events` stays bounded, the returned model summary stays under cap, and `shiftwork_spill_read` retrieves targeted middle/tail line ranges accurately.

</details>

<details>
<summary>Frontend Agent Guide — Scannable Step Timeline & On-Demand Log Drawer (Non-Strict References)</summary>

> **Exploration Rule:** Check run detail timeline, virtualized/scrollable log drawers, and SSE event consumers in `ui/`.

- **What to Implement:**
  1. Group noisy raw ACP chunks into clean, scannable step cards (Thinking / Planning / File Edits / Commands / Tool Calls) instead of dumping walls of unreadable JSON.
  2. When a step has spilled large output, show the compact summary inline with a **"View full log (X MB)"** action that lazy-loads chunks on demand so the browser never freezes on 100 MB traces.

</details>

---

## Phase 2 Exit Criteria

- A user can execute a coding task in Shiftwork using both an API-key configuration and a local paired subscription via the exact same ACP + `shiftwork-mcp` path.
- Worktree escape attempts or unauthorized MCP tool calls are blocked deterministically.
- A simulated noisy build producing >10 MB of terminal output spills cleanly to storage while the UI stays smooth and the agent can inspect exact error lines via `shiftwork_spill_read`.

---

## Phase 2 Coordination & Doubts

> **Workflow Rule:** Resolve every `OPEN` Phase 2 doubt here before closing Phase 2 or advancing to Phase 3. Mark resolved entries `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P2-D01 (Example)* | *Backend / Frontend* | *Frontend / Backend / Human* | *Normalized ACP event schema & spill log paging endpoint* | *TEMPLATE* |

<details>
<summary>How to Log & Resolve Phase 2 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P2-D01 — Short one-line summary of the question</summary>

- **Raised By:** Backend Agent / Frontend Agent
- **Ask Whom:** Frontend Agent / Backend Agent / Human
- **Context:** Brief description of the interface or UX ambiguity.
- **Question:** Exact decision or schema detail needed.
- **Answer:** *(Filled by the asked party)*
- **Resolution Verified:** *(Filled when marked COMPLETED)*

</details>
```

</details>
