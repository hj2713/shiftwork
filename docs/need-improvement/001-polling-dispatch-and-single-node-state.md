# 001 — Replace 4s DB Polling & Single-JVM Caches Before Horizontal Scaling

**Status:** Open (Known architectural debt for multi-node & high-throughput scale)  
**Target Phase:** Pre-public scale / multi-instance cloud deployment

---

## 1. Context & Where It Lives Today

1. **4-Second Database Polling Dispatcher:**
   - [RunDispatcher.java](../../backend/control-plane/src/main/java/com/shiftwork/run/RunDispatcher.java) runs a `@Scheduled` sweep every `4000ms` (`shiftwork.dispatch.interval-ms`) to:
     1. Trigger scheduled/recurring tasks whose `due_at <= now()`.
     2. Re-check `QUEUED_NO_CONNECTION` runs waiting for a rate-limited or offline connection to recover.
     3. Dispatch `QUEUED` server runs via `ServerRunExecutor` and [PostgresTaskRunRepository.java](../../backend/database/src/main/java/com/shiftwork/database/postgres/PostgresTaskRunRepository.java) (`FOR UPDATE SKIP LOCKED`).
2. **Single-JVM In-Memory State (`ConcurrentHashMap`):**
   - **Live SSE connections:** [ChatStreamService.java](../../backend/control-plane/src/main/java/com/shiftwork/chat/ChatStreamService.java) keeps active `SseEmitter` subscribers in an in-memory `ConcurrentHashMap<UUID, CopyOnWriteArrayList<Subscription>>`.
   - **Tool capability cache & revocation:** [CapabilityTokenService.java](../../backend/control-plane/src/main/java/com/shiftwork/security/CapabilityTokenService.java) caches agent grants (`grantsCache`), minimum allowed `permissions_version` (`minAgentVersion`), and `revokedGrants` / `revokedConnections` in local JVM memory.
   - **Local CLI login attempts:** [LocalCliSubscriptionService.java](../../backend/control-plane/src/main/java/com/shiftwork/connection/LocalCliSubscriptionService.java) tracks active login attempts in an in-memory map (local-dev only).

---

## 2. Why We Chose This Initially

- **Zero extra infrastructure for v1:** Shipping only Spring Boot + PostgreSQL avoids operating Redis, Kafka, RabbitMQ, or a separate scheduler service during early development.
- **Crash durability:** Because all run state (`task_runs`), schedules, and chat messages live in Postgres first, a backend restart loses zero queued work—the next 4s sweep picks it back up cleanly.
- **Fast local iteration:** `CapabilityTokenService` verifies tool permissions in memory with zero per-call DB overhead.

---

## 3. Flaws & Why It Breaks at Scale

1. **Up to 4-Second Cold-Start Latency:** Even when a user sends an interactive chat message, the run can sit in `QUEUED` for up to 4 seconds before `RunDispatcher` notices it.
2. **Idle DB Polling Tax:** Every running backend instance queries Postgres every 4 seconds even when zero runs are queued.
3. **Multi-Pod Contention:** With N backend replicas polling every 4s, DB connection pools and `task_runs` index scans scale linearly with replica count (even though `FOR UPDATE SKIP LOCKED` prevents double-claiming).
4. **Broken Multi-Instance Fan-Out & Revocation:**
   - **SSE split-brain:** If a user's SSE stream is connected to Pod A, and Pod B executes the run and calls `ChatStreamService.emitRunToken(...)`, Pod A's browser tab will **never** receive the live tokens.
   - **Revocation skew:** If an owner revokes a Gmail grant on Pod A, Pod B's `CapabilityTokenService` won't know about the bumped `minAgentVersion` until that token expires (up to 15 min) or Pod B reloads grants.

---

## 4. When & How to Fix It

### Trigger to Fix
- **Latency fix:** Before public beta (anytime interactive chat feels sluggish on initial turn).
- **Distributed state fix:** **Mandatory** before running `> 1` backend replica behind a load balancer.

### Fix Path
1. **Stage 1 (Still Postgres-only, 0ms Chat Latency):**
   - Trigger an immediate in-process wake-up (or Postgres `LISTEN` / `NOTIFY`) when `createChatRun` commits so interactive runs dispatch immediately instead of waiting up to 4s.
   - Relax the `@Scheduled` sweep to 30–60s as a fallback safety sweeper for missed notifications and scheduled tasks.
2. **Stage 2 (Multi-Instance / Microservice Ready):**
   - **SSE & Revocation Fan-Out:** Back `ChatStreamService` broadcasts and `CapabilityTokenService` revocation events with **Redis / Valkey Pub-Sub** (or store short revocation version entries in Redis).
   - **Queue Dispatch:** Move from DB polling to a **Transactional Outbox** table + message broker (SQS / Kafka / NATS / Redis Streams) so enqueueing a run and publishing the work event are atomic.
