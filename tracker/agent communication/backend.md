# Agent Communication, Traces, Heavy Logs & Per-Agent Tool Isolation — Backend Spec

> **Owner:** Backend Agent (`backend/**` only — do **not** modify `ui/**` or `runner/**`)
> **Paired UI Spec:** [ui.md](./ui.md) — every enum, route, query param, JSON field, and SSE event name below MUST stay 1:1 synchronized with `ui.md`.
> **Confirmed Decisions:** [006-built-in-chat-visibility-and-tool-isolation.md](../../docs/doubts/choices/006-built-in-chat-visibility-and-tool-isolation.md) (`D-126`, `D-127`, `D-128`, `D-129`).
> **Do not implement MCP endpoints in this sprint** — MCP comes in a follow-up sprint after this core ships.

---

## 1. Objectives & Non-Negotiable Boundaries

1. **Company-scoped ordered chat (`D-126`):**
   - Support both **1:1 Agent Chat** (`AGENT_DM`) and **Company Multi-Agent Channels** (`COMPANY_CHANNEL`), plus optional `TASK_THREAD`, inside Shiftwork's PostgreSQL database.
   - All threads, messages, participants, and agents are strictly scoped by `company_id` (e.g., `Test1` agents never interact with or see anything outside `Test1`).
2. **Agent-to-agent visibility & capped handoffs (`D-127`):**
   - Support both human `@AgentName` targeting (`targetAgentIds`) and automatic backend handoffs when an agent emits a structured `shiftwork-handoff` block inside a multi-agent thread.
   - Enforce `hop_depth <= 3` per user turn chain; at `hop_depth == 3`, reject further auto-handoff and append a visible `SYSTEM` message asking the human to reply to continue.
   - Link every agent reply back to its `task_runs` row (`run_id`, `parent_run_id`, `trace_id`) so the UI can render the full agent-to-agent trace tree.
3. **Heavy execution logs in blob storage (`D-128`):**
   - Implement `LocalDiskStorageService` for the existing [StorageService](../../backend/control-plane/src/main/java/com/shiftwork/storage/StorageService.java) interface (`put`/`get` under `${shiftwork.storage-dir}/run-logs/<companyId>/<runId>.ndjson`).
   - Save full prompt metadata (redacted), raw CLI/model chunks, and tool call traces as NDJSON via `StorageService`, and store only `log_storage_uri` on `task_runs`. Keep Postgres rows lean.
4. **Per-agent private tools (`GMAIL_READONLY`) & capability tokens (`D-129`):**
   - Add Google OAuth PKCE (`https://www.googleapis.com/auth/gmail.readonly`) storing encrypted refresh/access tokens in `shiftwork_runtime.user_tool_connections` via `SecretVaultService`.
   - Enforce strict `(company_id, owner_user_id, agent_id)` isolation via `agent_tool_grants`.
   - Load effective grants **once** at run start (backed by an in-memory cache keyed by `(agentId, permissionsVersion)`) and mint a **short-lived HMAC-SHA256 signed capability token** (`CapabilityTokenService`).
   - Tool execution verifies signature, expiry, in-memory revocation list, bitwise **`AND`** (`(capMask & requiredBit) == requiredBit` — **never** `XOR`), and `allowedToolConnectionIds.contains(connectionId)` with **zero DB calls per tool invocation**.
   - Keep `OutputRedactor` and write-only secret guarantees active on all logs, SSE events, DTOs, and Gmail snippets.

---

## 2. Architecture & Module Placement (Keep `DatabaseBoundaryTest` Green)

Respect all existing ArchUnit rules in [DatabaseBoundaryTest.java](../../backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java):
- **`:domain`** (`com.shiftwork.domain`, zero Spring/SQL/jOOQ):
  - Add enums/value objects as needed (`ChatThreadKind`, `ChatSenderKind`, `ToolKind`, `ToolCapabilityFlag` bit constants: `GMAIL_READ_METADATA = 1L`, `GMAIL_READ_BODY = 2L`, `GMAIL_READ_ALL = 3L`).
