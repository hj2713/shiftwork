# Shiftwork Backend Specification & Implementation Contract

> **Audience**: Dedicated Backend Coding Agent executing Phase 1–4 backend work in `backend/`.
> **Status**: Authoritative specification — every Java package, module dependency, ArchUnit rule, Flyway migration, enum, record, SPI, REST/SSE contract, and unit/integration test boundary below is binding.
> **Shared Contract Rule**: All enum names, enum values, JSON field names, path parameters, HTTP status codes, and SSE event shapes in this document MUST stay 1:1 synchronized with `tracker/agents/frontend.md`.
> **Baseline Sources**: Grounded in `backend/settings.gradle.kts`, `backend/build.gradle.kts`, `DatabaseBoundaryTest.java`, `CompanyControllerTest.java`, `AuthSecurityConfiguration.java`, `V1`–`V4` migrations, `tracker/agents/all-the-features.md`, and `tracker/agents/can-implement-features.md`.


## Implementation handoff · November 28, 2026

**Resume from this section.** Work is in the shared working tree. Keep the frontend agent’s changes in `ui/` and the original implementation contract below. Phase 1 is in progress. Phases 2–4 remain open.

<details open>
<summary>November 29 implementation and production-readiness audit</summary>

| Scope | Current status |
| --- | --- |
| Phase 1 local workflow | Core Java APIs, owner isolation, pairing, runner claim/events/completion, manual handoff, scheduling, task document links and SSE are implemented. Source macOS helper and local backend-host sign-in are separate paths. Live provider and browser acceptance remain open. |
| Phase 2 | Partial. Environment-gated OpenAI SIWC OAuth, refresh and execution are present. General cloud BYOK, cost ledger, budgets, approvals, emergency pause, hierarchy, delegation, working memory and document revisions are open. |
| Phases 3 and 4 | Open. V9 is a local-provider auth migration. It does not deliver teamwork. Earlier proposed V8/V9 phase migration numbers are planning references. Assign subsequent unused migration versions. |

**Production gap:** Server-executed runs receive a lease deadline, but the current lease reaper only visits paired runner IDs. A crashed backend worker can leave an unbound run RUNNING and block the task. Add server-run lease recovery and guard late completion with a claim identity before enabling these execution modes in production.

**Credential storage gap:** The macOS helper requires the OS keyring. The backend-host Codex mode separately copies an owner-restricted plaintext auth file under the configured storage directory. Treat this mode as local development. Before any hosted use, enforce a hard deployment boundary and use protected credential storage appropriate to that deployment.

**Verification:** 22 backend unit, MVC, runtime and architecture tests and 8 runner tests passed with zero skips. The current pass did not rerun PostgreSQL or browser tests. The prior 44-test PostgreSQL result below is historical. Focused tests are still missing for server-run recovery, credential-store failure paths and concurrent OAuth refresh.

</details>

### Confirmed product and frontend decisions

- Phase 1 stores server BYOK keys encrypted. Actual cloud BYOK execution starts in Phase 2. The Phase 1 resolver records `CLOUD_EXECUTION_UNAVAILABLE` for these keys, offers manual handoff when allowed and leaves scheduled work waiting when execution is unavailable. The resolver, scheduler and manual run lifecycle are implemented.
- The frontend confirms pairing by polling **one issued code** through `GET /api/runners/pairing-codes/{pairingCodeId}` using the issuing user’s JWT. The states are `PENDING`, `PAIRED`, and `EXPIRED`. On success the response includes the matching `runner` object (used by the frontend) and `runnerId`. The response also includes `pairingCodeId` and `expiresAt`. The pairing secret is returned only on issuance and the runner bearer token only on successful exchange. See [frontend contract](frontend.md) and [current API client](../../ui/src/api.ts).

### Working tree inventory

| Area | Implemented | Files to open |
| --- | --- | --- |
| Build and domain | Wired the five Gradle modules and root test dependencies. Added canonical enums, capability defaults, billing invariant, resolver and runtime adapter SPIs, agent settings/profile, runner protocol and audit event types. Added domain/runtime purity checks and service ownership checks for implemented repositories. | [Gradle settings](../../backend/settings.gradle.kts), [domain](../../backend/domain/src/main/java/com/shiftwork/domain/), [runtime SPI](../../backend/runtime-adapter/src/main/java/com/shiftwork/runtime/AgentRuntimeAdapter.java), [ArchUnit](../../backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java) |
| PostgreSQL | Added V5 agents, instructions and schedules, V6 credentials, runners and single-use pairing codes, and V7 tasks, runs, events, docs and audit. Includes unique active run per task, one root per agent, owner/pool checks, ciphertext requirements and non-metered cost nullability. Pairing codes store the exact paired runner FK. | [Migrations V5–V7](../../backend/database/src/main/resources/db/migration/) |
| Security | Human API route allowlist, DELETE/OPTIONS CORS and Last-Event-ID support. Separate stateless runner authentication chain using hashed, expiring, revocable tokens. Added AES-256-GCM key storage with per-connection/scope/principal AAD, production startup guard for missing key, output redactor and safe API error responses. | [Runner security](../../backend/control-plane/src/main/java/com/shiftwork/runner/RunnerSecurityConfiguration.java), [security services](../../backend/control-plane/src/main/java/com/shiftwork/security/), [API errors](../../backend/control-plane/src/main/java/com/shiftwork/api/ApiErrorHandler.java) |
| Agents and instructions | Owner-scoped list/filter, create, read, partial update, pause/resume, effective-connection inspection, instruction list/create/upsert/edit/delete. Create saves the agent, root AGENTS.md and schedule together. Edits lock the agent, preserve omitted settings, validate connection/runner bindings and guard root deletion/demotion. | [Agent controller and service](../../backend/control-plane/src/main/java/com/shiftwork/agent/), [agent repository](../../backend/database/src/main/java/com/shiftwork/database/PostgresAgentRepository.java) |
| Connections | Personal/company create and list, scoped delete, direct/company patch, write-only key rotation, verification metadata and masked summaries. Personal subscriptions are rejected in company pools. Resolver checks override, responsible-user default, company pool and manual tiers, including local runner liveness, provider and credential owner. Department pool has no data source until Phase 3. | [Connection service and resolver](../../backend/control-plane/src/main/java/com/shiftwork/connection/), [database access](../../backend/database/src/main/java/com/shiftwork/database/PostgresConnectionRepository.java) |
| Paired runners | Issue, inspect and redeem a single-use code, list devices, heartbeat and revoke. A 15-second reaper marks stale runners offline, fails their running work, releases task claims and records a system audit event. Claims, runner event uploads and run completion are implemented. | [Runner protocol handlers](../../backend/control-plane/src/main/java/com/shiftwork/runner/), [runner repository and reaper SQL](../../backend/database/src/main/java/com/shiftwork/database/PostgresRunnerRepository.java) |
| Task tracking and workspace counts | Owner-scoped task list, create, read and patch. Added atomic company-local issue keys, assignment checks, task audit entries, and persisted workspace counts. Task detail includes a stored company goal snapshot and ordered links to explicitly selected company documents. | [Task API](../../backend/control-plane/src/main/java/com/shiftwork/task/), [task repository](../../backend/database/src/main/java/com/shiftwork/database/PostgresTaskRepository.java) |
| Task run lifecycle and manual handoff | Added task starts, owner-scoped run history and reads, queued-run cancellation, and manual packet generation and result submission. Task starts lock the task and agent rows. Manual completion saves the redacted result, releases the task claim, and records an audit event in one transaction. Eligible local runs can be claimed with a stored input snapshot. Runner events and completion recheck authorization under a runner lock. Events redact structured payloads and deduplicate sequences. Runner completion releases the task claim while preserving task acceptance status. | [Run API](../../backend/control-plane/src/main/java/com/shiftwork/run/), [run repository](../../backend/database/src/main/java/com/shiftwork/database/PostgresTaskRunRepository.java) |
| Documents | Owner-scoped list, create, read and update. Updates increment the document version atomically and mutations record audit entries in the same transaction. Revision history and agent co-authoring remain Phase 2 work. | [Document API](../../backend/control-plane/src/main/java/com/shiftwork/doc/), [repository](../../backend/database/src/main/java/com/shiftwork/database/PostgresDocumentRepository.java) |
| Audit | Audit repository/service, redaction of summaries, and agent creation/status/settings events. The filtered activity HTTP aliases and run/task/document event writers are implemented. Phase 2 CSV export remains open. | [Audit service](../../backend/control-plane/src/main/java/com/shiftwork/audit/AuditService.java), [audit repository](../../backend/database/src/main/java/com/shiftwork/database/PostgresAuditRepository.java) |

### Verification checkpoint

All 44 backend tests passed with Docker-backed PostgreSQL and zero skips (`ConnectionControllerTest`, `OpenAiSiwcAdapterTest`, `ChatGptAuthIntegrationTest`, and all prior suite tests). Added environment-gated subscription sign-in (`V8__chatgpt_auth_modes.sql`, `V9__local_claude_and_antigravity_auth.sql`):
- **Local browser device-auth for ChatGPT (`SHIFTWORK_LOCAL_CHATGPT_ENABLED`, forced off in `prod`/`production` profiles):** `GET /api/me/connections/capabilities` + `POST /api/me/connections/local-chatgpt/start` + attempt poll/complete/cancel (`LocalCodexService`, `LocalCodexCredentialStore`, `SystemCodexProcessRunner`) and direct `QUEUED` execution via `ServerRunExecutor`. Keeps `auth.json` strictly on the local filesystem (`<storageDir>/local-codex/connections/<id>`) without requiring `Shiftwork Helper.app` or pairing codes.
- **Local-only browser OAuth + code-paste for Claude Code & Antigravity CLI (`SHIFTWORK_LOCAL_CLI_ENABLED`, forced off in `prod`/`production` profiles):** `POST /api/me/connections/local-subscriptions/{claude|antigravity}/start` + `/attempts/{attemptId}/code` + `/complete` + `/cancel` (`LocalCliSubscriptionService`, `LocalCliCredentialStore`, `SystemLocalCliRunner`). Runs `claude auth login --claudeai` (`LOCAL_CLAUDE_SUBSCRIPTION`, `ANTHROPIC`) and `agy acp --login` (`LOCAL_ANTIGRAVITY_SUBSCRIPTION`, `GEMINI`) via isolated PTY + `HOME`/`CLAUDE_CONFIG_DIR` (`<storageDir>/local-claude|local-antigravity/connections/<id>`), keeping credentials strictly on the user's local machine and never persisting tokens in PostgreSQL.
- **Cloud SIWC OAuth (`SHIFTWORK_OPENAI_SIWC_CLIENT_ID` + `SHIFTWORK_VAULT_KEY`):** `POST /api/me/connections/siwc/start`, `GET /api/oauth/openai-siwc/authorize`, `GET /api/oauth/openai-siwc/callback` (single-use PKCE state), `SELECT ... FOR UPDATE` token refresh (`OpenAiSiwcOAuthService`), and `OpenAiSiwcAdapter` (`store: false`, `stream: true`, `SUBSCRIPTION_ALLOWANCE`). Live OpenAI, Claude, and Antigravity account sign-ins/executions remain unverified against external provider servers from this sandbox.

All 37 earlier backend tests passed with Docker-backed PostgreSQL and zero skips after correcting timestamp binding for pairing-code and runner-token expiration. Coverage includes exact device pairing, code secrecy and isolation, runner revocation, agent edits and instruction root changes, and server-key fallback. The document and task integration cases cover version increments, persisted company counts, company-local task numbering, assignment clearing, partial updates, and company isolation. Run `./gradlew test --offline` from `backend/` and check the XML skipped count before reporting PostgreSQL coverage. The run integration test verifies simultaneous starts return one 201 and one 409, manual completion redacts the report and releases the claim, unauthorized reads return 404, queued runs can be cancelled, and paused agents reject starts. The runner claim test proves two eligible runners cannot both take the same attempt. It also verifies wrong-owner and wrong-company exclusion and that post-start edits do not alter the claim payload. The same integration now verifies duplicate event storage, structured secret redaction, foreign runner denial, terminal retries, active-slot release, task status preservation, and agent overview/activity. The actual source runner process passed the browser workflow with a stub provider on one machine. Live provider and hosted Google sign-in remain unverified. The user chose to run the local Codex subscription smoke.

### Resume order and remaining acceptance work

1. Start by reading the test result below. Verify agent and connection JSON against the current frontend client. Add isolated controller, service, resolver, vault, token, capability and redactor tests with the shared fixture factory from §7. Exercise concurrent root replacement, duplicate pairing redemption, expiry and revoked-token races. Check local connections bound to a company-scoped runner during verification. Ensure credentials never enter persisted events or logs.
2. Populate the manual packet’s acceptance checklist when the task model supports it.
3. Verify scheduled pause and cooldown races, replay across reconnects, and the real runner installation path. The scheduler, queued redispatch and both SSE aliases are implemented.
4. Prove §8 Phase 1 against actual PostgreSQL, especially double-start, simultaneous runner claims, cancellation, disconnect and rollback. Unit tests use mocks/fakes. Confirm the frontend can pair a real test device, reopen the agent and complete manual handoff against the API.
5. Continue with V8 and Phase 2 only after the Phase 1 workflows are verified. Cloud BYOK adapters, production acceptance for the existing SIWC OAuth path, ledger/budgets, approvals, memory, document revisions and delegation are outstanding. V9/teamwork and V10/enterprise features remain outstanding. Follow §§6–9 for the complete acceptance matrix.

---

## 1. Strategic Execution Context (Execution-First Strategy)

Shiftwork follows a strict **Execution-First, Cloud-Workspace + On-Device-First** rollout:

