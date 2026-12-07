# Reference Website: Linear

Source: https://linear.app/homepage (reviewed December 3, 2026)

## Verdict: Build Shiftwork — Do Not Replace It with Linear

**No, we should not use Linear instead of building Shiftwork.** Linear is a strong **UX and workflow reference** for human + agent collaboration, and could later be an optional external intake connector (`EXT-*` via Linear MCP/webhooks), but replacing Shiftwork with Linear would break Shiftwork's core product thesis, execution model, and already-built differentiators.

| Dimension | Linear (`linear.app`) | Shiftwork |
| --- | --- | --- |
| **Core unit** | Software engineering teams, issues, cycles, GitHub PRs | Private AI company workspaces for solo builders/projects (`D-116`, `D-120`) |
| **AI auth & billing** | Seat pricing + metered AI Credits (plus BYOK API keys for Cloud Coding Agent) | User's own AI subscriptions & API keys via Universal ACP + paired local runner (`D-125`, `D-132`) |
| **Deliverable scope** | Codebases & GitHub PR diffs | General deliverables, company docs, web previews (`verify_web_preview` + `<iframe sandbox>`), and code (`D-133`) |
| **Agent tools & governance** | Workspace MCP + GitHub/Slack integrations | Scoped personal OAuth (`D-129` Gmail), `reportsTo` org DAG, budgets, kill switch, 100 MB+ Spill-Store |

---

<details>
<summary>Why Linear cannot replace Shiftwork (5 structural mismatches)</summary>

1. **Wrong primary object model:** Linear is built around engineering sprints, teams, cycles, and GitHub PRs. Shiftwork serves people running side projects with named AI roles (Researcher, Writer, Builder), company documents, and multi-agent chat—without requiring a GitHub repo on day one (`D-130`).
2. **Cannot run users' existing consumer AI subscriptions:** Shiftwork's wedge is routing a user's existing ChatGPT/Codex, Claude, or Antigravity/Gemini plans safely through a paired local runner inside `0o700` per-run credential sandboxes (`D-132`, [AI Connections](../guides/AI-CONNECTIONS.md)). Linear's Cloud Coding Agent and Loops run in Linear's cloud on Linear AI Credits or BYOK API keys.
3. **Lacks Shiftwork's verification & safety stack:** Shiftwork already implemented per-run `git worktree` isolation, `D-129` HMAC capability tokens for personal OAuth tools, Independent Evaluators with Frozen Sprint Contracts, headless `verify_web_preview`, and `<iframe sandbox>` live HTML review (`D-133`)—none of which exist as a customizable control plane inside Linear.
4. **Platform lock-in:** Building on top of Linear leaves Shiftwork with no defensible product, tied to Linear's seat fees, API limits, and issue-tracker UX.
5. **Better as an optional connector later:** If Shiftwork users also track engineering tickets in Linear, Shiftwork can integrate via Linear MCP / webhooks under `EXT-*` rather than surrendering the workspace.

</details>

<details>
<summary>Relevant ideas from Linear to integrate into Shiftwork (6 high-value patterns)</summary>

1. **Semantic "Guided Reviews" & Grouped Diffs → Phase 3 Review Workbench (`D-133`)**
   - *Linear pattern:* Organizes diffs in semantic order (core logic separated from glue/boilerplate) tied directly to the issue context, and collapses stacked PRs into one expandable row with check/merge status.
   - *Shiftwork fit:* In the Deliverable Review Workbench, order diffs by significance instead of raw alphabetical file paths, and keep the Frozen Sprint Contract, `verify_web_preview` screenshots, diff, and one-click `Request changes` / `Revert` side-by-side.

2. **Glanceable Status Chips & Context Badges → Chat & Task Detail**
   - *Linear pattern:* Shows compact inline feedback on agent runs (`Working…`, `Worked for 8 sec`, `Changed 2 files · Draft PR awaiting your review`) plus explicit `"added to context"` badges on referenced issues/docs.
   - *Shiftwork fit:* Show exact injected doc/task pills (`added to context`) and a terse duration + outcome chip on chat handoffs and task run cards so owners know what the agent actually saw without opening raw trace logs.

3. **Plain-Language "Loops" → Phase 4 Router & Event Filter**
   - *Linear pattern:* Lets users write recurring or event-triggered agent automations in plain English (triggered by workspace changes, Slack, or GitHub) with selectable reasoning level and reusable templates.
   - *Shiftwork fit:* Extend Shiftwork's task scheduling (`D-121`) and Phase 4 Router/2-Stage Event Filter with lightweight plain-language Loops (e.g., *"When a builder run finishes, run QA review"* or *"Every morning summarize blocked tasks in Overview"*).

4. **Chat-to-Task Intake & Duplicate Triage → Company Chat & Task Blackboard**
   - *Linear pattern:* Turning messy chat threads into structured issues (`@Linear create issues and assign to me`) while auto-suggesting assignee/labels and flagging duplicate backlog items.
   - *Shiftwork fit:* In company channels (`D-126`), let `@Router` convert a thread into a structured task (with acceptance checklist, suggested agent role, and duplicate check against active tasks) in one action.

5. **"Pulse" Digest & Per-Agent Insights → Company Overview**
   - *Linear pattern:* *Pulse* delivers a calm daily/weekly digest across projects instead of raw event spam; *Insights* tracks metrics like `Cycle time by agent`.
   - *Shiftwork fit:* Add a concise **Pulse** summary (completed deliverables, blockers, items needing input) and simple per-agent metrics (completion rate, median cycle time, cost per completed task from `ledger_events`) to the Company Overview.

6. **One-Click Spec & Subtask Breakdown → Task Detail & Initializer**
   - *Linear pattern:* In-context prompt action that turns a rough issue into requirements, open decisions, and linked sub-issues.
   - *Shiftwork fit:* Pair with `shiftwork-mcp` `create-subtask` and the Phase 4 Initializer so an owner can turn any rough task card into a concrete checklist + assigned subtasks with one action.

</details>

<details>
<summary>What to skip (avoiding bloat)</summary>

- **Engineering-org workflows:** Teams, Cycles/Sprints, Releases, Changelogs, and stacked-PR git flows add overhead for solo/side-project workspaces.
- **Support-desk intake:** Zendesk/Intercom customer request queues and Linear Asks solve B2B support triage, not Shiftwork's core focus.
- **Standalone Mobile Diffs app & credit billing:** Keep Shiftwork responsive on mobile web (`390×844`) and keep billing tied to the user's own AI accounts (`D-117`, `AI-CONNECTIONS.md`).

</details>
