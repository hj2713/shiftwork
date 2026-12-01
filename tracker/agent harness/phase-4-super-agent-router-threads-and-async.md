# Phase 4: Super-Agent Router, Thread Subscriptions, Initializer & Full-Duplex Async

- **Master Overview:** [`agent-coding-harness-roadmap.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent-coding-harness-roadmap.md)
- **Previous Phase:** [`phase-3-self-verification-evaluator-and-preview.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-3-self-verification-evaluator-and-preview.md)
- **Next Phase:** [`phase-5-memory-dreaming-watchdog-and-cloud.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/agent%20harness/phase-5-memory-dreaming-watchdog-and-cloud.md)
- **Decisions & Requirements:** `D-131`, `D-132` | `ORG-03`, `RUN-03`, `RUN-04`, `RUN-05`, `RUN-06`, `EXT-05`, `EXT-08`

---

## Goal of Phase 4

Upgrade Shiftwork from single-shot task runs into an **always-responsive multi-agent company engine** (inspired by DeepSeek's Super-Agent architecture and Anthropic's Initializer pattern): a lightweight **Company Router** stays snappy while isolated **Workers** run multi-hour structured feature lists, wake automatically on **Thread Subscriptions**, investigate safely in the background via **Speculative Execution**, and accept **live mid-flight steering or graceful cancellation** (`start()/stop()`).

---

## Feature 4.1: Persistent Router vs. Isolated Workers + 2-Stage Event Filter

- **What users get:** Company chat and triage feel instantaneous even when three heavy engineering agents are running long builds in the background—and background agents only wake up when events actually concern them instead of burning tokens on every chat message.
- **Why this design:** When one bloated agent loop handles both quick conversation and deep builds, everything gets slow and noisy. Separating a cheap, stateless/fast **Router** from heavy **Worktree Workers**—with a 2-stage Event Filter (fast deterministic rules first, tiny semantic model second)—keeps latency low and token spend focused.

<details>
<summary>Backend Agent Guide — Router/Worker Split, 2-Stage Event Filter & Reference Graph (Non-Strict References)</summary>

> **Exploration Rule:** Explore `backend/control-plane/` (`ChatRunOrchestrator`, `ChatPromptBuilder`, `RunDispatcher`, `RunService`), `backend/database/`, and `docs/need-improvement/001-polling-dispatch-and-single-node-state.md`.

- **What to Implement:**
  1. Separate **Router decisions** (chat triage, deciding whether to answer directly, route to an existing worker, or dispatch a new isolated task run) from heavy **Worker ACP runs** inside worktrees.
  2. Implement a **2-stage Event Filter** for incoming messages/events (`company chat`, task comments, external triggers):
     - **Stage 1 (Deterministic Code):** Zero-LLM checks (`@mention`, direct assignee, active thread match, rate-limit/cooldown, permission check).
     - **Stage 2 (Lightweight Semantic Classifier):** Only when Stage 1 is ambiguous, ask a small fast model whether the event warrants waking/notifying an agent—otherwise ignore cleanly.
  3. Add a lightweight **Reference Graph** (`entity_links` / Postgres join table linking tasks, runs, PR/commits, artifacts, and threads by logical ID) so the Router and Workers recall exact related deliverables without needing a separate vector database yet.
  4. Replace crude 4s global polling bottlenecks cleanly where multi-agent wakeups require responsive event routing (listen/notify or targeted event dispatch).
- **Verification Focus:** Unit/integration tests measuring Stage 1 deterministic skips (zero LLM calls on unrelated chatter), accurate `@mention` routing, and Reference Graph multi-hop task -> run -> artifact lookup.

</details>

<details>
<summary>Frontend Agent Guide — Responsive Intake, Routing Feedback & Related Context Links (Non-Strict References)</summary>

> **Exploration Rule:** Check chat views, task sidebars, and agent activity feeds in `ui/`.

- **What to Implement:**
  1. Show immediate Router acknowledgment in chat (*Handled directly* vs. *Delegated to [Agent Name] on Task #...* with clickable jump link).
  2. Surface related tasks, commits, and artifacts cleanly via Reference Graph badges on task/thread headers so users see connected context immediately.

</details>

---

## Feature 4.2: Thread Subscriptions Fast-Path & Initializer (`feature_list.json` + `init.sh`)

- **What users get:** When a user replies in an ongoing task thread or another teammate finishes a blocking dependency, the assigned agent wakes right back into that work without re-reading the entire world—and large multi-hour builds break themselves into tracked incremental milestones with verified commits after every step.
- **Why this design:** Without structured milestones (`feature_list.json` + `init.sh`, Anthropic Nov 2025) and targeted Thread Subscriptions (DeepSeek Panel 04), multi-hour runs lose focus midway or overwrite half-finished work when resumed. Both patterns make long projects deterministic, resumable, and transparent.

<details>
<summary>Backend Agent Guide — Thread Subscriptions Table & Initializer Scaffolding (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `backend/control-plane/` (`TaskService`, `RunService`), `backend/database/`, and Phase 2's ACP `session/resume` implementation.

- **What to Implement:**
  1. Add **Thread Subscriptions** (`thread_subscriptions` keyed by thread/task/run + `agent_id` + subscription mode/TTL):
     - When a worker starts or pauses on a thread, subscribe it cleanly; matching thread replies bypass heavy triage and wake/resume the worker directly on its assigned branch/session.
  2. Add an optional **Initializer Stage** for multi-step coding/project tasks:
     - First turn produces a structured `feature_list.json` (each item starting `passes: false`) and a deterministic `init.sh` (or reproducible setup/test entry script) committed cleanly on the run branch.
     - Subsequent worker increments check off verified items (`passes: true`) alongside incremental git commits, allowing clean recovery if any individual turn restarts.
  3. Adapt output formatting subtly by **Channel Context** (concise human summary in chat channels vs. structured milestone updates in task logs).
- **Verification Focus:** Resumption test where a multi-feature run pauses after 1 of 3 items, receives a thread reply via subscription fast-path, and completes the remaining 2 items without redoing item 1.

</details>

<details>
<summary>Frontend Agent Guide — Milestone Progress Tracker & Thread Subscription Pill (Non-Strict References)</summary>

> **Exploration Rule:** Check task details, chat threads, and progress indicators in `ui/`.

- **What to Implement:**
  1. Render `feature_list.json` items as a clean live **Milestone Checklist** inside the task/run view so humans can see "3 of 5 features implemented & verified" in real time instead of guessing what an agent is doing during a 20-minute build.
  2. Show a subtle **"Agent subscribed to thread"** indicator in task chat so users know their follow-up reply will automatically reach the active worker.

</details>

---

## Feature 4.3: Full-Duplex Async (`start()` / `stop()`) & Read-Only Speculative Execution

- **What users get:** Humans can guide, redirect, or stop an active agent mid-task without waiting for it to finish a 10-minute loop—and while waiting on an approval or clarification, the agent safely prepares read-only research ahead of time so there is zero wasted wait once approved.
- **Why this design:** Traditional request-response runners lock users out until a run finishes or dies. DeepSeek's Full-Duplex `start()/stop()` + Speculative Execution lets humans steer work in real time while strictly restricting pre-approval speculation to **read-only actions** (never mutating files or external tools before approval).

<details>
<summary>Backend Agent Guide — Live Interrupt/Steer Queue & Read-Only Speculation Guard (Non-Strict References)</summary>

> **Exploration Rule:** Inspect `RunService`, `RunStreamService`, `runner/src/worker.mjs`, and ACP `session/cancel` / live turn steering primitives.

- **What to Implement:**
  1. Implement **Full-Duplex `start()/stop()` control**:
     - Expose live **Steer / Inject Guidance** and **Graceful Stop / Cancel** commands on active runs.
     - On Stop/Steer: cleanly issue ACP cancellation/interrupt if waiting on a turn, preserve current committed/tree state in the `git worktree`, append the user's steering message at the tail (preserving prefix-cache!), and continue cleanly without wiping progress.
  2. Implement **Read-Only Speculative Execution**:
     - While awaiting human approval on an explicit write/merge/external gate, allow an optional background read-only branch/phase (enforcing zero file edits, zero shell mutations, zero external mutations via MCP + OS sandbox policy) to gather codebase facts or draft options so execution accelerates immediately once approved.
- **Verification Focus:** Mid-flight steering test verifying prompt prefix preservation + live redirection without corrupting the worktree; speculation policy test proving any attempted write/mutation during speculative wait is blocked.

</details>

<details>
<summary>Frontend Agent Guide — Live "Steer" Input, Stop Button & Speculation Badge (Non-Strict References)</summary>

> **Exploration Rule:** Inspect active run headers, chat composers, and approval banners in `ui/`.

- **What to Implement:**
  1. When a run is active, provide a crisp **"Send guidance..."** live input alongside a clear **Stop Run** action (confirming clean preservation of work already done).
  2. When a run is paused awaiting human approval and doing safe read-only prep, show a transparent badge (*"Waiting for your approval — preparing read-only research meanwhile"*).

</details>

---

## Phase 4 Exit Criteria

- Rapid company chat stays responsive while background worktree tasks run concurrently, and unrelated chatter is filtered out by Stage 1 deterministic rules before hitting any LLM.
- Replying in a subscribed task thread automatically resumes the worker on its `feature_list.json` milestone plan and preserves prior progress.
- A user successfully sends mid-flight steering guidance to a running task without losing earlier edits, and speculative pre-approval work is strictly proven read-only.

---

## Phase 4 Coordination & Doubts

> **Workflow Rule:** Resolve every `OPEN` Phase 4 doubt here before closing Phase 4 or starting Phase 5. Mark resolved entries `OPEN` -> `ANSWERED` -> `COMPLETED`.

| ID | Raised By | Ask Whom | Topic | Status |
| :--- | :--- | :--- | :--- | :--- |
| *P4-D01 (Example)* | *Backend / Frontend* | *Frontend / Backend / Human* | *Steer/stop endpoint semantics & milestone JSON payload* | *TEMPLATE* |

<details>
<summary>How to Log & Resolve Phase 4 Doubts (Collapsed Template — Copy for New Doubts)</summary>

```markdown
<details>
<summary>[OPEN] P4-D01 — Short one-line summary of the question</summary>

- **Raised By:** Backend Agent / Frontend Agent
- **Ask Whom:** Frontend Agent / Backend Agent / Human
- **Context:** Brief description of the interface or UX ambiguity.
- **Question:** Exact decision or contract detail needed.
- **Answer:** *(Filled by the asked party)*
- **Resolution Verified:** *(Filled when marked COMPLETED)*

</details>
```

</details>