- **`:database`** (`com.shiftwork.database`, owns all SQL, jOOQ, and Flyway migrations):
  - Add `V10__agent_chat_traces_and_tool_grants.sql`.
  - Add **Repository interface + package-private `Postgres*Repository`** pairs:
    - `ChatRepository` + `PostgresChatRepository` (owned exclusively by `ChatService`)
    - `ToolGrantRepository` + `PostgresToolGrantRepository` (owned exclusively by `ToolGrantService`)
  - Register both repository ownership rules in `DatabaseBoundaryTest.onlyOwningServicesDependOnRepositoryInterfaces()`.
  - Extend `TaskRunRepository` / `PostgresTaskRunRepository` for `chat_thread_id`, `chat_message_id`, `parent_run_id`, `trace_id`, `log_storage_uri`, and trace tree queries.
- **`:control-plane`**:
  - `com.shiftwork.storage.LocalDiskStorageService` (`@Service` implementing `StorageService`).
  - `com.shiftwork.security.CapabilityTokenService` (HMAC-SHA256 sign/verify + in-memory revocation set + `(agentId, permissionsVersion)` Caffeine/ConcurrentHashMap cache).
  - `com.shiftwork.tools.*`: `ToolGrantService`, `ToolConnectionController`, `GoogleGmailOAuthService`, `GoogleGmailOAuthController`, `GmailReadService` (read-only Gmail REST client using `RestClient`/`HttpClient`).
  - `com.shiftwork.chat.*`: `ChatService`, `ChatController`, `ChatStreamService`, `ChatRunOrchestrator` (context assembly, handoff parser, hop-depth guard, trace builder).
  - Update `AuthSecurityConfiguration` to `permitAll()` on `GET /api/oauth/google-gmail/callback` and require `HUMAN_AUTHORITY` on `/api/oauth/google-gmail/authorize` and `/api/companies/**` chat/tool routes.

---

## 3. Flyway Migration: `V10__agent_chat_traces_and_tool_grants.sql`

Create `backend/database/src/main/resources/db/migration/V10__agent_chat_traces_and_tool_grants.sql`:

1. **`shiftwork_agent.agents`**:
   - `ADD COLUMN permissions_version INTEGER NOT NULL DEFAULT 1`
2. **`shiftwork_work.chat_threads`**:
   - `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`
   - `company_id UUID NOT NULL REFERENCES shiftwork_company.companies(id) ON DELETE CASCADE`
   - `owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users(id) ON DELETE CASCADE`
   - `thread_kind TEXT NOT NULL CHECK (thread_kind IN ('AGENT_DM', 'COMPANY_CHANNEL', 'TASK_THREAD'))`
   - `primary_agent_id UUID REFERENCES shiftwork_agent.agents(id) ON DELETE SET NULL`
   - `task_id UUID REFERENCES shiftwork_work.tasks(id) ON DELETE SET NULL`
   - `title VARCHAR(160) NOT NULL CHECK (btrim(title) <> '')`
   - `next_seq BIGINT NOT NULL DEFAULT 1`
   - `created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`
   - `updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`
   - Indexes on `(company_id, updated_at DESC)` and `(company_id, primary_agent_id, owner_user_id)`
3. **`shiftwork_work.chat_thread_participants`**:
   - `thread_id UUID NOT NULL REFERENCES shiftwork_work.chat_threads(id) ON DELETE CASCADE`
   - `company_id UUID NOT NULL`
   - `agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents(id) ON DELETE CASCADE`
   - `joined_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`
   - `PRIMARY KEY (thread_id, agent_id)`
4. **`shiftwork_work.chat_messages`**:
   - `id UUID PRIMARY KEY DEFAULT gen_random_uuid()`
   - `company_id UUID NOT NULL`
   - `thread_id UUID NOT NULL REFERENCES shiftwork_work.chat_threads(id) ON DELETE CASCADE`
   - `seq BIGINT NOT NULL`
   - `sender_kind TEXT NOT NULL CHECK (sender_kind IN ('HUMAN', 'AGENT', 'SYSTEM'))`
   - `sender_user_id UUID REFERENCES shiftwork_auth.users(id) ON DELETE SET NULL`
   - `sender_agent_id UUID REFERENCES shiftwork_agent.agents(id) ON DELETE SET NULL`
   - `reply_to_message_id UUID REFERENCES shiftwork_work.chat_messages(id) ON DELETE SET NULL`
   - `run_id UUID REFERENCES shiftwork_work.task_runs(id) ON DELETE SET NULL`
   - `hop_depth INTEGER NOT NULL DEFAULT 0 CHECK (hop_depth >= 0 AND hop_depth <= 3)`
   - `body_text TEXT NOT NULL`
   - `handoff_target_agent_id UUID REFERENCES shiftwork_agent.agents(id) ON DELETE SET NULL`
   - `linked_task_id UUID REFERENCES shiftwork_work.tasks(id) ON DELETE SET NULL`
   - `created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`
   - `UNIQUE (thread_id, seq)`
   - Sequence allocation MUST happen atomically in Postgres (`UPDATE shiftwork_work.chat_threads SET next_seq = next_seq + 1, updated_at = clock_timestamp() WHERE id = ? RETURNING next_seq - 1`).
