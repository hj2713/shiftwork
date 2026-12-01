package com.shiftwork.run;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.connection.ProviderConnectionResolverService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.database.repository.TaskRunRepository.TaskInput;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ResolutionTier;
import com.shiftwork.governance.AgentMemoryService;
import com.shiftwork.governance.CostBudgetService;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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

	@org.springframework.beans.factory.annotation.Autowired
	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners,
		org.springframework.beans.factory.ObjectProvider<CostBudgetService> costBudgetsProvider,
		org.springframework.beans.factory.ObjectProvider<AgentMemoryService> agentMemoriesProvider) {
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
	}

	RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json,
		org.springframework.beans.factory.ObjectProvider<List<RunLifecycleListener>> listeners) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, listeners, null, null);
	}

	public RunService(TaskRunRepository runs, AgentService agents, CompanyService companies, ConnectionService connections,
		ProviderConnectionResolverService resolver, AuditService audit, OutputRedactor redactor, JsonMapper json) {
		this(runs, agents, companies, connections, resolver, audit, redactor, json, null, null, null);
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
		if (!runs.submit(company, selected, taskId, redactor.redact(output), redactor.redact(input.summary()),
			Boolean.TRUE.equals(input.markTaskDone()))) throw manualConflict();
		audit.record(company, current.agentId(), selected, owner, "run.completed", "RUN", selected, "Saved manual result");
		return find(company, selected);
	}

	private TaskRun start(UUID owner, UUID company, TaskInput task, RunController.Start input, boolean forceManual, Instant scheduledFor) {
		companies.requireNotEmergencyPaused(company);
		if (task.activeRunId() != null) {
			throw new ApiException(HttpStatus.CONFLICT, "TASK_ALREADY_RUNNING", "Task already has an active execution run",
				java.util.Map.of("activeRunId", task.activeRunId()));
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
		boolean serverExecuted = !manual && connection != null
			&& (connection.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
				|| connection.authKind() == ConnectionAuthKind.SERVER_API_KEY
				|| (connection.authKind().isLocalCliSubscription() && runner == null));
		RunStatus status = manual ? RunStatus.AWAITING_MANUAL :
			connection == null ? RunStatus.QUEUED_NO_CONNECTION :
			serverExecuted ? RunStatus.QUEUED : RunStatus.AWAITING_LOCAL_RUNNER;
		UUID id = UUID.randomUUID();
		Instant now = Instant.now();
		var packet = manual ? packet(id, task, agent, now) : null;
		var saved = runs.insert(new TaskRunRepository.Start(id, company, task.id(), agentId, owner, agent.responsibleUserId(),
			connection == null ? null : connection.id(), runner, manual || connection == null ? ProviderKind.MANUAL : connection.provider(),
			manual || connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			manual || connection == null ? BillingModel.MANUAL_UNKNOWN : resolution.billingModel(),
			status, scheduledFor == null ? RunTrigger.ON_DEMAND : RunTrigger.SCHEDULED, offline ? RunFailureKind.RUNNER_OFFLINE : null, manual ? null : agent.settings().modelId(), packet,
			manual ? null : localPayload(id, task, agent, connection), now, override, scheduledFor));
		audit.record(company, agentId, id, owner, "run.created", "RUN", id, "Created task run");
		return saved;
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
		var payload = new RunnerProtocol.RunPayload(id, company, agentId, null, null,
			"Connection smoke test", "", redactor.redact(brief), settings.provider(),
			connection == null ? null : connection.authKind(),
			settings.modelId(), settings.thinkingEffort(), false, settings.timeoutSec(), settings.graceSec());
		UUID runner = connection == null ? null : settings.runnerId() == null ? connection.runnerId() : settings.runnerId();
		boolean serverExecuted = connection != null
			&& (connection.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
				|| connection.authKind() == ConnectionAuthKind.SERVER_API_KEY
				|| (connection.authKind().isLocalCliSubscription() && runner == null));
		RunStatus status = connection == null ? RunStatus.QUEUED_NO_CONNECTION :
			serverExecuted ? RunStatus.QUEUED : RunStatus.AWAITING_LOCAL_RUNNER;
		var saved = runs.insert(new TaskRunRepository.Start(id, company, null, agentId, owner, agent.responsibleUserId(),
			connection == null ? null : connection.id(), runner, connection == null ? settings.provider() : connection.provider(),
			connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			connection == null ? BillingModel.MANUAL_UNKNOWN : resolution.billingModel(),
			status, RunTrigger.TEST, null, settings.modelId(), null, payload, Instant.now(), null, null));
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

		var payload = new RunnerProtocol.RunPayload(snapshot.runId(), snapshot.companyId(), snapshot.agentId(),
			snapshot.taskId(), snapshot.taskKey(), snapshot.title(), snapshot.compiledInstructions(), snapshot.promptBody(),
			connection.provider(), connection.authKind(), snapshot.model(), snapshot.thinkingEffort(),
			snapshot.webSearchEnabled() && connection.capabilities().supportsWebSearch(), snapshot.timeoutSec(), snapshot.graceSec());
		UUID runner = agent.settings().runnerId() == null ? connection.runnerId() : agent.settings().runnerId();
		boolean serverExecuted = connection.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
			|| connection.authKind() == ConnectionAuthKind.SERVER_API_KEY
			|| (connection.authKind().isLocalCliSubscription() && runner == null);
		runs.activateDispatch(candidate.runId(), connection.id(), runner,
			serverExecuted ? RunStatus.QUEUED : RunStatus.AWAITING_LOCAL_RUNNER, resolution.billingModel(), payload);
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
		boolean serverExecuted = connection != null
			&& (connection.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
				|| connection.authKind() == ConnectionAuthKind.SERVER_API_KEY
				|| (connection.authKind().isLocalCliSubscription() && runner == null));
		RunStatus status = connection == null ? RunStatus.QUEUED_NO_CONNECTION :
			serverExecuted ? RunStatus.QUEUED : RunStatus.AWAITING_LOCAL_RUNNER;
		var payload = new RunnerProtocol.RunPayload(runId, companyId, agentId, null, null,
			redactor.redact(title), redactor.redact(compiledInstructions), redactor.redact(promptBody),
			connection == null ? settings.provider() : connection.provider(),
			connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			settings.modelId(), settings.thinkingEffort(),
			settings.permissions().canWebSearch() && (connection == null || connection.capabilities().supportsWebSearch()),
			settings.timeoutSec(), settings.graceSec());
		var saved = runs.insert(new TaskRunRepository.Start(runId, companyId, null, agentId, requestedByUserId,
			agent.responsibleUserId(), connection == null ? null : connection.id(), runner,
			connection == null ? settings.provider() : connection.provider(),
			connection == null ? ConnectionAuthKind.MANUAL_HANDOFF : connection.authKind(),
			connection == null ? BillingModel.MANUAL_UNKNOWN : resolution.billingModel(),
			status, trigger, null, settings.modelId(), null, payload, Instant.now(), null, null,
			chatThreadId, chatMessageId, parentRunId, effectiveTraceId, hopDepth));
		audit.record(companyId, agentId, runId, requestedByUserId, "run.created", "RUN", runId, "Created chat run");
		return saved;
	}

	@Transactional
	List<TaskRunRepository.ServerRunClaim> claimServerRuns(int limit, boolean localCodex, boolean cloudSiwc, boolean serverApiKey) {
		var claimed = runs.claimServerRuns(limit, localCodex, cloudSiwc, serverApiKey);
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
			notifyCompleted(item.companyId(), item.runId(), RunStatus.TIMED_OUT, null,
				item.failureMessage(), null, null);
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
			redactor.redact(result.summary()), redactor.redact(result.output()), redactor.redact(result.message()),
			result.retryAfterSec(), result.inputTokens(), result.cachedInputTokens(), result.outputTokens());
		var applied = runs.completeServerRunIfClaimed(runId, companyId, taskId, claimId, billingModel, safe);
		if (applied.isEmpty()) {
			return false;
		}
		RunStatus effective = applied.get();
		audit.record(companyId, agentId, runId, null, "run.completed", "RUN", runId, "Server run finished");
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
		for (var item : claimed) {
			notifyStarted(item.companyId(), item.runId());
		}
		return claimed;
	}

	@Transactional
	boolean events(RunnerProtocol.Principal runner, UUID run, List<RunnerRunController.Event> events) {
		var lease = lease(runner, run);
		if (lease.status() != RunStatus.RUNNING) {
			throw ApiException.conflict("RUN_NOT_RUNNING", "Run no longer accepts events");
		}
		var safe = events.stream().map(event -> new TaskRunRepository.Event(event.sequence(), event.eventType(),
			redactEvent(event.eventType(), event.payloadJson()), event.occurredAt())).toList();
		runs.saveEvents(run, safe);
		for (var event : safe) {
			notifyEvent(run, event.eventType(), event.payloadJson());
		}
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
		if (lease.status() != RunStatus.RUNNING) {
			if (lease.status() == status) return find(lease.companyId(), run);
			throw ApiException.conflict("RUN_NOT_RUNNING", "Run has already finished");
		}
		var failure = switch (status) {
			case SUCCEEDED -> null;
			case CANCELLED -> RunFailureKind.CANCELLED;
			default -> input.failureKind() == null ? RunFailureKind.UNKNOWN : input.failureKind();
		};
		var usage = input.usage();
		if (usage != null && usage.inputTokens() != null && usage.cachedInputTokens() != null
			&& usage.cachedInputTokens() > usage.inputTokens()) {
			throw invalidRunnerInput("Cached token count cannot exceed input token count");
		}
		String redactedOutput = redactor.redact(input.outputText());
		String redactedFailure = redactor.redact(input.failureMessage());
		RunStatus effective = runs.complete(run, lease, new TaskRunRepository.Result(status, failure, redactor.redact(input.summary()),
			redactedOutput, redactedFailure, input.retryAfterSec(),
			usage == null ? null : usage.inputTokens(), usage == null ? null : usage.cachedInputTokens(),
			usage == null ? null : usage.outputTokens()));
		var saved = find(lease.companyId(), run);
		audit.record(lease.companyId(), saved.agentId(), run, null, "run.completed", "RUN", run, "Local run finished");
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

	private RunnerProtocol.RunPayload localPayload(UUID run, TaskInput task, AgentProfile agent,
		ProviderConnectionResolver.ConnectionSummary connection) {
		var instructions = new StringBuilder();
		for (var file : runs.instructions(agent.id())) append(instructions, file.filename(), file.content());
		if (agentMemories != null) {
			for (var memory : agentMemories.runtimeMemories(agent.companyId(), agent.id())) {
				append(instructions, "Working memory · " + memory.memoryKey(), memory.content());
			}
		}
		var prompt = new StringBuilder();
		append(prompt, "Company goal", task.companyGoal());
		append(prompt, "Task", task.description());
		appendDocuments(prompt, runs.linkedDocuments(agent.companyId(), task.id()));
		var settings = agent.settings();
		return new RunnerProtocol.RunPayload(run, agent.companyId(), agent.id(), task.id(), task.issueKey(),
			redactor.redact(task.title()), redactor.redact(instructions.toString()), redactor.redact(prompt.toString()),
			settings.provider(), connection == null ? null : connection.authKind(), settings.modelId(), settings.thinkingEffort(),
			settings.permissions().canWebSearch() && (connection == null || connection.capabilities().supportsWebSearch()),
			settings.timeoutSec(), settings.graceSec());
	}

	private TaskRun.ManualPacket packet(UUID run, TaskInput task, AgentProfile agent, Instant now) {
		var markdown = new StringBuilder("# ").append(task.issueKey()).append(" · ").append(task.title());
		append(markdown, "Task", task.description());
		append(markdown, "Company goal", task.companyGoal());
		append(markdown, "Agent role", agent.settings().jobTitle());
		for (var instruction : runs.instructions(agent.id())) append(markdown, instruction.filename(), instruction.content());
		var documents = runs.linkedDocuments(agent.companyId(), task.id());
		appendDocuments(markdown, documents);
		var titles = documents.stream().map(document -> redactor.redact(document.title())).toList();
		return new TaskRun.ManualPacket(run, task.id(), task.issueKey(), redactor.redact(agent.settings().name()),
			redactor.redact(markdown.toString()), titles, List.of(), now);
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
