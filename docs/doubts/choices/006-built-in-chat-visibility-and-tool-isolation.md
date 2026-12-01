# 006 — Built-in Chat, Agent Visibility, Heavy Logs, and Tool Isolation

Status: Confirmed (`D-126`, `D-127`, `D-128`, `D-129`). Implementation specs live in [backend spec](../../../tracker/agent%20communication/backend.md) and [UI spec](../../../tracker/agent%20communication/ui.md).

## Decisions

1. **Built-in Shiftwork chat first; Slack and Teams later as adapters (`D-126`)**
   - Ship both **1:1 Agent Chat** (from each agent's `Chat` action) and **Company Multi-Agent Channels** inside Shiftwork first on a single ordered-thread model (`thread`, monotonic `seq`, `author`, `run_id`, `reply_to_id`), with **"Turn into task"** conversion.
   - Use **`@assistant-ui/react`** (`useExternalStoreRuntime`) on the React UI over Shiftwork's `fetch` + SSE backend so streaming markdown, auto-scroll, and tool/trace cards work cleanly without rebuilding chat primitives from scratch.
   - Connect a company's existing Slack or Microsoft Teams workspace in a later phase as optional channel adapters over these canonical Shiftwork threads.

2. **Agent-to-agent visibility & capped handoffs (`D-127`)**
   - Every agent belongs strictly to one customer company (for example, `Test1`).
   - Inside multi-agent channels, support both human `@AgentName` mentions and automatic backend agent-to-agent handoffs via structured `shiftwork-handoff` blocks, capped at **3 hops** (`hop_depth <= 3`) to prevent infinite loops.
   - Surface a dedicated live **Agent-to-Agent Trace** panel showing who triggered whom, `parent_run_id` trees, tool usage, billing model, status, duration, and token counts.

3. **Relational chat state in Postgres; heavy run logs in blob storage (`D-128`)**
   - Keep `chat_threads`, `chat_messages`, and trace summary metadata in PostgreSQL (`:database` jOOQ + Flyway).
   - Write bulky execution logs, raw CLI stdout/stderr streams, and tool payloads as NDJSON files via `StorageService` (local disk in dev, S3/object storage in cloud), storing only the `log_storage_uri` pointer in `task_runs`.

4. **Per-agent private tools (Gmail) with capability tokens (`D-129`)**
   - Personal OAuth tool integrations (starting with read-only **Gmail**) belong strictly to one `(company_id, owner_user_id, agent_id)` grant. Other agents in the same company cannot access another person's Gmail.
   - Load effective grants once at run start (cached by `(agent_id, permissions_version)`) and issue a short-lived **HMAC-SHA256 signed capability token** encoding a bitwise `&` (`AND`) permission mask plus exact allowed `tool_connection_id` values. Tool endpoints verify the signature, mask, and owner in memory with zero per-call DB hits.
   - MCP server endpoints (`shiftwork-mcp`) remain deferred until Phase 2 of the coding harness ([Choice 007](007-coding-harness-workspaces-and-verification.md), `D-132`), where these exact capability tokens govern Universal ACP tool sessions.

## Alternatives Considered and Why Not

- **Creating a Slack or Teams workspace per solo user:** Not supported for general SaaS users (`admin.teams.create` requires Slack Enterprise Grid; Microsoft Teams requires M365 tenants).
- **Slack/Teams as the primary agent-to-agent bus:** Teams drops bot-to-bot messages and rate-limits rapid threads; Slack limits native `@mention` autocomplete to one bot user per app.
- **Bitwise `XOR` alone for access checks:** `XOR` (`^`) toggles bits rather than checking permissions; standard checks use bitwise `AND` (`(mask & required) == required`), paired with signed run tokens binding exact `owner_user_id` and `tool_connection_id`.
- **Hosted external agent-chat services (`sharednet.ai`) or Spring AI chat memory:** Routing company/personal mail data to external chat SaaS breaks tenant isolation, and Spring AI's `JdbcChatMemoryRepository` lacks company multi-agent rooms, handoffs, and trace ownership.
