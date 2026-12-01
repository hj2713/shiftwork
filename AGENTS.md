# Working on Shiftwork

Start with [README.md](README.md) for the product, then [project status](docs/planning/STATUS.md) for current work. Use the relevant [PRD](docs/index.html#prd-heading) for implementation. See the [backend guide](backend/README.md) for the architecture and [decisions](docs/planning/DECISIONS.md) for the decision record.

- Before substantial work, check Supermemory in the `shiftwork` namespace. After material work, post a short update with changes, checks, and blockers.
- Keep requirement IDs (`ORG-*`, `RUN-*`, `EXT-*`, `PC-*`) stable. Record evidence and pending checks in [project status](docs/planning/STATUS.md).
- Turn confirmed product choices into requirements or decisions. Update the relevant doc where the team already looks for that information.
- Preserve the alternatives and rationale in [choice notes](docs/doubts/choices/). Add current context when a decision changes.
- Sync [the dashboard](docs/index.html) when status, decisions, or PRDs change. Assign clear file ownership when agents work in parallel.
- Use Paperclip only as a read-only reference. The [source notes](docs/reference/PAPERCLIP-BASELINE.md) describe an earlier study.
- Before designing, editing, or reviewing the browser UI, read [Taste’s design guidance](.agents/skills/design-taste-frontend/SKILL.md) and check the affected screens at desktop and mobile sizes. See the [browser app guide](ui/README.md) for setup.
- During design and architecture work, proactively bring out-of-the-box options to the table, research feasibility and mechanics before eliminating ideas, and explain the underlying trade-offs so decisions are collaborative and educational.

Use the connected Supermemory tool or the CLI. Keep credentials out of output and commits.

```sh
npx -y supermemory search "current Shiftwork status" --namespace shiftwork
npx -y supermemory add "Summary of progress, decisions, checks, and next steps" --namespace shiftwork
```

If the CLI picks up an outdated `SUPERMEMORY_API_KEY`, run it with `env -u SUPERMEMORY_API_KEY` so it uses the project configuration.
