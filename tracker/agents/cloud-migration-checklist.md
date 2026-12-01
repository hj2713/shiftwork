# Cloud Execution Migration Checklist

> **Scope:** Areas requiring changes when enabling **24/7 cloud execution** (`D-115`) alongside Shiftwork's initial **on-device execution** (`shiftwork-runner` / local CLI) and server-stored company, agent, and task state (`backend/database`, `backend/control-plane`, `ui/`).
> **Rule:** Canonical state (`companies`, `agents`, `tasks`, `company_documents`, `audit_events`) already lives in Postgres; only credentials, transport, scheduling, storage, and egress boundaries shift.

---

## 1. Auth & Provider Subscriptions (`oaiapp_` vs. Local Tokens)

| Area | On-Device Today | Cloud Execution Requirement | Stack Touchpoints |
| :--- | :--- | :--- | :--- |
| **OpenAI ChatGPT** | Local `~/.codex/auth.json` or OSS `dynamic_agent_client` on user's disk | **Must** use approved commercial SIWC `oaiapp_` client ID (`request-client-id`); importing local `auth.json` or using `dynamic_agent_client` on servers is **forbidden** (SIWC Terms §1) | `backend/control-plane` (PKCE OAuth), `ui/` (Connect flow) |
| **Token Rotation** | Managed locally by Codex CLI | Store encrypted access + single-use ~30d refresh tokens in `ai_connections`; acquire Postgres row lock `SELECT ... FOR UPDATE` before refresh to prevent concurrent runs invalidating tokens (`AF-088`) | `backend/database` (`ai_connections`), `OAuthRefreshCoordinator` |
| **Anthropic / Google Subs** | User runs local `claude` / `gemini` CLI signed in on device | **Permanently BYOK API / Manual Handoff (`AF-074`) only** — Anthropic and Google prohibit third-party cloud apps from proxying consumer subscription OAuth (`AI-CONNECTIONS.md`) | `ProviderConnectionResolver`, `ui/` connection picker |
| **Org / Shared Keys** | Local user scope | Enforce `Company Shared Default` = **Org API Keys ONLY**; reject personal SIWC attachments at API & UI boundaries | `ProviderConnectionResolver`, `ui/` Runtime tab |

---

## 2. OpenAI SIWC Cloud Inference Constraints (`OpenAiSiwcAdapter`)

- **Endpoint & Flags:** Call `POST /v1/responses` with `store: false` and `stream: true` (never `/v1/chat/completions`; Spring Boot workers must parse SSE even for headless scheduled runs and reconcile usage on `response.completed`).
- **Prompt Compilation:** Map `AGENTS.md` + persona rules to top-level `instructions` or `developer` role items; **never** emit `{role: "system"}`.
- **Model Catalog:** Populate `ui/` model pickers from `GET /v1/models` filtered strictly by `visibility == "list"`.
- **Unsupported Surfaces:** Strip `/v1/files`, Assistants, Embeddings, Image/Audio, Batch, File Search, Code Interpreter, computer use, hosted MCP, and `tool_search` via `RuntimeCapabilities` (`supportsFileUpload = false`, `supportsHostedMcp = false`, `requiresStoreFalse = true`).
- **Memory & History:** SIWC exposes zero ChatGPT memories/history and enforces `store: false` — inject relevant `ORG-07` conversation turns, task artifacts, and agent scratchpad notes directly from `backend/database` Postgres (`AF-108`, `AF-078`).
- **Admin Disablement:** Surface `403` / `disabled_by_admin` (ChatGPT Business/Enterprise workspace toggles) as `RunFailureKind.NEEDS_REAUTH` / `CAPABILITY_UNSUPPORTED`.

---

## 3. Secret Vault & Encryption

- **Envelope Encryption:** Replace local-only keys / runner env files with KMS-backed master key + per-record AES-GCM data keys for `ai_connections.encrypted_secret` and connector credentials (`backend/control-plane`, `backend/database`).
- **Key Rotation:** Track key version / `rotated_at` metadata (`AF-123`) so background re-wrapping runs without downtime.
- **Zero Exposure (`AF-034`, `AF-124`):**
  - DTOs and `ui/` responses must never project decrypted secrets or refresh tokens (`AF-034`).
  - Streaming/persistence output redactor (`AF-124`) must scrub `sk-`, `sk-ant-`, `AIza`, and bearer tokens before writing `task_runs` or `audit_events`.
- **Backend-Proxied Connectors (`AF-089`, `AF-122`):** Never expose raw tokens via `GET /agents/me/secrets` (`AF-039` excluded); execute external API calls through `backend/control-plane` proxies (`AF-089`) or issue short-lived, run-scoped TTL leases (`AF-122`) auto-revoked on completion/cancellation.

---

## 4. Execution Transport, Queues & Sandboxing

