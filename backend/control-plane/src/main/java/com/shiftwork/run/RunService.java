package com.shiftwork.run;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.connection.ProviderConnectionResolverService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.database.repository.TaskRunRepository.TaskInput;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ResolutionTier;
import com.shiftwork.governance.AgentMemoryService;
import com.shiftwork.governance.CostBudgetService;
import com.shiftwork.guardrails.OutputGuardrails;
import com.shiftwork.guardrails.PromptGuardrails;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RunService {
	private final TaskRunRepository runs;
	private final AgentService agents;
	private final CompanyService companies;
	private final ConnectionService connections;
	private final ProviderConnectionResolverService resolver;
	private final AuditService audit;
	private final OutputRedactor redactor;
	private final JsonMapper json;
	private final org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners;
	private final CostBudgetService costBudgets;
	private final AgentMemoryService agentMemories;
	private final CompanyWorkspaceService workspaceService;
	private final org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWakeupService> wakeupServiceProvider;
	private final org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskContextPromptEnricher> promptEnricherProvider;
	private final org.springframework.beans.factory.ObjectProvider<TaskRunSteeringRegistry> steeringRegistryProvider;
	private final org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskService> taskServiceProvider;
	private final org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWorkProductService> workProductServiceProvider;
	private final org.springframework.beans.factory.ObjectProvider<com.shiftwork.tools.ToolGrantService> toolGrantServiceProvider;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private com.shiftwork.governance.TieredMemoryService tieredMemory;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private com.shiftwork.governance.ProactiveMemoryInjector proactiveMemoryInjector;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private RunCheckpointService runCheckpointService;
	private final org.springframework.beans.factory.ObjectProvider<com.shiftwork.governance.ApprovalService> approvalServiceProvider;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private RunDispatchWakeupBus dispatchWakeupBus;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private Phase4HarnessService phase4Harness;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private SpeculativeExecutionService speculativeExecution;

	@org.springframework.beans.factory.annotation.Autowired
	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners,
		org.springframework.beans.factory.ObjectProvider<CostBudgetService> costBudgetsProvider,
		org.springframework.beans.factory.ObjectProvider<AgentMemoryService> agentMemoriesProvider,
		org.springframework.beans.factory.ObjectProvider<CompanyWorkspaceService> workspaceServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWakeupService> wakeupServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskContextPromptEnricher> promptEnricherProvider,
		org.springframework.beans.factory.ObjectProvider<TaskRunSteeringRegistry> steeringRegistryProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskService> taskServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWorkProductService> workProductServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.tools.ToolGrantService> toolGrantServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.governance.ApprovalService> approvalServiceProvider) {
		this.runs = runs;
		this.agents = agents;
		this.companies = companies;
		this.connections = connections;
		this.resolver = resolver;
		this.audit = audit;
		this.redactor = redactor;
		this.json = json;
		this.listeners = listeners;
		this.costBudgets = costBudgetsProvider == null ? null : costBudgetsProvider.getIfAvailable();
		this.agentMemories = agentMemoriesProvider == null ? null : agentMemoriesProvider.getIfAvailable();
		this.workspaceService = workspaceServiceProvider == null ? null : workspaceServiceProvider.getIfAvailable();
		this.wakeupServiceProvider = wakeupServiceProvider;
		this.promptEnricherProvider = promptEnricherProvider;
		this.steeringRegistryProvider = steeringRegistryProvider;
		this.taskServiceProvider = taskServiceProvider;
		this.workProductServiceProvider = workProductServiceProvider;
		this.toolGrantServiceProvider = toolGrantServiceProvider;
		this.approvalServiceProvider = approvalServiceProvider;
	}

	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners,
		org.springframework.beans.factory.ObjectProvider<CostBudgetService> costBudgetsProvider,
		org.springframework.beans.factory.ObjectProvider<AgentMemoryService> agentMemoriesProvider,
		org.springframework.beans.factory.ObjectProvider<CompanyWorkspaceService> workspaceServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWakeupService> wakeupServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskContextPromptEnricher> promptEnricherProvider,
		org.springframework.beans.factory.ObjectProvider<TaskRunSteeringRegistry> steeringRegistryProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskService> taskServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWorkProductService> workProductServiceProvider) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, listeners,
			costBudgetsProvider, agentMemoriesProvider, workspaceServiceProvider,
			wakeupServiceProvider, promptEnricherProvider, steeringRegistryProvider, taskServiceProvider,
			workProductServiceProvider, null, null);
	}

	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners,
		org.springframework.beans.factory.ObjectProvider<CostBudgetService> costBudgetsProvider,
		org.springframework.beans.factory.ObjectProvider<AgentMemoryService> agentMemoriesProvider,
		org.springframework.beans.factory.ObjectProvider<CompanyWorkspaceService> workspaceServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWakeupService> wakeupServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskContextPromptEnricher> promptEnricherProvider,
		org.springframework.beans.factory.ObjectProvider<TaskRunSteeringRegistry> steeringRegistryProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskService> taskServiceProvider) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, listeners,
			costBudgetsProvider, agentMemoriesProvider, workspaceServiceProvider,
			wakeupServiceProvider, promptEnricherProvider, steeringRegistryProvider, taskServiceProvider, null);
	}

	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners,
		org.springframework.beans.factory.ObjectProvider<CostBudgetService> costBudgetsProvider,
		org.springframework.beans.factory.ObjectProvider<AgentMemoryService> agentMemoriesProvider,
		org.springframework.beans.factory.ObjectProvider<CompanyWorkspaceService> workspaceServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskWakeupService> wakeupServiceProvider,
		org.springframework.beans.factory.ObjectProvider<com.shiftwork.task.TaskContextPromptEnricher> promptEnricherProvider,
		org.springframework.beans.factory.ObjectProvider<TaskRunSteeringRegistry> steeringRegistryProvider) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, listeners,
			costBudgetsProvider, agentMemoriesProvider, workspaceServiceProvider,
			wakeupServiceProvider, promptEnricherProvider, steeringRegistryProvider, null);
	}

	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, listeners,
			null, null, null, null, null, null);
	}

	public RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, null,
			null, null, null, null, null, null);
	}

	@Transactional
	TaskRun start(AuthenticatedUser user, UUID company, UUID taskId, RunController.Start request) {
		UUID owner = companies.requireOwner(user, company);
		return start(owner, company, task(company, taskId), request, false, null);
	}

	@Transactional
	TaskRun handoff(AuthenticatedUser user, UUID company, UUID taskId, UUID runId, RunController.Handoff input) {
		UUID owner = companies.requireOwner(user, company);
		if (runId != null) taskId = get(user, company, runId).taskId();
		if (taskId == null) throw ApiException.notFound();
		TaskInput task = task(company, taskId);
		String output = input.resultText() != null ? input.resultText() : input.outputText();
		boolean submit = input.action() == RunController.HandoffAction.SUBMIT_RESULT
			|| (input.action() == null && output != null);
		if (!submit && task.activeRunId() == null && runId == null) {
			return start(owner, company, task, new RunController.Start(null, null, true), true, null);
		}
		UUID selected = runId == null ? task.activeRunId() : runId;
		if (selected == null || !Objects.equals(selected, task.activeRunId())) throw manualConflict();
		TaskRun current = find(company, selected);
		if (current.status() != RunStatus.AWAITING_MANUAL) throw manualConflict();
		if (!submit) return current;
		if (output == null || output.isBlank()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "A manual result is required");
		}
		if (Boolean.TRUE.equals(input.markTaskDone())) {
			var taskService = taskServiceProvider == null ? null : taskServiceProvider.getIfAvailable();
			if (taskService != null) {
				taskService.assertReadyToDone(company, taskId);
			}
		}
		TaskStatus priorStatus = task.status();
		if (!runs.submit(company, selected, taskId, redactor.redact(output), redactor.redact(input.summary()),
			Boolean.TRUE.equals(input.markTaskDone()))) throw manualConflict();
		audit.record(company, current.agentId(), selected, owner, "run.completed", "RUN", selected, "Saved manual result");
		evaluateTaskWakeProgress(company, taskId, current.agentId(), selected, RunStatus.SUCCEEDED);
		if (Boolean.TRUE.equals(input.markTaskDone())) {
			var taskService = taskServiceProvider == null ? null : taskServiceProvider.getIfAvailable();
			if (taskService != null) {
				taskService.onTaskTransitioned(company, taskId, priorStatus, TaskStatus.DONE,
					TaskActivityActorType.USER, owner, null);
			}
		}
		return find(company, selected);
	}

	@Transactional
	public TaskRun startWakeupRun(UUID requestedByUserId, UUID companyId, UUID taskId, UUID agentId,
		UUID chatThreadId, UUID sourceMessageId, UUID parentRunId, UUID traceId, int hopDepth,
		RunTrigger trigger, String extraContext) {
		TaskInput task = task(companyId, taskId);
		return startInternal(requestedByUserId, companyId, task, new RunController.Start(agentId, null, false),
			false, null, trigger == null ? RunTrigger.COMMENT_WAKE : trigger,
			chatThreadId, sourceMessageId, parentRunId, traceId, hopDepth, extraContext);
	}

	public Optional<TaskRunRepository.ActiveTaskRunInfo> findActiveRunForTask(UUID companyId, UUID taskId) {
		return runs.findActiveRunForTask(companyId, taskId);
	}

	@Transactional
	public Optional<UUID> appendContextToQueuedTaskRun(UUID companyId, UUID taskId, UUID agentId,
		String heading, String extraText) {
		return runs.appendContextToQueuedTaskRun(companyId, taskId, agentId, heading, redactor.redact(extraText));
	}

	public boolean steerActiveRun(UUID runId, String payload) {
		if (steeringRegistryProvider == null) return false;
		TaskRunSteeringRegistry registry = steeringRegistryProvider.getIfAvailable();
		return registry != null && registry.steer(runId, redactor.redact(payload));
	}

	private TaskRun start(UUID owner, UUID company, TaskInput task, RunController.Start input, boolean forceManual, Instant scheduledFor) {
		return startInternal(owner, company, task, input, forceManual, scheduledFor,
			scheduledFor == null ? RunTrigger.ON_DEMAND : RunTrigger.SCHEDULED,
			null, null, null, null, 0, null);
	}

	private TaskRun startInternal(UUID owner, UUID company, TaskInput task, RunController.Start input,
		boolean forceManual, Instant scheduledFor, RunTrigger trigger,
		UUID chatThreadId, UUID chatMessageId, UUID parentRunId, UUID traceId, int hopDepth, String extraContext) {
		companies.requireNotEmergencyPaused(company);
		var taskService = taskServiceProvider == null ? null : taskServiceProvider.getIfAvailable();
		if (taskService != null && task != null && task.id() != null) {
			taskService.assertReadyToStartRun(company, task.id(), input.agentId());
		}
		if (task.activeRunId() != null) {
			throw new ApiException(HttpStatus.CONFLICT, "TASK_ALREADY_RUNNING", "Task already has an active execution run",
				java.util.Map.of("activeRunId", task.activeRunId()));
		}
		if (task.assigneeType() == TaskAssigneeType.USER && input.agentId() == null) {
			throw ApiException.conflict("TASK_ASSIGNED_TO_HUMAN",
				"Task is currently assigned to a human. Reassign to an active agent before starting a run.");
		}
		if (task.assigneeType() == TaskAssigneeType.USER && input.agentId() != null && trigger != RunTrigger.COMMENT_WAKE && trigger != RunTrigger.CLARIFICATION_ANSWERED) {
			throw ApiException.conflict("TASK_ASSIGNED_TO_HUMAN",
				"Task is currently assigned to a human. Reassign to an active agent before starting a run.");
		}
		UUID agentId = input.agentId() != null ? input.agentId() : task.agentId();
		if (agentId == null) throw ApiException.conflict("AGENT_REQUIRED", "Assign an agent before starting a run");
		AgentStatus state = runs.lockAgent(company, agentId);
		if (state == null) throw ApiException.notFound();
		if (state != AgentStatus.ACTIVE) throw ApiException.conflict("AGENT_NOT_ACTIVE", "Only active agents can start runs");
		if (costBudgets != null) costBudgets.assertWithinBudget(company, agentId);
		AgentProfile agent = agents.runtimeAgent(company, agentId);
		UUID override = input.overrideConnectionId() != null ? input.overrideConnectionId() : task.connectionOverrideId();
		if (scheduledFor == null && !forceManual && override != null && connections.eligible(agent.responsibleUserId(), company, override).isEmpty()) {
			throw ApiException.notFound();
		}
		var resolution = resolver.inspect(agent, override, Boolean.TRUE.equals(input.allowManualFallback()));
		boolean missingOverride = scheduledFor != null && override != null
			&& connections.eligible(agent.responsibleUserId(), company, override).isEmpty();
		var connection = forceManual || missingOverride ? null : resolution.resolvedConnection();
		boolean manual = forceManual || resolution.winningTier() == ResolutionTier.MANUAL_FALLBACK
			|| (connection != null && connection.authKind() == ConnectionAuthKind.MANUAL_HANDOFF);
		boolean offline = !manual && "RUNNER_OFFLINE".equals(resolution.blockedReason());
		UUID runner = connection == null || manual ? null : agent.settings().runnerId() == null ?
			connection.runnerId() : agent.settings().runnerId();
		var route = resolveExecutionRoute(connection, runner, manual, offline);
		UUID id = UUID.randomUUID();
		Instant now = Instant.now();
		String effectiveExtraContext = appendMilestoneResumeContext(company, task.id(), extraContext);
		var packet = manual ? packet(id, task, agent, now, effectiveExtraContext) : null;
		var saved = runs.insert(new TaskRunRepository.Start(id, company, task.id(), agentId, owner, agent.responsibleUserId(),
			connection == null ? null : connection.id(), runner, manual || connection == null ? ProviderKind.MANUAL : connection.provider(),
			manual || connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			manual || connection == null ? BillingModel.MANUAL_UNKNOWN : resolution.billingModel(),
			route.status(), trigger, route.initialFailureKind(), manual ? null : agent.settings().modelId(), packet,
			manual ? null : localPayload(id, task, agent, connection, effectiveExtraContext), now, override, scheduledFor,
			chatThreadId, chatMessageId, parentRunId, traceId == null ? id : traceId, hopDepth, task.contractVersion()));
		audit.record(company, agentId, id, owner, "run.created", "RUN", id, "Created task run");
		if (phase4Harness != null) {
			phase4Harness.linkEntities(company,
				com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.TASK, task.id().toString(),
				com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.RUN, id.toString(),
				"HAS_RUN", java.util.Map.of("trigger", trigger.name()),
				com.shiftwork.domain.Phase4HarnessModels.EntityActorType.SYSTEM, owner);
			phase4Harness.subscribe(company, chatThreadId, task.id(), agentId, id, null, null,
				com.shiftwork.domain.Phase4HarnessModels.SubscriptionMode.ACTIVE,
				chatThreadId != null
					? com.shiftwork.domain.Phase4HarnessModels.ChannelContext.CHAT_CHANNEL
					: com.shiftwork.domain.Phase4HarnessModels.ChannelContext.TASK_LOG,
				null);
		}
		if (saved.status() == RunStatus.QUEUED && dispatchWakeupBus != null) {
			dispatchWakeupBus.requestWakeupAfterCommit();
		}
		return saved;
	}

	private String appendMilestoneResumeContext(UUID companyId, UUID taskId, String extraContext) {
		if (phase4Harness == null || taskId == null) return extraContext;
		var progress = phase4Harness.getTaskMilestones(companyId, taskId);
		if (progress.items().isEmpty()) return extraContext;
		StringBuilder sb = new StringBuilder();
		if (extraContext != null && !extraContext.isBlank()) {
			sb.append(extraContext.strip()).append("\n\n");
		}
		sb.append("## Feature List Resume State (").append(progress.passed()).append("/").append(progress.total()).append(" passed)\n");
		if (progress.initScriptPath() != null && !progress.initScriptPath().isBlank()) {
			sb.append("Init script: ").append(progress.initScriptPath()).append("\n");
		}
		for (var item : progress.items()) {
			sb.append("- [").append(item.passes() ? "PASS" : "TODO").append("] ")
				.append(item.featureKey()).append(": ").append(item.description()).append("\n");
		}
		sb.append("Skip already [PASS] items and complete only remaining [TODO] items.\n");
		return sb.toString();
	}

	private record ExecutionRoute(boolean serverExecuted, RunStatus status, RunFailureKind initialFailureKind) {}

	private ExecutionRoute resolveExecutionRoute(ProviderConnectionResolver.ConnectionSummary connection, UUID runner,
		boolean manual, boolean blockedRunnerOffline) {
		if (manual) {
			return new ExecutionRoute(false, RunStatus.AWAITING_MANUAL, null);
		}
		if (connection == null) {
			return new ExecutionRoute(false, RunStatus.QUEUED_NO_CONNECTION, blockedRunnerOffline ? RunFailureKind.RUNNER_OFFLINE : null);
		}
		var caps = connections.capabilities();
		boolean localChatGpt = caps != null && caps.localChatGptLoginAvailable();
		boolean localCli = caps != null && caps.localClaudeLoginAvailable();
		boolean consumerForbidden = com.shiftwork.adapter.acp.AcpEngineRegistry.isConsumerOAuthForbiddenOnServer(connection.authKind());
		boolean serverExecuted = connection.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
			|| connection.authKind() == ConnectionAuthKind.SERVER_API_KEY
			|| (connection.authKind() == ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION && runner == null && localChatGpt)
			|| (connection.authKind().isLocalCliSubscription() && runner == null && consumerForbidden && localCli);
		RunStatus status = serverExecuted ? RunStatus.QUEUED : RunStatus.AWAITING_LOCAL_RUNNER;
		RunFailureKind initialFailure = blockedRunnerOffline
			|| (connection.authKind().isLocalCliSubscription() && !serverExecuted && runner == null)
			? RunFailureKind.RUNNER_OFFLINE
			: null;
		return new ExecutionRoute(serverExecuted, status, initialFailure);
	}

	@Transactional
	TaskRun smokeTest(AuthenticatedUser user, UUID company, UUID agentId, String prompt) {
		UUID owner = companies.requireOwner(user, company);
		companies.requireNotEmergencyPaused(company);
		AgentStatus state = runs.lockAgent(company, agentId);
		if (state == null) throw ApiException.notFound();
		if (state != AgentStatus.ACTIVE) throw ApiException.conflict("AGENT_NOT_ACTIVE", "Only active agents can start runs");
		var active = runs.activeSmokeRun(company, agentId);
		if (active.isPresent()) return find(company, active.get());

		AgentProfile agent = agents.runtimeAgent(company, agentId);
		var resolution = resolver.inspect(agent, null, false);
		var connection = resolution.resolvedConnection();
		var settings = agent.settings();
		UUID id = UUID.randomUUID();
		String brief = prompt == null || prompt.isBlank() ? "Reply with a short message confirming this connection works." : prompt;
		String engineId = com.shiftwork.adapter.acp.AcpEngineRegistry.resolveEngineId(
			connection == null ? settings.provider() : connection.provider(), settings.engineId());
		boolean allowWrite = settings.permissions() == null || settings.permissions().canEditDocs();
		var payload = new RunnerProtocol.RunPayload(id, company, agentId, null, null,
			"Connection smoke test", "", redactor.redact(brief), settings.provider(),
			connection == null ? null : connection.authKind(),
			settings.modelId(), settings.thinkingEffort(), false, settings.timeoutSec(), settings.graceSec())
			.withAcp(new RunnerProtocol.AcpExecutionContext(
				engineId, null, null, RunSpillService.DEFAULT_INLINE_CAP_BYTES, allowWrite));
		UUID runner = connection == null ? null : settings.runnerId() == null ? connection.runnerId() : settings.runnerId();
		boolean blockedOffline = "RUNNER_OFFLINE".equals(resolution.blockedReason());
		var route = resolveExecutionRoute(connection, runner, false, blockedOffline);
		var saved = runs.insert(new TaskRunRepository.Start(id, company, null, agentId, owner, agent.responsibleUserId(),
			connection == null ? null : connection.id(), runner, connection == null ? settings.provider() : connection.provider(),
			connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			connection == null ? BillingModel.MANUAL_UNKNOWN : resolution.billingModel(),
			route.status(), RunTrigger.TEST, route.initialFailureKind(), settings.modelId(), null, payload, Instant.now(), null, null));
		audit.record(company, agentId, id, owner, "run.created", "RUN", id, "Created connection smoke test");
		return saved;
	}

	List<TaskRunRepository.ScheduledTask> dueTasks(int limit) {
		return runs.dueTasks(limit);
	}

	List<TaskRunRepository.DispatchCandidate> pendingDispatches(int limit) {
		return runs.pendingDispatches(limit);
	}

	@Transactional
	void schedule(TaskRunRepository.ScheduledTask candidate) {
		if (companies.isEmergencyPaused(candidate.companyId())) return;
		var work = runs.lockTask(candidate.companyId(), candidate.taskId());
		if (work.isEmpty()) return;
		var task = work.get();
		UUID agentId = task.agentId();
		if (agentId == null || task.activeRunId() != null || task.dueAt() == null
			|| (task.status() != TaskStatus.TODO && task.status() != TaskStatus.IN_PROGRESS)) return;
		if (runs.lockAgent(candidate.companyId(), agentId) != AgentStatus.ACTIVE) return;
		if (costBudgets != null && costBudgets.isBudgetExceeded(candidate.companyId(), agentId)) return;
		AgentProfile agent = agents.runtimeAgent(candidate.companyId(), agentId);
		if (!WorkingHoursPolicy.isWithinShift(agent.settings().heartbeat(), Instant.now())) return;
		var schedule = runs.lockDueSchedule(candidate.companyId(), agentId, task.id(), task.dueAt());
		if (schedule.isEmpty()) return;
		start(null, candidate.companyId(), task, new RunController.Start(null, null, false), false, task.dueAt());
		runs.advanceSchedule(agentId, schedule.get());
	}

	@Transactional
	void redispatch(TaskRunRepository.DispatchCandidate candidate) {
		UUID company = candidate.companyId();
		if (companies.isEmergencyPaused(company)) return;
		if (candidate.taskId() != null) {
			var task = runs.lockTask(company, candidate.taskId());
			if (task.isEmpty() || !candidate.runId().equals(task.get().activeRunId())
				|| task.get().status() == TaskStatus.DONE || task.get().status() == TaskStatus.CANCELLED) return;
		}
		if (runs.lockAgent(company, candidate.agentId()) != AgentStatus.ACTIVE) return;
		var locked = runs.lockPendingDispatch(candidate.runId());
		if (locked.isEmpty()) return;
		var pending = locked.get();
		var agent = agents.runtimeAgent(company, candidate.agentId());
		if (!agent.responsibleUserId().equals(pending.responsibleUserId())) return;
		UUID override = pending.overrideConnectionId();
		if (override != null && connections.eligible(agent.responsibleUserId(), company, override).isEmpty()) return;
		var resolution = resolver.inspect(agent, override, false);
		var connection = resolution.resolvedConnection();
		var snapshot = pending.payload();
		if (connection == null || connection.provider() != snapshot.provider()) return;

		String engineId = com.shiftwork.adapter.acp.AcpEngineRegistry.resolveEngineId(connection.provider(), agent.settings().engineId());
		boolean allowWrite = agent.settings().permissions() == null || agent.settings().permissions().canEditDocs();
		var payload = new RunnerProtocol.RunPayload(snapshot.runId(), snapshot.companyId(), snapshot.agentId(),
			snapshot.taskId(), snapshot.taskKey(), snapshot.title(), snapshot.compiledInstructions(), snapshot.promptBody(),
			connection.provider(), connection.authKind(), snapshot.model(), snapshot.thinkingEffort(),
			snapshot.webSearchEnabled() && connection.capabilities().supportsWebSearch(), snapshot.timeoutSec(), snapshot.graceSec())
			.withAcp(snapshot.acp() != null ? snapshot.acp()
				: new RunnerProtocol.AcpExecutionContext(engineId, null, null, RunSpillService.DEFAULT_INLINE_CAP_BYTES, allowWrite));
		UUID runner = agent.settings().runnerId() == null ? connection.runnerId() : agent.settings().runnerId();
		var route = resolveExecutionRoute(connection, runner, false, "RUNNER_OFFLINE".equals(resolution.blockedReason()));
		runs.activateDispatch(candidate.runId(), connection.id(), runner,
			route.status(), resolution.billingModel(), payload);
		audit.record(company, candidate.agentId(), candidate.runId(), null, "run.queued_for_runner", "RUN",
			candidate.runId(), "Connection available for queued run");
	}

	@Transactional
	public TaskRun createChatRun(UUID companyId, UUID agentId, UUID requestedByUserId, UUID chatThreadId,
		UUID chatMessageId, UUID parentRunId, UUID traceId, int hopDepth, RunTrigger trigger,
		String title, String compiledInstructions, String promptBody) {
		companies.requireNotEmergencyPaused(companyId);
		AgentStatus state = runs.lockAgent(companyId, agentId);
		if (state == null) throw ApiException.notFound();
		if (state != AgentStatus.ACTIVE) {
			throw ApiException.conflict("AGENT_NOT_ACTIVE", "Target agent is not active");
		}
		if (costBudgets != null) costBudgets.assertWithinBudget(companyId, agentId);
		AgentProfile agent = agents.runtimeAgent(companyId, agentId);
		var resolution = resolver.inspect(agent, null, false);
		var connection = resolution.resolvedConnection();
		var settings = agent.settings();
		UUID runId = UUID.randomUUID();
		UUID effectiveTraceId = traceId == null ? runId : traceId;
		UUID runner = connection == null ? null : settings.runnerId() == null ? connection.runnerId() : settings.runnerId();
		var route = resolveExecutionRoute(connection, runner, false, "RUNNER_OFFLINE".equals(resolution.blockedReason()));
		String engineId = com.shiftwork.adapter.acp.AcpEngineRegistry.resolveEngineId(
			connection == null ? settings.provider() : connection.provider(), settings.engineId());
		boolean allowWrite = settings.permissions() == null || settings.permissions().canEditDocs();
		var payload = new RunnerProtocol.RunPayload(runId, companyId, agentId, null, null,
			redactor.redact(title), redactor.redact(PromptGuardrails.apply(compiledInstructions)), redactor.redact(promptBody),
			connection == null ? settings.provider() : connection.provider(),
			connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			settings.modelId(), settings.thinkingEffort(),
			settings.permissions().canWebSearch() && (connection == null || connection.capabilities().supportsWebSearch()),
			settings.timeoutSec(), settings.graceSec())
			.withAcp(new RunnerProtocol.AcpExecutionContext(
				engineId, null, null, RunSpillService.DEFAULT_INLINE_CAP_BYTES, allowWrite));
		var saved = runs.insert(new TaskRunRepository.Start(runId, companyId, null, agentId, requestedByUserId,
			agent.responsibleUserId(), connection == null ? null : connection.id(), runner,
			connection == null ? settings.provider() : connection.provider(),
			connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			connection == null ? BillingModel.MANUAL_UNKNOWN : resolution.billingModel(),
			route.status(), trigger, route.initialFailureKind(), settings.modelId(), null, payload, Instant.now(), null, null,
			chatThreadId, chatMessageId, parentRunId, effectiveTraceId, hopDepth));
		audit.record(companyId, agentId, runId, requestedByUserId, "run.created", "RUN", runId, "Created chat run");
		if (saved.status() == RunStatus.QUEUED && dispatchWakeupBus != null) {
			dispatchWakeupBus.requestWakeupAfterCommit();
		}
		return saved;
	}

	@Transactional
	List<TaskRunRepository.ServerRunClaim> claimServerRuns(int limit, boolean localCodex, boolean cloudSiwc, boolean serverApiKey) {
		return claimServerRuns(limit, localCodex, localCodex, cloudSiwc, serverApiKey);
	}

	@Transactional
	List<TaskRunRepository.ServerRunClaim> claimServerRuns(int limit, boolean localChatGpt, boolean localCli,
		boolean cloudSiwc, boolean serverApiKey) {
		var claimed = runs.claimServerRuns(limit, localChatGpt, localCli, cloudSiwc, serverApiKey);
		for (var item : claimed) {
			notifyStarted(item.companyId(), item.runId());
		}
		return claimed;
	}

	boolean isCancelRequested(UUID companyId, UUID runId) {
		return runs.isCancelRequested(companyId, runId);
	}

	@Transactional
	int renewServerRunLeases(java.util.Map<UUID, UUID> activeRunClaims, int leaseSeconds) {
		return runs.renewServerRunLeases(activeRunClaims, leaseSeconds);
	}

	@Scheduled(fixedDelayString = "${shiftwork.run.reap-interval-ms:15000}")
	@Transactional
	public void reapExpiredServerRuns() {
		var reaped = runs.reapExpiredServerRuns(50);
		for (var item : reaped) {
			if (item.taskId() != null) {
				evaluateTaskWakeProgress(item.companyId(), item.taskId(), item.agentId(), item.runId(), RunStatus.TIMED_OUT);
			}
			if (workspaceService != null) {
				afterCommit(() -> workspaceService.pruneCompanyWorktrees(item.companyId()));
			}
			notifyCompleted(item.companyId(), item.runId(), RunStatus.TIMED_OUT, null,
				item.failureMessage(), null, null);
		}
	}

	WorkspaceRef prepareServerRunWorkspace(UUID companyId, UUID runId) {
		if (workspaceService == null) return null;
		try {
			WorkspaceRef ref = workspaceService.prepareRunWorktree(companyId, runId);
			runs.markRunWorkspaceProvisioned(runId, ref.baseBranch(), ref.baseCommitSha(), ref.branchName(),
				"workspaces/" + companyId + "/worktrees/" + runId);
			return ref;
		} catch (RuntimeException ex) {
			runs.markRunWorkspaceFailed(runId, "Could not provision isolated run workspace");
			throw ex;
		}
	}

	@Transactional
	public RunnerProtocol.WorkspaceContext runnerWorkspaceContext(RunnerProtocol.Principal runner, UUID companyId) {
		requireRunnerCompanyAccess(runner, companyId);
		if (workspaceService == null) {
			throw ApiException.notFound();
		}
		var info = workspaceService.ensureInitializedAndInspect(companyId, null);
		return new RunnerProtocol.WorkspaceContext(info.mode().name(), info.defaultBranch(), info.headCommitSha(),
			null, companyId.toString());
	}

	@Transactional
	public byte[] runnerWorkspaceBundle(RunnerProtocol.Principal runner, UUID companyId) {
		requireRunnerCompanyAccess(runner, companyId);
		if (workspaceService == null) {
			throw ApiException.notFound();
		}
		return workspaceService.createRunnerBundle(companyId);
	}

	@Transactional
	public RunnerWorkspaceController.UploadedBundleOutcome importRunnerRunBundle(
		RunnerProtocol.Principal runner, UUID runId, byte[] bundleBytes) {
		var lease = lease(runner, runId);
		if (bundleBytes == null || bundleBytes.length == 0 || bundleBytes.length > 64 * 1024 * 1024) {
			throw invalidRunnerInput("Run bundle must be between 1 byte and 64 MB");
		}
		if (workspaceService == null) {
			throw ApiException.notFound();
		}
		String headCommitSha = workspaceService.importRunnerRunBundle(lease.companyId(), runId, bundleBytes);
		String runBranch = com.shiftwork.workspace.GitExecutionWorkspaceManager.runBranchName(runId);
		return new RunnerWorkspaceController.UploadedBundleOutcome(runBranch, headCommitSha);
	}

	private void requireRunnerCompanyAccess(RunnerProtocol.Principal runner, UUID companyId) {
		if (runner == null || !runs.lockRunner(runner)) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_RUNNER_CREDENTIAL", "Runner authentication failed");
		}
		if ((runner.companyId() != null && !runner.companyId().equals(companyId))
			|| !runs.hasCompanyAccessForRunner(companyId, runner.ownerUserId())) {
			throw ApiException.notFound();
		}
	}

	@Transactional
	void saveServerEvents(UUID runId, List<TaskRunRepository.Event> events) {
		var safe = events.stream().map(event -> new TaskRunRepository.Event(event.sequence(), event.eventType(),
			redactEvent(event.eventType(), event.payloadJson()), event.occurredAt())).toList();
		runs.saveEvents(runId, safe);
		for (var event : safe) {
			notifyEvent(runId, event.eventType(), event.payloadJson());
		}
		triggerProactiveMemory(runId, safe);
	}

	private void triggerProactiveMemory(UUID runId, List<TaskRunRepository.Event> events) {
		if (proactiveMemoryInjector == null || events == null || events.isEmpty()) return;
		try {
			UUID companyId = runs.companyForRun(runId);
			if (companyId == null) return;
			UUID agentId = runs.find(companyId, runId).map(TaskRun::agentId).orElse(null);
			List<String> texts = events.stream()
				.map(e -> (e.eventType() == null ? "" : e.eventType() + " ") + (e.payloadJson() == null ? "" : e.payloadJson()))
				.toList();
			proactiveMemoryInjector.inspectAndInject(companyId, runId, agentId, texts);
		} catch (Exception ignored) {
			// Proactive injection must never fail event ingestion
		}
		if (runCheckpointService != null) {
			for (var e : events) {
				if ("usage_update".equals(e.eventType()) && e.payloadJson() != null) {
					try {
						JsonNode node = json.readTree(e.payloadJson());
						long total = node.path("inputTokens").asLong(0) + node.path("outputTokens").asLong(0);
						if (total > 0) {
							runCheckpointService.recordMidRunTokens(runId, total, null);
						}
					} catch (Exception ignored) {}
				}
			}
		}
	}

	@Transactional
	void completeServerRun(UUID companyId, UUID runId, UUID taskId, UUID agentId, BillingModel billingModel,
		TaskRunRepository.Result result) {
		completeServerRun(companyId, runId, taskId, null, agentId, billingModel, result);
	}

	@Transactional
	boolean completeServerRun(UUID companyId, UUID runId, UUID taskId, UUID claimId, UUID agentId, BillingModel billingModel,
		TaskRunRepository.Result result) {
		var safe = new TaskRunRepository.Result(result.status(), result.failureKind(),
			redactor.redact(result.summary()),
			OutputGuardrails.sanitizeUserFacingText(redactor.redact(result.output())),
			OutputGuardrails.sanitizeUserFacingText(redactor.redact(result.message())),
			result.retryAfterSec(), result.inputTokens(), result.cachedInputTokens(), result.outputTokens());
		var applied = runs.completeServerRunIfClaimed(runId, companyId, taskId, claimId, billingModel, safe);
		if (applied.isEmpty()) {
			return false;
		}
		RunStatus effective = applied.get();
		if (workspaceService != null) {
			boolean succeeded = effective == RunStatus.SUCCEEDED;
			boolean cancelled = effective == RunStatus.CANCELLED;
			boolean preserveOnStop = cancelled && shouldPreserveWorktreeOnStop(companyId, runId);
			try {
				var metaOpt = runs.findWorkspaceMetadata(companyId, runId);
				var release = workspaceService.releaseRunWorktree(companyId, runId, !cancelled || preserveOnStop, true);
				String baseSha = metaOpt.map(TaskRunRepository.RunWorkspaceMetadata::baseCommitSha).orElse(null);
				boolean hasCommits = release.headCommitSha() != null
					&& !release.headCommitSha().isBlank()
					&& !release.headCommitSha().equals(baseSha);
				RunWorkspaceState terminalWorkspaceState = succeeded
					? RunWorkspaceState.COMPLETED_UNMERGED
					: (cancelled && !preserveOnStop)
						? RunWorkspaceState.PRUNED
						: (hasCommits || preserveOnStop ? RunWorkspaceState.COMPLETED_UNMERGED : RunWorkspaceState.PRUNED);
				runs.markRunWorkspaceCompleted(
					runId,
					terminalWorkspaceState,
					release.headCommitSha(),
					release.worktreeRemoved() ? Instant.now() : null
				);
				if ((!cancelled || (preserveOnStop && hasCommits)) && taskId != null && workProductServiceProvider != null) {
					var wpService = workProductServiceProvider.getIfAvailable();
					if (wpService != null) {
						String runBranch = metaOpt.map(TaskRunRepository.RunWorkspaceMetadata::runBranch)
							.orElse(release.runBranch());
						String headSha = release.headCommitSha();
						afterCommit(() -> {
							try {
								wpService.recordRunCompletionProducts(
									companyId, taskId, runId, agentId, baseSha, runBranch,
									headSha, null, null, false, effective);
							} catch (RuntimeException ignored) {}
						});
					}
				}
			} catch (RuntimeException ignored) {}
		}
		audit.record(companyId, agentId, runId, null, "run.completed", "RUN", runId, "Server run finished");
		if (speculativeExecution != null) {
			speculativeExecution.closeRunningForRun(companyId, runId, effective == RunStatus.SUCCEEDED,
				effective == RunStatus.SUCCEEDED ? "Parent run completed" : "Parent run ended (" + effective.name() + ")");
		}
		evaluateTaskWakeProgress(companyId, taskId, agentId, runId, effective);
		if (costBudgets != null) {
			costBudgets.checkCircuitBreaker(companyId, agentId, billingModel);
		}
		String output = effective == RunStatus.CANCELLED ? null : safe.output();
		String message = effective == RunStatus.CANCELLED && (safe.message() == null || safe.message().isBlank())
			? "Stopped by owner."
			: safe.message();
		notifyCompleted(companyId, runId, effective, output, message, safe.inputTokens(), safe.outputTokens());
		return true;
	}

	@Transactional
	List<RunnerProtocol.RunPayload> claim(RunnerProtocol.Principal runner, int limit, List<ProviderKind> providers) {
		if (!runs.lockRunner(runner)) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_RUNNER_CREDENTIAL", "Runner authentication failed");
		}
		var claimed = runs.claim(runner.runnerId(), limit, providers);
		var enriched = new java.util.ArrayList<RunnerProtocol.RunPayload>(claimed.size());
		for (var item : claimed) {
			var payload = item;
			if (workspaceService != null) {
				try {
					var ctx = workspaceService.ensureRunnerContext(item.companyId(), item.runId());
					runs.markRunWorkspaceProvisioned(item.runId(), ctx.baseBranch(), ctx.baseCommitSha(),
						ctx.runBranch(), "workspaces/" + item.companyId() + "/worktrees/" + item.runId());
					payload = payload.withWorkspace(ctx);
				} catch (RuntimeException ex) {
					runs.markRunWorkspaceFailed(item.runId(), "Could not prepare workspace metadata");
				}
			}
			payload = enrichPayloadWithAcp(payload);
			enriched.add(payload);
			notifyStarted(payload.companyId(), payload.runId());
		}
		return List.copyOf(enriched);
	}

	@Transactional
	boolean events(RunnerProtocol.Principal runner, UUID run, List<RunnerRunController.Event> events) {
		var lease = lease(runner, run);
		if (lease.status() != RunStatus.RUNNING && lease.status() != RunStatus.AWAITING_APPROVAL) {
			throw ApiException.conflict("RUN_NOT_RUNNING", "Run no longer accepts events");
		}
		var safe = events.stream().map(event -> new TaskRunRepository.Event(event.sequence(), event.eventType(),
			redactEvent(event.eventType(), event.payloadJson()), event.occurredAt())).toList();
		runs.saveEvents(run, safe);
		for (var event : safe) {
			notifyEvent(run, event.eventType(), event.payloadJson());
		}
		triggerProactiveMemory(run, safe);
		return lease.cancelRequested();
	}

	@Transactional
	TaskRun complete(RunnerProtocol.Principal runner, UUID run, RunnerRunController.Complete input) {
		var lease = lease(runner, run);
		var status = input.terminalStatus();
		if (status != RunStatus.SUCCEEDED && status != RunStatus.FAILED
			&& status != RunStatus.CANCELLED && status != RunStatus.TIMED_OUT) {
			throw invalidRunnerInput("A terminal status is required");
		}
		var usage = input.usage();
		if (usage != null && usage.inputTokens() != null && usage.cachedInputTokens() != null
			&& usage.cachedInputTokens() > usage.inputTokens()) {
			throw invalidRunnerInput("Cached token count cannot exceed input token count");
		}
		if (lease.status() != RunStatus.RUNNING) {
			if (lease.status() == status) {
				if (status == RunStatus.CANCELLED && usage != null) {
					runs.recordLateUsage(run, usage.inputTokens(), usage.cachedInputTokens(), usage.outputTokens());
				}
				if (status == RunStatus.CANCELLED && input.workspace() != null) {
					boolean preserveOnStop = shouldPreserveWorktreeOnStop(lease.companyId(), run);
					runs.markRunWorkspaceCompleted(run,
						preserveOnStop ? RunWorkspaceState.COMPLETED_UNMERGED : RunWorkspaceState.PRUNED,
						input.workspace().headCommitSha(), Instant.now());
				}
				return find(lease.companyId(), run);
			}
			throw ApiException.conflict("RUN_NOT_RUNNING", "Run has already finished");
		}
		var failure = switch (status) {
			case SUCCEEDED -> null;
			case CANCELLED -> RunFailureKind.CANCELLED;
			default -> input.failureKind() == null ? RunFailureKind.UNKNOWN : input.failureKind();
		};
		String redactedOutput = redactor.redact(input.outputText());
		String redactedFailure = redactor.redact(input.failureMessage());
		RunStatus effective = runs.complete(run, lease, new TaskRunRepository.Result(status, failure, redactor.redact(input.summary()),
			redactedOutput, redactedFailure, input.retryAfterSec(),
			usage == null ? null : usage.inputTokens(), usage == null ? null : usage.cachedInputTokens(),
			usage == null ? null : usage.outputTokens()));
		boolean preserveOnStop = effective == RunStatus.CANCELLED && shouldPreserveWorktreeOnStop(lease.companyId(), run);
		boolean hasCommitsForProducts = false;
		if (input.workspace() != null) {
			boolean hasHead = input.workspace().headCommitSha() != null && !input.workspace().headCommitSha().isBlank();
			boolean hasCommits = Boolean.TRUE.equals(input.workspace().hasChanges())
				|| (hasHead && !input.workspace().headCommitSha().equals(input.workspace().baseCommitSha()));
			hasCommitsForProducts = hasCommits
				|| (input.workspace().commits() != null && !input.workspace().commits().isEmpty());
			RunWorkspaceState wsState = effective == RunStatus.SUCCEEDED
				? RunWorkspaceState.COMPLETED_UNMERGED
				: effective == RunStatus.CANCELLED
					? (preserveOnStop ? RunWorkspaceState.COMPLETED_UNMERGED : RunWorkspaceState.PRUNED)
					: (hasCommits ? RunWorkspaceState.COMPLETED_UNMERGED : RunWorkspaceState.PRUNED);
			runs.markRunWorkspaceCompleted(run, wsState, input.workspace().headCommitSha(), Instant.now());
		}
		var saved = find(lease.companyId(), run);
		if (input.workspace() != null
			&& (effective != RunStatus.CANCELLED || (preserveOnStop && hasCommitsForProducts))
			&& lease.taskId() != null
			&& workProductServiceProvider != null) {
			var wpService = workProductServiceProvider.getIfAvailable();
			if (wpService != null) {
				var metaOpt = runs.findWorkspaceMetadata(lease.companyId(), run);
				String baseSha = input.workspace().baseCommitSha() != null
					? input.workspace().baseCommitSha()
					: metaOpt.map(TaskRunRepository.RunWorkspaceMetadata::baseCommitSha).orElse(null);
				String runBranch = input.workspace().runBranch() != null
					? input.workspace().runBranch()
					: metaOpt.map(TaskRunRepository.RunWorkspaceMetadata::runBranch).orElse(null);
				UUID companyId = lease.companyId();
				UUID taskId = lease.taskId();
				UUID agentId = saved.agentId();
				var wsPayload = input.workspace();
				afterCommit(() -> {
					try {
						wpService.recordRunCompletionProducts(
							companyId, taskId, run, agentId,
							baseSha, runBranch, wsPayload.headCommitSha(),
							wsPayload.commits(), wsPayload.diffStat(),
							Boolean.TRUE.equals(wsPayload.hasChanges()), effective);
					} catch (RuntimeException ignored) {}
				});
			}
		}
		audit.record(lease.companyId(), saved.agentId(), run, null, "run.completed", "RUN", run, "Local run finished");
		if (speculativeExecution != null) {
			speculativeExecution.closeRunningForRun(lease.companyId(), run, effective == RunStatus.SUCCEEDED,
				effective == RunStatus.SUCCEEDED ? "Parent run completed" : "Parent run ended (" + effective.name() + ")");
		}
		evaluateTaskWakeProgress(lease.companyId(), lease.taskId(), saved.agentId(), run, effective);
		String notifyOutput = effective == RunStatus.CANCELLED ? null : redactedOutput;
		String notifyFailure = effective == RunStatus.CANCELLED && (redactedFailure == null || redactedFailure.isBlank())
			? "Stopped by owner." : redactedFailure;
		notifyCompleted(lease.companyId(), run, effective, notifyOutput, notifyFailure,
			usage == null ? null : usage.inputTokens(), usage == null ? null : usage.outputTokens());
		return saved;
	}

	private void notifyStarted(UUID companyId, UUID runId) {
		if (listeners == null) return;
		var list = listeners.getIfAvailable();
		if (list == null || list.isEmpty()) return;
		afterCommit(() -> {
			for (var l : list) l.onRunStarted(companyId, runId);
		});
	}

	private void notifyCancelling(UUID companyId, UUID runId) {
		if (listeners == null) return;
		var list = listeners.getIfAvailable();
		if (list == null || list.isEmpty()) return;
		afterCommit(() -> {
			for (var l : list) l.onRunCancelling(companyId, runId);
		});
	}

	private void notifyEvent(UUID runId, String eventType, String payloadJson) {
		if (listeners == null) return;
		var list = listeners.getIfAvailable();
		if (list == null || list.isEmpty()) return;
		afterCommit(() -> {
			for (var l : list) l.onRunEvent(runId, eventType, payloadJson);
		});
	}

	private void notifyCompleted(UUID companyId, UUID runId, RunStatus status, String outputText,
		String failureMessage, Long inputTokens, Long outputTokens) {
		if (listeners == null) return;
		var list = listeners.getIfAvailable();
		if (list == null || list.isEmpty()) return;
		afterCommit(() -> {
			for (var l : list) l.onRunCompleted(companyId, runId, status, outputText, failureMessage, inputTokens, outputTokens);
		});
	}

	private static void afterCommit(Runnable action) {
		if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
			org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
				new org.springframework.transaction.support.TransactionSynchronization() {
					@Override
					public void afterCommit() {
						action.run();
					}
				});
		} else {
			action.run();
		}
	}

	public TaskRun getForAgentRun(UUID companyId, UUID runId) {
		return find(companyId, runId);
	}

	TaskRunRepository.Lease requireActiveRunnerLease(RunnerProtocol.Principal runner, UUID run) {
		return lease(runner, run);
	}

	private TaskRunRepository.Lease lease(RunnerProtocol.Principal runner, UUID run) {
		if (!runs.lockRunner(runner)) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_RUNNER_CREDENTIAL", "Runner authentication failed");
		}
		return runs.lockLease(runner.runnerId(), run).orElseThrow(ApiException::notFound);
	}

	private String redactEvent(String eventType, String payload) {
		try {
			var node = json.readTree(payload);
			if (node == null || !node.isObject()) throw invalidRunnerInput("Event payload must be a JSON object");
			if ("token".equals(eventType)) {
				var text = node.get("text");
				if (text == null || !text.isString() || !text.asString().endsWith("\n")) {
					throw invalidRunnerInput("Output events must contain complete newline-terminated lines");
				}
			}
			return json.writeValueAsString(redactNode(node));
		} catch (JacksonException ex) {
			throw invalidRunnerInput("Event payload must be valid JSON");
		}
	}

	private JsonNode redactNode(JsonNode node) {
		if (node.isString()) return json.valueToTree(redactor.redact(node.asString()).replace("\u0000", ""));
		if (node.isObject()) {
			var result = json.createObjectNode();
			for (var field : node.properties()) {
				String key = redactor.redact(field.getKey()).replace("\u0000", "");
				if (result.has(key)) throw invalidRunnerInput("Ambiguous event keys after redaction");
				result.set(key, redactNode(field.getValue()));
			}
			return result;
		}
		if (node.isArray()) {
			var result = json.createArrayNode();
			for (var item : node) result.add(redactNode(item));
			return result;
		}
		return node;
	}

	private static ApiException invalidRunnerInput(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", message);
	}

	private void evaluateTaskWakeProgress(UUID companyId, UUID taskId, UUID agentId, UUID runId, RunStatus status) {
		if (taskId == null || wakeupServiceProvider == null) return;
		var wakeupService = wakeupServiceProvider.getIfAvailable();
		if (wakeupService != null) {
			wakeupService.onTaskRunTerminal(companyId, taskId, agentId, runId, status);
		}
	}

	private RunnerProtocol.RunPayload localPayload(UUID run, TaskInput task, AgentProfile agent,
		ProviderConnectionResolver.ConnectionSummary connection, String extraContext) {
		var instructions = new StringBuilder();
		for (var file : runs.instructions(agent.id())) append(instructions, file.filename(), file.content());
		if (tieredMemory != null) {
			String tieredBlock = tieredMemory.buildBudgetedMemoryBlock(agent.companyId(), agent.id(),
				com.shiftwork.governance.TieredMemoryService.CORE_MEMORY_BYTE_BUDGET);
			if (!tieredBlock.isBlank()) {
				append(instructions, "3-Tier Memory & Learned Skills", tieredBlock);
			}
		} else if (agentMemories != null) {
			for (var memory : agentMemories.runtimeMemories(agent.companyId(), agent.id())) {
				append(instructions, "Working memory · " + memory.memoryKey(), memory.content());
			}
		}
		if (task.issueKey() != null && !task.issueKey().isBlank()) {
			append(instructions, "Git Commit Trailers",
				"When creating Git commits in the run worktree, include these trailers at the bottom of your commit message:\n"
					+ "Shiftwork-Task: " + task.issueKey() + "\n"
					+ "Shiftwork-Run: " + run);
		}
		var prompt = new StringBuilder();
		append(prompt, "Company goal", task.companyGoal());
		append(prompt, "Task", task.description());
		append(prompt, "Acceptance criteria", task.acceptanceCriteria());
		appendDocuments(prompt, runs.linkedDocuments(agent.companyId(), task.id()));
		if (promptEnricherProvider != null) {
			var enricher = promptEnricherProvider.getIfAvailable();
			if (enricher != null) {
				String blackboardSection = enricher.buildTaskContextSection(agent.companyId(), task.id());
				if (!blackboardSection.isBlank()) {
					prompt.append("\n\n").append(blackboardSection);
				}
			}
		}
		append(prompt, "Wakeup / Clarification Context", extraContext);
		var settings = agent.settings();
		String engineId = com.shiftwork.adapter.acp.AcpEngineRegistry.resolveEngineId(settings.provider(), settings.engineId());
		boolean allowWrite = settings.permissions() == null || settings.permissions().canEditDocs();
		var base = new RunnerProtocol.RunPayload(run, agent.companyId(), agent.id(), task.id(), task.issueKey(),
			redactor.redact(task.title()), redactor.redact(PromptGuardrails.apply(instructions.toString())), redactor.redact(prompt.toString()),
			settings.provider(), connection == null ? null : connection.authKind(), settings.modelId(), settings.thinkingEffort(),
			settings.permissions().canWebSearch() && (connection == null || connection.capabilities().supportsWebSearch()),
			settings.timeoutSec(), settings.graceSec());
		return base.withAcp(new RunnerProtocol.AcpExecutionContext(
			engineId, null, null, RunSpillService.DEFAULT_INLINE_CAP_BYTES, allowWrite));
	}

	private RunnerProtocol.RunPayload enrichPayloadWithAcp(RunnerProtocol.RunPayload payload) {
		String configuredEngine = null;
		boolean allowWrite = true;
		try {
			var settings = agents.runtimeAgent(payload.companyId(), payload.agentId()).settings();
			configuredEngine = settings.engineId();
			allowWrite = settings.permissions() == null || settings.permissions().canEditDocs();
		} catch (RuntimeException ignored) {}
		String engineId = com.shiftwork.adapter.acp.AcpEngineRegistry.resolveEngineId(payload.provider(), configuredEngine);
		String resumeSessionId = runs.findAcpSessionId(payload.runId()).orElse(null);
		String mcpToken = null;
		var grants = toolGrantServiceProvider == null ? null : toolGrantServiceProvider.getIfAvailable();
		if (grants != null) {
			try {
				long minTtlSec = Math.max(900L, (long) payload.timeoutSec() + payload.graceSec() + 600L);
				mcpToken = grants.mintAgentRunToken(payload.runId(), payload.agentId(), minTtlSec).orElse(null);
			} catch (RuntimeException ignored) {}
		}
		return payload.withAcp(new RunnerProtocol.AcpExecutionContext(
			engineId, resumeSessionId, mcpToken, RunSpillService.DEFAULT_INLINE_CAP_BYTES, allowWrite));
	}

	@Transactional
	void recordServerAcpSession(UUID runId, String engineId, String sessionId,
		com.shiftwork.domain.AcpModels.RuntimePhase phase) {
		runs.updateAcpMetadata(runId, engineId, sessionId, phase);
	}

	@Transactional
	com.shiftwork.domain.ApprovalModels.ApprovalRequest requestServerApproval(UUID companyId, UUID runId, UUID taskId,
		UUID agentId, String summary, Object payload, String riskTier, String acpPermissionRequestId) {
		var approvals = approvalServiceProvider == null ? null : approvalServiceProvider.getIfAvailable();
		if (approvals == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "APPROVALS_UNAVAILABLE", "Approval service unavailable");
		}
		var created = approvals.createAcpPermissionApproval(
			companyId, agentId, runId, taskId,
			com.shiftwork.domain.ApprovalModels.ApprovalActionKind.TOOL_PERMISSION,
			summary, payload, riskTier == null ? "MEDIUM" : riskTier, acpPermissionRequestId);
		pauseRunForApproval(companyId, runId, created.id(), true, summary);
		return created;
	}

	Optional<com.shiftwork.domain.ApprovalModels.ApprovalRequest> findServerApproval(
		UUID companyId, UUID runId, UUID approvalId) {
		var approvals = approvalServiceProvider == null ? null : approvalServiceProvider.getIfAvailable();
		if (approvals == null) return Optional.empty();
		return approvals.findForRun(companyId, runId, approvalId);
	}

	boolean allowWorkspaceWriteForAgent(UUID companyId, UUID agentId) {
		try {
			var permissions = agents.runtimeAgent(companyId, agentId).settings().permissions();
			return permissions == null || permissions.canEditDocs();
		} catch (RuntimeException ex) {
			return true;
		}
	}

	String resolveEngineIdForAgent(UUID companyId, UUID agentId, ProviderKind provider, RunnerProtocol.AcpExecutionContext acp) {
		if (acp != null && acp.engineId() != null && !acp.engineId().isBlank()) {
			return acp.engineId();
		}
		try {
			return com.shiftwork.adapter.acp.AcpEngineRegistry.resolveEngineId(
				provider, agents.runtimeAgent(companyId, agentId).settings().engineId());
		} catch (RuntimeException ex) {
			return com.shiftwork.adapter.acp.AcpEngineRegistry.defaultEngineIdFor(provider);
		}
	}

	@Transactional
	void updateRunnerAcpSession(RunnerProtocol.Principal runner, UUID runId, String engineId, String sessionId,
		com.shiftwork.domain.AcpModels.RuntimePhase phase) {
		lease(runner, runId);
		runs.updateAcpMetadata(runId, engineId, sessionId, phase);
	}

	@Transactional
	com.shiftwork.domain.ApprovalModels.ApprovalRequest requestRunnerApproval(RunnerProtocol.Principal runner, UUID runId,
		RunnerRunController.CreateRunnerApprovalRequest input) {
		var lease = lease(runner, runId);
		if (lease.status() != RunStatus.RUNNING) {
			throw ApiException.conflict("RUN_NOT_RUNNING", "Run must be running to escalate approval");
		}
		var approvals = approvalServiceProvider == null ? null : approvalServiceProvider.getIfAvailable();
		if (approvals == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "APPROVALS_UNAVAILABLE", "Approval service unavailable");
		}
		var current = find(lease.companyId(), runId);
		var created = approvals.createAcpPermissionApproval(
			lease.companyId(),
			current.agentId(),
			runId,
			lease.taskId(),
			com.shiftwork.domain.ApprovalModels.ApprovalActionKind.TOOL_PERMISSION,
			input.summary(),
			input.payload(),
			input.riskTier() == null ? "MEDIUM" : input.riskTier(),
			input.acpPermissionRequestId()
		);
		boolean inPlace = input.inPlace() == null || Boolean.TRUE.equals(input.inPlace());
		runs.pauseRunForApproval(lease.companyId(), runId, created.id(), inPlace);
		if (speculativeExecution != null) {
			speculativeExecution.startReadOnlySpeculation(lease.companyId(), lease.taskId(), runId, created.id(), current.agentId());
		}
		int seq = runs.nextServerStatusSequence(runId);
		try {
			String payloadJson = json.writeValueAsString(java.util.Map.of(
				"status", "AWAITING_APPROVAL",
				"runtimePhase", com.shiftwork.domain.AcpModels.RuntimePhase.AWAITING_APPROVAL.name(),
				"approvalId", created.id().toString(),
				"summary", redactor.redact(input.summary())));
			runs.saveEvents(runId, List.of(new TaskRunRepository.Event(seq, "status", payloadJson, Instant.now())));
			notifyEvent(runId, "status", payloadJson);
		} catch (RuntimeException ignored) {}
		return created;
	}

	com.shiftwork.domain.ApprovalModels.ApprovalRequest getRunnerApproval(RunnerProtocol.Principal runner, UUID runId, UUID approvalId) {
		var lease = lease(runner, runId);
		var approvals = approvalServiceProvider == null ? null : approvalServiceProvider.getIfAvailable();
		if (approvals == null) {
			throw ApiException.notFound();
		}
		return approvals.findForRun(lease.companyId(), runId, approvalId).orElseThrow(ApiException::notFound);
	}

	@Transactional
	public void pauseRunForApproval(UUID companyId, UUID runId, UUID approvalId, boolean inPlace, String summary) {
		runs.pauseRunForApproval(companyId, runId, approvalId, inPlace);
		if (speculativeExecution != null) {
			var current = find(companyId, runId);
			speculativeExecution.startReadOnlySpeculation(companyId, current.taskId(), runId, approvalId, current.agentId());
		}
		int seq = runs.nextServerStatusSequence(runId);
		try {
			String payloadJson = json.writeValueAsString(java.util.Map.of(
				"status", "AWAITING_APPROVAL",
				"runtimePhase", com.shiftwork.domain.AcpModels.RuntimePhase.AWAITING_APPROVAL.name(),
				"approvalId", approvalId.toString(),
				"summary", redactor.redact(summary == null ? "Awaiting human approval" : summary)));
			runs.saveEvents(runId, List.of(new TaskRunRepository.Event(seq, "status", payloadJson, Instant.now())));
			notifyEvent(runId, "status", payloadJson);
		} catch (RuntimeException ignored) {}
	}

	private TaskRun.ManualPacket packet(UUID run, TaskInput task, AgentProfile agent, Instant now, String extraContext) {
		var markdown = new StringBuilder("# ").append(task.issueKey()).append(" · ").append(task.title());
		append(markdown, "Task", task.description());
		append(markdown, "Acceptance criteria", task.acceptanceCriteria());
		append(markdown, "Company goal", task.companyGoal());
		append(markdown, "Agent role", agent.settings().jobTitle());
		for (var instruction : runs.instructions(agent.id())) append(markdown, instruction.filename(), instruction.content());
		var documents = runs.linkedDocuments(agent.companyId(), task.id());
		appendDocuments(markdown, documents);
		if (promptEnricherProvider != null) {
			var enricher = promptEnricherProvider.getIfAvailable();
			if (enricher != null) {
				String blackboardSection = enricher.buildTaskContextSection(agent.companyId(), task.id());
				if (!blackboardSection.isBlank()) {
					markdown.append("\n\n").append(blackboardSection);
				}
			}
		}
		append(markdown, "Wakeup / Clarification Context", extraContext);
		if (task.issueKey() != null && !task.issueKey().isBlank()) {
			append(markdown, "Git Commit Trailers",
				"When committing work for this task, include Git trailers:\n"
					+ "Shiftwork-Task: " + task.issueKey() + "\n"
					+ "Shiftwork-Run: " + run);
		}
		var titles = documents.stream().map(document -> redactor.redact(document.title())).toList();
		List<String> checklist = parseAcceptanceChecklist(task.acceptanceCriteria(), redactor);
		return new TaskRun.ManualPacket(run, task.id(), task.issueKey(), redactor.redact(agent.settings().name()),
			redactor.redact(markdown.toString()), titles, checklist, now);
	}

	private static List<String> parseAcceptanceChecklist(String criteria, OutputRedactor redactor) {
		if (criteria == null || criteria.isBlank()) return List.of();
		return criteria.lines()
			.map(String::strip)
			.filter(line -> !line.isEmpty())
			.map(line -> {
				if (line.startsWith("- [ ] ") || line.startsWith("- [x] ") || line.startsWith("- [X] ")) {
					return line.substring(6).strip();
				}
				if (line.startsWith("- ") || line.startsWith("* ")) {
					return line.substring(2).strip();
				}
				return line;
			})
			.filter(line -> !line.isEmpty())
			.map(redactor::redact)
			.toList();
	}

	private static void appendDocuments(StringBuilder markdown, List<TaskRunRepository.LinkedDocument> documents) {
		for (var document : documents) {
			String body = document.truncated() ? document.excerpt() + "\n\n[Document excerpt truncated]" : document.excerpt();
			append(markdown, "Linked document · " + document.title(), body);
		}
	}

	private static void append(StringBuilder markdown, String heading, String content) {
		if (content != null && !content.isBlank()) markdown.append("\n\n## ").append(heading).append("\n\n").append(content);
	}

	public TaskRun get(AuthenticatedUser user, UUID company, UUID id) {
		UUID scoped = company == null ? runs.companyForRun(id) : company;
		if (scoped == null) throw ApiException.notFound();
		companies.requireOwner(user, scoped);
		return find(scoped, id);
	}

	public Optional<TaskRun> findRuntimeRun(UUID companyId, UUID runId) {
		return runs.find(companyId, runId);
	}

	public void markRunWorkspaceMerged(UUID companyId, UUID runId, String mergeCommitSha) {
		runs.markRunWorkspaceMerged(companyId, runId, mergeCommitSha);
	}

	RunStatus streamStatus(UUID company, UUID run) {
		return runs.streamStatus(company, run).orElseThrow(ApiException::notFound);
	}

	List<TaskRunRepository.StreamEvent> streamEvents(UUID company, UUID run, long after, int limit) {
		return runs.streamEvents(company, run, after, limit);
	}

	TaskRun streamResult(UUID company, UUID run) {
		return find(company, run);
	}

	List<TaskRun> list(AuthenticatedUser user, UUID company, UUID agent, RunStatus status, int limit, UUID cursor) {
		UUID scoped = company == null ? runs.companyForAgent(agent) : company;
		if (scoped == null) throw ApiException.notFound();
		agents.get(user, scoped, agent);
		if (limit < 1 || limit > 200) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Limit must be 1 to 200");
		return runs.list(scoped, agent, status, limit, cursor);
	}

	TaskRunRepository.Overview overview(AuthenticatedUser user, UUID company, UUID agent) {
		agents.get(user, company, agent);
		return runs.overview(company, agent);
	}

	List<AuditEvent> activity(AuthenticatedUser user, UUID company, UUID agent, String action, String entityType,
		Instant from, Instant to, UUID actor) {
		UUID scoped = company == null ? runs.companyForAgent(agent) : company;
		if (scoped == null) throw ApiException.notFound();
		agents.get(user, scoped, agent);
		if (from != null && to != null && from.isAfter(to)) throw invalidRunnerInput("Invalid activity time range");
		return audit.activity(scoped, agent, action, entityType, from, to, actor);
	}

	private boolean shouldPreserveWorktreeOnStop(UUID companyId, UUID runId) {
		if (phase4Harness == null) return false;
		return phase4Harness.listSteeringCommands(companyId, runId).stream()
			.anyMatch(cmd -> cmd.kind() == com.shiftwork.domain.Phase4HarnessModels.SteeringCommandKind.STOP
				&& cmd.preserveWorktree());
	}

	@Transactional
	public com.shiftwork.domain.Phase4HarnessModels.SteeringCommand steerRun(
		AuthenticatedUser user, UUID company, UUID id, String guidance
	) {
		TaskRun run = get(user, company, id);
		UUID owner = companies.requireOwner(user, run.companyId());
		if (run.status().isTerminal()) {
			throw ApiException.conflict("RUN_ALREADY_TERMINAL", "Cannot steer a completed or cancelled run.");
		}
		String safeGuidance = redactor.redact(guidance == null ? "" : guidance.strip());
		if (safeGuidance.isBlank()) {
			throw ApiException.invalid("STEER_GUIDANCE_REQUIRED", "Steering guidance must not be blank.");
		}
		var cmd = phase4Harness != null
			? phase4Harness.enqueueSteering(run.companyId(), id,
				com.shiftwork.domain.Phase4HarnessModels.SteeringCommandKind.STEER, safeGuidance, owner, true)
			: null;
		boolean deliveredLive = steerActiveRun(id, safeGuidance);
		if (deliveredLive && cmd != null) {
			phase4Harness.markSteeringStatus(cmd.id(),
				com.shiftwork.domain.Phase4HarnessModels.SteeringCommandStatus.DELIVERED);
		} else if (!run.status().isTerminal() && run.status() != RunStatus.RUNNING) {
			// Append at the tail of promptBody to preserve prompt prefix caching (covers both task and chat queued runs).
			var appended = runs.appendContextToQueuedRun(run.companyId(), id,
				"User Guidance (Tail-Appended)", safeGuidance);
			if (appended.isPresent() && cmd != null) {
				phase4Harness.markSteeringStatus(cmd.id(),
					com.shiftwork.domain.Phase4HarnessModels.SteeringCommandStatus.APPLIED);
			}
		}
		audit.record(run.companyId(), run.agentId(), id, owner, "run.steered", "RUN", id,
			"Injected live steering guidance");
		if (dispatchWakeupBus != null && run.status() == RunStatus.QUEUED) {
			dispatchWakeupBus.requestWakeupAfterCommit();
		}
		return phase4Harness != null && cmd != null
			? phase4Harness.listSteeringCommands(run.companyId(), id).stream()
				.filter(c -> c.id().equals(cmd.id())).findFirst().orElse(cmd)
			: cmd;
	}

	@Transactional
	public TaskRun stopRun(AuthenticatedUser user, UUID company, UUID id, boolean preserveWorktree, String reason) {
		TaskRun run = get(user, company, id);
		UUID owner = companies.requireOwner(user, run.companyId());
		if (phase4Harness != null) {
			phase4Harness.enqueueSteering(run.companyId(), id,
				com.shiftwork.domain.Phase4HarnessModels.SteeringCommandKind.STOP,
				reason == null ? "Graceful stop requested by owner." : redactor.redact(reason),
				owner, preserveWorktree);
		}
		return cancel(user, company, id);
	}

	@Transactional
	public void pauseRunForWatchdog(UUID companyId, UUID runId, String reason) {
		Optional<TaskRun> found = runs.find(companyId, runId);
		if (found.isEmpty() || found.get().status() != RunStatus.RUNNING) {
			return;
		}
		var approvals = approvalServiceProvider == null ? null : approvalServiceProvider.getIfAvailable();
		if (approvals != null) {
			var created = approvals.createAcpPermissionApproval(
				companyId, found.get().agentId(), runId, found.get().taskId(),
				com.shiftwork.domain.ApprovalModels.ApprovalActionKind.TOOL_PERMISSION,
				redactor.redact(reason == null ? "Watchdog paused run for human guidance" : reason),
				java.util.Map.of("source", "WATCHDOG"), "HIGH", null
			);
			runs.pauseRunForApproval(companyId, runId, created.id(), true);
			if (speculativeExecution != null) {
				speculativeExecution.startReadOnlySpeculation(
					companyId, found.get().taskId(), runId, created.id(), found.get().agentId());
			}
		}
		int seq = runs.nextServerStatusSequence(runId);
		try {
			String payloadJson = json.writeValueAsString(java.util.Map.of(
				"status", "AWAITING_APPROVAL",
				"source", "WATCHDOG",
				"summary", redactor.redact(reason == null ? "Watchdog paused run" : reason)));
			runs.saveEvents(runId, List.of(new TaskRunRepository.Event(seq, "status", payloadJson, Instant.now())));
			notifyEvent(runId, "status", payloadJson);
		} catch (RuntimeException ignored) {}
	}

	@Transactional
	public void haltRunForWatchdog(UUID companyId, UUID runId, String reason) {
		Optional<TaskRun> found = runs.find(companyId, runId);
		if (found.isEmpty() || found.get().status().isTerminal()) {
			return;
		}
		TaskRun current = found.get();
		String safeReason = redactor.redact(reason == null ? "Watchdog halted run cleanly" : reason);
		BillingModel billing = current.authKind() == ConnectionAuthKind.SERVER_API_KEY
			? BillingModel.API_METERED
			: BillingModel.SUBSCRIPTION_ALLOWANCE;
		runs.completeServerRunIfClaimed(runId, companyId, current.taskId(), null, billing,
			new TaskRunRepository.Result(RunStatus.FAILED, RunFailureKind.WATCHDOG_HALTED,
				safeReason, null, safeReason, null, null, null, null));
		if (speculativeExecution != null) {
			speculativeExecution.closeRunningForRun(companyId, runId, false, safeReason);
		}
		if (workspaceService != null) {
			try {
				workspaceService.releaseRunWorktree(companyId, runId, true, true);
			} catch (Exception ignored) {}
		}
		evaluateTaskWakeProgress(companyId, current.taskId(), current.agentId(), runId, RunStatus.FAILED);
	}

	@Transactional
	TaskRun cancel(AuthenticatedUser user, UUID company, UUID id) {
		TaskRun run = get(user, company, id);
		UUID owner = companies.requireOwner(user, run.companyId());
		if (run.taskId() != null) task(run.companyId(), run.taskId());
		var outcomeOpt = runs.cancelRun(run.companyId(), id, "Stopped by owner.");
		if (outcomeOpt.isPresent()) {
			var outcome = outcomeOpt.get();
			if (outcome.newlyCancelled()) {
				audit.record(run.companyId(), run.agentId(), id, owner, "run.cancel_requested", "RUN", id,
					"Cancelled queued run");
				notifyCompleted(run.companyId(), id, RunStatus.CANCELLED, null, outcome.failureMessage(), null, null);
			} else if (outcome.newlyRequestedCancel()) {
				audit.record(run.companyId(), run.agentId(), id, owner, "run.cancel_requested", "RUN", id,
					"Requested run cancellation");
				notifyCancelling(run.companyId(), id);
			}
		}
		return find(run.companyId(), id);
	}

	@Transactional
	public TaskRunRepository.ThreadCancelBatchResult cancelChatThreadRuns(UUID ownerUserId, UUID companyId,
		UUID threadId, List<UUID> runIds, boolean cancelQueued) {
		var batch = runs.cancelChatThreadRuns(companyId, threadId, runIds, cancelQueued, "Stopped by owner.");
		for (var outcome : batch.outcomes()) {
			if (outcome.newlyCancelled()) {
				audit.record(companyId, outcome.agentId(), outcome.runId(), ownerUserId,
					"run.cancel_requested", "RUN", outcome.runId(), "Cancelled queued chat run");
				notifyCompleted(companyId, outcome.runId(), RunStatus.CANCELLED, null, outcome.failureMessage(), null, null);
			} else if (outcome.newlyRequestedCancel()) {
				audit.record(companyId, outcome.agentId(), outcome.runId(), ownerUserId,
					"run.cancel_requested", "RUN", outcome.runId(), "Requested chat run cancellation");
				notifyCancelling(companyId, outcome.runId());
			}
		}
		return batch;
	}

	@Transactional
	public int cancelCompanyActiveRuns(UUID ownerUserId, UUID companyId, String reason) {
		String effectiveReason = (reason == null || reason.isBlank()) ? "Paused by company emergency kill switch." : reason;
		var outcomes = runs.cancelCompanyRuns(companyId, effectiveReason);
		int count = 0;
		for (var outcome : outcomes) {
			if (outcome.newlyCancelled()) {
				count++;
				audit.record(companyId, outcome.agentId(), outcome.runId(), ownerUserId,
					"run.cancelled", "RUN", outcome.runId(), "Cancelled queued run by emergency kill switch");
				notifyCompleted(companyId, outcome.runId(), RunStatus.CANCELLED, null, outcome.failureMessage(), null, null);
			} else if (outcome.newlyRequestedCancel()) {
				count++;
				audit.record(companyId, outcome.agentId(), outcome.runId(), ownerUserId,
					"run.cancel_requested", "RUN", outcome.runId(), "Requested run cancellation by emergency kill switch");
				notifyCancelling(companyId, outcome.runId());
			}
		}
		return count;
	}

	private TaskInput task(UUID company, UUID task) {
		return runs.lockTask(company, task).orElseThrow(ApiException::notFound);
	}
	private TaskRun find(UUID company, UUID run) {
		return runs.find(company, run).orElseThrow(ApiException::notFound);
	}
	private static ApiException manualConflict() {
		return ApiException.conflict("MANUAL_HANDOFF_NOT_PENDING", "Task does not have the requested pending manual handoff");
	}
}
