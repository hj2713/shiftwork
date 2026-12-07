# Working on Shiftwork

## Where to start (read only what your task touches)
- **Java backend (`backend/`)**: Read [backend/AGENTS.md](backend/AGENTS.md) and [architecture map](backend/docs/ARCHITECTURE-MAP.md) first—do not grep blindly across `backend/`.
- **React UI (`ui/`)**: Read [ui/AGENTS.md](ui/AGENTS.md). Before designing, editing, or reviewing browser UI, read [Taste’s design guidance](.agents/skills/design-taste-frontend/SKILL.md) and check desktop + mobile sizes.
- **Local runner (`runner/`)**: Read [runner/AGENTS.md](runner/AGENTS.md).
- **Product, PRDs & decisions**: Read [README.md](README.md), [project status](docs/planning/STATUS.md), [decisions](docs/planning/DECISIONS.md), or the relevant file in `docs/prds/` only when needed for the task. Avoid reading `docs/index.html` or `docs/reference/PAPERCLIP-BASELINE.md` (read-only reference) unless explicitly asked.

## Search & token hygiene
- **Structural search (`ast-grep` MCP):** Use `find_code` / `find_code_by_rule` (or `ast-grep` CLI) instead of `grep`/`rg` or reading whole files when locating classes, annotations, endpoints, or call sites.
- **Compressed map (`repomix` MCP):** When exploring an unfamiliar package, use `pack_codebase` with `compress: true` (Tree-sitter signature-only output) instead of reading 10+ files individually.
- **Targeted reads & batched edits:** Always pass `StartLine`/`EndLine` (or `offset`/`limit`) when reading files—never dump whole large files. Batch multiple changes in one file into a single `Edits` call.
- **Offload broad discovery:** Delegate multi-file exploration, log/test-failure triage, or independent subtasks to a subagent (`research` / `self`) so only file paths, line ranges, and a concise summary enter the main context. Keep trivial 1-file reads/edits in the main agent.
- **Keep commands & paths tight:** Search only `backend/*/src`, `ui/src`, `runner/src` (never `backend/data/`, `**/bin/`, `**/build/`, or `architecture/*.excalidraw`). Filter verbose build/test output (e.g., `--console=plain | tail -n 60`).

## Project rules
- Before substantial work, check Supermemory in the `shiftwork` namespace (`supermemory search "current Shiftwork status" --mode memories --namespace shiftwork`, using `env -u SUPERMEMORY_API_KEY` if an outdated key is picked up). After material work, post a short update (`supermemory add "..." --namespace shiftwork`). Keep credentials out of output and commits.
- Keep requirement IDs (`ORG-*`, `RUN-*`, `EXT-*`, `PC-*`) stable. Record evidence and pending checks in [project status](docs/planning/STATUS.md).
- Turn confirmed product choices into requirements or decisions, preserve alternatives/rationale in [choice notes](docs/doubts/choices/), and sync [the dashboard](docs/index.html) when status, decisions, or PRDs change. Assign clear file ownership when agents work in parallel.
- During design and architecture work, proactively bring out-of-the-box options to the table, research feasibility and mechanics before eliminating ideas, and explain the underlying trade-offs so decisions are collaborative and educational.