5. **`shiftwork_work.task_runs` extensions**:
   - `ADD COLUMN chat_thread_id UUID REFERENCES shiftwork_work.chat_threads(id) ON DELETE SET NULL`
   - `ADD COLUMN chat_message_id UUID`
   - `ADD COLUMN parent_run_id UUID REFERENCES shiftwork_work.task_runs(id) ON DELETE SET NULL`
   - `ADD COLUMN trace_id UUID`
   - `ADD COLUMN log_storage_uri VARCHAR(500)`
   - Index on `(chat_thread_id, created_at)` and `(trace_id, created_at)`
   - Also relax `task_runs.trigger_kind` if needed (or add `'CHAT'` alongside `'ON_DEMAND'`, `'SCHEDULED'`, `'HANDOFF'`, `'RETRY'`, `'TEST'` — check `V7__tasks_runs_docs_audit.sql` constraint `task_runs_trigger_kind_check` and update it + `RunTrigger.java` enum to include `CHAT`!).
6. **`shiftwork_runtime.user_tool_connections`**, **`shiftwork_runtime.tool_oauth_states`**, **`shiftwork_runtime.agent_tool_grants`**:
   - `user_tool_connections`: `(id, company_id, owner_user_id, tool_kind CHECK ('GMAIL_READONLY'), account_label, encrypted_refresh_token BYTEA, refresh_iv BYTEA length 12, encrypted_access_token BYTEA, access_iv BYTEA, access_expires_at, status CHECK ('CONNECTED','NEEDS_REAUTH','REVOKED'), created_at, updated_at)`.
   - `tool_oauth_states`: mirror `oauth_login_states` from `V8`, adding `tool_kind` (`'GMAIL_READONLY'`).
   - `agent_tool_grants`: `(id, company_id, agent_id, tool_connection_id, owner_user_id, capability_mask BIGINT NOT NULL CHECK (capability_mask >= 0), created_at, updated_at, UNIQUE (agent_id, tool_connection_id))`.

---

## 4. Exact REST & SSE API Contracts (1:1 with `ui.md`)

All company endpoints check company ownership / membership via `CompanyService.requireOwner(user, companyId)` (and personal tool operations additionally verify `owner_user_id == callerUserId`).

### 4.1 Chat Threads, Messages, Handoffs & Traces