| Concern | On-Device Today | Cloud Migration Change |
| :--- | :--- | :--- |
| **Runtime Transport** | Local subprocess / CLI via `shiftwork-runner` (`LocalBridgeRunnerAdapter`) | Cloud HTTP/SSE clients (`OpenAiResponsesApiAdapter`, `AnthropicMessagesApiAdapter`, `GeminiApiAdapter`, `OpenAiSiwcAdapter`) in `backend/control-plane` |
| **Work Claiming** | Runner polls outbound WebSocket | Postgres durable queue using `SKIP LOCKED` + atomic checkout (`UPDATE tasks SET active_run_id = :runId WHERE id = :taskId AND active_run_id IS NULL`, partial unique index on `task_runs`, `AF-142`) |
| **Timeouts, Cancellation & Restarts** | Kill local child process | Enforce per-run/HTTP timeouts (`RunRequest`), persist `cancel_requested_at` in Postgres, abort in-flight JDK `HttpClient` SSE streams, and reconcile interrupted/stale runs on worker boot (`RUN-10`) |
| **Custom Endpoints & Webhooks** | Local LAN / localhost access | Enforce SSRF private-IP/metadata blocklist (`169.254.169.254`, RFC1918) + egress domain allowlist (`AF-120`) for `AF-071` OpenAI-compatible URLs and outbound webhooks |

---

## 5. Scheduling, Rate Limits & Multi-Tenant Noisy Neighbors

- **24/7 Scheduling (`AF-047`):** Move from laptop-awake execution to cloud `@Scheduled` / `SKIP LOCKED` workers honoring `interval_sec`, `cooldown_sec`, and `skip_when_no_actionable_work` (`RUN-03`); queue as `QUEUED_NO_CONNECTION` when no credential resolves.
- **Shared NAT IP Backoff:** Outbound cloud workers share NAT/egress IPs — honor provider `429` `Retry-After` headers with jittered exponential backoff (`RETRYABLE_TRANSIENT` / `RATE_LIMITED_WINDOW`) and surface `AF-115` rolling 5h/weekly saturation warnings.
- **Concurrency & Rate Caps (`AF-132`):** Enforce per-agent (`maxConcurrentRuns`, RPM, daily cap) and per-company limits in `backend/control-plane` before claiming runs.
- **Strict Tenant & User Isolation:** `ProviderConnectionResolver` must **never** fall back from User B's agent onto User A's personal SIWC or personal API key. Offboarding (`AF-090`) revokes personal `ai_connections` and marks affected agents `NEEDS_REASSIGNMENT` in one transaction.

---

## 6. Files, Repos & External Email / Webhooks

- **Storage (`D-115`):** Replace `SHIFTWORK_STORAGE_DIR` (`./data/storage` in `application.yml`) and local disk prompts (`AF-020` excluded) with managed cloud object storage (S3 / Supabase Storage) for attachments, exports, and artifacts.
- **Repositories (`AF-154`):** Cloud agents cannot touch local laptop paths; bind project repos via GitHub App installation tokens (branch/PR operations via API or ephemeral clone) or explicitly route repo/CLI tasks back to opt-in `shiftwork-runner` (`AF-072`, queuing as `RUNNER_OFFLINE` when unreachable).
- **Agent Email (`AF-091`, `AF-094`):**
  - Provision transactional inbound/outbound mail (Resend/Postmark/SES) with verified `SPF`, `DKIM`, and custom MX routing into `AF-141` triage inbox.
  - Guard against external prompt injection by keeping `AF-094` human approval before external send ON by default, enforcing `Reply-To` supervisor headers, and restricting outbound tool calls via `AF-120` allowlists.

---

## Quick Area Ownership Summary

| Codebase / Infra Area | Primary Cloud Migration Work |
| :--- | :--- |
| **`backend/database`** | Flyway migrations for `ai_connections` token lock/rotation fields, `SKIP LOCKED` run queue, `ledger_events` (`UNIQUE (run_id, sequence)`), and RLS/membership checks |
| **`backend/control-plane`** | `ProviderConnectionResolver`, `OAuthRefreshCoordinator` (`SELECT ... FOR UPDATE`), SSE `OpenAiSiwcAdapter` + API adapters, KMS envelope encryption, `AF-124` redactor, `AF-120` SSRF/egress guard, `AF-132` throttling |
| **`ui/`** | SIWC `oaiapp_` OAuth connect/reauth UX, `visibility == "list"` model picker, `Subscription` vs. `$USD` `UsageRecord` display, `AF-034` write-only secret banners, live SSE run stream |
| **Infra & DNS** | Secret manager/KMS keys, managed object storage (`D-115`), NAT egress IP pool, GitHub App creds, transactional email `SPF`/`DKIM`/MX records |
