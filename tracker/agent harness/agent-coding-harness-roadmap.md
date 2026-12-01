# Shiftwork Long-Living Agent Harness Roadmap

- **Status:** Approved Blueprint (Ready for Phase-by-Phase Execution)
- **Architecture:** Shiftwork Long-Living Harness + Universal ACP + `shiftwork-mcp` + Independent Verification
- **Phase Plans Directory:** [`tracker/agent harness/`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/)
- **Decision Record:** `D-130`, `D-131`, `D-132`, `D-133`

---

## 1. Plain-English Overview: What We Are Building & Why

Shiftwork needs AI employees that do far more than reply in chat: they must be able to plan complex work, build real software and websites inside isolated project workspaces, check their own visual and functional output in a real browser before claiming success, coordinate with teammates over hours-long projects, and run smoothly whether a user connects a **provider subscription** (ChatGPT/Codex, Claude, Antigravity/Gemini) or an **API key**.

This roadmap splits that capability into **five incremental phases**. Every phase leaves the product cleanly usable and verifiable on its own:

1. **Phase 1 — Managed Company Workspaces & Credential Sandboxing:** Every Shiftwork company automatically gets its own local Git-backed project workspace right after sign-up—while keeping Google Sign-In strictly for identity, never forcing scary GitHub permissions upfront. Each agent run works on its own isolated copy so teammates never overwrite each other, with strict credential isolation so one user or agent never leaks tokens to another.
2. **Phase 2 — Universal Agent Runtime (ACP) + Large-Output Spill-Store:** Instead of building separate brains for API keys vs. subscriptions, Shiftwork speaks one open standard—**ACP (Agent Client Protocol)**—to drive native coding agents (Codex, Claude Code, Antigravity, and future agents like Hermes or OpenClaw) alongside a unified **Shiftwork Tool Bridge (`shiftwork-mcp`)**. Massive logs (100 MB+ builds/traces) are offloaded cleanly to storage so neither the AI's context window nor the database chokes.
3. **Phase 3 — Self-Verification, Independent Evaluator & Live HTML Preview:** An agent never gets to mark web or app work "done" just because it wrote files. A dedicated **fresh-context Evaluator** inspects the deliverable against agreed acceptance rules inside a real headless browser, and humans review the **live sandboxed preview**, git diff, and approval controls right inside Shiftwork.
4. **Phase 4 — Super-Agent Router, Thread Subscriptions & Full-Duplex Coordination:** Separates a fast, always-awake **Company Router** from heavy isolated **Execution Workers**. Workers initialize structured multi-hour plans, subscribe to conversation threads, run read-only research speculatively while waiting on confirmations, and accept live mid-flight guidance or cancellation without losing state.
5. **Phase 5 — Long-Term Memory, Dreaming, Watchdog & Cloud Sandboxes:** Adds cross-task company memory, automatic skill creation from hard-won successes, background "Dreaming" memory cleanup, an independent **Progress Watchdog** that catches stalled or looping agents, seamless mid-task cross-engine recovery if quota runs out, and optional cloud containers + GitHub linking.

> **Note on Example Test Prompts:** Throughout Phase 3, *"build Sam Altman's personal HTML portfolio"* is cited strictly as an **illustrative user test prompt** to verify end-to-end creation, browser testing, and live preview. Shiftwork must stay 100% general-purpose—do **not** hardcode templates, layouts, or shortcuts for any portfolio example.

---

## 2. How We Arrived at This Architecture (Context for Human & Agents)

Before settling on this design, we evaluated five architectures against Shiftwork's goals (multi-provider subscriptions + API keys, hours-long reliability, strong coding intelligence, zero prompt parity drift, and clean future extensibility):

