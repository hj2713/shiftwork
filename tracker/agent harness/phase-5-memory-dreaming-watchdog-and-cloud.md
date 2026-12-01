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
| *P5-D01 (Example)* | *Backend / Frontend* | *Frontend / Backend / Human* | *Memory inspector schema & GitHub App installation callback URL* | *TEMPLATE* |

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
