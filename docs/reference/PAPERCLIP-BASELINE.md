# Paperclip source notes

The November 24, 2026 review used Paperclip commit `8ce422e45d0c47ede1c8ea905575b93879c1854b` from November 23. The commit gives the review a fixed source. Shiftwork uses Paperclip as a read-only product reference. See the [Shiftwork README](../../README.md) for the current product plan.

The review read public docs, release notes, and selected source files. It did not run Paperclip.

## Sources from the November review

| ID | Source | Used for |
| --- | --- | --- |
| S01 | [README](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/README.md) | Positioning and overall scope |
| S02 | [What is Paperclip?](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/start/what-is-paperclip.md) | Problem and control-plane model |
| S03 | [Core concepts](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/start/core-concepts.md) | Company, task, agent, delegation, heartbeat |
| S04 | [Task management](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/board-operator/managing-tasks.md) | Task fields, ownership, progress |
| S05 | [Organization structure](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/board-operator/org-structure.md) | Reporting and escalation |
| S06 | [Heartbeat protocol](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/agent-developer/heartbeat-protocol.md) | Wake, checkout, context, work, updates |
| S07 | [Adapters](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/adapters/overview.md) | Runtime bridge and differing capabilities |
| S08 | [Approvals](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/board-operator/approvals.md) | Approval proposals and operator actions |
| S09 | [Costs and budgets](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/board-operator/costs-and-budgets.md) | Usage and spending controls |
| S10 | [Execution workspaces](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/board-operator/execution-workspaces-and-runtime-services.md) | Files, checkout state, services/jobs |
| S11 | [ROADMAP](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/ROADMAP.md) | All 34 named milestone statuses |
| S12 | [v2026.1117.0 notes](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/releases/v2026.1117.0.md) | Released UX and behavior changes |
| S13 | [Additional release-note file](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/releases/beta/v2026.1120.0-beta.0.md) | Newer snapshot behavior; publication status uncertain |
| S14 | [Organization import/export](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/docs/guides/board-operator/importing-and-exporting.md) | Portable company configuration |
| S15 | [Database records](https://github.com/paperclipai/paperclip/tree/8ce422e45d0c47ede1c8ea905575b93879c1854b/packages/db/src/schema), [issue routes](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/server/src/routes/issues.ts), [issue service](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/server/src/services/issues.ts) | Companies/agents/issues/runs, hire-gate default, ownership, native completion |
| S16 | [Task recovery](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/doc/task-recovery.md), [memory connections](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/doc/connections/MEMORY.md) | Recovery and experimental knowledge scope |

The review also checked the [live docs](https://docs.paperclip.ing/), [quickstart](https://docs.paperclip.ing/guides/getting-started/five-minute-path/), [experimental overview](https://docs.paperclip.ing/experimental/overview/), and [release list](https://github.com/paperclipai/paperclip/releases). Those pages can change.

## Where the November sources differed

| Topic | What the review found |
| --- | --- |
| Hiring | Older docs described mandatory approval. The schema default had the hiring gate turned off. |
| Task completion | The heartbeat guide described updating the task. Newer sources described a separate finish or block action for a native run that owned the task. |
| Subtasks | Release notes described different nesting limits for agents and people, and independent working files for subtasks by default. |
| Agent chat | Some docs still placed agent chat under Experimental. The roadmap and v2026.1117.0 release notes described it as available. |
| Release status | The release list showed v2026.1117.0 as latest during the review. The local beta note had a newer version in its heading, with unclear release status. |
| Supported adapters | The older guide and newer roadmap listed different sets of adapters. |

Paperclip AI publishes the repo under the [MIT license](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/LICENSE).

## Roadmap at the time

| Status at that snapshot | Paperclip topics | Shiftwork feature IDs |
| --- | --- | --- |
| Listed as available | Agent setup, several AI runtimes, mixed teams, shared and personal AI accounts, persistent agent chat, several human operators | PC-03, PC-06, PC-08, PC-14, PC-24 |
| Listed as available | Company activity and search, saved outputs, document history, plan and work reviews | PC-05, PC-09, PC-12, PC-17, PC-19, PC-20, PC-25, PC-28 |
| Listed as available | Scheduled work, recovery, budgets, scoped secrets, connected apps, GitHub identity, and remote sandboxes | PC-13, PC-18, PC-21, PC-22, PC-23, PC-25, PC-31 |
| Listed as available | Skills and evaluations, plugin extensions, and organization import/export | PC-26, PC-27, PC-29, PC-30 |
| Partial or experimental | Wider hosted operation and knowledge features | PC-33, PC-34 |
| Planned | Higher autonomy, continuous work intake, team changes, learning from past work, a desktop app, and external ticket intake | PC-35–PC-40 |

The earlier review used Paperclip's own labels. Some features depend on setup or on the Paperclip version. See the [reviewed roadmap](https://github.com/paperclipai/paperclip/blob/8ce422e45d0c47ede1c8ea905575b93879c1854b/ROADMAP.md).