| Method & Path | Request | Response (`2xx`) & Behavior |
| --- | --- | --- |
| `GET /api/companies/{companyId}/chat/threads` | Query: `kind?`, `agentId?` | `200 ChatThreadSummary[]` |
| `POST /api/companies/{companyId}/chat/threads` | `{ threadKind, title?, primaryAgentId?, participantAgentIds?, taskId?, reuseExisting?: boolean }` | `201 ChatThreadDetail` (if `reuseExisting` is true for `AGENT_DM` and an active thread exists for `(companyId, ownerUserId, primaryAgentId)`, returns existing thread as `200`/`201`) |
| `GET /api/companies/{companyId}/chat/threads/{threadId}` | — | `200 ChatThreadDetail` (`participants[]`) |
| `PATCH /api/companies/{companyId}/chat/threads/{threadId}` | `{ title?, participantAgentIds? }` | `200 ChatThreadDetail` (validates all `participantAgentIds` belong to `companyId`) |
| `GET /api/companies/{companyId}/chat/threads/{threadId}/messages` | Query: `afterSeq?`, `beforeSeq?`, `aroundMessageId?`, `limit?` (default 100, max 200; cursor params mutually exclusive) | `200 ChatMessage[]` ordered by `seq ASC` |
| `GET /api/companies/{companyId}/chat/threads/{threadId}/messages/{messageId}/replies` | Query: `afterSeq?`, `limit?` (default 100, max 200) | `200 ChatMessageRepliesResponse`: `{ parent, replies, totalReplies, hasMore, nextAfterSeq }` |
| `POST /api/companies/{companyId}/chat/threads/{threadId}/messages` | `{ body, targetAgentIds?: UUID[], replyToMessageId?: UUID }` | `201 PostChatMessageResponse`: `{ userMessage: ChatMessage, triggeredRuns: ChatTriggeredRun[] }` |
| `POST /api/companies/{companyId}/chat/threads/{threadId}/cancel` | `{ runIds?: UUID[], cancelQueued?: boolean }` (default `cancelQueued: true`) | `200 CancelChatRunsResponse`: `{ threadId, cancelQueued, stoppingRuns, cancelledRuns, remainingQueuedRuns, systemMessage }` |
| `GET /api/companies/{companyId}/chat/threads/{threadId}/stream` | `Accept: text/event-stream`, optional `Last-Event-ID` / `?afterSeq=` | SSE events: `chat.message`, `chat.run.started`, `chat.run.status`, `chat.run.token`, `chat.run.part`, `chat.run.tool`, `chat.run.completed`, `chat.heartbeat` (replays missed messages + active/queued runs + buffered run parts on connect) |
| `POST /api/companies/{companyId}/chat/messages/{messageId}/turn-into-task` | `{ title?, assignedAgentId?: UUID, priority? }` | `201 TaskSummary` (creates task from message body, updates `chat_messages.linked_task_id`, returns created task; `409` if already linked) |
| `GET /api/companies/{companyId}/chat/threads/{threadId}/traces` | — | `200 AgentTraceSpan[]` |
| `GET /api/companies/{companyId}/runs/{runId}/log` | — | `200 { runId, storageAvailable: boolean, entries: RunLogEntry[] }` |

#### DTO Shapes (exact JSON keys)
```json
// ChatThreadSummary
{
  "id": "uuid",
  "companyId": "uuid",
  "threadKind": "AGENT_DM | COMPANY_CHANNEL | TASK_THREAD",
  "title": "string",
  "primaryAgentId": "uuid | null",
  "taskId": "uuid | null",
  "participantAgents": [{ "id": "uuid", "name": "string", "slug": "string", "jobTitle": "string", "status": "ACTIVE", "avatarCharacterVersion": "string", "avatarPaletteId": "string" }],
  "lastMessageSeq": 12,
  "lastMessagePreview": "string | null",
  "updatedAt": "iso-8601"
}

// ChatMessage
{
  "id": "uuid",
  "threadId": "uuid",
  "seq": 12,
  "senderKind": "HUMAN | AGENT | SYSTEM",
  "senderUserId": "uuid | null",
  "senderAgentId": "uuid | null",
  "senderDisplayName": "string",
  "replyToMessageId": "uuid | null",
  "replyCount": 0,
  "runId": "uuid | null",
  "hopDepth": 0,
  "bodyText": "string",
  "contentParts": [],
  "handoffTargetAgentId": "uuid | null",
  "linkedTaskId": "uuid | null",
  "createdAt": "iso-8601"
}

// AgentTraceSpan
{
  "runId": "uuid",
  "parentRunId": "uuid | null",
  "traceId": "uuid",
  "chatMessageId": "uuid | null",
  "agentId": "uuid",
  "agentName": "string",
  "provider": "OPENAI | ANTHROPIC | GEMINI | ...",
  "authKind": "LOCAL_CHATGPT_SUBSCRIPTION | LOCAL_CLAUDE_SUBSCRIPTION | LOCAL_ANTIGRAVITY_SUBSCRIPTION | ...",
  "billingModel": "LOCAL_BYO | SUBSCRIPTION_ALLOWANCE | API_METERED | MANUAL_UNKNOWN",
  "status": "QUEUED | RUNNING | SUCCEEDED | FAILED | CANCELLED | TIMED_OUT",
  "cancelRequested": false,
  "hopDepth": 0,
  "durationMs": 1420,
  "inputTokens": 410,
  "outputTokens": 195,
  "toolCallsSummary": [{ "toolKind": "GMAIL_READONLY", "action": "SEARCH", "accountLabel": "alice@gmail.com", "allowed": true, "summary": "3 messages matched" }],
  "logAvailable": true,
  "failureMessage": "string | null",
  "startedAt": "iso-8601 | null",
  "finishedAt": "iso-8601 | null"
}
```

