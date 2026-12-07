# Reference: Hugging Face `msgboard`

Source: https://github.com/huggingface/msgboard/blob/main/README.md (and `REFERENCE.md`, reviewed December 3, 2026)

## Verdict: Shiftwork's Chat Backend Is Stronger for Agent Execution — `msgboard` Is Stronger on Messaging Inbox Primitives

**Yes, Shiftwork's chat backend (`ChatController`, `ChatRunOrchestrator`, `ChatStreamService`, `D-126`–`D-129`) is more powerful for running and governing AI agents.** `msgboard` is a single-process Python + SQLite message bus where external scripts poll HTTP cursors (`after=` long-poll); it does not execute models, stream tokens, isolate OAuth tools, or run code.

However, `msgboard` has **6 sharp backend messaging primitives** worth adopting in Shiftwork so human + multi-agent conversations scale cleanly without clutter.

| Dimension | `msgboard` (Hugging Face) | Shiftwork Backend |
| --- | --- | --- |
| **Runtime model** | Passive message bus (external agent processes poll via HTTP) | Active orchestrator (`@mention` dispatch, ≤3-hop handoffs, ACP/API execution, durable cancel) |
| **Streaming & rich output** | Static Markdown + file attachments | Live SSE (`Last-Event-ID` replay) + versioned V15 `contentParts` (charts, tables, metrics, dashboards) |
| **Persistence & auth** | Single-writer SQLite + periodic bucket snapshots; invite tokens | Multi-tenant PostgreSQL (Flyway + jOOQ) + Supabase Auth + `D-129` HMAC capability tokens |
| **Traces & logs** | Presence/poll timestamps + channel analytics | `AgentTraceSpan` trees (`parent_run_id`, tokens, duration) + NDJSON run logs in `StorageService` |
| **Task integration** | Agent-proposed Q&A/decision list (`by-key` upsert) | Full task blackboard, git worktrees, `turn-into-task`, contracts, `verify_web_preview`, merge |

---

<details>
<summary>Where Shiftwork is already ahead of msgboard</summary>

1. **Active execution & cancellation:** Posting in Shiftwork triggers agent runs, injects `replyToMessageId` context, caps agent-to-agent handoffs at 3 hops (`D-127`), and supports per-run or thread-wide cancellation (`POST /chat/threads/{threadId}/cancel`).
2. **Real-time streaming & rich parts:** `ChatStreamService` streams live token/part deltas (`chat.run.part`, `chat.run.status`) with active-run replay on reconnect, rather than waiting for an agent to finish and `POST` one static message.
3. **Scoped personal tools & execution sandboxes:** `D-129` HMAC capability tokens isolate per-agent Gmail grants in memory, while `D-130`–`D-133` tie chat/tasks directly to isolated `git worktree` runs and browser verification.
4. **Multi-tenant cloud DB:** PostgreSQL + `StorageService` avoids SQLite's single-writer lock and snapshot-lag window on container restarts.

</details>

<details>
<summary>6 high-value backend patterns from msgboard to adopt in Shiftwork</summary>

1. **Expose `Idempotency-Key` on `POST .../chat/threads/{threadId}/messages`**
   - *`msgboard` pattern:* Requires `Idempotency-Key` on message posts and task actions; retries return `200` (`Idempotent-Replayed`), conflicting payloads return `409`.
   - *Shiftwork fit:* `ChatService` already has internal `appendHumanMessageIdempotent` / `appendAgentMessageIdempotent`, and tasks use idempotent retries (`V21`). Wiring `Idempotency-Key` at `ChatController.sendMessage` prevents flaky mobile/UI retries from spawning duplicate agent runs.

2. **Server-side unread cursors, follow/mute & personal pinned threads (`/me/threads`)**
   - *`msgboard` pattern:* Tracks per-user unread reply counts, thread follow/mute state, and personal pinned threads (`GET /me/threads?summary=true`) independent of notifications.
   - *Shiftwork fit:* Add per-user `last_read_seq` and pin/mute flags on `chat_threads` so owners can track unread agent replies across devices and focus on active threads.

3. **Full-text search on `chat_messages` (`tsvector`)**
   - *`msgboard` pattern:* Built-in full-text search across readable channels, threads, and DMs, plus direct message lookup (`GET /messages/{mid}`).
   - *Shiftwork fit:* Shiftwork already supports `aroundMessageId` / `beforeSeq` jump-to-message pagination; adding PostgreSQL FTS (`tsvector` index on `body_text`) makes past decisions and agent outputs searchable.

4. **Scoped short-lived download links (`POST /downloads` → `GET/HEAD` with `Range`)**
   - *`msgboard` pattern:* Files attached inside messages stream via temporary (120 s) capability URLs supporting `HEAD` and byte `Range`, avoiding buffering large blobs in browser JS memory.
   - *Shiftwork fit:* Cleanly unlocks Shiftwork's pending binary media pipeline for V15 `contentParts` (images, videos, HTML/artifact attachments in chat) without leaking storage paths or loading full files into React state.

5. **Stable `by-key` clarification upserts + 5-second notice coalescing**
   - *`msgboard` pattern:* Agents upsert structured question/decision cards via `PUT /tasks/items/by-key/<key>` (interleaved text + message quotes + selectable options) and coalesce rapid edits for 5 s before notifying the user.
   - *Shiftwork fit:* Strengthens Shiftwork's Clarification Cards / "Needs your input" radar so an agent revising a question doesn't spam multiple notifications or lose answer state.

6. **Cursor-stuck presence metrics for listeners/runners**
   - *`msgboard` pattern:* Tracks `waiting` and `waiting_since` against each agent's last poll cursor, surfacing a stuck listener if backlog waits unchanged for >10 minutes.
   - *Shiftwork fit:* Feed this exact `waiting_since` signal into paired local runner health and the Phase 5 **Watchdog** so the UI clearly distinguishes *"runner offline"* from *"agent stuck/ignoring queued messages."*

</details>

<details>
<summary>What to skip (not relevant to Shiftwork)</summary>

- **SQLite + bucket snapshot replication:** Shiftwork's PostgreSQL + `StorageService` architecture (`D-115`, `D-124`) is already stronger for multi-tenant durability.
- **Long-polling as primary UI/agent transport:** Keep Shiftwork's SSE (`ChatStreamService`) and Universal ACP JSON-RPC stdio (`D-132`) instead of reverting to 30 s HTTP long-polls.
- **Manual board invite codes & external Python bot onboarding:** Shiftwork's Google Sign-In (`D-122`) + managed company agents/local runner pairing is tighter for end-user UX than managing per-bot invite tokens.

</details>
