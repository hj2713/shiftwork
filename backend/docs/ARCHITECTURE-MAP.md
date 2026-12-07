# Backend architecture map

This is a navigation guide to the current Java backend. It maps product capabilities to the packages and modules that implement them; it does not propose one Gradle module or deployable service per capability.

## At a glance

Shiftwork runs as **one Spring Boot application** in `control-plane`. Its feature packages coordinate the product. Supporting Gradle modules isolate domain types, database access, provider/tool adapters, document parsing, shared utilities, and Git workspaces. The application depends on these supporting modules; they are not separate services.

```text
Browser / runner
      │ HTTP / SSE
      ▼
control-plane: API controllers → feature services and orchestrators
      ├── database: repository contracts → PostgreSQL implementations + Flyway
      ├── agent-adapter: ACP, CLI, API, and OAuth execution adapters
      ├── tool-adapter: tool contracts and integrations
      ├── document-engine: document parsing and excerpts
      ├── execution-workspace: isolated Git workspaces
      ├── domain: shared business models and contracts
      └── common: small framework-free utilities
```

The module list and dependency declarations are in [`settings.gradle.kts`](../settings.gradle.kts), [`control-plane/build.gradle.kts`](../control-plane/build.gradle.kts), and [`database/build.gradle.kts`](../database/build.gradle.kts). The application entry point is [`ShiftworkApplication.java`](../control-plane/src/main/java/com/shiftwork/ShiftworkApplication.java).

## Product capabilities → current code

