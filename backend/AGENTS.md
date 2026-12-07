# Working in `backend/`

- **Start with the map**: Read [docs/ARCHITECTURE-MAP.md](docs/ARCHITECTURE-MAP.md) to jump straight to the right Gradle module and package instead of grepping `backend/`.
- **Architecture & setup**: See [README.md](README.md) for local run/database/auth setup.
- **Module layout**:
  - `control-plane`: Spring Boot entry point (`ShiftworkApplication.java`), REST/SSE controllers, feature services (`auth`, `security`, `company`, `agent`, `connection`, `run`, `runner`, `task`, `chat`, `tools`, `mcp`, `governance`, `storage`, `audit`).
  - `database`: repository interfaces, PostgreSQL implementations, Flyway migrations. Enforced by `DatabaseBoundaryTest.java`—keep SQL out of `control-plane`.
  - `domain`: shared business models and contracts.
  - `agent-adapter`, `tool-adapter`, `document-engine`, `execution-workspace`, `common`: supporting runtime/utility modules.
- **Search & read hygiene**:
  - Prefer `ast-grep` MCP (`find_code`) for Java classes, annotations (`@PostMapping`, `@Service`), and callers, or `repomix` MCP (`pack_codebase` with `compress: true`) to inspect a package's signatures at once.
  - Search only `*/src/` (never `**/bin/`, `**/build/`, `.gradle/`, or `data/`), read with `StartLine`/`EndLine`, and batch edits per file.
- **Testing**: Run targeted tests with `./gradlew :module:test --tests "com.shiftwork...." --console=plain | tail -n 60` from `backend/`.
