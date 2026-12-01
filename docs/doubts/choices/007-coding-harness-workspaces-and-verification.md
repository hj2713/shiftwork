# Choice 007: Long-Living Agent Harness, Managed Git Workspaces, Universal ACP, and Independent Verification

- Date: 2026-12-01 (updated with full architectural rationale & collapsible Q&A log)
- Status: Adopted (`D-130`, `D-131`, `D-132`, `D-133`)
- Execution Blueprint: [`tracker/agent-coding-harness-roadmap.md`](../../../tracker/agent-coding-harness-roadmap.md) · [`tracker/agent harness/`](../../../tracker/agent%20harness/)
- Related Decisions & Requirements: `D-122`, `D-124`, `D-128`, `D-129`, `D-130`, `D-131`, `D-132`, `D-133` | `ORG-01`..`ORG-04`, `RUN-01`..`RUN-07`, `EXT-01`, `EXT-05`, `EXT-07`, `EXT-08`

---

## Executive Summary of Final Choices

1. **Identity vs. Workspaces (`D-130`):** Keep Google Sign-In (`D-122`) strictly for identity; automatically provision a Shiftwork-managed Git workspace (`git init -b main`) per company locally first (with cloud snapshot sync later via `StorageService`) and keep GitHub repository linking **opt-in via a GitHub App (`EXT-01`)**.
2. **Monorepo & Isolation (`D-131`):** Keep the harness inside this Shiftwork monorepo (`execution-workspace`, `control-plane`, `runner/`). Isolate parallel runs via **ephemeral per-run `git worktree` slots** with bounded local concurrency (`RUN-05`) and strict `0o700` per-run credential sandboxes + DB-locked OAuth refreshes.
3. **Universal ACP + `shiftwork-mcp` + Shiftwork Long-Living Harness (`D-132`):** Use **ACP (Agent Client Protocol)** (`codex-acp` / `app-server`, `claude-agent-acp`, `agy acp`, and extensible to `hermes acp`, `openclaw acp`, `opencode acp`, Grok Build) for **both API keys and local subscriptions** alongside `shiftwork-mcp`, wrapped inside Shiftwork's DeepSeek + Frontier-inspired **Long-Living Harness** (Persistent Router vs. Workers, 2-stage Event Filter, Thread Subscriptions, Spill-Store, Reference Graph, Initializer, Speculative Execution, Full-Duplex `start()/stop()`, 3-Tier Memory + Proactive Recall + `SKILL.md` + Dreaming, Neutral `git write-tree` Checkpoints, and Independent Progress Watchdog).
4. **Browser Verification, Independent Evaluator & Preview (`D-133`):** Require headless real-browser checks (`verify_web_preview`) plus a **fresh-context Independent Evaluator** against a **Frozen Sprint Contract**, and render HTML/web deliverables inside a strictly isolated `<iframe sandbox="allow-scripts">` alongside diffs and Approve & Merge controls.

---

## Complete Q&A, Doubts & Architectural Discussions (Expand Each Line for Full Rationale)

### A. Onboarding, Git Workspaces & Repository Ownership (`D-130`, `D-131`)

<details>
<summary>[DECIDED] Should onboarding ask users to sign in with GitHub and request repo-creation access instead of Google Sign-In?</summary>

- **Options Considered:**
  1. Switch onboarding to GitHub Sign-In and request repo creation scopes upfront so Shiftwork can create repos under the user's GitHub account.
  2. Create Shiftwork-owned GitHub repos on Shiftwork's org account for every customer company.
  3. Keep Google Sign-In (`D-122`) strictly for identity, auto-create a Shiftwork-managed Git repository locally first (`StorageService` / company folder -> cloud object/bundle sync later), and make GitHub integration an opt-in company setting (`EXT-01`).
- **Decision & Why:** **Option 3.** Demanding GitHub repo edit/creation permissions before a first-time user even sees value causes heavy onboarding drop-off, and non-technical founders may not want GitHub setup at step 1. Storing all customer company code inside one platform GitHub org also introduces multi-tenant governance/rate-limit complexity. Managed local-first Git gives instant commits, branches, worktrees, diffs, and rollbacks on day one, while an opt-in **GitHub App** lets teams connect external repos and PR workflows cleanly in Phase 5.

</details>