| Capability | Current locations | What lives there |
|---|---|---|
| **Identity & Access Management** | [`auth`](../control-plane/src/main/java/com/shiftwork/auth/), [`security`](../control-plane/src/main/java/com/shiftwork/security/), [`UserRepository`](../database/src/main/java/com/shiftwork/database/repository/UserRepository.java) | Human identity/session checks, user profiles, company and agent authorization, runner authentication, capability tokens, and secret protection. Authentication and authorization are split between `auth` and `security`. |
| **Company & Organization Management** | [`company`](../control-plane/src/main/java/com/shiftwork/company/), company repositories in [`database`](../database/src/main/java/com/shiftwork/database/repository/) | Company lifecycle and access, company workspace APIs, and the company kill switch. The current product model is company-centered. |
| **Agent Registry** | [`agent`](../control-plane/src/main/java/com/shiftwork/agent/), [`connection`](../control-plane/src/main/java/com/shiftwork/connection/), agent/connection repositories | Agent profiles/settings and provider connections/resolution. The agent package describes itself as the registry and reporting tree. |
| **Agent Control Plane** | [`run`](../control-plane/src/main/java/com/shiftwork/run/), [`runner`](../control-plane/src/main/java/com/shiftwork/runner/), [`task`](../control-plane/src/main/java/com/shiftwork/task/), `connection` | Coordinates run lifecycle and dispatch, runner management, scheduled task wakeups, and execution eligibility. No single application package owns this entire capability. |
| ↳ Lifecycle and dispatch | [`RunService.java`](../control-plane/src/main/java/com/shiftwork/run/RunService.java), [`RunDispatcher.java`](../control-plane/src/main/java/com/shiftwork/run/RunDispatcher.java), [`RunLifecycleListener.java`](../control-plane/src/main/java/com/shiftwork/run/RunLifecycleListener.java) | Run lifecycle, periodic dispatch, and lifecycle callbacks. |
| ↳ Scheduling and wakeups | [`TaskWakeupService.java`](../control-plane/src/main/java/com/shiftwork/task/TaskWakeupService.java), [`TaskWakeupPolicy.java`](../control-plane/src/main/java/com/shiftwork/task/TaskWakeupPolicy.java), `RunDispatcher.java` | Due work and wakeup policy are centered in `task`; periodic scheduling and dispatch are in `run`. |
| ↳ Runner availability and recovery | [`runner`](../control-plane/src/main/java/com/shiftwork/runner/), [`connection`](../control-plane/src/main/java/com/shiftwork/connection/), `run` | Runner and provider connection state affect execution. Recovery/redispatch behavior is around run dispatch and task wakeups; this map does not claim a separate recovery subsystem. |
| **Agent Runtime** | [`agent-adapter`](../agent-adapter/src/main/java/com/shiftwork/adapter/), [`execution-workspace`](../execution-workspace/src/main/java/com/shiftwork/workspace/), [`CredentialSandbox.java`](../common/src/main/java/com/shiftwork/common/process/CredentialSandbox.java) | Provider/harness execution, isolated Git workspaces, and credential sandboxing. These are distinct technical pieces of the runtime. |
| ↳ Harness and model adapters | [`ACP adapters`](../agent-adapter/src/main/java/com/shiftwork/adapter/acp/), [`CLI adapters`](../agent-adapter/src/main/java/com/shiftwork/adapter/cli/), [`API adapters`](../agent-adapter/src/main/java/com/shiftwork/adapter/api/), [`OAuth adapters`](../agent-adapter/src/main/java/com/shiftwork/adapter/oauth/) | ACP/CLI harnesses and API/OAuth model-provider integrations. |
| **Communication Service** | [`chat`](../control-plane/src/main/java/com/shiftwork/chat/), chat repository | Threads, messages, mentions, handoffs, streaming, and chat-run orchestration. Chat also participates in run lifecycle and task wakeups. |
| **Task Management** | [`task`](../control-plane/src/main/java/com/shiftwork/task/), [`task tool adapters`](../tool-adapter/src/main/java/com/shiftwork/tool/tasks/), task repositories | Tasks, types, review, clarification, triage, wakeups, work products, and agent-facing task tools. |
| **Tool Gateway** | [`tools`](../control-plane/src/main/java/com/shiftwork/tools/), [`mcp`](../control-plane/src/main/java/com/shiftwork/mcp/), [`security`](../control-plane/src/main/java/com/shiftwork/security/), [`tool-adapter`](../tool-adapter/src/main/java/com/shiftwork/tool/) | Tool grants and connections, Gmail integration, MCP endpoints, capability-token checks, and tool adapters. The gateway is distributed across API, security, and adapter code. |
| **Evaluation Service** | [`IndependentEvaluatorService.java`](../control-plane/src/main/java/com/shiftwork/run/IndependentEvaluatorService.java), [`RunVerificationService.java`](../control-plane/src/main/java/com/shiftwork/run/RunVerificationService.java), verification repository | Independent evaluation and run verification are implemented under the broad `run` package. |
| **Workspace & Artifact Storage** | [`company`](../control-plane/src/main/java/com/shiftwork/company/), [`storage`](../control-plane/src/main/java/com/shiftwork/storage/), [`execution-workspace`](../execution-workspace/src/main/java/com/shiftwork/workspace/), [`document-engine`](../document-engine/src/main/java/com/shiftwork/document/), document/workspace repositories | Company and per-run Git workspaces, raw logs/artifacts, document parsing, and persistence. These are related product concerns with distinct technical owners. |
| **Observability & Cost Management** | [`audit`](../control-plane/src/main/java/com/shiftwork/audit/), [`CostBudgetService.java`](../control-plane/src/main/java/com/shiftwork/governance/CostBudgetService.java), [`MeteredCostCalculator.java`](../domain/src/main/java/com/shiftwork/domain/MeteredCostCalculator.java), audit/cost repositories | Audit events and cost/budget policy. This mapping does not imply that all metrics, tracing, and operations monitoring live here. |

Other cross-cutting policy code includes approvals, agent memory, and agent secrets under [`governance`](../control-plane/src/main/java/com/shiftwork/governance/), plus authorization under `auth`/`security` and task review under `task`.

## Two paths through the backend

### 1. An HTTP request that reads or changes product data

```text
HTTP request
  → controller in control-plane feature package
  → feature service
  → repository contract in database
  → PostgreSQL implementation in database
  → response
```

