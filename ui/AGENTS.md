# Working in `ui/`

- **App stack**: React + TypeScript + Vite + Vitest (`ui/src/`). See [README.md](README.md) for local dev and Google/Supabase auth setup.
- **UI quality**: Before designing, editing, or reviewing UI, read [../.agents/skills/design-taste-frontend/SKILL.md](../.agents/skills/design-taste-frontend/SKILL.md) and check both desktop and mobile viewports.
- **Key entry points**:
  - `src/main.tsx`, `src/router.ts`, `src/WorkspaceShell.tsx`, `src/api.ts`, `src/types.ts`
  - Feature areas in `src/`: `Task*` (board/blackboard/deliverables), `Chat*` (threads/mentions/traces), `Company*` (governance/views/git), `Agent*` (workspace/runtime/finance), `Run*` (approvals/live activity/spill log).
- **Commands** (from repo root):
  - Dev: `npm --prefix ui run dev`
  - Typecheck + build: `npm --prefix ui run build`
  - Targeted tests: `npx --prefix ui vitest run src/<File>.test.tsx` (avoid dumping full-suite output unless needed).
- **Search hygiene**: Search only `ui/src/`; never scan `ui/node_modules/` or `ui/dist/`.