<details>
<summary>[DECIDED] Should the coding harness live in a separate repository or inside this Shiftwork monorepo, and use 1 container per agent or ephemeral worktrees?</summary>

- **Options Considered:**
  1. Separate harness repo communicating over external HTTP/webhooks + 1 persistent Docker container per agent.
  2. Shiftwork monorepo (`backend/execution-workspace` + `backend/control-plane` + `runner/`) using **ephemeral per-run `git worktree` slots** with bounded local concurrency (`RUN-05`) locally, decoupling to ephemeral cloud sandboxes in Phase 5.
- **Decision & Why:** **Option 2.** Keeping the harness in the monorepo prevents schema/DTO drift across `RunnerProtocol`, `TaskRunRepository`, and `RunStreamService`. Per-run `git worktree` checkouts share the company Git object store in milliseconds, guarantee deterministic per-task isolation without persistent container bloat or cross-task stale file leakage, and respect laptop/host limits via bounded concurrency slots.

</details>

---

### B. Subscriptions vs. API Keys, Pi Agent vs. Codex vs. Rust vs. Paperclip vs. Universal ACP (`D-132`)

<details>
<summary>[DECIDED] Why not Pi Agent for API keys + CLI streaming for subscriptions, or a full Rust / codex-rs fork?</summary>

- **Approaches Evaluated:**
  1. **Dual Engine (`pi-agent-core` TS loop for API keys + raw CLI parsing for subscriptions):** Gives high TS hackability, session trees, and tight prompt/context control (`Pi`), while Codex CLI excels in out-of-the-box sandboxing, token efficiency per task, autonomy, and team completeness (`Codex`). **Why rejected as primary path:** Running two completely different agent loops splits intelligence and tool ergonomics between API-key users and subscription users, causing constant parity drift and requiring Shiftwork to re-implement vendor loop improvements manually. *(Note: lightweight bespoke TS loops remain easy to bridge via ACP later if ever needed for niche utilities.)*
  2. **Rust / `codex-rs` Fork:** **Why rejected:** Shiftwork's multi-tenant control plane (companies, org hierarchy, budgets, approvals, `D-129` capability tokens, Flyway + jOOQ Postgres) already runs cleanly in Spring Boot. Rewriting or forking `codex-rs` locks Shiftwork to OpenAI's runtime and makes Anthropic Claude / Google Antigravity / Hermes subscription routing awkward.
  3. **Raw CLI Flag Scraping (early Paperclip pattern):** Spawning `claude`, `codex`, `gemini` with hardcoded vendor flags and parsing custom JSONL formats per binary. **Why superseded:** Fragile across CLI updates and lacks unified permission callbacks, MCP plumbing, or standard session resume—industry ecosystems are converging on ACP for this exact reason.
  4. **Universal ACP + `shiftwork-mcp` + Shiftwork Long-Living Harness (ADOPTED):** Speak **ACP (Agent Client Protocol)** to drive `@agentclientprotocol/codex-acp` (or `codex app-server`), `@agentclientprotocol/claude-agent-acp`, `agy acp` / `gemini --acp`, and future ACP engines (`hermes acp`, `openclaw acp`, `opencode acp`, Grok Build) for **BOTH API keys and subscriptions**.
- **Decision & Why:** Native vendor engines receive upstream improvements automatically, API-key and subscription modes share **zero behavioral drift**, consumer subscriptions respect provider policies on the local runner, and Shiftwork focuses its engineering on the durable **outer harness** instead of reinventing a fragile inner agent loop.

</details>

<details>
<summary>[DECIDED] Don't consumer subscriptions call vendor LLM APIs internally anyway—so why can't Claude/Google subscriptions run from Shiftwork's cloud?</summary>