For example, [`CompanyController.java`](../control-plane/src/main/java/com/shiftwork/company/CompanyController.java) delegates company operations to [`CompanyService.java`](../control-plane/src/main/java/com/shiftwork/company/CompanyService.java), which uses [`CompanyRepository.java`](../database/src/main/java/com/shiftwork/database/repository/CompanyRepository.java). PostgreSQL SQL and migrations stay in the database module. The architecture rules are in [`DatabaseBoundaryTest.java`](../src/test/java/com/shiftwork/database/DatabaseBoundaryTest.java): they restrict database-library usage and check that repository contracts are used through their owning services.

### 2. Scheduled or requested agent execution

```text
task/run request or due schedule
  → run service + task scheduling/wakeup
  → run dispatcher
  → server executor or paired runner
  → provider/harness adapter
  → isolated workspace and authorized tools as needed
  → run events/results stored through repositories and storage
```

The main navigation points are [`RunDispatcher.java`](../control-plane/src/main/java/com/shiftwork/run/RunDispatcher.java), [`RunService.java`](../control-plane/src/main/java/com/shiftwork/run/RunService.java), [`ServerRunExecutor.java`](../control-plane/src/main/java/com/shiftwork/run/ServerRunExecutor.java), [`AdapterRegistry.java`](../agent-adapter/src/main/java/com/shiftwork/adapter/core/AdapterRegistry.java), and [`ExecutionWorkspaceManager.java`](../execution-workspace/src/main/java/com/shiftwork/workspace/ExecutionWorkspaceManager.java). Which parts execute depends on the run and connection mode.

## Cross-capability seams

These connections are visible in code and are useful to know before following a feature. They are not, by themselves, evidence that the packages should be merged or split.

- **Task ↔ Run:** the dispatcher schedules and dispatches work; run services use task wakeup/context services. Start with [`RunDispatcher.java`](../control-plane/src/main/java/com/shiftwork/run/RunDispatcher.java), [`RunService.java`](../control-plane/src/main/java/com/shiftwork/run/RunService.java), and [`TaskWakeupService.java`](../control-plane/src/main/java/com/shiftwork/task/TaskWakeupService.java).
- **Chat ↔ Run ↔ Task:** chat orchestration participates in run lifecycle and task-thread wakeups. Start with [`ChatRunOrchestrator.java`](../control-plane/src/main/java/com/shiftwork/chat/ChatRunOrchestrator.java) and [`ChatPromptBuilder.java`](../control-plane/src/main/java/com/shiftwork/chat/orchestration/ChatPromptBuilder.java).
- **Tools ↔ Security ↔ MCP:** tool grants, capability checks, MCP endpoints, and adapter implementations live in separate packages/modules. Start with [`ToolGrantService.java`](../control-plane/src/main/java/com/shiftwork/tools/ToolGrantService.java), [`CapabilityTokenService.java`](../control-plane/src/main/java/com/shiftwork/security/CapabilityTokenService.java), [`McpBridgeService.java`](../control-plane/src/main/java/com/shiftwork/mcp/McpBridgeService.java), and [`ToolAdapter.java`](../tool-adapter/src/main/java/com/shiftwork/tool/core/ToolAdapter.java).
- **Workspace ↔ Storage ↔ Documents:** Git workspace isolation, raw artifact storage, document parsing, and database records are separate boundaries. Start with [`ExecutionWorkspaceManager.java`](../execution-workspace/src/main/java/com/shiftwork/workspace/ExecutionWorkspaceManager.java), [`StorageService.java`](../control-plane/src/main/java/com/shiftwork/storage/StorageService.java), and [`DocumentHandler.java`](../document-engine/src/main/java/com/shiftwork/document/core/DocumentHandler.java).

## Naming takeaway

The current layout mixes product names (`task`, `chat`, `company`), execution names (`run`, `runner`), technical names (`adapter`, `document-engine`, `execution-workspace`), and broad groupings (`governance`, `tools`, `security`). The capability map gives a product-level entry point while retaining the real source locations. It is a navigation aid, not a recommendation to rename or split modules.

This guide describes locations and selected interactions; it does not trace every method or establish whether each package is internally cohesive. Use the linked source and architecture test when making a specific change.
