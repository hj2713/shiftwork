# Shiftwork Tasks Roadmap (Jira-Grade Multi-Actor Collaboration)

- **Status:** Planning Blueprint (Ready for Phase-by-Phase Execution)
- **Database Strategy:** PostgreSQL **Current State + Structured Change Log** (Option 1 — single transactional boundary in `:database` via jOOQ + Flyway, never duplicating auth or splitting truth)
- **Key Reference Learnings Applied:** Paperclip's issue/comment/wakeup/work-product patterns (avoiding their early pitfalls from Day 1), Beads (`bd ready` dependency queue), Plane (typed schemas & transitions), Linear (unified live activity stream)
- **Core Architectural Pillars Adopted:**
  1. **Unified Blackboard + `TASK_THREAD` (Idea 1):** Task discussion, `@mentions`, structured clarifications, and field-change cards live in one coherent timeline without split-brain chat.
  2. **Ready-to-Work Dependency Queue (Idea 2):** Typed `blocks` / `parent_child` / `discovered_from` relationships power a deterministic **"Ready"** filter so humans and agents never waste runs on blocked tasks.
  3. **Two-Stage Mandatory Field Gates (Idea 3):** Ultra-fast `BACKLOG` capture (`title` only) paired with strict, type-specific mandatory validation when moving to `TODO` / `IN_PROGRESS` or starting a run.
  4. **Frozen Acceptance Contract (Idea 8):** Versioned requirements + acceptance criteria so any edit mid-run or mid-review flags stale runs/approvals automatically.
  5. **Configurable Per-Agent Task-Creation Allowances:** Per-agent modes (`DISABLED`, `PROPOSE_APPROVAL`, `DIRECT`), nesting-depth caps (flattening beyond depth 2), hourly/per-run quotas, and idempotency keys.
  6. **4-Layer Anti-Loop Wakeup Protection:** Self-comment suppression, merged per-`(agent, task)` wakeup queue, escalating no-progress backoff throttle, and delegation cycle prevention.
  7. **Unified Work Products & Git Tracking:** Task-level aggregation of branches, commits (`Shiftwork-Task: SW-XX` trailers), diff summaries, HTML previews, and future GitHub PR links.

---

## Phase Index (Blocker-Free Build Order)

| Phase | File | Focus | What Ships at the End of the Phase |
| :--- | :--- | :--- | :--- |
| **Phase 1** | [`phase1.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase1.md) | **Multi-Actor Ownership, Collaborators, Jira Field-Diff Activity & Frozen Contract** | Tasks support human or agent primary assignees, collaborators/reviewers/watchers, unread badges, labels, versioned acceptance contracts, and a full before/after Jira-style activity log. |
| **Phase 2** | [`phase2.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase2.md) | **Unified Blackboard (`TASK_THREAD`), Clarifications & Anti-Loop Wakeups** | People and agents comment & `@mention` on tasks via a unified blackboard, ask structured blocking clarifications with resolver rules, escalate stalled questions, and never trigger infinite agent wake loops. |
| **Phase 3** | [`phase3.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase3.md) | **Configurable Agent Task Creation, Subtasks, Dependency DAG & Ready Queue** | Agents create/assign tasks within configurable per-agent allowances & approvals; tasks support subtasks and `blocks`/`discovered-from` graphs with a deterministic **Ready-to-Work** queue and auto-unblock wakeups. |
| **Phase 4** | [`phase4.md`](file:///Users/himanshujhawar/Desktop/Developing/Shiftwork/tracker/tasks/phase4.md) | **Task Types, Two-Stage Mandatory Field Gates & Git/Work-Product Tracking** | Configurable task templates enforce mandatory fields on dispatch (with optional AI triage prep), aggregate Git commits/branches/previews/PRs across runs (`V14`), and enforce multi-reviewer sign-off before completion. |

---

## Collaboration Model (For Human, Backend Agent & Frontend Agent)

- **Owner Split:** Assign **1 Backend Agent** (Java `:domain`, `:database` Flyway/jOOQ, `:control-plane`, `:tool-adapter` / `runner/` as needed) and **1 Frontend Agent** (`ui/**`) per phase.
- **No Rigid File Locks:** Every agent guide inside `phaseN.md` provides non-strict exploration pointers. Explore the codebase and upstream references freely before designing changes.
- **Per-Phase Gate:** All `OPEN` doubts in a phase's **Coordination & Doubts** table must reach `ANSWERED` → `COMPLETED` (with tests passing) before starting the next phase.