| Phase | Execution Strategy & Canonical Scope |
| --- | --- |
| **Phase 1: On-Device Execution + Server-Stored Workspace** | Spring Boot (`:control-plane`) + PostgreSQL (`:database`) is the canonical workspace store for companies, agents, instruction files, connection metadata, encrypted server-stored BYOK API keys, paired local runners, tasks, runs, documents, and audit logs. **Execution starts on-device** via a paired outbound local runner bridge (`shiftwork-runner`) supporting **(a) local ChatGPT subscription** (Codex CLI / OSS SIWC tokens kept strictly on the user's device per OpenAI SIWC Terms §1 — **never** imported to or stored on Shiftwork servers) and **(b) local OR server-stored BYOK API keys** (OpenAI, Anthropic, Gemini), **plus** `Manual Handoff` (`Shiftwork Packet`) fallback when no runner or key is online. |
| **Phase 2: Cloud BYOK + Official Cloud SIWC (`oaiapp_`) + Governance** | Enables server-side BYOK HTTPS adapters (`OpenAiResponsesApiAdapter`, `AnthropicMessagesApiAdapter`, `GeminiApiAdapter`) and official cloud ChatGPT SIWC (`oaiapp_` OAuth PKCE with `SELECT ... FOR UPDATE` serialized refresh, `store: false`, `stream: true`). Adds dual-mode Cost/Budget ledger (`API_METERED` vs `SUBSCRIPTION_ALLOWANCE` vs `LOCAL_BYO` vs `MANUAL_UNKNOWN`), risk-tiered Approvals, Agent-to-Agent Delegation, Live SSE streaming (`/api/runs/{runId}/stream`), Working Memory (compensating for SIWC exposing no ChatGPT memories), `reports_to_agent_id` with DAG cycle rejection, and Document co-authoring/revisions. |
| **Phase 3: Multi-User Teamwork, Employee Comms & Repo Bindings** | Expands `company_memberships` (`OWNER`, `ADMIN`, `MEMBER`, `VIEWER`) + `company_invitations`, enforces strict **no-personal-subscription-sharing** isolation across human members, adds `DEPARTMENT_ORG_API` connection pools, atomic offboarding re-binding, Dedicated Agent Email/Slack identities + Shared Triage Inbox, and Local Repo workspace bindings (`:execution-workspace`). |
| **Phase 4: Enterprise Gateways, Client CRM & Tamper-Evident Audit** | Adds enterprise cloud gateways (OpenRouter, AWS Bedrock, GCP Vertex AI, Azure OpenAI), custom OpenAI-compatible VPC endpoints (with SSRF IP-blocklist), Client CRM & sandboxed guest portals, hash-chained SIEM audit export, `SHADOW` dry-run mode, and versioned Company Blueprint export/import. |

### Non-Negotiable Provider & Security Boundaries
1. **Zero Personal Subscription Sharing:** User B's agent MUST NEVER resolve or fall back onto User A's personal ChatGPT subscription (`LOCAL_CHATGPT_SUBSCRIPTION` or `CLOUD_SIWC_OAUTH`) or User A's `USER_PERSONAL` API key.
2. **No Consumer Subscription Proxying for Anthropic/Google:** Wrapping Claude Pro/Max or Gemini Advanced OAuth tokens in the cloud is permanently excluded.
3. **No Server Import of Local Codex Auth:** `~/.codex/auth.json` and `dynamic_agent_client` tokens remain strictly on the user's local device under `shiftwork-runner` (`LOCAL_CHATGPT_SUBSCRIPTION`).
4. **Write-Only Secret Guarantee:** Plaintext API keys, OAuth tokens, and `RunnerToken` secrets MUST NEVER appear in any API response DTO, SSE payload, `task_runs` transcript, or `audit_events` row.

---

## 2. Gradle Module Architecture & ArchUnit Boundaries

### 2.1 Existing vs. Target `backend/settings.gradle.kts`

Currently `backend/settings.gradle.kts` includes only `"control-plane"`, `"database"`, and `"domain"`, while `backend/runtime-adapter/` and `backend/execution-workspace/` already exist on disk.

Update `backend/settings.gradle.kts`:
```kotlin
rootProject.name = "shiftwork-backend"

include(
	"control-plane",
	"database",
	"domain",
	"runtime-adapter",
	"execution-workspace"
)
```

### 2.2 Module Dependency Graph & Ownership

```
  :domain  (pure Java 25 — zero Spring, zero SQL/jOOQ, zero HTTP client deps)
     ▲
     ├──────────────────┬─────────────────────────┐
     │                  │                         │
:database       :runtime-adapter       :execution-workspace (Phase 3)
(Flyway, jOOQ,   (AgentRuntimeAdapter SPI    (Workspace/repo checkout
 Postgres repos)  & HTTP/Manual adapters)     & git binding contracts)
     ▲                  ▲                         ▲
     └──────────────────┴─────────────────────────┘
                        │
                 :control-plane
     (Spring Boot controllers, services, AuthSecurityConfiguration,
      RunnerToken auth, ProviderConnectionResolver, SecretVault,
      OutputRedactor, Scheduler/Dispatcher, SSE Registry)
```

| Module | `build.gradle.kts` Dependencies | Packages Owned |
| --- | --- | --- |
| **`:domain`** | None (standard JDK 25 only) | `com.shiftwork.domain` (`WorkspaceRef`, all shared enums, `RuntimeCapabilities`, `UsageRecord`, `RunFailureKind`, `RunRequest`, `RunEvent`, `RunOutcome`, `ProviderConnectionResolver` SPI, `EffectiveConnectionTrace`, `ResolvedCredential`) |
| **`:runtime-adapter`** | `implementation(project(":domain"))` | `com.shiftwork.runtime` (`AgentRuntimeAdapter`, `ManualHandoffAdapter`, `LocalRunnerDispatchAdapter`; Phase 2+: `OpenAiResponsesApiAdapter`, `AnthropicMessagesApiAdapter`, `GeminiApiAdapter`, `OpenAiSiwcAdapter`; Phase 4: `OpenAiCompatibleAdapter`, `CloudGatewayAdapter`) |
| **`:database`** | `implementation(project(":domain"))`, Flyway, jOOQ, PostgreSQL | `com.shiftwork.database` (Repository interfaces + package-private `Postgres*Repository` jOOQ classes + `db/migration/V5__*.sql` onwards) |
| **`:execution-workspace`** | `implementation(project(":domain"))` | `com.shiftwork.workspace` (`ExecutionWorkspaceManager` — Phase 3 repo/branch workspace bindings) |
| **`:control-plane`** | `implementation(project(":domain"))`, `implementation(project(":database"))`, `implementation(project(":runtime-adapter"))`, `implementation(project(":execution-workspace"))`, Spring Boot starters | `com.shiftwork.auth`, `com.shiftwork.company`, `com.shiftwork.agent`, `com.shiftwork.connection`, `com.shiftwork.runner`, `com.shiftwork.task`, `com.shiftwork.run`, `com.shiftwork.doc`, `com.shiftwork.audit`, `com.shiftwork.ledger`, `com.shiftwork.approval`, `com.shiftwork.security`, `com.shiftwork.config` |
| **Root (`:`)** | `testImplementation` on `:control-plane`, `:database`, `:domain`, `:runtime-adapter`, `:execution-workspace`, JUnit 5, Mockito, WebMvcTest, Testcontainers, ArchUnit | `backend/src/test/java/com/shiftwork/**` (Unit tests + `com.shiftwork.integration.*` Testcontainers tests) |

### 2.3 Required Updates to `DatabaseBoundaryTest`

Keep `backend/src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java` enforcing all boundaries. Update it to:
1. Retain `databaseTechnologyStaysInsideTheDatabasePackage()` (`java.sql..`, `javax.sql..`, `org.jooq..`, `org.postgresql..`, `org.flywaydb..`, `org.springframework.jdbc..`, `com.shiftwork.database.generated..` allowed only in `com.shiftwork.database..`).
2. Register every new repository + single owning service in `onlyOwningServicesDependOnRepositoryInterfaces()`:
   - `CurrentUserService` -> `UserRepository`
   - `CompanyService` -> `CompanyRepository`
   - `AgentService` -> `AgentRepository`
   - `ConnectionService` -> `ConnectionRepository` (Note: `ProviderConnectionResolverImpl` delegates through `ConnectionService` OR lives in `com.shiftwork.connection` and owns `ConnectionRepository` — pick ONE owning class per repository interface; recommended: `ConnectionRepository` owned by `ConnectionService`, and `ProviderConnectionResolverService` reads via `ConnectionService`, OR `ConnectionCredentialStore` is the single owner).
   - `RunnerService` -> `RunnerRepository`
   - `TaskService` -> `TaskRepository`
   - `RunService` -> `TaskRunRepository`
   - `DocumentService` -> `DocumentRepository`
   - `AuditService` -> `AuditRepository`
   - Phase 2+: `LedgerService` -> `LedgerRepository`, `BudgetService` -> `BudgetRepository`, `ApprovalService` -> `ApprovalRepository`, `MemoryService` -> `MemoryRepository`
   - Phase 3+: `MembershipService` -> `MembershipRepository`, `EmailIdentityService` -> `EmailIdentityRepository`, `InboxService` -> `InboxRepository`, `WorkspaceBindingService` -> `WorkspaceBindingRepository`
   - Phase 4+: `ClientService` -> `ClientRepository`, `BlueprintService` -> `BlueprintRepository`
3. Add module purity rules:
   - `domainStaysFrameworkAndDatabaseFree()`: `com.shiftwork.domain..` MUST NOT depend on `org.springframework..`, `org.jooq..`, `java.sql..`, `jakarta..`, or `com.shiftwork.database..`.
   - `runtimeAdapterStaysDecoupledFromWebAndDatabase()`: `com.shiftwork.runtime..` MUST NOT depend on `com.shiftwork.database..`, `org.jooq..`, `java.sql..`, or `org.springframework.web..`.

---

## 3. Shared Domain Contracts (1:1 with `frontend.md`)

All types below live in `:domain` under `com.shiftwork.domain` (except `AgentRuntimeAdapter` in `:runtime-adapter` under `com.shiftwork.runtime`). Serialize all enums as exact uppercase `name()` strings in JSON and PostgreSQL `TEXT` columns.

### 3.1 Canonical Enums

```java
package com.shiftwork.domain;

public enum AgentStatus {
	ACTIVE, PAUSED, ONBOARDING, ARCHIVED
}

public enum ProviderKind {
	OPENAI, ANTHROPIC, GEMINI, CUSTOM_OPENAI_COMPATIBLE, MANUAL
}

public enum ConnectionAuthKind {
	LOCAL_CHATGPT_SUBSCRIPTION,
	LOCAL_API_KEY,
	SERVER_API_KEY,
	CLOUD_SIWC_OAUTH,
	MANUAL_HANDOFF
}

public enum ConnectionScope {
	USER_PERSONAL,
	COMPANY_SHARED_ORG_API,
	DEPARTMENT_ORG_API
}

public enum ConnectionHealth {
	HEALTHY, NEEDS_REAUTH, RATE_LIMITED, OFFLINE, DISABLED, UNVERIFIED
}

public enum ThinkingEffort {
	AUTO, LOW, MEDIUM, HIGH
}

public enum RunTrigger {
	ON_DEMAND, SCHEDULED, HANDOFF, RETRY, TEST
}

public enum RunStatus {
	QUEUED,
	QUEUED_NO_CONNECTION,
	AWAITING_LOCAL_RUNNER,
	AWAITING_MANUAL,
	RUNNING,
	AWAITING_APPROVAL,
	SUCCEEDED,
	FAILED,
	CANCELLED,
	TIMED_OUT
}

public enum RunFailureKind {
	AUTH_EXPIRED,
	POLICY_OR_TIER_BLOCKED,
	QUOTA_EXHAUSTED,
	RATE_LIMITED_WINDOW,
	RETRYABLE_TRANSIENT,
	CAPABILITY_UNSUPPORTED,
	RUNNER_OFFLINE,
	BUDGET_EXCEEDED,
	CONTEXT_TOO_LONG,
	CONTENT_FILTERED,
	CANCELLED,
	UNKNOWN
}

public enum BillingModel {
	API_METERED, SUBSCRIPTION_ALLOWANCE, LOCAL_BYO, MANUAL_UNKNOWN
}
```

### 3.2 Core Value Objects & SPIs

#### `RuntimeCapabilities` (`com.shiftwork.domain`)
```java
package com.shiftwork.domain;

import java.util.List;

public record RuntimeCapabilities(
	boolean supportsStreaming,
	boolean supportsToolUse,
	boolean supportsVision,
	boolean supportsThinkingEffort,
	boolean supportsCancel,
	boolean supportsResumeSession,
	boolean supportsWebSearch,
	boolean supportsCostReporting,
	boolean requiresLocalRunner,
	boolean requiresStoreFalse,
	boolean supportsSystemRoleItem,
	boolean supportsHostedMcp,
	boolean supportsFileUpload,
	List<String> supportedModels
) {}
```

Capability matrix defaults by `(ProviderKind, ConnectionAuthKind)`:

| Adapter / Mode | `streaming` | `toolUse` | `thinkingEffort` | `cancel` | `webSearch` | `costReporting` | `requiresLocalRunner` | `requiresStoreFalse` | `systemRoleItem` | `fileUpload` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `LOCAL_CHATGPT_SUBSCRIPTION` (Local Runner) | `true` | `true` | `true` | `true` | `false` | `false` | `true` | `true` | `false` (`instructions` only) | `false` |
| `LOCAL_API_KEY` (Local Runner) | `true` | `true` | `true` | `true` | `false` | `true` | `true` | `false` | `true` | `false` |
| `SERVER_API_KEY` (OpenAI Responses) | `true` | `true` | `true` | `true` | `true` | `true` | `false` | `false` | `true` | `false` |
| `SERVER_API_KEY` (Anthropic Messages) | `true` | `true` | `true` | `true` | `false` | `true` | `false` | `false` | `true` (`system` param) | `false` |
| `SERVER_API_KEY` (Gemini API) | `true` | `true` | `true` | `true` | `false` | `true` | `false` | `false` | `true` (`systemInstruction`) | `false` |
| `CLOUD_SIWC_OAUTH` (Phase 2 `oaiapp_`) | `true` | `true` | `true` | `true` | `false` | `false` | `false` | `true` | `false` (`instructions`/`developer`) | `false` |
| `MANUAL_HANDOFF` | `false` | `false` | `false` | `true` | `false` | `false` | `false` | `false` | `false` | `false` |

#### `UsageRecord` (`com.shiftwork.domain`)
```java
package com.shiftwork.domain;

import java.math.BigDecimal;
import java.util.UUID;

public record UsageRecord(
	UUID runId,
	int sequence,
	String ledgerEventKey,   // Canonical: runId + ":" + sequence
	BillingModel billingModel,
	ProviderKind provider,
	String modelId,          // Nullable; maps to "unknown" in aggregations when null
	Long inputTokens,        // Nullable when adapter does not report tokens
	Long cachedInputTokens,  // Nullable
	Long outputTokens,       // Nullable
	BigDecimal estimatedCostUsd // STRICTLY NULL for SUBSCRIPTION_ALLOWANCE, LOCAL_BYO, MANUAL_UNKNOWN
) {
	public UsageRecord {
		if (billingModel != BillingModel.API_METERED && estimatedCostUsd != null) {
			throw new IllegalArgumentException(
				"estimatedCostUsd must be null unless billingModel is API_METERED");
		}
	}
}
```

#### `ProviderConnectionResolver` (`com.shiftwork.domain`)
```java
package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProviderConnectionResolver {

	EffectiveConnectionResolution inspect(ResolutionContext context);

	Optional<ResolvedCredential> resolveForExecution(ResolutionContext context);

	record ResolutionContext(
		UUID companyId,
		UUID agentId,
		UUID responsibleUserId,
		UUID departmentId,             // Nullable (Phase 3+)
		UUID agentOverrideConnectionId,// Nullable
		UUID runOverrideConnectionId,  // Nullable
		ProviderKind preferredProvider,
		boolean allowManualFallback
	) {}

	enum ResolutionTier {
		TASK_OVERRIDE,
		AGENT_OVERRIDE,
		DEPARTMENT_POOL,
		RESPONSIBLE_USER_DEFAULT,
		COMPANY_SHARED_POOL,
		MANUAL_FALLBACK
	}

	record ConnectionResolutionStep(
		ResolutionTier tier,
		boolean matched,
		UUID connectionId,       // Nullable
		String connectionLabel,  // Nullable; never contains secret material
		String reason            // e.g. "MATCHED", "NOT_SET", "USER_BOUNDARY_BLOCKED", "RATE_LIMITED", "RUNNER_OFFLINE"
	) {}

	record EffectiveConnectionResolution(
		ConnectionSummary resolvedConnection, // Nullable for MANUAL_FALLBACK or blocked; zero secret material
		ResolutionTier winningTier,
		String credentialOwnerLabel,
		BillingModel billingModel,
		String blockedReason,                 // Nullable when executionReady
		List<ConnectionResolutionStep> trace
	) {}

	record ConnectionSummary(
		UUID id,
		UUID companyId,
		UUID ownerUserId,
		String ownerDisplayName,
		String label,
		ProviderKind provider,
		ConnectionAuthKind authKind,
		ConnectionScope scope,
		ConnectionHealth health,
		String maskedKeyLast4,
		String baseUrl,
		UUID runnerId,
		String runnerName,
		Instant rateLimitResetAt,
		Instant lastVerifiedAt,
		RunFailureKind lastErrorKind,
		String lastErrorMessage,
		RuntimeCapabilities capabilities,
		Instant createdAt,
		Instant updatedAt
	) {}

	/** Internal backend-only credential payload; NEVER serialize to HTTP responses or logs. */
	record ResolvedCredential(
		UUID connectionId,
		ResolutionTier tier,
		ProviderKind provider,
		ConnectionAuthKind authKind,
		ConnectionScope scope,
		BillingModel billingModel,
		UUID ownerUserId,
		UUID boundRunnerId,
		String modelOverride,
		String decryptedSecret,       // Nullable (null for LOCAL_CHATGPT_SUBSCRIPTION & MANUAL_HANDOFF)
		String baseUrlOverride,       // Nullable (Phase 4 custom endpoints)
		RuntimeCapabilities capabilities
	) {}
}
```

**Deterministic Resolution Chain Order (Evaluated Top-to-Bottom):**
1. `TASK_OVERRIDE` (`runOverrideConnectionId` — must belong to `companyId` with Org API scope OR belong to `responsibleUserId` as personal).
2. `AGENT_OVERRIDE` (`agent.override_connection_id` — same strict tenant/owner check).
3. `DEPARTMENT_POOL` (Phase 3 — `DEPARTMENT_ORG_API` pool only; never personal subs).
4. `RESPONSIBLE_USER_DEFAULT` (`ai_connections` where `owner_user_id = agent.responsible_user_id AND scope = USER_PERSONAL AND is_default = true`).
5. `COMPANY_SHARED_POOL` (`ai_connections` where `company_id = context.companyId AND scope = COMPANY_SHARED_ORG_API AND is_default = true`; **ONLY `SERVER_API_KEY` or `CLOUD_GATEWAY`** — never personal subscriptions).
6. `MANUAL_FALLBACK` (if `allowManualFallback` and no healthy/online connection matched; otherwise `resolvedConnection = null`, `blockedReason != null` -> `QUEUED_NO_CONNECTION`).

**Runner Availability Rule inside Resolver:**
If a candidate connection uses `LOCAL_CHATGPT_SUBSCRIPTION` or `LOCAL_API_KEY`, it is only `HEALTHY` / executable when its `boundRunnerId` (or an online runner owned by `ownerUserId`) has `last_heartbeat_at > now - 45s` and `status = ONLINE`. Otherwise that step records `reason = "RUNNER_OFFLINE"` and either falls through to an eligible Org API fallback (if fallback chain permits) or resolves to `AWAITING_LOCAL_RUNNER` / `RUNNER_OFFLINE`.

#### `AgentRuntimeAdapter` (`com.shiftwork.runtime`)
```java
package com.shiftwork.runtime;

import com.shiftwork.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface AgentRuntimeAdapter {

	String adapterKey();

	boolean supports(ProviderKind provider, ConnectionAuthKind authKind);

	RuntimeCapabilities capabilities(ProviderKind provider, ConnectionAuthKind authKind);

	ConnectionVerificationResult verifyConnection(ProviderConnectionResolver.ResolvedCredential credential, String testModel);

	RunExecutionResult execute(RunRequest request, ProviderConnectionResolver.ResolvedCredential credential, RunEventSink sink);

	void cancel(UUID runId);

	record RunRequest(
		UUID runId,
		UUID companyId,
		UUID agentId,
		UUID taskId,
		String taskKey,
		String title,
		String compiledInstructions,
		String promptBody,
		String model,
		ThinkingEffort thinkingEffort,
		boolean webSearchEnabled,
		int timeoutSec,
		int graceSec,
		boolean shadowMode,
		List<ToolPermission> allowedTools,
		Map<String, String> nonSecretContext
	) {}

	enum ToolPermission {
		READ_DOCS, PUBLISH_DOCS, EDIT_DOCS, CREATE_SUBTASKS, REQUEST_APPROVAL, WEB_SEARCH, LOCAL_WORKSPACE_WRITE
	}

	@FunctionalInterface
	interface RunEventSink {
		void emit(RunEvent event);
	}

	record RunEvent(
		UUID runId,
		int sequence,
		String eventType,      // "status" | "token" | "tool_call" | "tool_result" | "artifact" | "warning" | "error"
		String payloadJson,
		Instant occurredAt
	) {}

	record ConnectionVerificationResult(
		ConnectionHealth health,
		String message,
		List<String> availableModels,
		Long latencyMs,
		RunFailureKind failureKind
	) {}

	record RunExecutionResult(
		RunStatus terminalStatus,   // SUCCEEDED | AWAITING_LOCAL_RUNNER | AWAITING_MANUAL | AWAITING_APPROVAL | FAILED | CANCELLED | TIMED_OUT
		RunFailureKind failureKind, // Nullable unless FAILED/TIMED_OUT
		String summary,
		String outputText,
		String failureMessage,
		Long retryAfterSec,
		UsageRecord usage
	) {}
}
```

### 3.3 Normalized Error & Retry Mapping (`RunFailureKind`)

| Provider / Runtime Signal | `RunFailureKind` | Resulting `RunStatus` | Retry / Operator Behavior |
| --- | --- | --- | --- |
| HTTP 401, revoked API key, `invalid_grant` on SIWC refresh | `AUTH_EXPIRED` | `FAILED` | Connection marked `NEEDS_REAUTH`; no automatic retry; alert owner. |
| HTTP 403 `disabled_by_admin`, user lacks company/tier permission, cross-user sub block | `POLICY_OR_TIER_BLOCKED` | `FAILED` | Connection marked `DISABLED` or `NEEDS_REAUTH`; no retry; remediation message shown. |
| Monthly/hard subscription cap exhausted, `insufficient_quota` | `QUOTA_EXHAUSTED` | `FAILED` | Triggers fallback chain in P2 if configured; else pauses/alerts. |
| HTTP 429 with `Retry-After` / rolling 5h window cap | `RATE_LIMITED_WINDOW` | `QUEUED` or `FAILED` | Connection marked `RATE_LIMITED` until `rate_limit_reset_at`; scheduler cools down heartbeats. |
| HTTP 500/502/503/504, socket reset, upstream timeout | `RETRYABLE_TRANSIENT` | `FAILED` (or `QUEUED` retry) | Exponential backoff up to `maxRetries` (default 2). |
| Feature unsupported by mode (e.g. `/v1/files` or `system` item on SIWC) | `CAPABILITY_UNSUPPORTED` | `FAILED` | Blocked pre-flight via `RuntimeCapabilities` where detectable. |
| Paired `shiftwork-runner` missing or heartbeat > 45s stale | `RUNNER_OFFLINE` | `AWAITING_LOCAL_RUNNER` / `FAILED` | Mid-run disconnect -> `FAILED(RUNNER_OFFLINE)`; pre-run offline -> `AWAITING_LOCAL_RUNNER` (up to TTL) or fallback. |
| Company/Agent/User hard monthly budget >= 100% | `BUDGET_EXCEEDED` | `FAILED` | Blocked pre-flight or halted mid-run by circuit breaker. |
| Prompt + context exceeds model context window | `CONTEXT_TOO_LONG` | `FAILED` | No blind retry; prompt truncation/split hint. |
| Provider safety / moderation block | `CONTENT_FILTERED` | `FAILED` | Recorded with safe summary; no retry. |
| Operator clicked Cancel / Global kill switch | `CANCELLED` | `CANCELLED` | Cooperative cancel flag + HTTP abort / runner cancel signal. |
| Unmapped exception | `UNKNOWN` | `FAILED` | Safe redacted message; full stack only in server structured logs. |

---

## 4. Flyway PostgreSQL Schema (`V5__...` onwards)

Follow existing conventions in `V1`–`V4`:
- Every new schema runs `CREATE SCHEMA ...; REVOKE ALL ON SCHEMA ... FROM PUBLIC;`.
- Primary keys are `UUID PRIMARY KEY DEFAULT gen_random_uuid()`.
- Timestamps are `TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`.
- Text bounds use `CHECK (btrim(col) <> '')` and `CHECK (col IN (...))`.
- Keep all jOOQ SQL exclusively inside `:database` (`com.shiftwork.database`).

### 4.1 Phase 1 Migrations

#### `V5__agents_and_instructions.sql`
```sql
CREATE SCHEMA shiftwork_agent;
REVOKE ALL ON SCHEMA shiftwork_agent FROM PUBLIC;

CREATE TABLE shiftwork_agent.agents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    responsible_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id),
    name VARCHAR(80) NOT NULL CHECK (btrim(name) <> ''),
    slug VARCHAR(80) NOT NULL CHECK (btrim(slug) <> ''),
    job_title VARCHAR(120) NOT NULL CHECK (btrim(job_title) <> ''),
    role_type VARCHAR(60) NOT NULL DEFAULT 'General' CHECK (btrim(role_type) <> ''),
    department VARCHAR(80),
    bio VARCHAR(1000),
    status TEXT NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'PAUSED', 'ONBOARDING', 'ARCHIVED')),
    is_lead BOOLEAN NOT NULL DEFAULT FALSE,
    avatar_character_version VARCHAR(32) NOT NULL DEFAULT 'cap-v1',
    avatar_palette_id VARCHAR(40) NOT NULL DEFAULT 'tangerine-cobalt',
    preferred_provider TEXT NOT NULL DEFAULT 'OPENAI'
        CHECK (preferred_provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    model_id VARCHAR(120) NOT NULL DEFAULT 'gpt-5-codex',
    thinking_effort TEXT NOT NULL DEFAULT 'AUTO'
        CHECK (thinking_effort IN ('AUTO', 'LOW', 'MEDIUM', 'HIGH')),
    override_connection_id UUID, -- FK added in V6 after ai_connections exists
    web_search_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    timeout_sec INTEGER NOT NULL DEFAULT 300 CHECK (timeout_sec >= 0 AND timeout_sec <= 3600),
    grace_sec INTEGER NOT NULL DEFAULT 15 CHECK (grace_sec >= 0 AND grace_sec <= 120),
    permissions_json JSONB NOT NULL DEFAULT '{"readDocs":true,"publishDocs":true,"editDocs":true,"assignTasks":true}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, slug)
);

CREATE INDEX agents_by_company ON shiftwork_agent.agents (company_id, created_at DESC);
CREATE INDEX agents_by_responsible_user ON shiftwork_agent.agents (responsible_user_id, company_id);

CREATE TABLE shiftwork_agent.agent_instruction_files (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    file_name VARCHAR(120) NOT NULL CHECK (btrim(file_name) <> ''),
    is_root BOOLEAN NOT NULL DEFAULT FALSE,
    content TEXT NOT NULL DEFAULT '',
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    updated_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (agent_id, file_name)
);

CREATE UNIQUE INDEX agent_instruction_files_one_root
    ON shiftwork_agent.agent_instruction_files (agent_id) WHERE is_root = TRUE;

CREATE TABLE shiftwork_agent.agent_schedules (
    agent_id UUID PRIMARY KEY REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    interval_sec INTEGER NOT NULL DEFAULT 300 CHECK (interval_sec >= 30 AND interval_sec <= 86400),
    cooldown_sec INTEGER NOT NULL DEFAULT 10 CHECK (cooldown_sec >= 0 AND cooldown_sec <= 3600),
    max_concurrent_runs INTEGER NOT NULL DEFAULT 1 CHECK (max_concurrent_runs >= 1 AND max_concurrent_runs <= 20),
    skip_when_no_actionable_work BOOLEAN NOT NULL DEFAULT TRUE,
    next_run_at TIMESTAMPTZ,
    last_dispatched_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX agent_schedules_due ON shiftwork_agent.agent_schedules (next_run_at)
    WHERE enabled = TRUE;
```

#### `V6__connections_and_runners.sql`
```sql
CREATE SCHEMA shiftwork_runtime;
REVOKE ALL ON SCHEMA shiftwork_runtime FROM PUBLIC;

CREATE TABLE shiftwork_runtime.local_runners (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    name VARCHAR(120) NOT NULL CHECK (btrim(name) <> ''),
    device_os VARCHAR(60) NOT NULL DEFAULT 'unknown',
    runner_version VARCHAR(40) NOT NULL DEFAULT '0.1.0',
    token_hash CHAR(64) NOT NULL UNIQUE,
    token_prefix VARCHAR(16) NOT NULL,
    supported_providers JSONB NOT NULL DEFAULT '["OPENAI","ANTHROPIC","GEMINI"]'::jsonb,
    capabilities_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    status TEXT NOT NULL DEFAULT 'OFFLINE' CHECK (status IN ('ONLINE', 'OFFLINE', 'REVOKED')),
    last_heartbeat_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX local_runners_by_owner ON shiftwork_runtime.local_runners (owner_user_id, status);

CREATE TABLE shiftwork_runtime.runner_pairing_codes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    code_hash CHAR(64) NOT NULL UNIQUE,
    runner_label VARCHAR(120) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE shiftwork_runtime.ai_connections (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope TEXT NOT NULL CHECK (scope IN ('USER_PERSONAL', 'COMPANY_SHARED_ORG_API', 'DEPARTMENT_ORG_API')),
    owner_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE CASCADE,
    company_id UUID REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    department_id UUID, -- FK added in V9
    bound_runner_id UUID REFERENCES shiftwork_runtime.local_runners (id) ON DELETE SET NULL,
    label VARCHAR(120) NOT NULL CHECK (btrim(label) <> ''),
    provider TEXT NOT NULL CHECK (provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    auth_kind TEXT NOT NULL CHECK (auth_kind IN (
        'LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY', 'SERVER_API_KEY', 'CLOUD_SIWC_OAUTH', 'MANUAL_HANDOFF'
    )),
    encrypted_secret BYTEA,
    secret_iv BYTEA,
    secret_last4 VARCHAR(8),
    base_url VARCHAR(500),
    default_model VARCHAR(120),
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    health TEXT NOT NULL DEFAULT 'UNVERIFIED'
        CHECK (health IN ('HEALTHY', 'NEEDS_REAUTH', 'RATE_LIMITED', 'OFFLINE', 'DISABLED', 'UNVERIFIED')),
    health_message VARCHAR(500),
    rate_limit_reset_at TIMESTAMPTZ,
    last_verified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- Strict legal & tenant isolation invariant enforced at DB level:
    CONSTRAINT ai_connections_scope_ownership CHECK (
        (scope = 'USER_PERSONAL' AND owner_user_id IS NOT NULL AND company_id IS NULL) OR
        (scope = 'COMPANY_SHARED_ORG_API' AND company_id IS NOT NULL AND auth_kind IN ('SERVER_API_KEY')) OR
        (scope = 'DEPARTMENT_ORG_API' AND company_id IS NOT NULL AND department_id IS NOT NULL AND auth_kind IN ('SERVER_API_KEY'))
    )
);

CREATE UNIQUE INDEX ai_connections_one_personal_default
    ON shiftwork_runtime.ai_connections (owner_user_id)
    WHERE scope = 'USER_PERSONAL' AND is_default = TRUE;

CREATE UNIQUE INDEX ai_connections_one_company_default
    ON shiftwork_runtime.ai_connections (company_id)
    WHERE scope = 'COMPANY_SHARED_ORG_API' AND is_default = TRUE;

CREATE INDEX ai_connections_by_owner ON shiftwork_runtime.ai_connections (owner_user_id);
CREATE INDEX ai_connections_by_company ON shiftwork_runtime.ai_connections (company_id);

ALTER TABLE shiftwork_agent.agents
    ADD CONSTRAINT agents_override_connection_fk
    FOREIGN KEY (override_connection_id) REFERENCES shiftwork_runtime.ai_connections (id) ON DELETE SET NULL;
```

> **Note for Phase 4 (`CUSTOM_OPENAI_COMPATIBLE`):** In Phase 4 migration `V10`, widen `ai_connections_scope_ownership` to also permit `CLOUD_GATEWAY` / `CUSTOM_OPENAI_COMPATIBLE` (`SERVER_API_KEY`) in shared company/department scopes, while continuing to **forbid** `LOCAL_CHATGPT_SUBSCRIPTION` and `CLOUD_SIWC_OAUTH` in shared pools forever.

#### `V7__tasks_runs_docs_audit.sql`
```sql
CREATE SCHEMA shiftwork_work;
REVOKE ALL ON SCHEMA shiftwork_work FROM PUBLIC;

CREATE TABLE shiftwork_company.company_counters (
    company_id UUID PRIMARY KEY REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    next_task_seq INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE shiftwork_work.tasks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    task_key VARCHAR(32) NOT NULL,
    title VARCHAR(240) NOT NULL CHECK (btrim(title) <> ''),
    description TEXT,
    status TEXT NOT NULL DEFAULT 'TODO'
        CHECK (status IN ('BACKLOG', 'TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'DONE', 'CANCELLED')),
    priority TEXT NOT NULL DEFAULT 'MEDIUM'
        CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    assigned_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    created_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    active_run_id UUID, -- FK added after task_runs
    override_connection_id UUID REFERENCES shiftwork_runtime.ai_connections (id) ON DELETE SET NULL,
    due_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, task_key)
);

CREATE INDEX tasks_by_company_status ON shiftwork_work.tasks (company_id, status, updated_at DESC);
CREATE INDEX tasks_by_agent ON shiftwork_work.tasks (assigned_agent_id, status);

CREATE TABLE shiftwork_work.task_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID NOT NULL REFERENCES shiftwork_agent.agents (id) ON DELETE CASCADE,
    task_id UUID REFERENCES shiftwork_work.tasks (id) ON DELETE SET NULL, -- nullable for TEST runs
    trigger_kind TEXT NOT NULL CHECK (trigger_kind IN ('ON_DEMAND', 'SCHEDULED', 'HANDOFF', 'RETRY', 'TEST')),
    status TEXT NOT NULL CHECK (status IN (
        'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL',
        'RUNNING', 'AWAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT'
    )),
    failure_kind TEXT CHECK (failure_kind IS NULL OR failure_kind IN (
        'AUTH_EXPIRED', 'POLICY_OR_TIER_BLOCKED', 'QUOTA_EXHAUSTED', 'RATE_LIMITED_WINDOW',
        'RETRYABLE_TRANSIENT', 'CAPABILITY_UNSUPPORTED', 'RUNNER_OFFLINE', 'BUDGET_EXCEEDED',
        'CONTEXT_TOO_LONG', 'CONTENT_FILTERED', 'CANCELLED', 'UNKNOWN'
    )),
    connection_id UUID REFERENCES shiftwork_runtime.ai_connections (id) ON DELETE SET NULL,
    runner_id UUID REFERENCES shiftwork_runtime.local_runners (id) ON DELETE SET NULL,
    target_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    provider TEXT NOT NULL CHECK (provider IN ('OPENAI', 'ANTHROPIC', 'GEMINI', 'CUSTOM_OPENAI_COMPATIBLE', 'MANUAL')),
    auth_kind TEXT NOT NULL CHECK (auth_kind IN (
        'LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY', 'SERVER_API_KEY', 'CLOUD_SIWC_OAUTH', 'MANUAL_HANDOFF'
    )),
    billing_model TEXT NOT NULL CHECK (billing_model IN (
        'API_METERED', 'SUBSCRIPTION_ALLOWANCE', 'LOCAL_BYO', 'MANUAL_UNKNOWN'
    )),
    model_id VARCHAR(120),
    prompt_snapshot_hash CHAR(64),
    packet_payload JSONB, -- Shiftwork Packet for Manual Handoff or Runner payload
    summary VARCHAR(1000),
    output_text TEXT,
    failure_message VARCHAR(1000),
    input_tokens BIGINT,
    cached_input_tokens BIGINT,
    output_tokens BIGINT,
    estimated_cost_usd NUMERIC(12, 6), -- STRICTLY NULL unless billing_model = 'API_METERED'
    cancel_requested BOOLEAN NOT NULL DEFAULT FALSE,
    requested_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    claimed_at TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT task_runs_cost_null_unless_metered CHECK (
        billing_model = 'API_METERED' OR estimated_cost_usd IS NULL
    )
);

-- RUN-02: Guarantees at most one active run per task at the database layer.
CREATE UNIQUE INDEX task_runs_one_active_per_task
    ON shiftwork_work.task_runs (task_id)
    WHERE task_id IS NOT NULL AND status IN (
        'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL'
    );

CREATE INDEX task_runs_by_agent_recent ON shiftwork_work.task_runs (agent_id, created_at DESC);
CREATE INDEX task_runs_pending_runner ON shiftwork_work.task_runs (target_user_id, status, created_at)
    WHERE status IN ('QUEUED', 'AWAITING_LOCAL_RUNNER');

ALTER TABLE shiftwork_work.tasks
    ADD CONSTRAINT tasks_active_run_fk
    FOREIGN KEY (active_run_id) REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL;

CREATE TABLE shiftwork_work.run_events (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES shiftwork_work.task_runs (id) ON DELETE CASCADE,
    sequence INTEGER NOT NULL CHECK (sequence >= 1),
    event_type VARCHAR(40) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (run_id, sequence)
);

CREATE TABLE shiftwork_work.company_documents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    title VARCHAR(200) NOT NULL CHECK (btrim(title) <> ''),
    slug VARCHAR(200) NOT NULL,
    content TEXT NOT NULL DEFAULT '',
    created_by_user_id UUID REFERENCES shiftwork_auth.users (id),
    created_by_agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    source_run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    version INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (company_id, slug)
);

CREATE INDEX company_documents_by_company ON shiftwork_work.company_documents (company_id, updated_at DESC);

CREATE TABLE shiftwork_work.audit_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id UUID NOT NULL REFERENCES shiftwork_company.companies (id) ON DELETE CASCADE,
    agent_id UUID REFERENCES shiftwork_agent.agents (id) ON DELETE SET NULL,
    run_id UUID REFERENCES shiftwork_work.task_runs (id) ON DELETE SET NULL,
    actor_type TEXT NOT NULL CHECK (actor_type IN ('USER', 'AGENT', 'RUNNER', 'SYSTEM')),
    actor_user_id UUID REFERENCES shiftwork_auth.users (id) ON DELETE SET NULL,
    action_code VARCHAR(100) NOT NULL,
    entity_type VARCHAR(60) NOT NULL,
    entity_id UUID,
    summary VARCHAR(500) NOT NULL,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX audit_events_by_agent ON shiftwork_work.audit_events (agent_id, created_at DESC);
CREATE INDEX audit_events_by_company ON shiftwork_work.audit_events (company_id, created_at DESC);
```

### 4.2 Phase 2–4 Migrations (Specification)

| Migration | Schema Additions & Alterations |
| --- | --- |
| **`V8__phase2_siwc_ledger_approvals_memory.sql`** | **Alter `agents`**: add `reports_to_agent_id UUID REFERENCES shiftwork_agent.agents(id) ON DELETE SET NULL`, `working_hours_json JSONB`, `timezone VARCHAR(64) DEFAULT 'UTC'`, `persona_matrix_json JSONB`, `onboarding_completed_at TIMESTAMPTZ`, `fallback_chain_json JSONB`. **Alter `ai_connections`**: add `encrypted_refresh_token BYTEA`, `refresh_token_iv BYTEA`, `refresh_token_last_rotated_at TIMESTAMPTZ`, `access_token_expires_at TIMESTAMPTZ`, `oauth_client_id VARCHAR(120)`. **Alter `tasks`**: add `parent_task_id UUID REFERENCES shiftwork_work.tasks(id) ON DELETE SET NULL`, `delegated_by_agent_id UUID REFERENCES shiftwork_agent.agents(id) ON DELETE SET NULL`, `requires_plan_approval BOOLEAN DEFAULT FALSE`, `plan_status TEXT`. **Alter `companies`**: add `emergency_paused_at TIMESTAMPTZ`. **New tables**: `shiftwork_work.ledger_events` (`id`, `company_id`, `agent_id`, `run_id`, `sequence`, `ledger_event_key` UNIQUE, `billing_model`, `provider`, `model_id`, `input_tokens`, `cached_input_tokens`, `output_tokens`, `estimated_cost_usd`, `occurred_at`), `shiftwork_work.budgets` (`id`, `company_id`, `scope_type` [`COMPANY\|USER\|AGENT\|DEPARTMENT\|PROJECT`], `scope_id`, `monthly_limit_usd`, `warn_pct`, `hard_pause_pct`, `period_ym`), `shiftwork_work.approvals` (`id`, `company_id`, `agent_id`, `run_id`, `task_id`, `action_kind`, `risk_tier`, `payload_diff_json`, `status` [`PENDING\|APPROVED\|REJECTED\|EXPIRED`], `decided_by_user_id`, `decision_note`, `decided_at`), `shiftwork_agent.agent_memories` (`id`, `agent_id`, `memory_key`, `content`, `updated_at`), `shiftwork_agent.agent_instruction_revisions` (`id`, `file_id`, `version`, `content`, `author_user_id`, `created_at`), `shiftwork_work.document_revisions`, `shiftwork_work.agent_chat_messages`. |
| **`V9__phase3_teamwork_comms_workspaces.sql`** | **Alter `shiftwork_company.company_memberships`**: drop `role = 'OWNER'` check, replace with `CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER'))`. **New tables**: `shiftwork_company.company_invitations` (`id`, `company_id`, `email`, `role`, `token_hash`, `invited_by_user_id`, `expires_at`, `accepted_at`), `shiftwork_company.departments` (`id`, `company_id`, `name`) + wire FK `ai_connections.department_id`, `shiftwork_agent.agent_email_identities` (`id`, `agent_id`, `company_id`, `address`, `custom_domain`, `spf_verified`, `dkim_verified`, `signature_html`, `disclosure_required`, `reply_to_supervisor`), `shiftwork_work.inbox_items` (`id`, `company_id`, `source_channel` [`EMAIL\|SLACK\|WEBHOOK`], `sender`, `subject`, `body`, `assigned_agent_id`, `assigned_user_id`, `task_id`, `status`), `shiftwork_runtime.workspace_bindings` (`id`, `company_id`, `project_tag`, `repo_url`, `default_branch`, `runner_local_path`, `runner_id`), `shiftwork_runtime.jit_secret_leases` (`id`, `run_id`, `secret_alias`, `expires_at`, `revoked_at`). |
| **`V10__phase4_enterprise_crm_siem_blueprints.sql`** | **Alter `audit_events`**: add `prev_hash CHAR(64)`, `event_hash CHAR(64)`. **Alter `agents`**: add `shadow_mode BOOLEAN DEFAULT FALSE`, `trust_tier TEXT DEFAULT 'STANDARD'`. **New tables**: `shiftwork_company.client_accounts` (`id`, `company_id`, `name`, `tone_guidelines`, `portal_enabled`), `shiftwork_company.client_guest_tokens`, `shiftwork_work.siem_export_configs`, `shiftwork_agent.agent_scorecards`, `shiftwork_agent.coaching_proposals` (`id`, `agent_id`, `source_task_id`, `proposed_diff`, `status`), `shiftwork_company.company_blueprints`. |

---

## 5. Security, Vault, Runner Auth & Redaction Contracts

### 5.1 Dual `SecurityFilterChain` in `AuthSecurityConfiguration`

1. **`@Order(1)` Runner Protocol Chain (`/api/runner/**`)**:
   - Stateless, CSRF disabled.
   - `POST /api/runner/pair`: `permitAll()` at HTTP filter layer; controller validates one-time `pairingCode` (`swp_...` hashed via SHA-256 against `runner_pairing_codes` where `consumed_at IS NULL AND expires_at > now()`).
   - All other `/api/runner/**` routes (`heartbeat`, `runs/claim`, `runs/{runId}/events`, `runs/{runId}/complete`): authenticated by `RunnerTokenAuthenticationFilter` reading `Authorization: Bearer swr_...`, hashing token via SHA-256, loading active non-revoked, non-expired `LocalRunner`, and setting `RunnerPrincipal(runnerId, ownerUserId, companyId)` with authority `ROLE_SHIFTWORK_RUNNER`. Reject missing/invalid/revoked/expired tokens with `401 Unauthorized`.
2. **`@Order(2)` Human Control-Plane Chain (`/api/**`)**:
   - Retains existing Supabase JWT validation (`ROLE_SHIFTWORK_USER`).
   - Add explicit matchers for all Phase 1–4 `/api/companies/**`, `/api/me/**`, `/api/runners/**`, `/api/agents/**`, `/api/runs/**`, `/api/approvals/**`, `/api/invitations/**`.
   - Keep `.anyRequest().denyAll()` at the bottom so unregistered routes never leak unauthenticated.
   - Update `corsConfigurationSource` `allowedMethods` to include `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`.

### 5.2 Envelope Encryption (`SecretVaultService`)
- Algorithm: `AES/GCM/NoPadding`, 128-bit auth tag, random 12-byte IV per encryption.
- Key source: `shiftwork.vault-master-key-base64` (`SHIFTWORK_VAULT_KEY`, 32-byte key; in local dev/test default only if explicitly configured in test profile — fail startup in `prod` if absent).
- AAD: UTF-8 bytes of `connectionId + ":" + scope + ":" + (ownerUserId or companyId)` so encrypted bytes cannot be moved across tenants/connections.
- DTO projection rule: extract `secret_last4` at write time (e.g., `"…9a2f"`). Never return decrypted secret or raw ciphertext in any `Controller`, `AuditEvent`, or `RunEvent`.

### 5.3 Secret & PII Output Redactor (`OutputRedactor`)
- Applied synchronously in `RunService` and `AuditService` **before** persisting `run_events`, `task_runs.summary/output_text/failure_message`, or `audit_events.summary/metadata`, and **before** emitting SSE events.
- Scrubs patterns (replaced with `[REDACTED_SECRET]`):
  - OpenAI keys (`sk-[A-Za-z0-9_-]{16,}`, `sk-proj-[A-Za-z0-9_-]{16,}`)
  - Anthropic keys (`sk-ant-[A-Za-z0-9_-]{16,}`)
  - Google API keys (`AIza[0-9A-Za-z_-]{25,}`)
  - Shiftwork tokens (`swr_[A-Za-z0-9_-]{16,}`, `swp_[A-Za-z0-9_-]{16,}`, `oaiapp_[A-Za-z0-9_-]{16,}`)
  - HTTP `Authorization: Bearer <token>` and `x-api-key: <token>` headers.

---

## 6. REST & SSE Endpoint Contracts (Phases 1–4)

### 6.1 Canonical Error & Validation Rules

All human endpoints follow `CompanyController` conventions:
- Invalid UUID path variables -> `400 Bad Request`
- Bean validation failures (`@NotBlank`, `@Size`, `@Pattern(regexp = "[^\\x00]*")`, invalid enum) -> `400 Bad Request`
- Unauthenticated -> `401 Unauthorized`
- Missing or non-owned company/agent/task/run/connection -> `404 Not Found` (anti-IDOR)
- Ownership/role forbidden where resource exists in same company -> `403 Forbidden`
- State/lease conflict (double start, paused agent, deleting root instruction) -> `409 Conflict`
- Semantic/policy violation (personal sub in shared company pool, hierarchy DAG cycle, SSRF URL) -> `422 Unprocessable Entity`

Canonical JSON error envelope (`@RestControllerAdvice`):
```json
{
  "code": "TASK_ALREADY_RUNNING",
  "message": "Task already has an active execution run.",
  "details": { "activeRunId": "..." },
  "timestamp": "2026-11-28T18:30:00Z"
}
```

### 6.2 Phase 1 Endpoints (Core MVP — 1:1 Aligned with `frontend.md`)

> **Route Alias Rule:** For endpoints where both company-scoped (`/api/companies/{companyId}/...`) and direct resource (`/api/agents/{agentId}/...`, `/api/runs/{runId}/...`, `/api/connections/{connectionId}/...`) paths are used across frontend callers and backend specs, map **both** paths to the same controller handler and always verify authenticated company ownership/membership (`404` on non-owned).

#### Agents (`/api/companies/{companyId}/agents`)
| Method & Path | Auth | Request / Query | Response & Status |
| --- | --- | --- | --- |
| `GET /api/companies/{companyId}/agents` | Human JWT | `?status=ACTIVE\|PAUSED\|...` (optional) | `200` `List<AgentDto>` |
| `POST /api/companies/{companyId}/agents` | Human JWT | `{ name, jobTitle, roleType?, description?, characterVersion?, paletteId?, provider?, preferredAuthKind?, modelId?, thinkingEffort?, connectionOverrideId?, useResponsibleUserDefault?, rootInstructions? }` | `201 Created` + `Location` header, `AgentDto` (auto-creates root `AGENTS.md` + default `agent_schedules`) |
| `GET /api/companies/{companyId}/agents/{agentId}` | Human JWT | — | `200` `AgentDto` (fields: `id`, `companyId`, `name`, `jobTitle`, `roleType`, `description`, `status`, `isLead`, `characterVersion`, `paletteId`, `responsibleUserId`, `responsibleUserLabel`, `reportsToAgentId`, `reportsToAgentName`, `provider`, `preferredAuthKind`, `connectionOverrideId`, `useResponsibleUserDefault`, `runnerId`, `modelId`, `thinkingEffort`, `timeoutSec`, `graceSec`, `enabledCapabilities`, `permissions`, `heartbeat`, `createdAt`, `updatedAt`) |
| `GET /api/companies/{companyId}/agents/{agentId}/overview` | Human JWT | — | `200` `AgentOverviewSummaryDto` (`eventsThisWeek`, `recentRunsTotal`, `recentRunsFailed`, `monthToDateCostUsd`, `monthToDateBillingModel`, `monthlyBudgetLimitUsd`, `monthlyBudgetUsedUsd`, `recentTasks`) |
| `PATCH /api/companies/{companyId}/agents/{agentId}` | Human JWT | Partial/validated update (`name?`, `jobTitle?`, `roleType?`, `description?`, `provider?`, `preferredAuthKind?`, `modelId?`, `thinkingEffort?`, `connectionOverrideId?`, `useResponsibleUserDefault?`, `runnerId?`, `timeoutSec?`, `graceSec?`, `permissions?`, `heartbeat?`, `status?`, `reportsToAgentId?` [P2]) | `200` `AgentDto` (`422` if `connectionOverrideId` violates tenant/user isolation or `reportsToAgentId` creates a DAG cycle) |
| `POST /api/companies/{companyId}/agents/{agentId}/pause` | Human JWT | `{ reason? }` | `200` `AgentDto` (`status = PAUSED`, writes `audit_events` `agent.paused`) |
| `POST /api/companies/{companyId}/agents/{agentId}/resume` | Human JWT | `{}` | `200` `AgentDto` (`status = ACTIVE`, writes `audit_events` `agent.resumed`) |
| `POST /api/companies/{companyId}/agents/{agentId}/test` | Human JWT | `{ prompt? }` (default smoke prompt) | `201` or `200` `TaskRunDto` (`trigger = TEST`; runs connection resolution + smoke verification/dispatch) |
| `GET /api/companies/{companyId}/agents/{agentId}/effective-connection` | Human JWT | `?runOverrideConnectionId=...` | `200` `EffectiveConnectionResolution` (`resolvedConnection`, `winningTier`, `credentialOwnerLabel`, `billingModel`, `blockedReason`, `trace`; zero secrets) |
| `GET /api/companies/{companyId}/agents/{agentId}/instructions` | Human JWT | — | `200` `List<AgentInstructionFileDto>` (`id`, `agentId`, `filename`, `isRoot`, `content`, `managedBy: "SHIFTWORK_CLOUD"`, `version`, `updatedAt`, `updatedByLabel`) |
| `POST /api/companies/{companyId}/agents/{agentId}/instructions` | Human JWT | `{ filename, content, isRoot? }` | `201` `AgentInstructionFileDto` |
| `PUT /api/companies/{companyId}/agents/{agentId}/instructions` | Human JWT | `{ filename, content, isRoot? }` (upsert by `filename`; if `isRoot=true`, atomically flips previous root) | `200` `AgentInstructionFileDto` |
| `PUT` or `PATCH /api/companies/{companyId}/agents/{agentId}/instructions/{fileId}` | Human JWT | `{ filename?, content?, isRoot? }` | `200` `AgentInstructionFileDto` |
| `DELETE /api/companies/{companyId}/agents/{agentId}/instructions/{fileId}` | Human JWT | — | `204 No Content` (`409 CANNOT_DELETE_ROOT_INSTRUCTION` if `isRoot = true`) |

<details>
<summary>Implementation checkpoint · Agent endpoints</summary>

Agent identity, settings, pause/resume, connection inspection and instruction editing are implemented. Agent overview and filtered activity are implemented. Smoke runs are implemented through the paired runner queue. Overview uses a trailing seven-day window and leaves cost and budget values null until Phase 2 supplies their read models.

</details>

<details>
<summary>Implementation checkpoint · Agent smoke runs</summary>

The agent test route returns a taskless `TEST` run. It sends a bounded smoke prompt without the agent’s saved instructions or task documents. It uses the same runner eligibility, claim and completion paths as normal local runs. Repeated clicks reuse the active test. V7.2 enforces that invariant in PostgreSQL. An unavailable connection leaves the test queued, pending redispatch or cancellation. The backend integration simulates a paired runner and verifies the claim, completion and history response.

</details>

#### Connections (`/api/me/connections`, `/api/companies/{companyId}/connections`, `/api/connections/{connectionId}`)
| Method & Path | Auth | Request / Validation | Response & Status |
| --- | --- | --- | --- |
| `GET /api/me/connections` | Human JWT | — | `200` `List<AiConnectionDto>` (scoped strictly to authenticated user; `maskedKeyLast4`, `health`, `runnerId`, `runnerName`, `rateLimitResetAt`, `capabilities`) |
| `POST /api/me/connections` | Human JWT | `{ label, provider, authKind, secretValue? (required for SERVER_API_KEY; MUST be null for LOCAL_CHATGPT_SUBSCRIPTION / LOCAL_API_KEY / MANUAL_HANDOFF), runnerId?, defaultModel?, isDefault?, baseUrl? }` | `201 Created` `AiConnectionDto` (`422` if `SERVER_API_KEY` has blank secret, or if `LOCAL_CHATGPT_SUBSCRIPTION` tries to upload a secret) |
| `DELETE /api/me/connections/{connectionId}` | Human JWT | — | `204 No Content` (`404` if not owned by user) |
| `GET /api/companies/{companyId}/connections` | Human JWT | — | `200` `List<AiConnectionDto>` (Company/Department Org API pools only) |
| `POST /api/companies/{companyId}/connections` | Human JWT | `{ label, provider, authKind, scope?, departmentId?, secretValue, defaultModel?, isDefault? }` | `201 Created` `AiConnectionDto`. **REJECT with `422 Unprocessable Entity` (`PERSONAL_SUBSCRIPTION_NOT_ALLOWED_IN_SHARED_POOL`)** if `authKind` is `LOCAL_CHATGPT_SUBSCRIPTION` or `CLOUD_SIWC_OAUTH`, OR if `scope` is `USER_PERSONAL`, OR if `provider == OPENAI && authKind != SERVER_API_KEY` (and not P4 gateway). |
| `PATCH /api/connections/{connectionId}` (and `/api/companies/{companyId}/connections/{connectionId}`) | Human JWT | `{ label?, secretValue?, health?, isDefault? }` (write-only secret rotation) | `200` `AiConnectionDto` (`404` if not owner/admin) |
| `DELETE /api/companies/{companyId}/connections/{connectionId}` (and `/api/connections/{connectionId}`) | Human JWT | — | `204 No Content` |
| `POST /api/companies/{companyId}/connections/{connectionId}/verify` (and `/api/connections/{connectionId}/verify`, `/api/me/connections/{connectionId}/verify`) | Human JWT | — | `200` `ConnectionVerificationDto` (`health`, `message`, `availableModels`, `latencyMs`, `verifiedAt`). |

#### Local Runner Pairing & Protocol (`/api/runners/**` & `/api/runner/**`)
| Method & Path | Auth | Request / Behavior | Response & Status |
| --- | --- | --- | --- |
| `POST /api/runners/pairing-codes` | Human JWT | `{ runnerLabel, companyId? }` | `201` `{ pairingCodeId, pairingCode ("swp_..."), cliCommand ("node runner/src/cli.mjs pair"), expiresAt }` (shown once; stored as SHA-256 hash) |
| `GET /api/runners/pairing-codes/{pairingCodeId}` | Human JWT | Issuer only. Check a single pairing attempt. | `200` `{ pairingCodeId, status: "PENDING" / "PAIRED" / "EXPIRED", runnerId, runner, expiresAt }`. The runner ID and LocalRunner DTO are null until consumed. Foreign or missing IDs return `404`. |
| `GET /api/runners` | Human JWT | `?companyId=` (optional) | `200` `List<LocalRunnerDto>` (`id`, `companyId`, `ownerUserId`, `name`, `hostname`, `osLabel`, `cliVersion`, `tokenPrefix`, `status` [`ONLINE\|OFFLINE\|STALE`], `detectedProviders`, `supportedAuthKinds`, `lastHeartbeatAt`, `createdAt`) |
| `DELETE /api/runners/{runnerId}` | Human JWT | — | `204 No Content` (sets `status = REVOKED`, `revoked_at = now()`; fails any `RUNNING` runs assigned to this runner with `RUNNER_OFFLINE` and clears `tasks.active_run_id`). |
| `POST /api/runner/pair` | Pairing code | `{ pairingCode, name, hostname, osLabel, cliVersion, detectedProviders, supportedAuthKinds }` | `201` `{ runnerId, runnerToken ("swr_..."), expiresAt }` (`401` if invalid/expired/consumed) |
| `POST /api/runner/heartbeat` | RunnerToken | `{ cliVersion?, detectedProviders?, supportedAuthKinds?, activeRunIds? }` | `200` `{ status: "ONLINE", serverTime, cancelRunIds: [UUID] }` (updates `last_heartbeat_at = now()`, `status = ONLINE`) |
| `POST /api/runner/runs/claim` | RunnerToken | `{ maxRuns? (default 1, max 5), detectedProviders? }` | `200` `List<ClaimedRunPayload>` (atomic Postgres `SELECT ... FOR UPDATE SKIP LOCKED` on `task_runs` where `target_user_id = runner.ownerUserId AND status IN ('QUEUED', 'AWAITING_LOCAL_RUNNER') AND auth_kind IN ('LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY')`; sets `status = RUNNING`, `runner_id = runner.id`, `claimed_at = now()`, `started_at = now()`) |
| `POST /api/runner/runs/{runId}/events` | RunnerToken | `{ events: [{ sequence, eventType, payloadJson, occurredAt }] }` | `202 Accepted` `{ cancelRequested: boolean }` (validates runner owns `runId`; runs `OutputRedactor`; idempotent `ON CONFLICT (run_id, sequence) DO NOTHING`; pushes to SSE listeners) |
| `POST /api/runner/runs/{runId}/complete` | RunnerToken | `{ terminalStatus (SUCCEEDED\|FAILED\|CANCELLED\|TIMED_OUT), failureKind?, summary?, outputText?, failureMessage?, retryAfterSec?, usage?: { provider, modelId, inputTokens, cachedInputTokens, outputTokens } }` | `200` `TaskRunDto` (validates runner owns `runId`; forces `billingModel = LOCAL_BYO` when `authKind` is `LOCAL_*`, `estimatedCostUsd = null`; redacts output; sets `finished_at = now()`; clears `tasks.active_run_id = null`; writes `audit_events`) |

<details>
<summary>Implementation checkpoint · Runner endpoints</summary>

Pairing, status lookup, heartbeat, revocation and stale cleanup are implemented. Claim now delivers immutable inputs and checks runner credentials again inside the transaction. The claim SQL also checks company, responsible user, binding, capabilities, connection health and agent status. Event ingestion and completion use the same runner credential check, enforce run ownership, and acquire the task lock before updating the run. Same-status completion retries return the original result. Queued runs without a resolved connection still need a redispatch path.

</details>

<details>
<summary>Implementation checkpoint · Runner claim wire contract</summary>

The claimed payload contains `runId`, `companyId`, `agentId`, `taskId`, `taskKey`, `title`, `compiledInstructions`, `promptBody`, `provider`, `authKind`, `model`, `thinkingEffort`, `webSearchEnabled`, `timeoutSec`, and `graceSec`. It contains no credential field. The browser observes state through its human run routes. The runner polls the protocol route using its paired credentials. Runs created before local snapshots were added, and runs originally queued without a usable connection, require redispatch or a new start. Claim skips old queued rows without snapshots. New queued rows already have a snapshot and recover through the dispatcher.

</details>

<details>
<summary>Implementation checkpoint · Source runner and live browser compatibility</summary>

The user chose to build the runner in this repository after the public npm registry returned 404. The browser now supplies the source checkout command. The CLI reads the pairing code interactively, pairs, stores a restricted local credential, heartbeats, claims one run at a time, honors cancellation and retries result delivery. Local key adapters use fixed provider endpoints. ChatGPT subscription mode invokes the locally signed-in Codex CLI with an ephemeral text-only configuration. Provider adapters have fixture coverage. API-key adapters emit a completed preview, with the persisted terminal result as the source of truth.

Chrome exercised the production UI at 1440×900 and 390×844 against Spring, disposable PostgreSQL and the actual CLI process. The run covered pairing and exact device status, task start, claim, SSE, terminal report, linked-document context in mobile manual handoff, and reload persistence. Auth was a signed local fixture and provider output was stubbed. A live provider check and hosted Google sign-in still need account access. See the [runner guide](../../runner/README.md).

</details>

<details>
<summary>Implementation checkpoint · Local browser sign-in and saved connection</summary>

The macOS source helper starts a loopback-only browser page. Pairing uses the existing one-time runner code. Connect ChatGPT invokes official Codex browser login with its OS keyring mode required. Each pairing gets an isolated Codex home, and the server receives only runner and connection metadata. The helper stores its separate device bearer token with owner-only file permissions. Reopening the helper can reuse the same paired Codex login. Another agent can use the owner’s default or select the saved personal connection.

This is a source macOS launcher with Node.js and Codex prerequisites. Signed distribution, live OpenAI sign-in and a macOS Keychain check remain pending.

</details>

#### Tasks, Runs & Audit (`/api/companies/{companyId}/tasks`, `/api/agents/{agentId}/*`, `/api/runs/*`)
| Method & Path | Auth | Request / Behavior | Response & Status |
| --- | --- | --- | --- |
| `GET /api/companies/{companyId}/tasks` | Human JWT | `?status=&agentId=` | `200` `List<TaskSummaryDto>` (`id`, `companyId`, `issueKey`, `title`, `status`, `priority`, `assignedAgentId`, `assignedAgentName`, `activeRunId`, `activeRunStatus`, `updatedAt`) |
| `GET /api/companies/{companyId}/tasks/{taskId}` | Human JWT | — | `200` `TaskDetailDto` (extends `TaskSummaryDto` with `description`, `goalSnapshot`, `linkedDocIds`, `latestReportText`, `latestReportRunId`, `latestReportSource`, `createdByLabel`, `createdAt`) |
| `POST /api/companies/{companyId}/tasks` | Human JWT | `{ title, description?, priority?, assignedAgentId?, overrideConnectionId?, dueAt?, linkedDocIds? }` | `201` `TaskDetailDto` (generates sequential `issueKey` e.g. `SW-1` atomically) |
| `PATCH /api/companies/{companyId}/tasks/{taskId}` | Human JWT | `{ title?, description?, status?, priority?, assignedAgentId?, overrideConnectionId?, dueAt?, linkedDocIds? }` | `200` `TaskDetailDto` |
| `POST /api/companies/{companyId}/tasks/{taskId}/start` (and `POST /api/companies/{companyId}/tasks/{taskId}/runs`) | Human JWT | `{ agentId?, overrideConnectionId?, allowManualFallback? }` | `201` `TaskRunDto`. **Atomic `RUN-02` claim**: checks agent exists in company & `status != PAUSED/ARCHIVED` (`409` if paused); inserts `task_runs` + runs `UPDATE tasks SET active_run_id = :runId WHERE id = :taskId AND active_run_id IS NULL`. If 0 rows updated or partial unique index violated -> **`409 Conflict` (`TASK_ALREADY_RUNNING`)**. Dispatches via resolved adapter (`AWAITING_LOCAL_RUNNER`, `AWAITING_MANUAL`, `QUEUED_NO_CONNECTION`, or `RUNNING`). |
| `POST /api/companies/{companyId}/tasks/{taskId}/manual-handoff` (and `POST /api/companies/{companyId}/runs/{runId}/manual-handoff`) | Human JWT | `{ action?: "GENERATE_PACKET" \| "SUBMIT_RESULT", resultText?, outputText?, summary?, markTaskDone? }` | `200` `TaskRunDto` (`GENERATE_PACKET` creates/returns `AWAITING_MANUAL` run with `manualHandoffPacket` (`packetMarkdown`, `contextDocTitles`, `acceptanceChecklist`); `SUBMIT_RESULT` or `resultText` submission completes active `AWAITING_MANUAL` run with `BillingModel.MANUAL_UNKNOWN`, `estimatedCostUsd = null`, releases `active_run_id`, optionally marks task `DONE` or `IN_REVIEW`). |
| `GET /api/agents/{agentId}/runs` (and `GET /api/companies/{companyId}/agents/{agentId}/runs`) | Human JWT | `?status=&limit=200&cursor=` | `200` `List<TaskRunDto>` (`id`, `shortId`, `companyId`, `taskId`, `taskIssueKey`, `agentId`, `agentName`, `trigger`, `status`, `failureKind`, `failureMessage`, `connectionLabel`, `credentialOwnerLabel`, `runnerName`, `durationMs`, `usage`, `outputText`, `manualHandoffPacket`, `startedAt`, `finishedAt`, `createdAt`) |
| `GET /api/runs/{runId}` (and `GET /api/companies/{companyId}/runs/{runId}`) | Human JWT | — | `200` `TaskRunDto` (with `manualHandoffPacket`, redacted `outputText`, `failureKind`, `usage`) |
| `POST /api/runs/{runId}/cancel` (and `POST /api/companies/{companyId}/runs/{runId}/cancel`) | Human JWT | `{ reason? }` | `200` `TaskRunDto` (sets `cancel_requested = true`; if `QUEUED`/`AWAITING_*`, transitions immediately to `CANCELLED` + `failureKind = CANCELLED` + clears `tasks.active_run_id`; if `RUNNING`, aborts HTTP handle or signals runner via next heartbeat/events response) |
| `GET /api/runs/{runId}/stream` (and `GET /api/companies/{companyId}/runs/{runId}/stream`) | Human JWT | Header `Last-Event-ID` optional | `200` `text/event-stream` (`SseEmitter`; replays persisted `run_events` with delivery ID greater than `Last-Event-ID`, then streams live redacted events with SSE `event:` names `run.started`, `run.delta`, `run.tool_call`, `run.status`, `run.completed`, `run.heartbeat` matching `RunStreamEvent`) |
| `GET /api/agents/{agentId}/activity` (and `GET /api/companies/{companyId}/agents/{agentId}/activity`) | Human JWT | `?action=&entityType=&from=&to=&userId=&export=csv` (`export=csv` active in P2) | `200` `List<AuditEventDto>` (`id`, `companyId`, `agentId`, `runId`, `taskId`, `eventCode`, `summary`, `actorUserId`, `actorLabel`, `entityType`, `entityId`, `createdAt`) or `text/csv` when `export=csv` in P2 |

<details>
<summary>Implementation checkpoint · Task and run endpoints</summary>

Task tracking and human run lifecycle are implemented. Manual packets include the task, company goal, agent role and instructions. Linked documents are captured in manual and local runner inputs. Queued-run recovery, scheduling and SSE are implemented for eligible local runs.

</details>

<details>
<summary>Implementation checkpoint · Task document links and run snapshots (RUN-06)</summary>

Task create and patch accept an optional ordered `linkedDocIds` array of up to 20 unique document UUIDs. On patch, omission preserves links, an empty array clears them, and null returns 400. Missing and foreign-company documents return 404. Migration V7.1 enforces same-company relationships with composite foreign keys. It backfills older tasks from their company’s goal at migration time. New tasks snapshot the goal at creation.

The manual packet lists linked document titles. Local and manual run inputs include ordered excerpts of up to 8,000 characters per linked document, with a marker for longer documents. Existing packets retain their captured context after edits or unlinking. PostgreSQL integration verifies order, tenant isolation, duplicate rejection, clearing, and snapshot persistence. The frontend displays document titles and supports editing links and due times. The acceptance-checklist data source remains open.

</details>

<details>
<summary>Implementation checkpoint · Scheduling and queued recovery (RUN-03)</summary>

A task with an absolute `dueAt` is eligible when its assigned, active agent’s heartbeat is enabled and due. Only TODO and IN_PROGRESS work can start this way. The dispatcher advances the agent’s next tick by the greater of the interval and cooldown, uses the configured concurrency cap, and writes one scheduled run per task and timestamp. Idle ticks do not call a provider. A scheduled task without an executable connection keeps its existing run ID in QUEUED_NO_CONNECTION and never falls back to a manual packet. When a healthy eligible local connection appears, the worker preserves the captured prompt and rebinds that run. Older queued rows without a snapshot can be cancelled and restarted. An explicit connection override that’s gone or out of scope stays blocked.

PostgreSQL verification covers scheduling without a provider, recovery when a paired runner and local connection appear, immutable task content, completion, and no repeat of the original due occurrence. Working hours and automatic dependency wake-up belong to later phases.

</details>

<details>
<summary>Implementation checkpoint · Live run events and replay</summary>

Both stream routes take a human JWT. The API pages committed PostgreSQL events by a server-generated delivery ID and resumes from `Last-Event-ID`. The payload keeps the runner event sequence for frontend deduplication. The stream sends a terminal snapshot after draining persisted events and closes. Live token uploads must contain complete newline-terminated lines. The runner must buffer provider token fragments and sanitize output before upload. The backend redacts each structured payload and the stream skips legacy incomplete output rows. The final result is independent of partial output.

PostgreSQL HTTP tests exercise a stream opened during execution, duplicate event rejection, redaction, terminal output, resuming past the prior cursor, and 404 for another company’s caller. The production UI build passed a desktop and mobile smoke against the live Spring API, disposable PostgreSQL and the source CLI. Auth used a local signed issuer and provider output was stubbed.

</details>

#### Company Documents (Phase 1 Core + Phase 2 Co-Authoring)
| Method & Path | Auth | Behavior | Response & Status |
| --- | --- | --- | --- |
| `GET /api/companies/{companyId}/docs` | Human JWT | Lists company docs | `200` `List<DocumentSummaryDto>` |
| `POST /api/companies/{companyId}/docs` | Human JWT | `{ title, content }` | `201` `DocumentDto` |
| `GET /api/companies/{companyId}/docs/{docId}` | Human JWT | Returns doc + latest version | `200` `DocumentDto` |
| `PATCH /api/companies/{companyId}/docs/{docId}` | Human JWT | `{ title?, content }` | `200` `DocumentDto` (P2 writes `document_revisions`) |

<details>
<summary>Implementation checkpoint · Document endpoints</summary>

Phase 1 list, create, read and update are verified. Phase 2 revision history, restoration and agent co-authoring remain open.

</details>

### 6.3 Phase 2, 3 & 4 Endpoints (Contract Summary)

| Phase | Method & Path | Purpose & Key Contract Rules |
| --- | --- | --- |
| **P2** | `POST /api/me/connections/siwc/start`, `POST /api/me/connections/{connectionId}/siwc/reconnect`, `GET /api/oauth/openai-siwc/authorize` & `GET /api/oauth/openai-siwc/callback` | Initiates PKCE OAuth with `oaiapp_` client ID; stores encrypted access + rotating ~30d refresh tokens (`CLOUD_SIWC_OAUTH`) in `USER_PERSONAL` scope only. Supports optional `reconnectConnectionId` (or dedicated `/reconnect`) to refresh credentials in place without unlinking pinned agents. |
| **P2** | `GET /api/agents/{agentId}/costs` & `GET /api/companies/{companyId}/costs` | `?window=MTD\|7D\|30D\|YTD\|ALL\|CUSTOM&from=&to=` (also `/api/companies/{companyId}/agents/{agentId}/costs` alias). Returns `AgentCostSummary`: `window`, `totalUsdSpend` (`API_METERED` only), `ledgerEventCount`, `tokenBreakdown` (`input`, `cached`, `output`), `runSplit` (`apiRuns`, `subscriptionRuns`, `localByoRuns`, `manualRuns`), and `byModel` (`ModelCostBucket`). |
| **P2** | `GET/PUT /api/companies/{companyId}/budgets` & `GET/PUT /api/agents/{agentId}/budgets` | Configure monthly USD caps (`BudgetPolicy`: `id`, `scope`, `scopeId`, `monthlyLimitUsd`, `warnPct` default `80`, `hardPausePct` default `100`, `currentSpendUsd`, plus `/api/companies/{companyId}/agents/{agentId}/budgets` alias); enforced pre-flight (`BUDGET_EXCEEDED`) and by post-run circuit breaker. |
| **P2** | `GET/POST /api/companies/{companyId}/approvals` & `POST /api/approvals/{approvalId}/decide` | List/create approvals (`ApprovalRequest`: `actionKind`, `summary`, `payloadDiffJson`, `riskTier`, `status`, `requestedAt`, `decidedByLabel`, `decidedAt`) and decide (`APPROVED` wakes `AWAITING_APPROVAL` run back to `QUEUED`; `REJECTED` fails cleanly; company-scoped `/decide` alias also supported). |
| **P2** | `GET/POST /api/companies/{companyId}/kill-switch` | `{ paused: boolean, reason? }` -> `EmergencyPauseState` — Emergency global kill switch: blocks new starts/claims/scheduled dispatches while preserving `agent_schedules`, cancels active runs (`CANCELLED`), and lifts on `{ paused: false }`. |
| **P2** | `GET/PUT/DELETE /api/agents/{agentId}/memory` | Manages `agent_memories` key/value scratchpads (`MemoryEntry` on `/memory`, `/memory?memoryKey=...`, `/memory/{memoryKey}`, and `/memory/entries/{entryId}`, plus company-scoped aliases) injected into prompt payloads & run instructions. |
| **P2** | `GET/POST/PUT/DELETE /api/agents/{agentId}/secrets` | Write-only AES-GCM secret bindings (`BindSecretRequest{alias, value}` validated against `^[A-Za-z_][A-Za-z0-9_]{1,79}$` returning `SecretSummary` with masked `…last4` preview; company-scoped aliases supported). |
| **P2** | `GET /api/companies/{companyId}/docs/{docId}/revisions` & `POST .../restore/{revisionId}` | Versioned document history and rollback (`AF-150`) with optional `agentId`/`sourceRunId` attribution on `PATCH /docs/{docId}`. |
| **P2** | `GET .../agents/{id}/instructions/{fileId}/revisions` & `POST .../restore/{revisionId}` | Versioned `InstructionRevision` history on instruction updates/demotions and atomic root-safe restoration. |
| **P2** | `GET /api/agents/{agentId}/activity?export=csv` | Exports filtered agent audit events as `text/csv` attachment (`agent-activity.csv`) with CSV formula-injection prefixing (`=`, `+`, `-`, `@`). |
| **P3** | `GET/PATCH/DELETE /api/companies/{companyId}/members` & `GET/POST /api/companies/{companyId}/invitations` & `POST /api/invitations/{token}/accept` | Multi-user RBAC (`OWNER\|ADMIN\|MEMBER\|VIEWER`). Removing a member runs atomic offboarding transaction: revokes member's personal connections, flags affected agents `ONBOARDING` / `NEEDS_REASSIGNMENT` (`responsible_user_id` reassignment required). |
| **P3** | `GET/PUT /api/agents/{agentId}/email-identity` & `GET/POST /api/companies/{companyId}/inbox` | Configures `agent@company.shiftwork` / custom MX (`SPF`/`DKIM`), signature, disclosure banner, supervisor `Reply-To`, and shared triage inbox routing. |
| **P3** | `GET/POST/DELETE /api/companies/{companyId}/workspaces` | Repo & local path bindings (`:execution-workspace`) dispatched only to paired `shiftwork-runner`. |
| **P4** | `GET/POST/PATCH /api/companies/{companyId}/clients` | External client CRM accounts, tone rules, and scoped guest portal tokens. |
| **P4** | `GET/POST /api/companies/{companyId}/blueprints/export` & `POST /api/companies/{companyId}/blueprints/import` | Portable JSON/YAML org + agent blueprint export and conflict-previewed import (`EXT-06`). |
| **P4** | `GET/POST /api/companies/{companyId}/audit/siem` | Hash-chained `audit_events` JSON/CEF export & SIEM webhook config. |
| **P4** | `GET /api/companies/{companyId}/agents/{agentId}/coaching-proposals` & `POST .../apply` | Supervisor feedback diff proposals on `AGENTS.md`. |

---

<details>
<summary>Implementation checkpoint · Phase 2 Backend APIs & Priority 1 Reliability Verified (66 Unit + 27 PostgreSQL Integration)</summary>

Priority 1 reliability & security guards and Phase 2 backend services are implemented across `V12` and `V13` and verified against Docker PostgreSQL:
- **Priority 1:** Split-token live stream redaction (`OutputRedactor.StreamRedactor`), server-run lease recovery & `server_claim_id` fencing (`V12`, `TaskRunRepository.reapExpiredServerRuns` / `renewServerRunLeases` / `completeServerRunIfClaimed`), hard deployment boundary blocking plaintext local Codex/CLI credential modes outside local dev (`ChatGptAuthProperties.isLocalDevEnvironment` + `LocalCliCredentialStore`), and in-place Cloud ChatGPT SIWC reconnect preserving `connectionId` (`POST /api/me/connections/{connectionId}/siwc/reconnect`).
- **Phase 2:** Hardened Cloud BYOK adapters (`OpenAiApiAdapter`, `ClaudeApiAdapter`, `GeminiApiAdapter` with bounded HTTP/output I/O, cancellation, cached-token extraction, and `UsageRecord`), Company Emergency Kill Switch, `reportsToAgentId` DAG cycle/depth enforcement, `workingHours`/`timezone` authorization & scheduler filtering (`WorkingHoursPolicy`), `MeteredCostCalculator` + `ledger_events` + Costs/Budgets + pre-flight/post-run circuit breaker, Approvals Inbox (`AWAITING_APPROVAL` wake/fail transitions), Document revisions + co-author attribution, Instruction revisions/restore, Agent Working Memory (including `?memoryKey=...` and `entries/{entryId}` deletion for special characters), Agent Secret Bindings, and Activity CSV export.
- **Verification (Nov 30):** All 66 DB-free unit & ArchUnit tests (`./gradlew test`, 30 suites) and all 27 Docker-backed PostgreSQL integration tests (`./gradlew integrationTest`, 4 suites, including `AcceptanceAndRaceIntegrationTest` covering SIWC concurrency, reconnect, server lease recovery, runner revoke race, working-hours PATCH/reload, emergency pause cancellation, revisions/restore, memory special-key deletion, secrets, costs/budgets, approvals, and CSV export) pass with `0` failures, `0` errors, and `0` skips. Browser re-check of emergency pause writes, working-hours saves, and revision restores against live Spring Boot + hosted Google/provider smoke remain open for UI verification.

</details>

<details>
<summary>Verification plan · Frontend and backend compatibility</summary>

The frontend's Phase 1 completion and the backend's runtime readiness have separate gates. The current browser API client has callers for agent overview, smoke testing and activity. Overview and activity now have backend routes and fixture-free HTTP checks. Queued-run recovery, scheduling and SSE now have backend evidence.

1. Run real PostgreSQL HTTP tests with the same paths, auth headers, request bodies and response fields as the browser client. Cover create, edit, reload, pairing status, task starts, cancellation, manual results and authorization failures.
2. Run the frontend's build and unit tests for client handling. Add a cross-stack smoke test using the built UI and real Spring API before calling compatibility verified. Browser stubs help test UI states but cannot verify the wire contract.
3. After the backend gates pass, run a manual browser smoke with a test account on desktop and mobile. Create a company and agent, edit instructions, pair a test runner, verify the exact device appears, run and reload a task, and verify report persistence and workspace isolation.

Phase 2 cost, budget, approval and emergency pause endpoints are still planned. The frontend's declarations can guide contract tests. Keep OAuth, chat and secret-binding behavior provisional until the backend supports the corresponding authorization and persistence paths.

</details>

<details>
<summary>Verification checkpoint · Frontend Phase 1 checklist</summary>

| Checklist item | Evidence and remaining cases |
| --- | --- |
| Ownership and persistence | PostgreSQL and signed JWT tests cover separate accounts and private workspace reloads. Expand nested write aliases and rollback checks for each new mutation. |
| Agents | Agent settings, instruction roots, pause, overview and activity have coverage. The runner-backed smoke path is implemented. Dedicated archived-agent acceptance remains open. |
| Connections | Tests exercise write-only storage, shared-pool rejection, runner scope and verification with active cooldown. Rotation integration verifies authorization, masked output and changed ciphertext. Broader log-leak coverage remains open. |
| Runners | Tests exercise single-use pairing, expiry, exact device status, heartbeat, authority separation, revocation and two-runner claims. Add expiry/revocation and stale-reaper races while an active attempt is completing. |
| Tasks and runs | PostgreSQL exercises 201/409 concurrent starts, conflict active run ID, state progression, runner and manual completion, duplicate runner events, redaction, release of active slot and separate task acceptance. Scheduler, redispatch and streaming are open. |
| Docs | Create, edit, revision number, reload and foreign-company denial are tested. Linked visibility is verified. Phase 2 history and restore remain open. |

Frontend Phase 2 DTOs for costs, budgets, approvals, emergency pause and revisions are inputs for later contract tests. There is no immediate frontend decision blocking the backend Phase 1 work. OAuth, chat and secret bindings still require Phase 2 backend contracts.

</details>

## 7. Mandatory Testing Architecture (Strict Unit vs. Integration Split)

### 7.1 STRICT UNIT TEST RULE (ZERO REAL DATABASE CALLS)

1. **NEVER touch PostgreSQL, JDBC, HikariCP, Flyway, jOOQ `DSLContext`, or Testcontainers in unit tests.**
2. Every unit test (`*ServiceTest`, `*ControllerTest`, `*ResolverTest`, `*AdapterTest`, `*RedactorTest`, `*VaultTest`) MUST:
   - Use **Mockito mocks** or **in-memory repository fakes** for all repository interfaces (`AgentRepository`, `ConnectionRepository`, `RunnerRepository`, `TaskRepository` and `TaskRunRepository`, `DocumentRepository`, `AuditRepository`, `UserRepository`, `CompanyRepository`).
   - Mock external HTTP calls (using Mockito or JDK `HttpClient` fake / OkHttp `MockWebServer` on localhost — never hitting live OpenAI/Anthropic/Gemini).
   - Construct test objects via a single shared factory:
     `backend/src/test/java/com/shiftwork/fixtures/ShiftworkTestFixtures.java`
3. Controller tests MUST use `@WebMvcTest(<Controller>.class)` + `@Import(AuthSecurityConfiguration.class)` + `@MockitoBean JwtDecoder` + `@MockitoBean <Service>` (matching `CompanyControllerTest`), plus `@WebMvcTest` tests for `/api/runner/**` mocking `RunnerRepository`/`RunnerTokenService`.

### 7.2 What Goes in Unit Tests vs. `com.shiftwork.integration.*`

| Layer / Concern | Unit Tests (`com.shiftwork.<feature>.*Test`, NO DB) | Integration Tests (`com.shiftwork.integration.*Test`, Testcontainers Postgres) |
| --- | --- | --- |
| **Controllers & Validation** | `@WebMvcTest`: auth `401`, invalid UUID/null-byte/oversized payload `400`, anti-IDOR `404`, `422` personal-sub-in-pool rejection, `409` double-start response mapping. | End-to-end HTTP + real RSA/ECDSA `TestTokenIssuer` + `MockMvc` across auth, company, agent, connection, runner, task, run, doc routes. |
| **Domain & SPIs** | `UsageRecord` invariant (`estimatedCostUsd != null` throws unless `API_METERED`), `WorkspaceRef` validation, `RuntimeCapabilities` matrix assertions. | — |
| **`ProviderConnectionResolver`** | All 6 resolution tiers, cross-user personal-sub isolation (`User B` never gets `User A`), offline runner detection, rate-limit window skip, `MANUAL_HANDOFF` fallback trace. | `ai_connections` DB `CHECK` constraint rejecting `LOCAL_CHATGPT_SUBSCRIPTION` or `USER_PERSONAL` in `COMPANY_SHARED_ORG_API`. |
| **Adapters (`:runtime-adapter`)** | `ManualHandoffAdapter` packet generation; Phase 2 `OpenAiSiwcAdapter` verifying `store: false`, `stream: true`, NO `{role: "system"}` item, and error code -> `RunFailureKind` mapping against stubbed HTTP responses. | — |
| **Security, Vault & Redactor** | `SecretVaultService` encrypt/decrypt round-trip & AAD tamper failure; `OutputRedactor` scrubbing `sk-`, `sk-ant-`, `AIza`, `swr_`, `swp_`, `Bearer`; `RunnerToken` SHA-256 hashing & expiry check. | Full filter chain enforcing `ROLE_SHIFTWORK_USER` vs `ROLE_SHIFTWORK_RUNNER` separation. |
| **Concurrency & SQL Invariants** | `TaskService` / `RunService` state transitions with mocked `claimTaskForRun(...)` returning `Optional.empty()` -> `409`. | **Real Postgres concurrency**: 2 threads calling `start` simultaneously (`RUN-02` partial unique index), `FOR UPDATE SKIP LOCKED` runner claim across 2 runners, `SELECT ... FOR UPDATE` SIWC token refresh serialization, heartbeat reaper SQL, Flyway `V1`–`V10` clean migration, transaction rollback. |
| **ArchUnit (`DatabaseBoundaryTest`)** | `DatabaseBoundaryTest` (fast bytecode check, no DB). | — |

---

## 8. Explicit Edge Cases & Acceptance Matrix (Per Phase)

The Backend Coding Agent MUST implement production guards AND tests for every edge case below:

### Phase 1 Edge Cases
1. **Concurrent Double-Start (`RUN-02`):** Two simultaneous `POST /api/companies/{companyId}/tasks/{taskId}/start` requests -> `TaskRunRepository` executes atomic `UPDATE tasks SET active_run_id = :runId WHERE id = :taskId AND active_run_id IS NULL` + Postgres partial unique index `task_runs_one_active_per_task`. Exactly one succeeds (`201`); the second receives `409 Conflict` (`TASK_ALREADY_RUNNING`).

   <details>
   <summary>Implementation checkpoint · Verified</summary>

   Real PostgreSQL produced one 201 and one 409. The task row lock serializes starts and the partial unique index backs the invariant. Scheduled starts must reuse the same atomic boundary.

   </details>

2. **Runner Disconnecting Mid-Run:** Scheduled reaper (every 15s) finds `local_runners` with `status = 'ONLINE' AND last_heartbeat_at < now() - interval '45 seconds'`, marks runner `OFFLINE`, transitions its `RUNNING` `task_runs` to `FAILED` with `failure_kind = 'RUNNER_OFFLINE'`, clears `tasks.active_run_id = NULL`, and writes `audit_events` (`runner.heartbeat_timed_out`).

   <details>
   <summary>Implementation checkpoint · Verified</summary>

   Cleanup locks affected tasks in ID order before changing running attempts, matching human cancellation. V12 adds `task_runs.server_claim_id` fencing, lease heartbeat renewal (`renewServerRunLeases`), and `reapExpiredServerRuns`. `ServerRunLeaseRecoveryTest` passes DB-free and `AcceptanceAndRaceIntegrationTest` verifies server lease expiry + stale claim rejection on PostgreSQL.

   </details>

3. **Runner Token Expiry & Revocation:** `DELETE /api/runners/{runnerId}` sets `revoked_at = now()`, `status = 'REVOKED'`. Any `/api/runner/**` request with a revoked or expired `swr_` token returns `401 Unauthorized`. A valid runner attempting to post events/complete a `runId` not claimed by itself returns `404 Not Found`.

   <details>
   <summary>Implementation checkpoint · Verified</summary>

   Pairing, expiry, runner/human separation and revocation before heartbeat are tested. Event and completion handlers recheck the token state in the mutation transaction. `AcceptanceAndRaceIntegrationTest` verifies concurrent `DELETE /api/runners/{id}` vs `POST /api/runner/runs/{id}/complete` against PostgreSQL.

   </details>

4. **Cross-User Personal Subscription Isolation:** User B owns an agent in Company X; User A has a default `LOCAL_CHATGPT_SUBSCRIPTION`. `ProviderConnectionResolver` filters personal connections strictly by `owner_user_id = agent.responsible_user_id`. User B's trace records `NOT_SET` / `USER_BOUNDARY_BLOCKED` and NEVER uses User A's subscription.

   <details>
   <summary>Implementation checkpoint · Unit-verified · Postgres suite pending Docker</summary>

   `RunAcceptanceAndBoundaryTest` verifies two-user personal subscription isolation (`User B` receives `USER_BOUNDARY_BLOCKED` and `LOCAL_CREDENTIAL_MODE_DISABLED` production boundary via `ProductionDeploymentBoundaryTest`). PostgreSQL cross-user checks remain pending Docker.

   </details>

5. **Attaching Personal Subscription to Company Shared Pool:** `POST /api/companies/{companyId}/connections` with `LOCAL_CHATGPT_SUBSCRIPTION`, `CLOUD_SIWC_OAUTH`, or `USER_PERSONAL` returns `422 Unprocessable Entity` (`PERSONAL_SUBSCRIPTION_NOT_ALLOWED_IN_SHARED_POOL`) — backed by both service validation AND Postgres `ai_connections_scope_ownership` check constraint.

   <details>
   <summary>Implementation checkpoint · Partial</summary>

   HTTP rejects a personal subscription in the shared pool. V6 constrains shared scopes to server keys. Add direct constraint tests and enumerate every rejected mode and scope combination.

   </details>

6. **`429` Rolling 5h/Weekly Window vs. API `429`:** Runner or adapter reporting `429` + `Retry-After` maps to `RunFailureKind.RATE_LIMITED_WINDOW`, stamps `ai_connections.health = RATE_LIMITED` and `rate_limit_reset_at`, and prevents `agent_schedules` from dispatching new runs on that connection until reset.

   <details>
   <summary>Implementation checkpoint · Unit-verified · Postgres scheduler check pending Docker</summary>

   Verification preserves an active rate limit and `NEEDS_REAUTH`. Runner completion persists `rate_limit_reset_at` from `RATE_LIMITED_WINDOW` + `retryAfterSec`. `RunAcceptanceAndBoundaryTest` verifies `429` cooldown gating and scheduler release once `rateLimitResetAt` passes; end-to-end PostgreSQL completion-to-release remains pending Docker.

   </details>

7. **Secret Redaction in Logs & Errors:** Any `sk-`, `sk-proj-`, `sk-ant-`, `AIza`, `swr_`, `swp_`, or `Bearer ...` substring in runner stdout, HTTP error body, or exception message is replaced with `[REDACTED_SECRET]` before DB persistence or SSE emission.

   <details>
   <summary>Implementation checkpoint · Verified (Unit)</summary>

   `OutputRedactor.StreamRedactor` buffers incomplete secret prefixes (`sk-`, `swr_`, `swp_`, `oaiapp_`, `AIza`, `bearer`, `authorization`, `x-api-key`) and active un-delimited tokens across live chunk boundaries (capped at `4096` chars) across `ChatRunOrchestrator`, `RunStreamService`, and `ServerRunExecutor`. `OutputRedactorStreamTest` verifies arbitrary splits, character-by-character streaming, EOF flushing, and bounded buffers.

   </details>

8. **Paused / Archived Agent Rejecting Starts:** `AgentStatus.PAUSED` or `ARCHIVED` rejects `POST .../tasks/{taskId}/start` with `409 Conflict` (`AGENT_NOT_ACTIVE`) and is skipped by `agent_schedules` dispatcher.

   <details>
   <summary>Implementation checkpoint · Verified</summary>

   `RunAcceptanceAndBoundaryTest` verifies explicit `ARCHIVED` rejection across task start, chat run, and schedule registration (`409 AGENT_NOT_ACTIVE`), and `AcceptanceAndRaceIntegrationTest` verifies PostgreSQL `ARCHIVED` task start rejection.

   </details>

9. **Input & Path Validation:** Null bytes (`\u0000`), blank required names, oversized fields (`>120` name, `>4000` description), or malformed UUID path parameters return `400 Bad Request` before touching services/DB.

   <details>
   <summary>Implementation checkpoint · Partial</summary>

   Validation exists across the implemented endpoints. Add malformed protocol payloads, strict UUID cases and omitted-versus-explicit-null PATCH tests. Reconcile any request length limits with endpoint-specific schemas.

   </details>

10. **Cross-Company / Cross-Owner IDOR:** Any request targeting a `companyId`, `agentId`, `taskId`, `runId`, `connectionId`, or `docId` belonging to another user/company returns `404 Not Found` (never `403`, avoiding resource existence leakage).

   <details>
   <summary>Implementation checkpoint · Partial</summary>

   Tests exercise foreign reads across companies, agents, pairing codes, connections, tasks, runs and documents. Expand to write aliases, nested cross-company IDs, and runner events and completion.

   </details>

11. **Root Instruction Deletion Guard:** `DELETE .../instructions/{fileId}` where `is_root = true` returns `409 Conflict` (`CANNOT_DELETE_ROOT_INSTRUCTION`). Uploading a new file with `isRoot = true` clears the previous root inside a single DB transaction.

   <details>
   <summary>Implementation checkpoint · Partial</summary>

   Root deletion, replacement and deletion after demotion are covered. The agent lock serializes edits and the database limits each agent to one root. Add concurrent replacement and rollback checks.

   </details>


### Phase 2 Edge Cases
12. **SIWC Rotating Refresh-Token Race:** Two concurrent runs resolve the same `CLOUD_SIWC_OAUTH` connection whose access token is within 120s of expiry -> `OAuthRefreshCoordinator` acquires Postgres `SELECT ... FOR UPDATE` on `ai_connections` row; Thread 1 rotates the single-use ~30d refresh token and commits; Thread 2 re-reads the updated token without calling the OAuth endpoint again. If OpenAI returns `invalid_grant`, connection transitions to `NEEDS_REAUTH`.

   <details>
   <summary>Implementation checkpoint · PostgreSQL stub-verified · Live OpenAI entitlement pending</summary>

   In-place reconnect (`POST /api/me/connections/{connectionId}/siwc/reconnect` and `reconnectConnectionId`) refreshes credentials without breaking pinned agent links (`OpenAiSiwcReconnectTest`). `AcceptanceAndRaceIntegrationTest` passes serialized `SELECT ... FOR UPDATE` refresh, `invalid_grant` -> `NEEDS_REAUTH`, two-user reconnect rejection (`404`), and in-place reconnect preserving `connectionOverrideId` against PostgreSQL with a stub provider. Official live OpenAI SIWC client access still requires runtime verification.

   </details>

13. **DAG Cycle Rejection on `reports_to_agent_id`:** `PATCH .../agents/{agentId}` setting `reportsToAgentId` walks parent links (`A -> B -> ...`); self-reference or cycle (or depth > 32) fails with `422 Unprocessable Entity` (`ORG_HIERARCHY_CYCLE_DETECTED`).

   <details>
   <summary>Implementation checkpoint · PostgreSQL HTTP-verified · Inverse-edge concurrency race test optional</summary>

   `V13` adds `agents.reports_to_agent_id`; `AgentService` acquires per-company hierarchy locking (`lockCompanyHierarchy`) and rejects self-references, cycles, cross-company refs, and depth > 32 with `422 ORG_HIERARCHY_CYCLE_DETECTED`. `AgentHierarchyAndWorkingHoursTest` covers unit validation and `AcceptanceAndRaceIntegrationTest` verifies PostgreSQL HTTP cycle rejection (`422`).

   </details>

14. **Dual-Mode Billing Nullability & Idempotency:** `SUBSCRIPTION_ALLOWANCE`, `LOCAL_BYO`, and `MANUAL_UNKNOWN` runs ALWAYS write `estimated_cost_usd = NULL` (enforced in `UsageRecord` constructor AND DB constraint `task_runs_cost_null_unless_metered`); `ledger_events` deduplicates on `UNIQUE (run_id, sequence)`.

   <details>
   <summary>Implementation checkpoint · Unit-verified · Postgres ledger aggregation smoke-verified</summary>

   `MeteredCostCalculator` computes USD cost exclusively for `BillingModel.API_METERED` (`null` otherwise); `V13` creates `ledger_events` with `UNIQUE (run_id, sequence)`, and `PostgresTaskRunRepository.finishRun` records cost and inserts ledger events idempotently (`ON CONFLICT (run_id, sequence) DO NOTHING`). `CostBudgetAndApprovalTest` verifies metered vs non-metered calculations and model breakdown invariants, and `AcceptanceAndRaceIntegrationTest` exercises `/costs` and `/budgets` against PostgreSQL.

   </details>

15. **Hard Budget Auto-Pause & Global Kill Switch:** Budget >= 100% blocks new runs (`BUDGET_EXCEEDED`); `POST /api/companies/{companyId}/kill-switch` atomically sets `emergency_paused_at`, cancels active runs, and blocks starts until cleared.

   <details>
   <summary>Implementation checkpoint · PostgreSQL HTTP-verified</summary>

   `CompanyKillSwitchService` sets `emergency_paused_at`, cancels active company runs via `RunService.cancelCompanyActiveRuns`, and blocks new starts, runner claims, and scheduled dispatches while preserving `agent_schedules`. `CostBudgetService` enforces pre-flight `BUDGET_EXCEEDED` and post-run circuit-breaker auto-pause when spend crosses `hardPausePct`. Verified in `CompanyGovernanceAndHierarchyTest`, `CostBudgetAndApprovalTest`, and PostgreSQL `AcceptanceAndRaceIntegrationTest` (kill-switch activation with active run cancellation + resume).

   </details>

16. **SSE Replay on Reconnect:** `GET /api/runs/{runId}/stream` reads `Last-Event-ID`, replays missed `run_events` in committed delivery order while preserving the runner sequence, then streams live events without duplicate sequences.

   <details>
   <summary>Implementation checkpoint · Open</summary>

   PostgreSQL and live browser tests verify Phase 1 stream delivery. A PostgreSQL HTTP test covers reconnect from the delivery cursor, terminal output, and authorization. Later cloud adapters still need equivalent event coverage.

   </details>


### Phase 3 Edge Cases
17. **Member Offboarding Atomic Re-Binding:** Removing a company member revokes their `USER_PERSONAL` connections inside the company context, updates `company_memberships`, sets any agents with `responsible_user_id = removedUser` to `status = ONBOARDING` (`needsReassignment = true`) in one transaction.
18. **RBAC Enforcement:** `VIEWER` cannot mutate agents/tasks/connections (`403`); `MEMBER` cannot create/delete `COMPANY_SHARED_ORG_API` connections or invite/remove members (`403`).
19. **External Email/Slack Injection Guardrail:** Outbound external emails pass through `approvals` gate (`AWAITING_APPROVAL`) when `disclosure_required` / external approval policy is enabled, and auto-set `Reply-To` to supervisor.

### Phase 4 Edge Cases
20. **SSRF Guardrail on `CUSTOM_OPENAI_COMPATIBLE`:** Rejects non-HTTPS (except explicitly configured local dev flag), loopback (`127.0.0.0/8`, `::1`), link-local/cloud metadata (`169.254.0.0/16`), and private RFC1918 CIDRs (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) at both validation time and DNS-resolution time (`422 INVALID_ENDPOINT_URL`).
21. **Hash-Chained Audit Verification:** Each `audit_events` row computes `event_hash = SHA256(coalesce(prev_hash, 'GENESIS') || '|' || canonical_fields)` under per-company advisory lock so SIEM exports are tamper-evident.
22. **Shadow Mode Write Isolation:** When `agent.shadow_mode = true`, `AgentRuntimeAdapter` tool execution intercepts `PUBLISH_DOCS`, `EDIT_DOCS`, `CREATE_SUBTASKS`, and external sends, recording proposed diffs in `run_events` without mutating company tables.

---

## 9. Recommended Implementation Order for Backend Coding Agent

1. **Step 1 — Module Wiring & ArchUnit Baseline:** Update `backend/settings.gradle.kts`, `backend/build.gradle.kts`, `backend/control-plane/build.gradle.kts`, and `backend/database/build.gradle.kts`; add `domain` enums, `RuntimeCapabilities`, `UsageRecord`, `ProviderConnectionResolver`, and update `:runtime-adapter`'s `AgentRuntimeAdapter`. Update `DatabaseBoundaryTest`.
2. **Step 2 — Flyway Migrations (`V5`–`V7`):** Implement Phase 1 schemas, tables, constraints, and partial unique indexes; verify via Testcontainers `ShiftworkApplicationTests`.
3. **Step 3 — Security, Vault & Redaction:** Implement `SecretVaultService`, `OutputRedactor`, `RunnerTokenAuthenticationFilter`, and dual-chain `AuthSecurityConfiguration` (`CORS` + `ROLE_SHIFTWORK_USER` + `ROLE_SHIFTWORK_RUNNER`). Write unit tests (`SecretVaultServiceTest`, `OutputRedactorTest`, `RunnerAuthTest`).
4. **Step 4 — Repositories (`:database`):** Implement `AgentRepository`, `ConnectionRepository`, `RunnerRepository`, `TaskRepository` and `TaskRunRepository`, `DocumentRepository`, `AuditRepository` + jOOQ `Postgres*Repository` implementations.
5. **Step 5 — Services, Resolver & Phase 1 Adapters:** Implement `ProviderConnectionResolverService`, `AgentService`, `ConnectionService`, `RunnerService`, `TaskService`, `RunService` (with `ManualHandoffAdapter`, `LocalRunnerDispatchAdapter`, heartbeat timeout reaper, SSE `SseEmitter` registry), `DocumentService`, `AuditService`. Write unit tests using `ShiftworkTestFixtures` and mocked repositories (ZERO DB).
6. **Step 6 — Controllers & Integration Tests:** Implement all Phase 1 REST/SSE controllers + `@WebMvcTest` unit tests, then add `com.shiftwork.integration.*` Testcontainers concurrency & isolation tests (`RUN-02` double-start, `ai_connections` constraint, runner lifecycle).
7. **Step 7 — Phases 2, 3, 4:** Execute migrations `V8`, `V9`, `V10` and corresponding services/adapters/controllers incrementally with full unit + integration coverage per phase.
