package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.ChatService;
import com.shiftwork.chat.ChatStreamService;
import com.shiftwork.chat.orchestration.ChatPromptBuilder;
import com.shiftwork.common.security.CryptoUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.database.repository.TaskWakeupRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskPhase2Models.TaskWakeupRequest;
import com.shiftwork.domain.TaskPhase2Models.TaskWakeupStatusSummary;
import com.shiftwork.run.RunService;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TaskWakeupService {

	private static final Set<String> TERMINAL_WAKEUP_ERROR_CODES = Set.of(
		"AGENT_NOT_ACTIVE", "AGENT_REQUIRED", "TASK_ASSIGNED_TO_HUMAN", "TERMINAL_TASK",
		"MISSING_REQUIRED_FIELDS", "BLOCKED_BY_DEPENDENCIES", "REVIEW_REQUIRED"
	);

	private final TaskWakeupRepository wakeups;
	private final TaskService tasks;
	private final CompanyService companies;
	private final AgentService agents;
	private final RunService runs;
	private final ChatService chat;
	private final ChatStreamService streams;
	private final AuditService audit;
	private final TaskWakeupPolicy policy;
	private final ObjectProvider<TaskClarificationService> clarificationServiceProvider;
	private final ObjectProvider<PlatformTransactionManager> txManagerProvider;

	@Autowired
	TaskWakeupService(TaskWakeupRepository wakeups, TaskService tasks, CompanyService companies,
		AgentService agents, RunService runs, ChatService chat, ChatStreamService streams,
		AuditService audit, TaskWakeupPolicy policy,
		ObjectProvider<TaskClarificationService> clarificationServiceProvider,
		ObjectProvider<PlatformTransactionManager> txManagerProvider) {
		this.wakeups = wakeups;
		this.tasks = tasks;
		this.companies = companies;
		this.agents = agents;
		this.runs = runs;
		this.chat = chat;
		this.streams = streams;
		this.audit = audit;
		this.policy = policy;
		this.clarificationServiceProvider = clarificationServiceProvider;
		this.txManagerProvider = txManagerProvider;
	}

	TaskWakeupService(TaskWakeupRepository wakeups, TaskService tasks, CompanyService companies,
		AgentService agents, RunService runs, ChatService chat, ChatStreamService streams,
		AuditService audit, TaskWakeupPolicy policy) {
		this(wakeups, tasks, companies, agents, runs, chat, streams, audit, policy, null, null);
	}

	public record WakeupOutcome(
		TaskWakeupRequest request,
		TaskWakeupPolicy.Decision decision,
		UUID triggeredRunId,
		boolean coalesced,
		boolean deduplicated
	) {}

	@Transactional
	public WakeupOutcome evaluateAndScheduleWakeup(
		UUID companyId,
		UUID taskId,
		UUID targetAgentId,
		TaskWakeupReason reason,
		TaskActorType senderType,
		UUID senderUserId,
		UUID senderAgentId,
		UUID sourceMessageId,
		UUID sourceMessageRunId,
		UUID sourceClarificationId,
		UUID traceId,
		UUID parentRunId,
		int hopDepth,
		String idempotencyKey,
		String contextNote,
		boolean forceHumanOverride
	) {
		return evaluateAndScheduleWakeup(companyId, taskId, targetAgentId, reason, senderType, senderUserId,
			senderAgentId, sourceMessageId, sourceMessageRunId, sourceClarificationId, traceId, parentRunId,
			hopDepth, idempotencyKey, contextNote, forceHumanOverride, null);
	}

	@Transactional
	public WakeupOutcome evaluateAndScheduleWakeup(
		UUID companyId,
		UUID taskId,
		UUID targetAgentId,
		TaskWakeupReason reason,
		TaskActorType senderType,
		UUID senderUserId,
		UUID senderAgentId,
		UUID sourceMessageId,
		UUID sourceMessageRunId,
		UUID sourceClarificationId,
		UUID traceId,
		UUID parentRunId,
		int hopDepth,
		String idempotencyKey,
		String contextNote,
		boolean forceHumanOverride,
		String clarificationPayloadSha256
	) {
		if (idempotencyKey != null && !idempotencyKey.isBlank()) {
			var existingOpt = wakeups.findByIdempotencyKey(companyId, idempotencyKey);
			if (existingOpt.isPresent()) {
				TaskWakeupRequest existing = existingOpt.get();
				return new WakeupOutcome(existing, TaskWakeupPolicy.Decision.allow(existing.noProgressStreak()),
					existing.runId(), false, true);
			}
		}

		TaskRepository.Detail task = tasks.runtimeTask(companyId, taskId, senderUserId);
		AgentProfile agent = agents.runtimeAgent(companyId, targetAgentId);

		boolean isHuman = forceHumanOverride || senderType == TaskActorType.USER;
		if (isHuman) {
			wakeups.resetWakeState(companyId, taskId, targetAgentId);
		}
		TaskWakeupRepository.WakeState wakeState = wakeups.getWakeState(companyId, taskId, targetAgentId);

		Set<UUID> ancestors = new LinkedHashSet<>();
		if (!isHuman && reason != TaskWakeupReason.CLARIFICATION_ANSWERED
			&& (traceId != null || parentRunId != null)) {
			ancestors.addAll(wakeups.findTraceAncestorAgents(companyId, traceId, parentRunId));
		}

		var decision = policy.evaluate(new TaskWakeupPolicy.Input(
			task.summary().status(),
			task.summary().activeRunId(),
			targetAgentId,
			agent.settings().status(),
			senderType,
			senderAgentId,
			sourceMessageRunId,
			hopDepth,
			ancestors,
			wakeState.noProgressStreak(),
			forceHumanOverride
		));

		if (decision.kind() == TaskWakeupPolicy.DecisionKind.SUPPRESS) {
			TaskWakeupRequest suppressed = wakeups.recordOutcome(
				companyId, taskId, targetAgentId, reason, null,
				sourceMessageId, sourceClarificationId, traceId, parentRunId, hopDepth, clarificationPayloadSha256,
				TaskWakeupStatus.CANCELLED, wakeState.noProgressStreak(), decision.reasonCode(), null,
				contextNote, Instant.now());
			if ("DELEGATION_CYCLE_GUARD".equals(decision.reasonCode())
				|| "DELEGATION_HOP_LIMIT_REACHED".equals(decision.reasonCode())) {
				emitSystemTaskNote(companyId, task, sourceMessageId, sourceMessageRunId, hopDepth,
					"Skipped automatic wakeup for " + agent.settings().name() + " (" + decision.reasonCode() + ").");
			}
			return new WakeupOutcome(suppressed, decision, null, false, false);
		}

		if (decision.kind() == TaskWakeupPolicy.DecisionKind.THROTTLE) {
			Instant eligibleAt = Instant.now().plus(decision.backoff());
			wakeups.updateThrottleWindow(companyId, taskId, targetAgentId, eligibleAt, decision.effectiveStreak());
			var throttled = wakeups.enqueueOrCoalesceThrottled(
				companyId, taskId, targetAgentId, reason, idempotencyKey,
				sourceMessageId, sourceClarificationId, traceId, parentRunId, hopDepth,
				clarificationPayloadSha256, decision.effectiveStreak(), decision.reasonCode(), contextNote, eligibleAt);
			return new WakeupOutcome(throttled.request(), decision, null, throttled.coalesced(), throttled.deduplicated());
		}

		// Layer 2: Check if a queued run is already waiting on this task for this agent -> coalesce directly into it
		Optional<UUID> coalescedQueuedRun = runs.appendContextToQueuedTaskRun(
			companyId, taskId, targetAgentId, "New " + reason.name() + " Update", contextNote);
		if (coalescedQueuedRun.isPresent()) {
			TaskWakeupRequest req = wakeups.recordOutcome(
				companyId, taskId, targetAgentId, reason, idempotencyKey,
				sourceMessageId, sourceClarificationId, traceId, parentRunId, hopDepth, clarificationPayloadSha256,
				TaskWakeupStatus.COALESCED, 0, "COALESCED_INTO_QUEUED_RUN", coalescedQueuedRun.get(),
				contextNote, Instant.now());
			return new WakeupOutcome(req, decision, coalescedQueuedRun.get(), true, false);
		}

		// Layer 2: Enqueue or coalesce into single PENDING wakeup per (agent, task)
		var enqueue = wakeups.enqueueOrCoalescePending(
			companyId, taskId, targetAgentId, reason, idempotencyKey,
			sourceMessageId, sourceClarificationId, traceId, parentRunId, hopDepth, clarificationPayloadSha256,
			0, contextNote, Instant.now());
		if (enqueue.deduplicated()) {
			return new WakeupOutcome(enqueue.request(), decision, enqueue.request().runId(), false, true);
		}
		if (enqueue.coalesced()) {
			return new WakeupOutcome(enqueue.request(), decision, null, true, false);
		}

		// If no active run holds the task lock, dispatch immediately
		if (task.summary().activeRunId() == null) {
			UUID ownerForThread = senderUserId != null ? senderUserId
				: (task.responsibleUserId() != null ? task.responsibleUserId() : agent.responsibleUserId());
			UUID threadId = chat.findOrCreateTaskThread(companyId, ownerForThread, taskId,
				task.summary().issueKey() + " · " + task.summary().title(), List.of(targetAgentId)).thread().id();

			RunTrigger trigger = toRunTrigger(reason);
			try {
				TaskRun started = runs.startWakeupRun(
					ownerForThread, companyId, taskId, targetAgentId, threadId,
					sourceMessageId, parentRunId, traceId, hopDepth, trigger, contextNote);
				wakeups.markDispatched(enqueue.request().id(), started.id());
				streams.emitRunStarted(threadId, started.id(), parentRunId,
					traceId != null ? traceId : started.id(),
					targetAgentId, agent.settings().name(), hopDepth, started.status());
				audit.record(companyId, targetAgentId, started.id(), ownerForThread,
					AuditAction.TASK_WAKEUP_TRIGGERED, "TASK", taskId,
					"Triggered wakeup run (" + reason.name() + ")");
				TaskWakeupRequest refreshed = wakeups.findById(companyId, enqueue.request().id())
					.orElse(enqueue.request());
				return new WakeupOutcome(refreshed, decision, started.id(), false, false);
			} catch (ApiException ex) {
				if ("TASK_ALREADY_RUNNING".equals(ex.code())) {
					return new WakeupOutcome(enqueue.request(), decision, null, true, false);
				}
				wakeups.markCancelled(enqueue.request().id(), ex.code());
				return new WakeupOutcome(enqueue.request(),
					TaskWakeupPolicy.Decision.suppress(ex.code(), 0), null, false, false);
			}
		}

		return new WakeupOutcome(enqueue.request(), decision, null, false, false);
	}

	public TaskWakeupStatusSummary statusForTask(AuthenticatedUser user, UUID companyId, UUID taskId) {
		companies.requireOwner(user, companyId);
		TaskRepository.Detail task = tasks.get(user, companyId, taskId, false);
		return statusForTask(companyId, task);
	}

	public TaskWakeupStatusSummary statusForTask(UUID companyId, TaskRepository.Detail task) {
		UUID taskId = task.summary().id();
		UUID agentId = task.summary().assignedAgentId();
		if (agentId == null) {
			Optional<TaskWakeupRequest> latest = wakeups.latestForTask(companyId, taskId, null);
			if (latest.isEmpty()) {
				return new TaskWakeupStatusSummary(taskId, null, null, 0, false, null, null, null);
			}
			agentId = latest.get().agentId();
		}
		AgentProfile agent = agents.runtimeAgent(companyId, agentId);
		TaskWakeupRepository.WakeState state = wakeups.getWakeState(companyId, taskId, agentId);
		Optional<TaskWakeupRequest> latest = wakeups.latestForTask(companyId, taskId, agentId);
		boolean throttled = state.throttledUntil() != null && state.throttledUntil().isAfter(Instant.now());
		String suppressionReason = latest.map(TaskWakeupRequest::suppressionReason).orElse(null);
		return new TaskWakeupStatusSummary(
			taskId,
			agentId,
			agent.settings().name(),
			state.noProgressStreak(),
			throttled,
			throttled ? state.throttledUntil() : null,
			suppressionReason,
			latest.orElse(null)
		);
	}

	@Transactional
	public TaskRun wakeNow(AuthenticatedUser user, UUID companyId, UUID taskId, UUID explicitAgentId) {
		UUID actor = companies.requireOwner(user, companyId);
		TaskRepository.Detail task = tasks.get(user, companyId, taskId, false);
		UUID targetAgentId = explicitAgentId != null ? explicitAgentId : task.summary().assignedAgentId();
		if (targetAgentId == null) {
			throw ApiException.conflict("AGENT_REQUIRED", "Assign an agent before waking this task");
		}
		if (task.summary().assigneeType() == TaskAssigneeType.USER && explicitAgentId == null) {
			throw ApiException.conflict("TASK_ASSIGNED_TO_HUMAN",
				"Task is currently assigned to a human. Reassign to an active agent before waking.");
		}
		agents.get(user, companyId, targetAgentId);
		wakeups.resetWakeState(companyId, taskId, targetAgentId);

		var outcome = evaluateAndScheduleWakeup(
			companyId, taskId, targetAgentId, TaskWakeupReason.COMMENT,
			TaskActorType.USER, actor, null, null, null, null,
			null, null, 0, null, "Manual wake triggered by user.", true);

		if (outcome.triggeredRunId() != null) {
			return runs.get(user, companyId, outcome.triggeredRunId());
		}
		if (task.summary().activeRunId() != null) {
			return runs.get(user, companyId, task.summary().activeRunId());
		}
		throw ApiException.conflict("WAKEUP_NOT_DISPATCHED",
			TextUtils.defaultIfBlank(outcome.decision().reasonCode(), "Could not start wakeup run"));
	}

	@Transactional
	public void onTaskRunTerminal(UUID companyId, UUID taskId, UUID agentId, UUID runId, RunStatus terminalStatus) {
		if (companyId == null || taskId == null || agentId == null || runId == null) return;
		if (terminalStatus == RunStatus.CANCELLED) return;
		wakeups.evaluateRunProgressAndUpdateStreak(companyId, taskId, agentId, runId, terminalStatus);
	}

	public int dispatchDueWakeups(int limit) {
		int dispatched = 0;
		for (TaskWakeupRequest req : wakeups.dueWakeups(limit)) {
			if (dispatchSingleInIsolatedTx(req)) {
				dispatched++;
			}
		}
		return dispatched;
	}

	private boolean dispatchSingleInIsolatedTx(TaskWakeupRequest req) {
		PlatformTransactionManager tm = txManagerProvider == null ? null : txManagerProvider.getIfAvailable();
		if (tm == null) {
			return dispatchSingleAttempt(req);
		}
		TransactionTemplate reqNew = new TransactionTemplate(tm);
		reqNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		try {
			return Boolean.TRUE.equals(reqNew.execute(status -> dispatchSingleAttempt(req)));
		} catch (RuntimeException ex) {
			handleDispatchFailure(req, ex);
			return false;
		}
	}

	private boolean dispatchSingleAttempt(TaskWakeupRequest req) {
		try {
			if (companies.isEmergencyPaused(req.companyId())) return false;
			TaskRepository.Detail task = tasks.runtimeTask(req.companyId(), req.taskId(), null);
			if (task.summary().status() == TaskStatus.DONE || task.summary().status() == TaskStatus.CANCELLED) {
				wakeups.markCancelled(req.id(), "TERMINAL_TASK");
				return false;
			}
			if (task.summary().activeRunId() != null) return false;
			AgentProfile agent = agents.runtimeAgent(req.companyId(), req.agentId());
			if (agent.settings().status() != AgentStatus.ACTIVE) {
				wakeups.markCancelled(req.id(), "AGENT_NOT_ACTIVE");
				return false;
			}
			if (req.hopDepth() >= ChatPromptBuilder.MAX_HOP_DEPTH) {
				wakeups.markCancelled(req.id(), "DELEGATION_HOP_LIMIT_REACHED");
				return false;
			}
			if (req.traceId() != null || req.parentRunId() != null) {
				List<UUID> ancestors = wakeups.findTraceAncestorAgents(req.companyId(), req.traceId(), req.parentRunId());
				if (ancestors.contains(req.agentId())) {
					wakeups.markCancelled(req.id(), "DELEGATION_CYCLE_GUARD");
					return false;
				}
			}
			UUID owner = task.responsibleUserId() != null ? task.responsibleUserId() : agent.responsibleUserId();
			UUID threadId = chat.findOrCreateTaskThread(req.companyId(), owner, req.taskId(),
				task.summary().issueKey() + " · " + task.summary().title(), List.of(req.agentId())).thread().id();
			String mergedNotes = String.join("\n\n", req.contextNotes());
			TaskRun started = runs.startWakeupRun(
				owner, req.companyId(), req.taskId(), req.agentId(), threadId,
				req.sourceMessageId(), req.parentRunId(), req.traceId(), req.hopDepth(),
				toRunTrigger(req.wakeReason()), mergedNotes);
			wakeups.markDispatched(req.id(), started.id());
			if (req.sourceClarificationId() != null && clarificationServiceProvider != null) {
				TaskClarificationService clarService = clarificationServiceProvider.getIfAvailable();
				if (clarService != null) {
					String sha = TextUtils.isBlank(req.clarificationPayloadSha256())
						? CryptoUtils.sha256Hex(mergedNotes) : req.clarificationPayloadSha256();
					clarService.recordDeliveryFromWakeup(req.companyId(), req.sourceClarificationId(), started.id(), sha);
				}
			}
			streams.emitRunStarted(threadId, started.id(), req.parentRunId(),
				req.traceId() != null ? req.traceId() : started.id(),
				req.agentId(), agent.settings().name(), req.hopDepth(), started.status());
			audit.record(req.companyId(), req.agentId(), started.id(), owner,
				AuditAction.TASK_WAKEUP_TRIGGERED, "TASK", req.taskId(),
				"Dispatched due wakeup (" + req.wakeReason().name() + ")");
			return true;
		} catch (RuntimeException ex) {
			handleDispatchFailure(req, ex);
			return false;
		}
	}

	private void handleDispatchFailure(TaskWakeupRequest req, RuntimeException ex) {
		if (ex instanceof ApiException apiEx) {
			if ("TASK_ALREADY_RUNNING".equals(apiEx.code())) {
				return;
			}
			if (TERMINAL_WAKEUP_ERROR_CODES.contains(apiEx.code())) {
				wakeups.markCancelled(req.id(), apiEx.code());
				return;
			}
			wakeups.deferRetry(req.id(), Instant.now().plusSeconds(60), apiEx.code(), 3);
			return;
		}
		wakeups.deferRetry(req.id(), Instant.now().plusSeconds(60), ex.getClass().getSimpleName(), 3);
	}

	private void emitSystemTaskNote(UUID companyId, TaskRepository.Detail task, UUID replyToMessageId,
		UUID runId, int hopDepth, String body) {
		UUID owner = task.responsibleUserId();
		if (owner == null) return;
		var thread = chat.findOrCreateTaskThread(companyId, owner, task.summary().id(),
			task.summary().issueKey() + " · " + task.summary().title(), List.of()).thread();
		var msg = chat.appendSystemMessage(companyId, thread.id(), replyToMessageId, runId, hopDepth, body);
		streams.emitMessage(thread.id(), msg);
	}

	private static RunTrigger toRunTrigger(TaskWakeupReason reason) {
		return switch (reason) {
			case CLARIFICATION_ANSWERED -> RunTrigger.CLARIFICATION_ANSWERED;
			case BLOCKERS_RESOLVED -> RunTrigger.BLOCKERS_RESOLVED;
			case ALL_SUBTASKS_COMPLETED -> RunTrigger.ALL_SUBTASKS_COMPLETED;
			case CHANGES_REQUESTED -> RunTrigger.CHANGES_REQUESTED;
			case MENTION, COMMENT -> RunTrigger.COMMENT_WAKE;
			case ASSIGNED -> RunTrigger.ON_DEMAND;
		};
	}
}
