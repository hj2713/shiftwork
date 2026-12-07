# Reference: Hugging Face `legion`

Source: https://github.com/huggingface/legion/tree/main and https://github.com/huggingface/legion/blob/main/docs/design.md (reviewed December 3, 2026)

## Verdict: Take Reference Only — Build a Smarter, More Scalable Shiftwork Architecture

**Yes, `legion` is a very strong reference for worker telemetry, health monitoring, and bounded spawning — but no, we should NOT copy its architecture directly.**

`legion` is a single-tenant Python/SQLite cluster runner built for Hugging Face Jobs, Slurm, and Harbor research benchmarks. By its own design doc, **`legion` has zero cognitive intelligence** (*"legion never decides what an agent should see: whoever calls `prompt` has decided that"*). Shiftwork already has a stronger multi-tenant control plane (Spring Boot + PostgreSQL + Universal ACP + `git worktree` + `D-129`/`D-133` verification). The right move is **Option 2**: combine `legion`-grade deterministic operations underneath Shiftwork's planned **Phase 4–5 intelligence** (Router, 2-Stage Event Filter, 3-Tier Memory, Semantic Watchdog, Cloud Sandboxes).

| Dimension | `legion` (Hugging Face) | Shiftwork (Target Architecture) |
| --- | --- | --- |
| **Core purpose** | Batch/research swarm runner (Slurm, HF Jobs, Docker) | Multi-tenant AI company OS for real projects & coding |
| **Intelligence** | None — dumb prompt dispatcher (`prompt` caller decides everything) | Phase 4 **Router** + 2-Stage Event Filter + Phase 5 **3-Tier Memory / Dreaming** |
| **Monitoring** | Strong deterministic 30 s health rollups (`silent_s`, cgroup OOM ETA, tool error ≥20%) | Combine `legion`-style infra probes + Phase 5 **Semantic Watchdog** (loop & goal-drift detection) |
| **Execution & state** | FastAPI + SQLite + long-poll workers + `msgboard` | Spring Boot + PostgreSQL + SSE + Universal ACP + `shiftwork-mcp` + `git worktree` |
| **Control vs. secrets** | Separate `HF_TOKEN` (infra) vs. `HF_INFERENCE_TOKEN` (agent) | Already aligned: `D-129` HMAC capability tokens + `0o700` per-run credential sandboxes |

---

<details>
<summary>5 monitoring & architecture ideas from legion to adopt into Shiftwork</summary>

1. **Incarnation Fencing & Graceful Worker Drain (`drain_window`)**
   - *`legion` pattern:* Each worker launch gets an incarnation token (stale worker posts get `409`), and hitting a deadline triggers `drain_window` (block new turns → finish in-flight work → flush final storage sync → exit cleanly).
   - *Shiftwork fit:* Harden paired local runners and Phase 5 cloud sandboxes against zombie runners overwriting active `TaskRun` state or dropping unpushed git bundles.

2. **Two-Tier Stuck & Health Monitoring (`30 s` Rollups + Auto-Pause Circuit Breakers)**
   - *`legion` pattern:* Samples swarm health every 30 s (`working`/`idle`/`stuck`/`unknown`/`dead`, `silent_s`, worker memory slope/OOM ETA, tool error/refusal rate ≥ 20%, `crashlooping`, `provider_down`), auto-pausing affected agents when a dependency/provider is down and auto-resuming on recovery.
   - *Shiftwork fit:* Run these zero-LLM deterministic probes alongside Phase 5's **Semantic Progress Watchdog**—infra probes catch silent/crashing runners and bad endpoints cheaply, while the Semantic Watchdog catches agents actively burning tokens in an infinite failing loop.

3. **Bounded Dynamic Sub-Agent Spawning (`spawn` DAG + Caps + Subtree Cascade)**
   - *`legion` pattern:* Enforces an acyclic spawn DAG at validation time, bounds child `depth`, per-type `max`, swarm `alive`, lifetime `spawned_total`, and `budget_usd`, and cascades removal to the entire subtree if a parent is cancelled.
   - *Shiftwork fit:* Extend Shiftwork's `reportsToAgentId` DAG and 3-hop chat handoff cap (`D-127`) with explicit spawn depth, active-child caps, and cascade cancellation when a parent task/run aborts.

4. **Model Preflight Probes & Pinned Context Windows**
   - *`legion` pattern:* Before starting a swarm, probes inference endpoints (`GET /models` + tool-call preflight) and pins the real served context window instead of assuming defaults.
   - *Shiftwork fit:* Add preflight capability/context-window checks on BYOK/local engines so Phase 4–5 context budgeting and Spill-Store thresholds reflect actual model limits.

5. **Two-Tier Telemetry Retention (Hot Memory + Downsampled DB History)**
   - *`legion` pattern:* Keeps 30 s snapshots in memory (6 h) and persists every 10th sample (5-min rollup) to DB for 48 h instead of bloating database tables with raw heartbeats.
   - *Shiftwork fit:* Keeps PostgreSQL lean as multi-company agent concurrency scales.

