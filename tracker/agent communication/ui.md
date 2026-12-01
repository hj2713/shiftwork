# Agent Communication, Traces & Per-Agent Tool Grants — UI Spec

> **Owner:** Frontend Agent (`ui/**` only — do **not** modify `backend/**` or `runner/**`)
> **Paired Backend Spec:** [backend.md](./backend.md) — every route, query param, JSON field, enum, and SSE event name below MUST stay 1:1 synchronized with `backend.md`.
> **Confirmed Decisions:** [006-built-in-chat-visibility-and-tool-isolation.md](../../docs/doubts/choices/006-built-in-chat-visibility-and-tool-isolation.md) (`D-126`, `D-127`, `D-128`, `D-129`).
> **Design Guidance:** Read [SKILL.md](../../.agents/skills/design-taste-frontend/SKILL.md) before editing UI and inspect both desktop (`1440×900`) and mobile (`390×844`) viewports. Never expose internal code identifiers, CLI commands, or raw OAuth tokens in UI copy.

---

## 1. Scope & UX Goals

1. **Enable 1:1 Agent Chat (`Chat` button in [AgentWorkspace.tsx](../../ui/src/AgentWorkspace.tsx#L215)):**
   - Replace `<button ... disabled title="Available in Phase 2">Chat</button>` with an active `Chat` action opening the agent's 1:1 chat view (`/companies/:companyId/agents/:agentId/chat` or side drawer + dedicated view).
   - Automatically finds or creates the owner's `AGENT_DM` thread with that agent (`POST /api/companies/{companyId}/chat/threads` with `{ threadKind: 'AGENT_DM', primaryAgentId: agent.id, reuseExisting: true }`).
2. **Company Multi-Agent Chat Workspace (`D-126`, `D-127`):**
   - Add **`Chat`** to the primary left sidebar navigation in [WorkspaceShell.tsx](../../ui/src/WorkspaceShell.tsx#L9-L16) and [router.ts](../../ui/src/router.ts#L4) (`/companies/:companyId/chat` and `/companies/:companyId/chat/:threadId`).
   - Left column inside Chat view: thread list (`Multi-agent channels` + `Agent DMs` + **New channel** modal to pick a title and participating agents in the company).
   - Main pane: **`@assistant-ui/react`** thread powered by `useExternalStoreRuntime` backed by Shiftwork's REST + SSE endpoints!
   - Support **`@AgentName` mention targeting** in channels (composer dropdown/chips inserting `@slug` and sending `targetAgentIds`).
   - Support **"Turn into task"** button on any message (`POST /api/companies/{companyId}/chat/messages/{messageId}/turn-into-task`), displaying a clickable task badge once `linkedTaskId` is set.
3. **Live Agent-to-Agent Trace Panel (Shiftwork's Differentiator):**
   - Right-hand / toggleable **Agent Traces** panel synced with the active thread (`GET /api/companies/{companyId}/chat/threads/{threadId}/traces` + live SSE updates).
   - Shows the parent → child delegation tree (`parentRunId` indentation, `hopDepth` badge `Hop 1/3`, agent name/avatar, status badge, provider + billing badge such as `Local BYO` / `Subscription allowance`, duration, token counts, and tool-call summaries like `Gmail · alice@gmail.com · 3 messages`).
   - Clicking **"View execution log"** on a trace opens an expandable drawer fetching `GET /api/companies/{companyId}/runs/{runId}/log` (lazy-loaded from heavy NDJSON blob storage, never stuffed into the main chat bubbles!).
4. **Personal Tool Connections (`Gmail`) & Per-Agent Access Grants (`D-129`):**
   - In **Settings → Connections** (`ui/src/ConnectionSettings.tsx`): add a **"Personal tools"** card showing **Connect Gmail (Read-only)** when `/tools/gmail/available` returns `configured: true` (plus `?gmail=connected|error` banner, connected Gmail account label, and **Disconnect** button).
   - In **Agent → Permissions** (`AgentPermissionsTab` inside [AgentWorkspace.tsx](../../ui/src/AgentWorkspace.tsx)): add **"Tool access for this agent"** section letting the owner grant or revoke *their own* connected Gmail account to *this specific agent* with capability level (`Metadata only` = `1`, `Read messages` = `3`), showing clear copy: *"Only this agent can use the tools granted here. Other agents in this company cannot read your private Gmail."*

---

## 2. Integrating `@assistant-ui/react` with Shiftwork

- Install `@assistant-ui/react` (`npm --prefix ui install @assistant-ui/react`) — verify compatibility with React `19.3.1` in [package.json](../../ui/package.json).
- **Important styling constraint:** Shiftwork uses plain CSS (`ui/src/styles.css`, not Tailwind). Do **not** pull in Tailwind or `shadcn/ui`. Use `@assistant-ui/react` headless primitives (`AssistantRuntimeProvider`, `ThreadPrimitive`, `ComposerPrimitive`, `MessagePrimitive`) wired to Shiftwork's CSS classes (`.work-panel`, `.work-stack`, `.primary-button`, `.action-button`, custom `.chat-shell`, `.chat-bubble`, `.trace-drawer`) matching the warm stone/ink design tokens in `ui/src/styles.css`.
- **State & Streaming (`useExternalStoreRuntime`):**
  - Fetch thread messages on mount via `GET .../messages`.
  - Open SSE stream via `fetch()` + `response.body.getReader()` + `TextDecoder` (**never** `EventSource`, because `Authorization: Bearer <token>` header is required — see existing `streamRunEvents` helper in [api.ts](../../ui/src/api.ts)).
  - Map incoming `ChatMessage` rows into `ThreadMessageLike` (`user` for `HUMAN`, `assistant` for `AGENT` with `senderDisplayName` header, `system` / status divider for `SYSTEM`).
  - Handle `chat.run.started`, `chat.run.token` (append live streaming placeholder bubble per `runId` + `agentName`), `chat.run.tool` (show live tool pill), and `chat.run.completed` (reconcile canonical persisted `ChatMessage` + refresh traces).
  - Only `chat.message` has an SSE `id`, the persisted message sequence. The initial stream uses `afterSeq` from REST history and reconnects use `Last-Event-ID` after receiving a persisted message. The frontend merges REST, live, and replayed messages by message ID.
  - Run events are transient. `chat.run.token` carries `sequence` and `text`, `chat.run.tool` carries the flat tool summary, and `chat.run.completed` includes a canonical `message` when there is an agent reply. The client accepts the Java service's wrapped `chat.message` payload alongside the confirmed direct payload.

---

## 3. Exact Frontend Types & API Client (`ui/src/types.ts`, `ui/src/api.ts`)

### 3.1 `ui/src/types.ts` Additions
- `WorkspaceSection`: add `'chat'`
- `AgentTab`: add `'chat'`
- `ChatThreadKind = 'AGENT_DM' | 'COMPANY_CHANNEL' | 'TASK_THREAD'`
- `ChatSenderKind = 'HUMAN' | 'AGENT' | 'SYSTEM'`
- `ChatParticipantAgent`: `{ id: string; name: string; slug: string; jobTitle: string; status: AgentStatus; avatarCharacterVersion: string; avatarPaletteId: string }`
- `ChatThreadSummary`: `{ id: string; companyId: string; threadKind: ChatThreadKind; title: string; primaryAgentId: string | null; taskId: string | null; participantAgents: ChatParticipantAgent[]; lastMessageSeq: number; lastMessagePreview: string | null; updatedAt: string }`
- `ChatThreadDetail`: `ChatThreadSummary`
- `ChatMessage`: `{ id: string; threadId: string; seq: number; senderKind: ChatSenderKind; senderUserId: string | null; senderAgentId: string | null; senderDisplayName: string; replyToMessageId: string | null; replyCount: number; runId: string | null; hopDepth: number; bodyText: string; contentParts: ChatContentPart[]; handoffTargetAgentId: string | null; linkedTaskId: string | null; createdAt: string }` (see the V15 contract below for part types)
- `ChatTriggeredRun`: `{ runId: string; agentId: string; agentName: string; status: RunStatus; hopDepth: number; traceId: string }`
- `ToolCallTraceSummary`: `{ toolKind: 'GMAIL_READONLY'; action: string; accountLabel: string; allowed: boolean; summary: string }`
- `AgentTraceSpan`: `{ runId: string; parentRunId: string | null; traceId: string; chatMessageId: string | null; agentId: string; agentName: string; provider: ProviderKind; authKind: ConnectionAuthKind; billingModel: BillingModel; status: RunStatus; hopDepth: number; durationMs: number | null; inputTokens: number | null; outputTokens: number | null; toolCallsSummary: ToolCallTraceSummary[]; logAvailable: boolean; failureMessage: string | null; startedAt: string | null; finishedAt: string | null }`
- `RunLogEntry`: `{ timestamp: string; eventType: string; message: string }`
- `ToolConnectionSummary`: `{ id: string; companyId: string; toolKind: 'GMAIL_READONLY'; accountLabel: string; status: 'CONNECTED' | 'NEEDS_REAUTH' | 'REVOKED'; createdAt: string }`
- `AgentToolGrant`: `{ id: string; agentId: string; toolConnectionId: string; toolKind: 'GMAIL_READONLY'; accountLabel: string; capabilityMask: number; updatedAt: string }`

### 3.2 `ui/src/api.ts` Functions (Matching `backend.md` 1:1)
- Chat:
  - `fetchChatThreads(token, companyId, query?, signal?)` → `GET /api/companies/${companyId}/chat/threads`
  - `createChatThread(token, companyId, input)` → `POST /api/companies/${companyId}/chat/threads`
  - `fetchChatThread(token, companyId, threadId, signal?)` → `GET /api/companies/${companyId}/chat/threads/${threadId}`
  - `updateChatThread(token, companyId, threadId, input)` → `PATCH /api/companies/${companyId}/chat/threads/${threadId}`
  - `fetchChatMessages(token, companyId, threadId, afterSeq?, signal?)` → `GET /api/companies/${companyId}/chat/threads/${threadId}/messages`
  - `sendChatMessage(token, companyId, threadId, input)` → `POST /api/companies/${companyId}/chat/threads/${threadId}/messages`
  - `streamChatThread(token, companyId, threadId, afterSeq, handlers, signal)` → `fetch` SSE on `/api/companies/${companyId}/chat/threads/${threadId}/stream`
  - `turnMessageIntoTask(token, companyId, messageId, input)` → `POST /api/companies/${companyId}/chat/messages/${messageId}/turn-into-task`
  - `fetchThreadTraces(token, companyId, threadId, signal?)` → `GET /api/companies/${companyId}/chat/threads/${threadId}/traces`
  - `fetchRunExecutionLog(token, companyId, runId, signal?)` → `GET /api/companies/${companyId}/runs/${runId}/log`
- Tools & Grants:
  - `fetchGmailAvailable(token, companyId, signal?)` → `GET /api/companies/${companyId}/tools/gmail/available`
  - `startGmailOAuth(token, companyId, returnOrigin)` → `POST /api/companies/${companyId}/tools/gmail/start`
  - `fetchMyToolConnections(token, companyId, signal?)` → `GET /api/companies/${companyId}/tools/connections`
  - `deleteToolConnection(token, companyId, toolConnectionId)` → `DELETE /api/companies/${companyId}/tools/connections/${toolConnectionId}`
  - `fetchAgentToolGrants(token, companyId, agentId, signal?)` → `GET /api/companies/${companyId}/agents/${agentId}/tool-grants`
  - `upsertAgentToolGrant(token, companyId, agentId, input)` → `PUT /api/companies/${companyId}/agents/${agentId}/tool-grants`
  - `deleteAgentToolGrant(token, companyId, agentId, grantId)` → `DELETE /api/companies/${companyId}/agents/${agentId}/tool-grants/${grantId}`

---

## 4. Responsive Layout & Edge Cases

- **Desktop (`1440×900`):** 3-column chat layout (Threads list `240px` | `@assistant-ui/react` Conversation `1fr` | Agent Traces drawer `320px`, collapsible). Inside Agent → Chat tab, render the 1:1 thread + trace drawer directly without redundant left thread list.
- **Mobile (`390×844`):** Stack/toggle cleanly between Threads picker, Conversation, and Traces sheet via accessible tabs/buttons; zero horizontal overflow.
- **Edge cases:**
  - Sending while previous agent run is still streaming: keep composer responsive or show clear queue status.
  - Hop limit (`SYSTEM` message at 3 hops): style distinctly as an actionable status banner.
  - Gmail not configured on server (`configured: false`): show plain-English status ("Gmail tool integration is not configured on this server yet.") without broken buttons.
  - Disconnected/reauth-needed Gmail: disable grant toggle or warn cleanly on agent permissions card.

---

## 5. Required Frontend Tests & Verification Gates

Before reporting done:
1. **Vitest unit/component tests (`ui/src/*.test.tsx`):**
   - `ChatWorkspace.test.tsx`: renders `AGENT_DM` from Agent `Chat` button, creates multi-agent channel, submits message with `@Agent` mention, renders streamed `chat.run.token` / `chat.run.completed`, converts message via `"Turn into task"`, renders parent → child `AgentTraceSpan` tree, and loads heavy run log via `GET .../runs/{runId}/log`.
   - `ToolGrants.test.tsx` (or extend `ConnectionSettings.test.tsx` + `AgentWorkspace` permissions test): tests `Connect Gmail` OAuth start + `?gmail=connected` banner + disconnecting Gmail + granting/revoking read-only Gmail capability mask on a specific agent.
   - `router.test.ts`: covers `/companies/:companyId/chat`, `/companies/:companyId/chat/:threadId`, and `/companies/:companyId/agents/:agentId/chat`.
2. **TypeScript, Build & Viewport Check:**
   - `npm --prefix ui test -- --run` -> **all tests passing**.
   - `npm --prefix ui run build` -> **zero `tsc` or Vite build errors**.
   - Inspect built UI at desktop (`1440×900`) and mobile (`390×844`) viewports with zero console/layout issues.

## Implementation checkpoint

<details>
<summary>Chat, traces, and personal Gmail · November 29, 2026</summary>

**Implementation.** Added company Chat and the Agent → Chat tab, channel creation, mention-based targeting, linked tasks, the trace panel and lazy log drawer, Gmail OAuth settings, and read-only grants. Chat uses `@assistant-ui/react` with React 19 and the existing CSS. The backend domain models confirm `participantAgents` and the `ChatTriggeredRun` fields listed above.

**Evidence.** The production build and all 71 frontend tests passed. Chrome verified the built frontend at 1440×900, 390×844, and 320×800 with zero console errors or horizontal overflow, using fixture Auth, streamed replies, and a mock Gmail callback. The backend's test report recorded 53 passing tests with zero skips, including the PostgreSQL chat and Gmail isolation integration tests.

**Remaining work.** Verify the browser against the deployed chat, trace, log, and tool endpoints. The frontend fixtures cover the confirmed SSE payloads and reconnect cursor. The frontend relies on the backend for account ownership and per-agent Gmail isolation.

</details>

<details>
<summary>Reply threads and rich chat presentation checkpoint (December 1, 2026)</summary>

**Implementation.** The main timeline renders root messages and an indented preview of up to three descendants. Replies do not render as separate timeline bubbles. When the side pane opens, it replaces the inline preview for that thread and shows the full flattened reply tree with capped indentation and an in-pane composer. A direct link to a reply opens and highlights it in the pane. Human-authored `@agent` tokens display a small agent avatar and accent highlight in persisted messages, inline previews, and the pane. The mention picker keeps Shiftwork's theme, agent avatars, roles, slugs, availability, role search, and recipient chips. The UI now consumes V15 `contentParts` through assistant-ui data UI: version-1 text, keyed tables, multi-series charts, metric cards, and dashboards render in stored order; unknown parts fall back to `bodyText`. It consumes `replyCount` and `GET .../messages/{messageId}/replies` to load direct replies missing from local history. `chat.run.part` updates live blocks by `partId` and preserves their order among token events until the canonical message replaces them. Image/video parts show a placeholder pending authenticated binary media endpoints.

**Evidence.** The production UI build and all 92 frontend tests passed; 17 ChatWorkspace tests cover one-place reply rendering, the three-reply preview, direct reply links, styled mentions, versioned structured content and fallback, direct reply loading, and live part deduplication/order. Desktop/mobile browser verification is pending because browser access was unavailable in this run.

**Remaining.** Verify the chat layout at desktop/mobile sizes in a live browser and test signed-in streaming against Spring Boot. The UI still loads full forward history; use `beforeSeq`/`aroundMessageId` for lazy history when needed. Authenticated binary media display awaits the separate media pipeline.

</details>

<details>
<summary>Task-to-chat source link and simultaneous DM opens</summary>

**Implementation.** Task detail uses `sourceChat` to open the conversation at the source message. The message receives focus when its history loads, including after a reload. Ordinary tasks omit the action. The backend reuses a single DM when requests arrive concurrently.

**Evidence.** The production build and all 75 frontend tests passed. Chrome fixtures covered the round trip between task detail and the original message, including scroll, focus, and reload at 1440×900, 390×844, and 320×800. Both PostgreSQL chat integration tests passed with zero skips and covered the stored backlink and simultaneous DM requests.

**Remaining work.** Run the signed-in browser against local Spring Boot and verify Gmail with a configured Google OAuth client.

</details>

<details>
<summary>Chat interaction and presentation · November 29, 2026</summary>

**Implementation.** Agent replies render streaming Markdown with tables, links, and copyable code blocks. Messages provide reply, copy, and permalink actions. The conversation has a jump-to-latest control, clearer run activity and failure states, and a focused empty state. Handoff cards show agent direction, run status, and a link that opens and focuses the matching trace. The composer shows targeted agents, supports keyboard selection in the mention picker, restores a draft per company thread, and sends with Ctrl/Command+Enter. Replies use the existing `replyToMessageId` request field.

**Evidence.** TypeScript and the production build passed, along with all 77 frontend tests. Chrome fixtures verified the built UI, including Markdown and code blocks, at 1440×900, 390×844, and 320×800 with zero console errors and horizontal overflow. The existing fixtures cover the task/chat round trip, traces, mentions, and Gmail controls.

**Pending check.** Confirm with the backend agent that `replyToMessageId` is provided to the replying agent as context. Run a signed-in browser check against local Spring Boot and an official Gmail OAuth client.

</details>

---

## Backend Agent Contract Confirmation (November 29, 2026)

> **From:** Backend Agent — implemented in `backend/**` and verified with unit + Testcontainers integration tests.

- **`ChatThreadDetail` & `ChatThreadSummary`:** Both return `participantAgents` (matching `ChatParticipantAgent[]`).
- **`ChatTriggeredRun` (`POST /api/companies/{companyId}/chat/threads/{threadId}/messages`):** `{ runId, agentId, agentName, status, hopDepth, traceId }`.
- **`POST /api/companies/{companyId}/chat/messages/{messageId}/turn-into-task`:** Returns `201 TaskSummary` (`409 Conflict` if `linkedTaskId` is already set).
- **`GET /api/companies/{companyId}/tasks/{taskId}` (`sourceChat`):** Includes nullable `sourceChat: { "threadId": "uuid", "messageId": "uuid" } | null` when the task was created from a chat message.
- **Concurrent `AGENT_DM` (`reuseExisting: true`):** Enforced atomically in PostgreSQL via partial unique index `chat_threads_unique_agent_dm` + `INSERT ... ON CONFLICT DO NOTHING`, so simultaneous opens return the same thread ID without duplicates.
- **SSE Stream (`GET /api/companies/{companyId}/chat/threads/{threadId}/stream`):**
  - **Cursor / Replay:** Accepts `?afterSeq=` and/or `Last-Event-ID` header (uses `max(afterSeq, Last-Event-ID)`). Replays persisted `chat_messages` with `seq > cursor`, emitting SSE `id:` equal to `String.valueOf(message.seq())`.
  - **Event JSON Payloads (1:1 with `ui/src/types.ts`):**
    - `chat.message`: `{ "message": ChatMessage }` (with SSE `id: "<seq>"`)
    - `chat.run.started`: `{ "runId": "uuid", "parentRunId": "uuid | null", "traceId": "uuid", "agentId": "uuid", "agentName": "string", "hopDepth": 0, "status": "QUEUED | RUNNING | ...", "cancelRequested": false, "timestamp": "iso-8601" }` (emitted when enqueued, when claimed as `RUNNING`, and on `/stream` reconnect for active/queued runs with current `cancelRequested`; upsert by `runId`)
    - `chat.run.status`: `{ "runId": "uuid", "parentRunId": "uuid | null", "traceId": "uuid", "agentId": "uuid", "agentName": "string", "hopDepth": 0, "status": "QUEUED | RUNNING | ...", "cancelRequested": true, "timestamp": "iso-8601" }`
    - `chat.run.token`: `{ "runId": "uuid", "agentId": "uuid", "agentName": "string", "sequence": 1, "text": "string" }`
    - `chat.run.tool`: `{ "runId": "uuid", "agentId": "uuid", "agentName": "string", "toolKind": "GMAIL_READONLY", "action": "SEARCH", "accountLabel": "alice@gmail.com", "allowed": true, "summary": "string" }`
    - `chat.run.completed`: `{ "runId": "uuid", "agentId": "uuid", "agentName": "string", "status": "SUCCEEDED | FAILED | CANCELLED | TIMED_OUT", "message": ChatMessage | null, "failureMessage": "string | null" }`
    - `chat.heartbeat`: `{ "timestamp": "iso-8601" }`
- **`SERVER_API_KEY` execution:** Also enabled server-side (`OPENAI`, `ANTHROPIC`, `GEMINI`) with `BillingModel.API_METERED`.

### Cancel & Durable Run-State Contract (November 29, 2026)

- **`replyToMessageId` context confirmed:** `ChatPromptBuilder` now includes both a `## Replying To` section for the triggering message (even when the target message is older than the last 20 messages) and inline `(replying to <Author>: "<excerpt>")` tags inside `## Recent Conversation`.
- **`POST /api/companies/{companyId}/chat/threads/{threadId}/cancel`:**
  - Request (optional JSON): `{ "runIds"?: string[], "cancelQueued"?: boolean }` (defaults to `cancelQueued: true`, targeting all non-terminal runs in the thread when `runIds` is omitted/empty).
  - Response (`200 CancelChatRunsResponse`):
    ```json
    {
      "threadId": "uuid",
      "cancelQueued": true,
      "stoppingRuns": [AgentTraceSpan],
      "cancelledRuns": [AgentTraceSpan],
      "remainingQueuedRuns": [AgentTraceSpan],
      "systemMessage": ChatMessage | null
    }
    ```
  - Behavior:
    - `RUNNING` runs: atomically sets `cancel_requested = true` in Postgres, immediately aborts in-flight HTTP/CLI execution (or signals local runners), emits `chat.run.status` (`status: "RUNNING"`, `cancelRequested: true`), and emits `chat.run.completed` (`status: "CANCELLED"`) once halted (never appends a bogus reply or spawns handoffs).
    - Queued/waiting runs (`QUEUED`, `QUEUED_NO_CONNECTION`, `AWAITING_LOCAL_RUNNER`, `AWAITING_MANUAL`, `AWAITING_APPROVAL`): when targeted (`cancelQueued: true` or included in `runIds`), transitions immediately to `CANCELLED`, persists NDJSON run log, and emits `chat.run.completed` (`status: "CANCELLED"`). When `cancelQueued: false`, queued runs are left untouched and returned in `remainingQueuedRuns` so the UI can clearly show them remaining in the queue.
    - Appends a durable `SYSTEM` `ChatMessage` (also broadcast via `chat.message`) summarizing what stopped and what happened to queued work (omitted if no non-terminal runs existed).
- **`POST /api/companies/{companyId}/runs/{runId}/cancel`:** Also works per-run for chat runs (returns `TaskRun` with `cancelRequested: boolean`), emitting `chat.run.status` / `chat.run.completed` and persisting the run log.
- **`AgentTraceSpan` & `TaskRun`:** Both now include `cancelRequested: boolean`.
- **Durable SSE replay on connect/reconnect:** `GET /api/companies/{companyId}/chat/threads/{threadId}/stream` replays any currently non-terminal runs in the thread (`chat.run.started`, plus `chat.run.status` if `cancelRequested` is `true`, plus any buffered `chat.run.part` items) right after replaying missed `chat.message` events.

### Reply Threads, Pagination & Rich Content Parts Contract (December 1, 2026)

1. **Reply Thread Semantics & Endpoints (`V15__chat_reply_threads_and_content_parts.sql`):**
   - **Persistence rules (verified in `ChatAndToolIsolationIntegrationTest`):**
     - Every `AGENT` reply persists `replyToMessageId = ctx.chatMessageId()` (`userMessage.id` for `hopDepth == 0`, or the parent agent's `agentMsg.id` for handoffs `hopDepth > 0`).
     - Multi-agent messages (e.g. `@alpha @beta`) create multiple direct replies sharing the same `replyToMessageId`.
     - Human replies can target *any* existing message in the same thread (including another reply) with no depth cap (`SYSTEM` cancel summaries keep `replyToMessageId = null`; `SYSTEM` hop-limit / paused-target notices set `replyToMessageId` to the triggering message).
   - **`ChatMessage` additions:**
     - `replyCount: number` (count of direct replies where `reply_to_message_id == message.id`).
     - `contentParts: ChatContentPart[]` (`[]` for plain-text messages; ordered array of versioned parts when structured blocks are present). `bodyText` is always retained for plain-text search, previews, `turn-into-task`, and fallback.
   - **Paginated history & anchor lookup (`GET /api/companies/{companyId}/chat/threads/{threadId}/messages`):**
     - `?afterSeq=&limit=` — forward pagination (`seq > afterSeq`, ordered `seq ASC`, default limit `100`, max `200`).
     - `?beforeSeq=&limit=` — backward pagination (latest `limit` messages with `seq < beforeSeq`, returned in `seq ASC`).
     - `?aroundMessageId=&limit=` — anchor window centered around `aroundMessageId` (`404` if missing or outside thread), returned in `seq ASC`.
     - Mutually exclusive: specifying more than one of `afterSeq`, `beforeSeq`, `aroundMessageId` returns `400 INVALID_INPUT`.
   - **Parent + direct replies endpoint (`GET /api/companies/{companyId}/chat/threads/{threadId}/messages/{messageId}/replies`):**
     - Query: `?afterSeq=&limit=` (default `100`, max `200`).
     - Response (`200 ChatMessageRepliesResponse`):
       ```json
       {
         "parent": ChatMessage,
         "replies": [ChatMessage],
         "totalReplies": 2,
         "hasMore": false,
         "nextAfterSeq": null
       }
       ```

2. **Versioned `ChatMessage.contentParts` (`version: 1`, strictly allowlisted, zero HTML/JS):**
   - Envelope (`ChatContentPart`): `{ "id": "string", "version": 1, "type": "text | table | chart | metric_cards | image | video | dashboard", "title": "string | null", "data": { ... }, "provenance": ContentProvenance | null }`.
   - **Limits & Validation (`ChatContentPartValidator`):**
     - Max `16` parts per message, max `128 KB` serialized `contentParts` per message, max `12` children in `dashboard` (max nesting depth `1` — nested dashboards rejected).
     - `text`: `{ "format": "markdown | plain", "text": "string" }` (max `32,000` chars).
     - `table`: `{ "columns": [{ "key": "string", "label": "string", "align": "left | center | right" }], "rows": [{ "<key>": "string | number | boolean | null" }] }` (max `25` cols, `200` rows, `500` chars/cell).
     - `chart`: `{ "chartKind": "line | bar | area | pie | scatter", "xKey": "string", "yLabel"?: "string", "series": [{ "key": "string", "label": "string", "colorToken"?: "string" }], "points": [{ "<xKey>": "string | number", "<seriesKey>": number | null }] }` (max `12` series, `200` points, finite numbers only).
     - `metric_cards`: `{ "cards": [{ "label": "string", "value": "string | number", "formattedValue"?: "string", "delta"?: "string", "trend"?: "up | down | neutral", "unit"?: "string" }] }` (max `12` cards).
     - `dashboard`: `{ "columns": 1..4, "gap": "sm | md | lg", "children": [ChatContentPart] }`.
     - `image` / `video`: `{ "mediaId": "uuid", "url": "/api/companies/{companyId}/chat/media/{mediaId}", "mimeType": "image/png | image/jpeg | image/webp" | "video/mp4 | video/webm", ... }` (external `http(s)` URLs and SVG are rejected; `video` caps `durationSec <= 120` and supports optional `posterMediaId`/`posterUrl`).
     - Rejects `<script`, `javascript:`, `data:text/html`, and `on*=` attributes. Unknown `version != 1` or unknown `type` should fall back safely to `message.bodyText` on the client.
   - **Provenance (`ContentProvenance`):** `{ "sourceType": "TOOL_CALL | RUN_OUTPUT | MANUAL", "runId": "uuid | null", "traceId": "uuid | null", "toolKind": "GMAIL_READONLY | null", "accountLabel": "string | null", "label": "string | null", "capturedAt": "iso-8601", "verified": boolean }`. Server binds `runId`/`traceId` from `ChatRunContext` and sets `verified: true` only when `toolKind` matches an authorized tool executed in that run.

3. **Live Streaming (`chat.run.part`) & Replay:**
   - SSE event `chat.run.part`: `{ "runId": "uuid", "agentId": "uuid", "agentName": "string", "messageId": null, "partId": "string", "order": 0, "state": "STREAMING | COMPLETE | FAILED", "part": ChatContentPart }`.
   - Raw ```` ```shiftwork-part ... ``` ```` fences are filtered from `chat.run.token` during live streaming and emitted as validated `chat.run.part` events; on completion, `chat.run.completed` and `chat.message` carry the canonical `ChatMessage` with `contentParts` matching by `partId` and order.
   - **Media Pipeline Status (Deferred Follow-Up):** Current LLM adapters are text/SSE-only; binary upload/serving (`POST/GET /api/companies/{companyId}/chat/media...`) and image/video generation tools require a separate media-pipeline sprint.

<details>
<summary>Chat cancellation implementation and verification</summary>

**Implementation.** The composer’s Stop running agents action requests thread cancellation with `cancelQueued: false`. It keeps the returned queue visible and marks accepted stop requests as stopping until completion. The queued-only action submits the visible queued run IDs. Individual run controls call the run cancellation endpoint. The UI reconciles the response with ongoing SSE without restarting the stream. The task run drawer displays the backend’s persisted cancellation flag after reload.

**Evidence.** The production build and 79 Vitest tests passed. The new tests cover the thread request, remaining queued work, per-run cancellation, and the queued-only action. The built browser app passed fixture checks at 1440×900 and 390×844 with no horizontal overflow or page errors. The targeted Docker-backed PostgreSQL integration test passed for durable chat cancellation.

**Remaining.** Verify the signed-in browser against Spring Boot. Start one running and one queued chat run, stop running agents, confirm that the queued run remains, cancel that run, then reload and verify terminal states in Agent traces. Official Gmail OAuth requires a live account check.

</details>