### 4.2 Structured Handoff & Context Assembly Rules

1. **Targeting agents from a human message (`POST .../messages`):**
   - For `AGENT_DM`: target defaults to `[thread.primaryAgentId]`.
   - For `COMPANY_CHANNEL`: resolve targets from explicit `targetAgentIds` plus `@slug` / `@Name` mentions matched against `thread.participantAgents` (deduplicated, active agents only; reject paused/archived targets with clear system note or `409`).
2. **Executing a chat run:**
   - Assemble prompt: `[Agent AGENTS.md] + [Authorized tool summary & optional Gmail results] + [Replying To excerpt when replyToMessageId is set] + [Recent N messages (e.g. last 20) from thread with inline reply references] + [Multi-agent handoff instructions if thread has >1 participant]`.
   - When the run completes, append an `AGENT` row to `chat_messages` (`run_id = runId`, `hop_depth = parentHopDepth`), write full NDJSON log via `StorageService`, and set `task_runs.log_storage_uri`.
   - When cancelled (`POST .../chat/threads/{threadId}/cancel` or `POST .../runs/{runId}/cancel`): queued runs transition immediately to `CANCELLED` (`log_storage_uri` written, `chat.run.completed` emitted), `RUNNING` runs set `cancel_requested = true` (`chat.run.status` emitted) and abort in-flight HTTP/CLI execution cleanly without appending an `AGENT` reply or spawning handoffs, and thread-level cancel appends a durable `SYSTEM` summary message.
3. **Structured Handoff Parsing (Max 3 Hops):**
   - Instruct agents in multi-agent threads that to pass work to another participant agent, they may append:
     ````
     ```shiftwork-handoff
     {"toAgentSlug":"second-agent","brief":"Write the journal article using these findings."}
     ```
     ````
   - Parse this block on completion. Verify target agent belongs to the **same `company_id`** and participates in the thread.
   - If `hopDepth < 3`: strip raw JSON block (replace with clean readable badge/note or store `handoffTargetAgentId`), enqueue the child run (`parent_run_id = runId`, same `trace_id`, `hop_depth = hopDepth + 1`) targeting the recipient agent!
   - If `hopDepth >= 3`: do **not** trigger another run; insert a `SYSTEM` message `"Agent handoff limit reached (3 hops). Reply to continue."`.

### 4.3 Per-Agent Tool Grants & Gmail OAuth Endpoints