| Option Evaluated | Core Idea | Why Kept / Rejected |
| :--- | :--- | :--- |
| **1. Embedded TypeScript Loop (`pi-agent-core`) for API Keys + Raw CLI for Subscriptions** | Run an open-source TS tool loop in Shiftwork for API keys, and scrape CLI stdout for subscriptions. | **Rejected as primary path:** Two completely different agent loops create behavioral drift between API keys and subscriptions, and Shiftwork would have to constantly re-invent tool/compaction improvements that Codex/Claude/Gemini ship natively. *(Lightweight custom scripts can still plug in via ACP later if ever needed.)* |
| **2. Full Rust Rewrite / `codex-rs` Fork** | Rewrite the runner around OpenAI's open-source Rust Codex harness. | **Rejected:** Shiftwork already owns multi-tenant governance, approvals, and OAuth isolation in Spring Boot + Postgres. Forking `codex-rs` couples the product to OpenAI's codebase and makes Anthropic Claude / Google Antigravity / Hermes subscription routing awkward. |
| **3. Paperclip Raw CLI Flag Scraping** | Spawn `claude`, `codex`, `gemini` via vendor-specific CLI flags and parse ad-hoc JSONL stdout formats per binary. | **Superseded by ACP:** Fragile across vendor CLI updates and lacks standard permission callbacks, MCP plumbing, or clean session resume—in fact, newer agent ecosystems are rapidly standardizing on ACP for exactly these reasons. |
| **4. DeepSeek Super-Agent / Harness (`dsh`) Pattern Alone** | Build a bespoke loop with Router/Workers, 2-stage Event Filter, Spill-Store, Reference Graph, Speculative Execution, Full-Duplex `start/stop`, and Independent Watchdog. | **Adopted for the Outer Harness, NOT re-inventing the Inner Coding Loop:** DeepSeek's architecture solves multi-hour orchestration, 100 MB+ outputs, and async coordination—things raw single-session protocols completely lack. |
| **5. Shiftwork Long-Living Harness + Universal ACP + `shiftwork-mcp` + Frontier Lab Verification (CHOSEN)** | Use **Universal ACP** (`codex-acp`, `claude-agent-acp`, `agy acp`, `hermes acp`, etc.) for the inner coding agent in **both** API-key and subscription modes, inject Shiftwork tools via **MCP**, and wrap everything in Shiftwork's **Long-Living Harness** (Router/Workers, Spill-Store, Reference Graph, Initializer, Independent Evaluator, 3-Tier Memory, Watchdog). | **Chosen:** Gives Shiftwork best-in-class native agent intelligence across OpenAI/Anthropic/Google/open agents with zero auth-mode drift, full multi-hour reliability, real browser verification, and clean compliance with provider subscription rules (local paired runner for consumer subscriptions; local or cloud for API keys / OpenAI SIWC). |

<details>
<summary>Research, Frontier Papers & Codebase Reference Library (Agents: Expand for Context — Additional Research Encouraged)</summary>

> **Important for Agents:** Deep research has already shaped this blueprint, **and you are still encouraged to verify upstream specs, inspect the codebase directly, and run your own targeted research whenever implementation details require it.** All codebase file paths inside the phase docs are **non-strict starting pointers**—explore and modify whatever modules are needed to build cleanly.

### External Industry & Academic References
- **Protocol Standards:**
  - **Agent Client Protocol (ACP):** Standard host-to-agent JSON-RPC protocol (`codex-acp` / `codex app-server`, `claude-agent-acp`, `agy acp` / `gemini --acp`, `hermes acp`, `openclaw acp`, `opencode acp`)—pay special attention to `session/resume` vs. `session/load`, `outputByteLimit` truncation behavior, and isolated auth home/env handling.
  - **Model Context Protocol (MCP):** Used by `shiftwork-mcp` so *every* ACP coding agent receives identical Shiftwork governance, storage/spill, web-preview verification, and capability-token-scoped personal tools.
- **DeepSeek Super-Agent & Long-Living Harness Architecture:**
  - Persistent lightweight **Router** vs. isolated **Workers**; **2-stage Event Filter** (deterministic rules -> semantic relevance model); **Thread Subscriptions** fast-path wakeups; **Inline + Spill Context Cache** for huge logs; **Reference Graph** logical entity recall (Postgres-backed without needing a premature vector DB); **Speculative Execution** of read-only steps ahead of approvals; **Full-Duplex `start()`/`stop()`** async control; **Multi-channel Output Adaptation**; **Independent Progress Watchdog** (checking progress/loops/drift, not merely PID liveness).
- **Anthropic Engineering Series:**
  - *Building Effective Agents* — minimal composable workflows, clear evaluator-optimizer loops.
  - *Effective Harnesses for Long-Running Agents* (Nov 2025) — **Initializer + Coding Agent** split using structured `feature_list.json` and `init.sh` across multi-hour incremental commits.
  - *Harness Design for Long-Running Application Development* (Mar 2026) — **Planner -> Generator -> Independent Evaluator** with **Frozen Sprint Contracts** to eliminate self-grading bias on UI/app quality.
- **OpenAI Engineering:**
  - *Unrolling the Codex Agent Loop* (Jan 2026) — strict **Prompt Prefix-Cache Discipline** (static instructions + immutable history prefix; dynamic volatile updates appended rather than mutating early messages).
  - *Harness Engineering* — living codebase maps (`AGENTS.md` / architecture docs) and automated doc/repo hygiene.