</details>

<details>
<summary>Approach to build a smarter, more scalable Shiftwork</summary>

1. **Keep Shiftwork's Core Stack (Do Not Rewrite to Python/SQLite/Slurm):** Continue on Spring Boot + PostgreSQL (`D-124`) + Universal ACP (`D-132`) + `git worktree` + `StorageService`.
2. **Pair Cheap Deterministic Ops with Selective LLM Intelligence:**
   - *Layer 1 (Zero LLM cost):* Stage-1 deterministic routing rules, 30 s health rollups, incarnation fencing, budget hard-stops, and provider outage circuit breakers.
   - *Layer 2 (Intelligent):* Phase 4 Router + Stage-2 semantic filter + Thread Subscriptions + Phase 5 Semantic Watchdog (`git diff` delta & repeated-error detection), 3-Tier Memory, and Independent Evaluator.
3. **Eliminate Single-Node Polling Before Scaling Out:** Replace global polling loops (noted in [001-polling-dispatch-and-single-node-state.md](../need-improvement/001-polling-dispatch-and-single-node-state.md)) with PostgreSQL `LISTEN/NOTIFY` + `SELECT ... FOR UPDATE SKIP LOCKED` (and later Redis/NATS if needed) so multiple control-plane instances can coordinate without race conditions.
4. **Decouple Compute via Ephemeral Sandboxes (Phase 5):** Run the exact same ACP + `shiftwork-mcp` runtime inside ephemeral microVMs/containers (Firecracker / E2B / Modal / Fly Machines) for API-key/SIWC runs, while keeping consumer subscriptions safely on paired local runners (`D-132`).

</details>

<details>
<summary>Practical timeline (building on completed Phases 1–3)</summary>

| Stage | Focus | Concrete Outcome |
| --- | --- | --- |
| **Stage 1 (Weeks 1–2)** | **Study + Telemetry & Fencing Hardening** | Add worker incarnation tokens, graceful `drain_window`, model preflight checks, and `30 s` health rollups (`silent_s`, tool error spikes, provider auto-pause). |
| **Stage 2 (Weeks 3–5)** | **Phase 4: Intelligent Coordination** ([Phase 4](../../tracker/agent%20harness/phase-4-super-agent-router-threads-and-async.md)) | Persistent Router vs. Worktree Workers, 2-Stage Event Filter, Thread Subscriptions, Initializer (`feature_list.json`), Full-Duplex `start()/stop()`, and bounded spawn DAG/cascade cancel. |
| **Stage 3 (Weeks 6–8)** | **Phase 5A: Memory & Semantic Watchdog** ([Phase 5](../../tracker/agent%20harness/phase-5-memory-dreaming-watchdog-and-cloud.md)) | 3-Tier Memory + mid-stream recall + `SKILL.md` + Dreaming consolidation, Semantic Watchdog (loop/drift detection), and `git write-tree` cross-engine checkpoints. |
| **Stage 4 (Weeks 9–11)** | **Phase 5B: Horizontal Scale & Cloud Sandboxes** | Replace polling with `LISTEN/NOTIFY` + `SKIP LOCKED`, add ephemeral cloud sandboxes (microVM/container), and ship opt-in GitHub App sync (`EXT-01`). |

</details>

<details>
<summary>High-signal study material (mapped directly to what you will build)</summary>

1. **Swarm Ops & Worker Reliability (Distributed Systems)**
   - *Designing Data-Intensive Applications* (Martin Kleppmann) — **Ch. 8–9**: leases, fencing tokens (exact theory behind `legion` incarnations), and distributed failure modes.
   - **Temporal / Durable Execution architecture docs**: how state machines, heartbeats, idempotent activities, and crash-resumable workflows work.
   - **PostgreSQL concurrency patterns**: `SELECT ... FOR UPDATE SKIP LOCKED` (distributed job queues) and `LISTEN/NOTIFY` (low-latency multi-node wakeup).
   - **MicroVM isolation**: Firecracker architecture overview & E2B sandbox lifecycle (how cloud sandboxes snapshot/boot in sub-seconds).

2. **Intelligent Agent Harnesses & Orchestration**
   - **`huggingface/legion` docs**: `docs/design.md`, `docs/health.md`, `docs/spawn.md`, `docs/loop.md` (operational telemetry, spawn caps, auto-pause loops).
   - **Anthropic Engineering**: *Building Effective Agents*, *Effective Harnesses for Long-Running Agents*, and *Harness Design for Long-Running Application Development*.
   - **OpenAI Engineering**: *Unrolling the Codex Agent Loop* (prompt prefix-cache discipline) and *Harness Engineering*.

3. **Memory, Verification & Agent Observability**
   - **MemGPT / Letta** (`arXiv:2504.13171`) & **Google DeepMind Proactive Memory** (`arXiv:2607.08716`) for 3-tier memory + tail-appended recall.
   - **OpenTelemetry GenAI Semantic Conventions**: modeling parent/child agent spans, token/cost attribution, and tool-error metrics across distributed workers.

</details>