| Method & Path | Request / Query | Response & Behavior |
| --- | --- | --- |
| `GET /api/companies/{companyId}/tools/gmail/available` | — | `200 { configured: boolean }` |
| `POST /api/companies/{companyId}/tools/gmail/start` | `{ returnOrigin?: string }` | `200 { authorizeUrl: string }` (requires `SHIFTWORK_GOOGLE_GMAIL_CLIENT_ID` + `SHIFTWORK_VAULT_KEY`) |
| `GET /api/oauth/google-gmail/callback` | `?state=&code=&error=` | `302` redirect to `<origin>/companies/{companyId}/settings/connections?gmail=connected\|error` (public `permitAll`, verifies single-use `state_hash`) |
| `GET /api/companies/{companyId}/tools/connections` | — | `200 ToolConnectionSummary[]` (strictly `owner_user_id == caller` — never exposes tokens or another user's connections) |
| `DELETE /api/companies/{companyId}/tools/connections/{toolConnectionId}` | — | `204` (only owner; deletes grants + revokes tokens + bumps `permissions_version` + evicts capability cache) |
| `GET /api/companies/{companyId}/agents/{agentId}/tool-grants` | — | `200 AgentToolGrantView[]` |
| `PUT /api/companies/{companyId}/agents/{agentId}/tool-grants` | `{ toolConnectionId: UUID, capabilityMask: number }` | `200 AgentToolGrantView` (verifies `owner_user_id == caller` on `toolConnectionId` AND `agent` belongs to `companyId`; increments `permissions_version`, evicts cache) |
| `DELETE /api/companies/{companyId}/agents/{agentId}/tool-grants/{grantId}` | — | `204` (only grant owner; increments `permissions_version`, adds token/grant revocation in memory) |

#### Config Properties (`application.yml` & `.env.example` — NEVER read `.env`)
- `shiftwork.capability-signing-key`: `${SHIFTWORK_CAPABILITY_SIGNING_KEY:}` (32-byte base64 HMAC secret; required in `prod`/`production`, ephemeral random fallback permitted only outside `prod` for local dev/tests).
- `shiftwork.google-gmail.client-id`: `${SHIFTWORK_GOOGLE_GMAIL_CLIENT_ID:}`
- `shiftwork.google-gmail.client-secret`: `${SHIFTWORK_GOOGLE_GMAIL_CLIENT_SECRET:}`
- `shiftwork.google-gmail.redirect-uri`: `${SHIFTWORK_GOOGLE_GMAIL_REDIRECT_URI:}`
- `shiftwork.google-gmail.auth-url`: `${SHIFTWORK_GOOGLE_GMAIL_AUTH_URL:https://accounts.google.com/o/oauth2/v2/auth}`
- `shiftwork.google-gmail.token-url`: `${SHIFTWORK_GOOGLE_GMAIL_TOKEN_URL:https://oauth2.googleapis.com/token}`
- `shiftwork.google-gmail.api-base-url`: `${SHIFTWORK_GOOGLE_GMAIL_API_BASE_URL:https://gmail.googleapis.com}`

#### Gmail Execution Integration in Chat Runs
- When `ChatRunOrchestrator` prepares a run for `agentId`:
  1. Fetch cached `(agentId, permissionsVersion)` grants and mint a short-lived HMAC capability token (`CapabilityTokenService`).
  2. If the capability token grants `(capMask & GMAIL_READ_METADATA) != 0` for a bound `toolConnectionId` AND the user/handoff asks for email context (or queries Gmail via `GmailReadService.searchRecent(capabilityToken, toolConnectionId, query, maxResults)`):
     - `GmailReadService` **must** verify the HMAC capability token in memory (`verify(token, GMAIL_READ_METADATA, toolConnectionId, expectedOwnerUserId)`).
     - Refresh Google access token using `user_tool_connections` encrypted refresh token if expired, call Gmail REST API (`messages.list` + `messages.get`), redact secrets/headers via `OutputRedactor`, log the tool call summary to NDJSON blob + `AgentTraceSpan`, and pass only the sanitized excerpts into the agent prompt.
  3. **Strict Isolation Proof:** If Agent B (even in the same company `Test1`) attempts `GmailReadService` for Agent A's `toolConnectionId`, `CapabilityTokenService.verify` rejects it in memory (`403 TOOL_ACCESS_DENIED`) with zero DB queries and zero Gmail API calls.

---

## 5. Required Backend Tests & Acceptance Gates

Before reporting done:
1. **Unit tests (zero DB):**
   - `CapabilityTokenServiceTest`: HMAC tamper rejection, expiry rejection, bitwise `&` mask enforcement (`READ_METADATA` cannot call `READ_BODY`), wrong `agentId` / `ownerUserId` / `companyId` rejection, immediate in-memory revocation on `permissions_version` bump.
   - `ChatControllerTest` (`@WebMvcTest`): auth checks (`401` unauthenticated), thread/message DTO validation, `turn-into-task`, trace & run-log endpoints.
   - `ToolConnectionControllerTest` (`@WebMvcTest`): Gmail OAuth `start` + `permitAll` callback + grant CRUD authorization.
   - `DatabaseBoundaryTest`: ArchUnit passes with all new packages/repositories.
2. **PostgreSQL Integration tests (`com.shiftwork.integration.*` with Testcontainers + `HttpServer` mocking Google OAuth & Gmail API):**
   - End-to-end 1:1 DM + multi-agent channel `@mention` -> real `task_runs` execution -> structured `shiftwork-handoff` triggers Agent B (`parent_run_id` + `trace_id`) -> stops cleanly at `hop_depth = 3`.
   - Heavy NDJSON log written via `LocalDiskStorageService`, `log_storage_uri` saved in `task_runs`, readable via `GET .../runs/{runId}/log`.
   - Gmail OAuth PKCE callback -> encrypted token storage -> `agent_tool_grants` bound to Agent A -> Agent A reads mocked Gmail message -> **Agent B in same company `Test1` is strictly blocked from Agent A's Gmail connection** -> cross-company isolation verified (`404`).
3. **Full verification command:**
   - `cd backend && JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home ./gradlew test --offline --rerun-tasks` -> verify **0 failures, 0 errors, and `skipped=0`** in `backend/build/test-results/test/TEST-*.xml`.