- **Google DeepMind & Academic Research (2025–2026):**
  - *Proactive Memory* (`arXiv:2607.08716`) & *Evo-Memory* — mid-stream memory injection rather than static prompt stuffing only at turn 0.
  - *VeriHarness* (`arXiv:2610.00972`) — external programmatic verification invariants paired with browser checks.
  - *Opera* (`arXiv:2609.33987`) — structured evaluation rubrics and rollback gates.
  - *MemGPT / Letta* (`arXiv:2504.13171`) — 3-tier memory architecture (core working memory, episodic run history, archival memory) + offline "Dreaming" consolidation.
  - *SWE-agent ACI* (`arXiv:2405.15793`) — Agent-Computer Interface ergonomics (bounded linted file edits, compact search windows, concise shell summaries).
  - *Substrate Independence* (`arXiv:2609.00546`) — storing durable execution checkpoints in neutral Git trees + structured state so work survives provider/model switches.
  - *Chroma Research: Context Rot* (2025) — preventing degradation in accuracy as long-context transcripts fill with raw logs (solved via Spill-Store + scoped worker contexts).
  - *Nous Research Hermes Agent* — procedural skill synthesis (`SKILL.md`) saved from verified successes.

### Shiftwork Codebase Starting Pointers (Non-Strict)
- **Planning & Decisions:** `docs/planning/STATUS.md`, `docs/planning/DECISIONS.md`, `docs/doubts/choices/007-coding-harness-workspaces-and-verification.md`, `docs/guides/AI-CONNECTIONS.md`, `docs/index.html`
- **Backend Control Plane & Modules:** `backend/domain/`, `backend/execution-workspace/`, `backend/agent-adapter/`, `backend/tool-adapter/`, `backend/control-plane/`, `backend/database/` (Flyway migrations currently up to `V13`, so next starts at `V14`)
- **Local Paired Runner:** `runner/src/` (`worker.mjs`, `providers.mjs`, `helper.mjs`)
- **Frontend Web App:** `ui/` (check `ui/README.md` and `.agents/skills/design-taste-frontend/SKILL.md` before building UI)

</details>

---

## 3. Team Assignment & Phase Execution Model

To ship fast without schema collisions or mismatched API contracts:

- **Agent Split (Recommended):** Assign **one Backend Agent** (owning the Java control plane + local runner together) and **one Frontend Agent** (owning the browser UI) to work **one phase at a time** in parallel.
  - *Why 1 Backend Agent instead of splitting server vs. runner:* Server, database migrations, protocol DTOs, and runner client evolve tightly together; one Backend Agent avoids duplicate Flyway `V*` migration numbers and wire-protocol mismatches.
- **Per-Phase Completion Gate:** Each phase file ends with a **Coordination & Doubts** section. Both agents record blockers or contract questions there, answer each other's doubts, mark resolved entries `ANSWERED` -> `COMPLETED`, and confirm the phase exit criteria pass before starting the next phase.

---

## 4. Phase Index

| Phase | Document | Primary Focus | Human Outcome |
| :--- | :--- | :--- | :--- |
| **Phase 1** | [`phase-1-managed-git-workspace.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-1-managed-git-workspace.md) | Managed Company Git Workspaces, Per-Run Worktrees & Credential Sandbox | Users sign in with Google once; companies automatically get isolated versioned workspaces with safe multi-agent concurrency and zero auth leakage. |
| **Phase 2** | [`phase-2-universal-acp-and-spill-store.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-2-universal-acp-and-spill-store.md) | Universal ACP Runner, `shiftwork-mcp` & Large-Output Spill-Store | API keys and local subscriptions run on native Codex/Claude/Antigravity agents via one protocol, with full tool traces and smooth handling of 100 MB+ logs. |
| **Phase 3** | [`phase-3-self-verification-evaluator-and-preview.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-3-self-verification-evaluator-and-preview.md) | Headless Self-Verification, Independent Evaluator & Sandboxed HTML Preview | Agents visually verify deliverables with an unbiased critic before completion, and humans inspect live sandboxed previews + diffs and Approve & Merge. |
| **Phase 4** | [`phase-4-super-agent-router-threads-and-async.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-4-super-agent-router-threads-and-async.md) | Persistent Router, 2-Stage Event Filter, Thread Subscriptions & Full-Duplex Control | Responsive org chat + multi-hour planned workers that wake on subscribed threads, run speculative research, and accept live mid-task guidance or cancellation. |
| **Phase 5** | [`phase-5-memory-dreaming-watchdog-and-cloud.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-5-memory-dreaming-watchdog-and-cloud.md) | 3-Tier Memory, Skill Synthesis & Dreaming, Watchdog, Cloud Sandboxes & GitHub App | Agents learn across runs without bloating prompts, auto-recover from stalls or quota limits across engines, and scale to cloud sandboxes & opt-in GitHub sync. |
