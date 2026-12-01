# Choice 007: Long-Living Agent Harness, Managed Git Workspaces, Universal ACP, and Independent Verification

- Date: 2026-12-01 (revised from earlier dual-engine Pi-for-API-keys draft)
- Status: Adopted
- Related decisions: `D-122`, `D-128`, `D-129`, `D-130`, `D-131`, `D-132`, `D-133`
- Related requirements: `ORG-01`, `ORG-02`, `ORG-03`, `ORG-04`, `RUN-01`, `RUN-03`, `RUN-04`, `RUN-05`, `RUN-06`, `RUN-07`, `EXT-01`, `EXT-05`, `EXT-07`, `EXT-08`

## Context

Shiftwork needs autonomous agents that can build complete deliverables (starting with full-stack/web artifacts such as HTML sites and multi-file apps), verify their own work before marking tasks done, handle multi-hour tasks across user messages and company threads, and let users seamlessly use either **provider subscriptions** (ChatGPT/Codex, Claude, Antigravity/Gemini) or **API keys** without re-implementing separate agent brains per mode.

Four architectural questions had to be resolved together:

1. **Authentication vs. Source Control (`D-130`):** Should onboarding switch from Google Sign-In (`D-122`) to GitHub Sign-In and request repo creation scopes upfront?
2. **Workspace Isolation & Concurrency (`D-131`):** Where do multiple company agents edit code without colliding, and should workspaces live inside Shiftwork or in a separate repository?
3. **Agent Execution & Long-Living Harness (`D-132`):** Should Shiftwork embed a TypeScript coding-agent loop (e.g., Pi Agent) for API keys alongside raw CLI streaming for subscriptions, fork `codex-rs` in Rust, or run **one unified Shiftwork Long-Living Harness over Universal ACP (`Agent Client Protocol`) + `shiftwork-mcp`** across both API keys and subscriptions?
4. **Verification & UI Preview (`D-133`):** How do agents prove a generated app or web page actually renders without broken layouts/console errors, and how do humans inspect and approve it?

## Decision

### 1. Keep Google Sign-In for Identity; Allocate Managed Company Git Workspaces Locally First (`D-130`)

- Keep Google Sign-In (`D-122`) exclusively for user identity (`users.email`, `google_sub`). Never demand GitHub repository write permissions during initial onboarding.
- Automatically allocate **one Shiftwork-managed Git repository per company** (`git init -b main`) using `StorageService` (local managed disk first under company storage root, cloud object/snapshot sync later via `D-116`).
- Treat external GitHub repository linking (`EXT-01`) as an opt-in company/project setting added via a fine-grained GitHub App later, pushing/PR-ing from the company's managed repo only when the user enables it.

### 2. Stay in the Shiftwork Monorepo with Ephemeral Per-Run `git worktree` Isolation (`D-131`)

- Implement the workspace and runner extensions inside `backend/execution-workspace`, `backend/control-plane`, and `runner/` rather than splitting into a separate repo, avoiding schema/DTO drift across `RunnerProtocol`, `TaskRunRepository`, and `RunStreamService`.
- Instead of 1 persistent container per agent, provision an **ephemeral per-run `git worktree`** on a dedicated run branch (`shiftwork/run/<runId>`) created from the company's base branch, governed by bounded concurrency (`RUN-05`) and clean merge/discard lifecycle.
- Pair every workspace slot with a strict **per-run credential sandbox**: `0o700` isolated `HOME` / `XDG_CONFIG_HOME` / `CODEX_HOME`, scrubbing ambient host auth env vars so ACP adapters cannot accidentally pick up the host machine's personal login, plus row-locked (`SELECT ... FOR UPDATE` + token generation counter) serialization for rotating OAuth refresh tokens.

### 3. Shiftwork Long-Living Harness + Universal ACP + `shiftwork-mcp` (`D-132`)

- **Universal ACP for BOTH Subscriptions and API Keys:** Instead of splitting API keys onto a separate TypeScript core (like Pi Agent) and subscriptions onto raw ad-hoc CLI JSONL parsers, run the **native vendor coding agents via ACP (`Agent Client Protocol`)** across both auth modes:
  - `@agentclientprotocol/codex-acp` (or `codex app-server` when deeper Codex native controls are needed) with `CODEX_API_KEY` / `OPENAI_API_KEY` or isolated `$CODEX_HOME/auth.json` (SIWC / local ChatGPT subscription).
  - `@agentclientprotocol/claude-agent-acp` with `ANTHROPIC_API_KEY` or isolated local Claude Code OAuth (`CLAUDE_CODE_OAUTH_TOKEN`).
  - `agy acp` / `gemini --acp` with `GEMINI_API_KEY` or isolated local Google OAuth.
  - Naturally extensible to future ACP-compatible agents (`hermes acp`, `openclaw acp`, `opencode acp`, Grok Build).