- **Mechanics & Policy Check (Verified):** Even though CLI tools talk to vendor HTTP/streaming backends under the hood, their OAuth/consumer plan tokens carry strict license boundaries and client checks (`docs/guides/AI-CONNECTIONS.md`):
  - **OpenAI / Codex:** Offers both API keys (`OPENAI_API_KEY` / `CODEX_API_KEY`) and **OpenAI SIWC (`CLOUD_SIWC_OAUTH`)** for approved hosted apps, plus local `$CODEX_HOME/auth.json` on paired devices.
  - **Anthropic Claude:** Consumer Claude.ai / Claude Code OAuth prohibits third-party cloud apps from proxying consumer subscription credentials on hosted servers; API keys (`ANTHROPIC_API_KEY`) work anywhere, while consumer OAuth runs strictly on the user's paired local device via `@agentclientprotocol/claude-agent-acp` (`CLAUDE_CODE_OAUTH_TOKEN` / local login).
  - **Google Antigravity / Gemini:** Consumer Antigravity/Google AI plans restrict third-party cloud wrapping (`AI-CONNECTIONS.md`); Gemini API keys (`GEMINI_API_KEY`) work anywhere, while local Antigravity/Gemini CLI OAuth runs strictly on the user's paired local device (`agy acp` / `gemini --acp`).
- **Operational Safeguard:** Shiftwork preserves this distinction cleanly—the **same ACP adapter code** routes consumer subscription runs strictly to the user's paired local `runner/`, while API keys and approved SIWC run locally OR in Phase 5 cloud sandboxes.

</details>

<details>
<summary>[DECIDED] How does Paperclip handle CLIs, long sessions, and tokens—and what critical ACP auth & runtime traps must Shiftwork guard against?</summary>

- **How Paperclip Works (Baseline Reference):** Spawns local vendor CLI binaries per heartbeat/task using structured stream flags, stores vendor session IDs for `--resume`, parses stdout line-by-line to accumulate token/cost events, and enforces max turns/timeouts—and is progressively adopting ACP-capable adapters.
- **Verified ACP Traps Shiftwork Must Solve Explicitly:**
  1. **Ambient Auth Leakage (CRITICAL):** Official ACP adapters (`claude-agent-acp`, `codex-acp`, `agy acp`) check cached host login directories (`~/.claude`, `~/.codex`, `~/.config`) **before** environment API keys! Therefore Shiftwork MUST launch every subprocess inside an isolated `0o700` per-run `HOME` / `XDG_CONFIG_HOME` / `CODEX_HOME`, scrub all inherited ambient auth env vars, and inject only that run's authorized key or isolated token cache.
  2. **Rotating OAuth Refresh Races:** Parallel runs using the same rotating OAuth refresh token can invalidate each other unless serialized behind PostgreSQL row locks (`SELECT ... FOR UPDATE`) + token generation counters.
  3. **Log Truncation & Backpressure:** ACP v1 `terminal/output` truncates via `outputByteLimit`, and `stdio` lacks application-layer backpressure. Solved via **Spill-Store** (`>4 KB` outputs spilled to `StorageService` with compact summaries + `shiftwork_spill_read`).
  4. **History Replay Overhead (`session/load` vs. `session/resume`):** Prefer stabilized `session/resume` + Shiftwork neutral Git checkpoints over replaying full transcript history via `session/load`.
  5. **Process Cleanup & Env Limits:** Spawn in detached process groups (`PGID`) so cancels kill entire build trees; send prompts over ACP JSON-RPC stdio (never huge CLI argv strings hitting `E2BIG`).

</details>

<details>
<summary>[DECIDED] If ACP connects Shiftwork to coding agents, why do we ALSO need `shiftwork-mcp`?</summary>

- **Short Answer:** **ACP** and **MCP** solve completely different halves of the pipe:
  - **ACP (Host <-> Agent Harness over JSON-RPC stdio, not gRPC):** Standardizes prompts, streaming deltas, file edits, terminal commands, permission callbacks, and session resume between Shiftwork and any agent (`codex-acp`, `claude-agent-acp`, `agy acp`, `hermes acp`).
  - **MCP (`shiftwork-mcp` passed into ACP `session/new`):** Standardizes **Shiftwork's own tools** so every vendor agent gets identical access to `verify_web_preview`, `shiftwork_spill_read`, `shiftwork_create_subtask`, `shiftwork_request_approval`, `shiftwork_publish_artifact`, and capability-token-scoped personal tools (`D-129` Gmail read-only), without Shiftwork maintaining separate tool integrations per vendor.

</details>

---

### C. DeepSeek Harness (`dsh`) + Frontier Lab Architecture (`D-132`, `D-133`)

<details>
<summary>[DECIDED] Are we adopting DeepSeek Harness as-is, or building Shiftwork's own harness combining DeepSeek + Frontier research?</summary>

