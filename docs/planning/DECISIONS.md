# Decisions

Updated December 1, 2026.

## Product

| ID | Decision |
| --- | --- |
| D-103 | Build Shiftwork as its own product. |
| D-105 | Keep the product plan, feature list, and requirements up to date as we build. |
| D-106 | Use Paperclip as a read-only reference for company, agent, and task management. |
| D-115 | Ship Shiftwork as a cloud web app. Use hosted Supabase for production sign-in and the main database. Keep Docker available for local development. Keep production documents, files, and results in managed cloud storage appropriate to each type of data. |
| D-116 | A company is a private workspace for one side project. An agent is a named role with a description and a link to a supported AI service the user already has access to. |
| D-117 | Start with whichever service officially supports the hosted workflow. Verify which plans work, what the connection can do, and who pays before offering it. |
| D-125 | Ship Phase 1 execution through an opt-in runner maintained in the Shiftwork repository. Keep provider credentials on the device. Store encrypted server keys in Phase 1 and enable cloud execution in Phase 2. |
| D-118 | If a subscription connection is unavailable, ship task tracking and a manual handoff. The user takes the task to their own AI app and saves the result in Shiftwork. |
| D-119 | The first connected agent writes an answer or a project document. It can publish and edit documents in its own company. File and repository actions can come later. |
| D-120 | Use **New company** to create a workspace. Only the creator can access it in the first release. Invitations and team roles come later. |
| D-121 | Support manual assignment and starts, owner scheduling, and assignment by connected agents in the first version. An agent can assign directly to any active agent in the same company. A due task waits in the queue if its connection is unavailable. |
| D-122 | Use Google as the only sign-in method in the first hosted release. Supabase Auth handles the Google sign-in. |
| D-123 | Start the backend fresh after reviewing what can be reused. See the [backend guide](../../backend/README.md#why-one-spring-boot-application) for the proposed architecture. |
| D-126 | Build Shiftwork's own 1:1 agent chat and company multi-agent channels first (React UI using `@assistant-ui/react`, Spring Boot ordered-thread API). Add Slack/Teams later as channel adapters. |
| D-127 | Support both human `@mentions` and capped (max 3 hops) agent-to-agent handoffs in chat with a visible parent/child trace tree scoped strictly to the company. |
| D-128 | Store chat threads, ordered messages, and trace summaries in PostgreSQL; store heavy execution logs as NDJSON blobs via `StorageService` referenced by `log_storage_uri`. |
| D-129 | Isolate personal OAuth tools (starting with read-only Gmail) per `(company_id, owner_user_id, agent_id)` grant and enforce tool calls in memory via short-lived HMAC capability tokens (`&` bitmask + allowed connection IDs). Defer MCP server endpoints until Phase 2 of the coding harness (`D-132`). |
| D-130 | Keep Google Sign-In (`D-122`) strictly for identity; automatically allocate one Shiftwork-managed Git workspace per company (`git init -b main`, local managed folder first and cloud storage later), and keep external GitHub repo linking opt-in via a GitHub App (`EXT-01`). |
| D-131 | Keep the coding harness in the Shiftwork monorepo (`runner/` + `execution-workspace`) using ephemeral per-run `git worktree` slots with bounded local concurrency rather than 1 persistent container per agent. |
| D-132 | Run one Shiftwork Long-Living Harness over Universal ACP (`codex-acp` / `app-server`, `claude-agent-acp`, `agy acp`, and future ACP agents) plus `shiftwork-mcp` for BOTH API keys and local subscriptions—adding DeepSeek-inspired Router/Workers, Spill-Store, Reference Graph, Watchdog, Initializer, Independent Evaluator, and 3-tier Memory/Dreaming on top of ACP. |
| D-133 | Require headless browser self-verification (`verify_web_preview`) plus a fresh-context Independent Evaluator against frozen sprint criteria for web deliverables, and render outputs inside a strictly sandboxed UI preview frame alongside diffs and merge/approval controls. |

## Code and data

One Spring Boot application is organized by feature. Its deployment and capacity are separate design choices. See [production checks](../../backend/README.md#what-production-ready-means).

| ID | Decision |
| --- | --- |
| D-109 | Use jOOQ for database queries and Flyway to apply database changes in order. |
| D-110 | Build the browser app with React and TypeScript. Use the backend's HTTP API. Add live updates when the user needs them. |
| D-113 | Supabase Auth signs people in. Spring Security checks their sessions. Shiftwork stores profiles and controls access to its companies. |
| D-114 | Use one Shiftwork database. Tag company data with its company ID and check a person's membership and role before granting access. |
| D-124 | Build the Spring Boot application in `:control-plane` and isolate database technology in `:database`. Feature services use repository interfaces. PostgreSQL implementations own SQL, transactions, and schema migrations. Store company ownership in its membership row. |

## Previous decisions

| ID | Previous decision | Status |
| --- | --- | --- |
| D-101, D-102 | Reproduce Paperclip across its full product scope as a learning project. | Replaced by D-115 and D-116. |
| D-104, P-101 | Pause implementation and pin the Paperclip reference to a commit. | Retired. |
| D-107 | Use a four-module Java and Spring Boot backend. | Replaced by D-123 and D-124. |
| D-108 | Use local Supabase Postgres and local file storage by default. | Local development option under D-115. |
| D-111 | Start execution with local Codex CLI and a mock adapter. | First real connection follows D-117. A test double can still help with automated tests. |
| D-112 | Require a Git repo per project and a separate worktree per run. | Updated by D-130 and D-131 for Shiftwork-managed company Git workspaces (`RUN-05`); external GitHub linking remains opt-in under `EXT-01`. |

The first planned demo is one complete path from company setup to a saved task result (P-102). The project name stays Shiftwork (P-103). Open decisions are listed with [project status](STATUS.md).

## Choice notes

- [Java vs. Go and agent workspace isolation](../doubts/choices/001-agent-workspaces-and-java-vs-go.md) · D-107, D-112, D-123
- [Supabase Postgres, Docker, and database alternatives](../doubts/choices/002-database-supabase-postgres-docker.md) · D-108, D-115
- [jOOQ, repository boundaries, and task claims](../doubts/choices/003-persistence-jooq-and-atomic-checkout.md) · D-109, D-124, RUN-02
- [Agent communication, SDKs, and context permissions](../doubts/choices/004-agent-communication-and-context.md) · Research proposal for RUN-01, RUN-02, RUN-06, RUN-12, EXT-02 and EXT-09

- [Phase 1 local runner delivery](../doubts/choices/005-local-runner-delivery.md) · D-125
- [Built-in chat, agent visibility, heavy logs, and tool isolation](../doubts/choices/006-built-in-chat-visibility-and-tool-isolation.md) · D-126, D-127, D-128, D-129
- [Agent coding harness, managed Git workspaces, and verification](../doubts/choices/007-coding-harness-workspaces-and-verification.md) · D-130, D-131, D-132, D-133