- **Vendor ToS Compliance Preserved:** Local consumer subscriptions (Claude, Antigravity/Gemini consumer OAuth) execute only through the user's paired local `runner/`, whereas API keys and OpenAI SIWC (`D-124`) can execute either locally or on Shiftwork's server.
- **Why Shiftwork Still Builds Its Own Long-Living Harness Around ACP:** ACP standardizes the single-turn/single-session agent wire protocol, **not** multi-hour memory, event routing, 100 MB+ log offloading, cross-agent scheduling, or unbiased verification. Inspired by DeepSeek Super-Agent/Harness (`dsh`), Anthropic's Initializer + Evaluator architecture, OpenAI's Codex Loop & Harness Engineering, and Google DeepMind's Proactive Memory & VeriHarness, Shiftwork owns the outer harness layer:
  - **`shiftwork-mcp` Bridge:** Injects Shiftwork company tools (org/task governance, `verify_web_preview`, `spill_read`, capability-scoped Gmail/external connectors) into any ACP runtime regardless of vendor.
  - **Spill-Store (`StorageService`):** Overcomes ACP's `outputByteLimit` truncation and Postgres bloat by spilling oversized tool stdout/stderr (>4 KB) to managed files/object storage and passing compact summaries + byte-offset locators to the model and UI.
  - **Persistent Router vs. Isolated Workers + 2-Stage Event Filter + Thread Subscriptions:** Keeps a lightweight org/chat router always responsive while spawning isolated worktree workers for heavy tasks, filtering noisy channel updates via deterministic code + semantic relevance, and waking subscribed workers on matching threads (`@mentions`, PR/run updates).
  - **Initializer (`feature_list.json` + `init.sh`) + Independent Evaluator + Frozen Sprint Contracts:** Separates the builder worker from a fresh-context critic that tests deliverables against agreed pass/fail criteria in a real headless browser.
  - **3-Tier Memory, Proactive Injection, Reference Graph, Skill Synthesis (`SKILL.md`), Offline Dreaming & Independent Watchdog:** Combines Postgres-backed logical entity links (without prematurely deploying a vector DB), mid-stream memory refresh, full-duplex async `start()/stop()` + speculative execution, and semantic loop/drift watchdogs.

### 4. Headless Self-Verification, Independent Evaluator & Sandboxed HTML Preview (`D-133`)

- Expose `verify_web_preview` (via `shiftwork-mcp` and server/runner Playwright/headless Chrome) so both builder workers and the fresh-context Independent Evaluator verify rendered DOM, viewport dimensions (desktop & mobile), console/page errors, broken assets, and captured screenshots—never trusting "files were written" alone.
- Render generated web artifacts in Shiftwork's frontend through an authenticated preview endpoint inside a strictly isolated `<iframe sandbox="allow-scripts">` (never sharing same-origin cookies/storage with the Shiftwork app, enforced via strict CSP) alongside git diff review and human Approve & Merge controls (`RUN-04`).

## Alternatives Considered

- **Separate Dual Core (`pi-agent-core` for API keys + raw CLI parsing for subscriptions):** Rejected as primary execution path because maintaining two behavioral loops creates prompt/tool parity drift across auth modes, whereas ACP lets both API keys and subscriptions run on the native Codex/Claude/Antigravity/Hermes agent cores. Note: custom TypeScript loops remain straightforward to bridge via ACP if ever needed for specialized lightweight utilities.
- **Full Rust Rewrite / `codex-rs` Fork:** Rejected as primary runtime because Shiftwork's control plane (Spring Boot + jOOQ + Postgres) owns company auth, capability tokens (`D-129`), approvals, and multi-provider routing; forking `codex-rs` ties the platform exclusively to OpenAI's codebase and makes Anthropic/Google/Hermes subscription routing harder.
- **Raw CLI Flag Scraping (Paperclip early pattern):** Fragile across CLI version upgrades and lacks unified permission/MCP/session-resume primitives; industry ecosystems are converging on ACP.
- **Frontend GitHub OAuth at Sign-Up / 1 Persistent Container per Agent:** Rejected due to onboarding drop-off and resource contention vs. managed local-first company repos + ephemeral `git worktree` slots.

## Consequences

- `runner/` implements a unified ACP Host Client + `shiftwork-mcp` local bridge + Spill-Store helper + credential sandbox wrapper, serving both subscription and API-key runs consistently.
- `execution-workspace` gains `git init` company root initialization, `git worktree` slot management, `git write-tree` turn checkpoints (enabling cross-engine resume if quota/model switches), and clean merge/discard semantics.
- Backend control plane (`D-129` forward-compatible) activates capability-verified local/server `shiftwork-mcp` endpoints when harness phases ship while keeping per-`(company, owner, agent)` OAuth isolation intact.
- UI adds workspace onboarding transparency, live ACP step + spill-log inspection, sandboxed HTML live preview + diff + Merge/Reject gates, and thread/memory/watchdog controls across Phases 1–5.