- **Decision:** Build **Shiftwork's own Long-Living Harness** in this repo (wrapping Universal ACP + `shiftwork-mcp`), adopting all proven structural patterns from the DeepSeek Super-Agent/Harness architecture (`01`–`13`) **AND** adding 4 capabilities that DeepSeek's blueprint leaves open:
  - **Adopted from DeepSeek Super-Agent / Harness:**
    - Persistent lightweight **Router** vs. isolated **Worktree Workers**
    - **2-Stage Event Filter** (deterministic zero-LLM code rules -> lightweight semantic classifier)
    - **Thread Subscriptions** fast-path wakeups bypassing redundant triage
    - **Inline + Spill Context Store** for 100 MB+ outputs (`StorageService`)
    - **Reference Graph** (`entity_links` logical joins in Postgres—avoiding premature vector DB infrastructure)
    - **Read-Only Speculative Execution** while waiting on human confirmation
    - **Full-Duplex Async (`start()` / `stop()`)** live mid-run steering & graceful cancel
    - **Multi-Channel Output Adaptation** + **Compute/State/Env Decoupling**
    - **Independent Watchdog** (checking progress/loops/goal drift, not merely OS PID liveness)
  - **Added from 2025–2026 Frontier Lab & Academic Research:**
    1. **Anthropic Initializer (`feature_list.json` + `init.sh`, Nov 2025):** Structured incremental milestones + reproducible check scripts across multi-hour runs.
    2. **Planner-Generator-Evaluator + Frozen Sprint Contracts (Anthropic Mar 2026, Google VeriHarness `2610.00972`, Opera `2609.33987`):** Separate fresh-context Evaluator verifying deliverables against locked acceptance rules to kill self-grading bias.
    3. **3-Tier Memory + Proactive Recall + Skill Synthesis + Dreaming (Google `2607.08716`, MemGPT/Letta `2504.13171`, Nous Hermes `SKILL.md`, OpenAI `AGENTS.md` Doc-Gardening):** Core/Episodic/Archival memory, tail-appended mid-stream recall, reusable `SKILL.md` playbooks, and offline consolidation.
    4. **Prompt Prefix-Cache Discipline, Context Rot Defense, SWE-agent ACI & Substrate Independence (OpenAI Codex Loop Jan 2026, Chroma 2025, `arXiv:2609.00546`):** Immutable prompt prefixes for cache hit rates + neutral `git write-tree` checkpoints enabling seamless cross-engine resume if quota expires.

</details>

<details>
<summary>[DECIDED] How does verification & UI review work (`D-133`), and is "Sam Altman's portfolio" a built-in feature?</summary>

- **Verification Stack (`D-133`):** Agents cannot complete web/app deliverables solely by saving files. Both builder workers and the fresh-context Independent Evaluator call `verify_web_preview` (headless Chromium/Playwright) at desktop (`1440x900`) and mobile (`390x844`) viewports, enforcing zero console/page errors, valid assets, layout checks, and screenshot evidence.
- **Human Review UI:** Rendered inside a strictly isolated `<iframe sandbox="allow-scripts">` (never sharing `allow-same-origin` cookies/storage with Shiftwork, enforced with strict CSP & traversal guards) beside unified diffs and Approve & Merge / Request Changes controls.
- **Portfolio Clarification:** Prompts like *"Research and build Sam Altman's personal HTML portfolio site"* are strictly **illustrative user test prompts** for Phase 3 acceptance testing—**never** build hardcoded templates or portfolio-specific shortcuts.

</details>

<details>
<summary>[DECIDED] How should agents be organized during implementation, and how are phase doubts tracked?</summary>

- **Agent Split:** Use **1 Backend Agent** (`backend/**` + `runner/**` + Flyway `V14+`) and **1 Frontend Agent** (`ui/**`) per phase—do **not** split Backend into parallel `backend1`/`backend2` sub-agents so Flyway migrations and runner wire protocols stay conflict-free.
- **Per-Phase Gate:** Each phase doc in [`tracker/agent harness/`](../../../tracker/agent%20harness/) keeps plain-English bullets upfront, puts separate non-strict `Backend Agent Guide` and `Frontend Agent Guide` `<details>` sections under each feature, and ends with its own collapsible **Coordination & Doubts** tracker (`OPEN` -> `ANSWERED` -> `COMPLETED`) resolved before starting the next phase.

</details>
