package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.ChatService;
import com.shiftwork.chat.ChatStreamService;
import com.shiftwork.common.security.CryptoUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.CompanyRepository;
import com.shiftwork.database.repository.TaskClarificationRepository;
import com.shiftwork.database.repository.TaskClarificationRepository.CreateClarification;
import com.shiftwork.database.repository.TaskClarificationRepository.EscalatedClarification;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswer;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswerResult;
import com.shiftwork.domain.TaskPhase2Models.ClarificationQuestion;
import com.shiftwork.domain.TaskPhase2Models.TaskClarification;
import com.shiftwork.domain.TaskPhase2Models.TaskClarificationDelivery;
import com.shiftwork.run.RunService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TaskClarificationService {

	private final TaskClarificationRepository clarifications;
	private final TaskService tasks;
	private final CompanyService companies;
	private final AgentService agents;
	private final ChatService chat;
	private final ChatStreamService streams;
	private final RunService runs;
	private final AuditService audit;
	private final ObjectProvider<TaskWakeupService> wakeupServiceProvider;
	private final TransactionTemplate txTemplate;

	TaskClarificationService(TaskClarificationRepository clarifications, TaskService tasks,
		CompanyService companies, AgentService agents, ChatService chat, ChatStreamService streams,
		RunService runs, AuditService audit, ObjectProvider<TaskWakeupService> wakeupServiceProvider) {
		this(clarifications, tasks, companies, agents, chat, streams, runs, audit, wakeupServiceProvider, null);
	}

	@Autowired
	TaskClarificationService(TaskClarificationRepository clarifications, TaskService tasks,
		CompanyService companies, AgentService agents, ChatService chat, ChatStreamService streams,
		RunService runs, AuditService audit, ObjectProvider<TaskWakeupService> wakeupServiceProvider,
		ObjectProvider<PlatformTransactionManager> txManagerProvider) {
		this.clarifications = clarifications;
		this.tasks = tasks;
		this.companies = companies;
		this.agents = agents;
		this.chat = chat;
		this.streams = streams;
		this.runs = runs;
		this.audit = audit;
		this.wakeupServiceProvider = wakeupServiceProvider;
		PlatformTransactionManager txManager = txManagerProvider == null ? null : txManagerProvider.getIfAvailable();
		this.txTemplate = txManager == null ? null : new TransactionTemplate(txManager);
	}

	public List<TaskClarification> list(AuthenticatedUser user, UUID companyId, UUID taskId,
		TaskClarificationStatus status) {
		tasks.get(user, companyId, taskId, false);
		return clarifications.listByTask(companyId, taskId, status);
	}

	public List<TaskClarification> listForPrompt(UUID companyId, UUID taskId) {
		return clarifications.listByTask(companyId, taskId, null);
	}

	public record CreateInput(
		String question,
		List<String> options,
		Boolean allowFreeText,
		TaskClarificationAddresseeType addresseeType,
		UUID addresseeUserId,
		UUID addresseeAgentId,
		TaskClarificationResolverPolicy resolverPolicy,
		UUID requestedByAgentId,
		UUID requestedByRunId,
		String nextAction,
		Boolean pauseActiveRun,
		Instant expiresAt
	) {}

	@Transactional
	public TaskClarification create(AuthenticatedUser user, UUID companyId, UUID taskId, CreateInput input) {
		UUID actorUserId = companies.requireOwner(user, companyId);
		TaskRepository.Detail task = tasks.get(user, companyId, taskId, false);
		return createInternal(user, actorUserId, companyId, task, input);
	}

	@Transactional
	public TaskClarification createInternal(AuthenticatedUser user, UUID ownerUserId, UUID companyId,
		TaskRepository.Detail task, CreateInput input) {
		if (input == null || TextUtils.isBlank(input.question())) {
			throw ApiException.invalid("INVALID_CLARIFICATION", "Clarification question cannot be blank");
		}
		if (input.options() != null && input.options().size() > 10) {
			throw ApiException.invalid("INVALID_CLARIFICATION", "At most 10 options are allowed");
		}
		TaskStatus currentStatus = task.summary().status();
		if (currentStatus == TaskStatus.DONE || currentStatus == TaskStatus.CANCELLED) {
			throw ApiException.conflict("TERMINAL_TASK", "Cannot request clarifications on a completed or cancelled task");
		}

		TaskClarificationAddresseeType addresseeType = input.addresseeType();
		if (addresseeType == null) {
			if (input.addresseeAgentId() != null) addresseeType = TaskClarificationAddresseeType.AGENT;
			else if (input.addresseeUserId() != null) addresseeType = TaskClarificationAddresseeType.USER;
			else addresseeType = TaskClarificationAddresseeType.USER;
		}
		UUID targetUserId = null;
		UUID targetAgentId = null;
		if (addresseeType == TaskClarificationAddresseeType.USER) {
			targetUserId = input.addresseeUserId() != null
				? input.addresseeUserId()
				: (task.responsibleUserId() != null ? task.responsibleUserId() : ownerUserId);
			if (targetUserId == null || !companies.isMember(companyId, targetUserId)) {
				throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Addressee user must be a company member");
			}
		} else if (addresseeType == TaskClarificationAddresseeType.AGENT) {
			targetAgentId = input.addresseeAgentId();
			if (targetAgentId == null) {
				throw ApiException.invalid("INVALID_CLARIFICATION", "addresseeAgentId is required for AGENT addressee");
			}
			AgentProfile addresseeAgent = agents.runtimeAgent(companyId, targetAgentId);
			if (addresseeAgent.settings().status() == AgentStatus.ARCHIVED) {
				throw ApiException.invalid("AGENT_ARCHIVED", "Cannot address a clarification to an archived agent");
			}
		}

		TaskClarificationResolverPolicy policy = input.resolverPolicy() != null
			? input.resolverPolicy() : TaskClarificationResolverPolicy.ANYONE;

		TaskActorType requesterType;
		UUID reqUserId;
		UUID reqAgentId;
		String reqLabel;
		if (input.requestedByAgentId() != null) {
			AgentProfile reqAgent = agents.runtimeAgent(companyId, input.requestedByAgentId());
			if (reqAgent.settings().status() != AgentStatus.ACTIVE) {
				throw ApiException.invalid("AGENT_NOT_ACTIVE", "Requesting agent must be ACTIVE");
			}
			if (input.requestedByRunId() != null) {
				TaskRun run = runs.findRuntimeRun(companyId, input.requestedByRunId())
					.orElseThrow(() -> ApiException.invalid("INVALID_RUN_CONTEXT", "requestedByRunId was not found in company"));
				if (!reqAgent.id().equals(run.agentId())) {
					throw ApiException.invalid("INVALID_RUN_CONTEXT", "requestedByRunId does not belong to requestedByAgentId");
				}
			}
			requesterType = TaskActorType.AGENT;
			reqUserId = null;
			reqAgentId = reqAgent.id();
			reqLabel = reqAgent.settings().name();
		} else {
			requesterType = TaskActorType.USER;
			reqUserId = ownerUserId;
			reqAgentId = null;
			reqLabel = user != null ? resolveMemberName(user, companyId, ownerUserId) : "Owner";
		}

		List<String> cleanOptions = input.options() == null ? List.of()
			: input.options().stream()
				.filter(o -> !TextUtils.isBlank(o))
				.map(o -> TextUtils.truncate(o.strip(), 200))
				.toList();
		boolean allowFreeText = input.allowFreeText() == null || input.allowFreeText();
		ClarificationQuestion question = new ClarificationQuestion(
			TextUtils.truncate(input.question().strip(), 2000), cleanOptions, allowFreeText);

		UUID effectiveOwner = ownerUserId != null ? ownerUserId : task.responsibleUserId();
		List<UUID> seedParticipants = targetAgentId != null ? List.of(targetAgentId)
			: (reqAgentId != null ? List.of(reqAgentId) : List.of());
		UUID threadId = chat.findOrCreateTaskThread(companyId, effectiveOwner, task.summary().id(),
			task.summary().issueKey() + " · " + task.summary().title(), seedParticipants).thread().id();

		String messageBody = formatClarificationQuestionMessage(question, addresseeType, policy);
		ChatMessage msg = requesterType == TaskActorType.AGENT
			? chat.appendAgentMessage(companyId, threadId, reqAgentId, null, input.requestedByRunId(), 0, messageBody, null)
			: chat.appendHumanMessageIdempotent(companyId, threadId, reqUserId, messageBody, null, null).message();
		streams.emitMessage(threadId, msg);

		boolean pauseActive = input.pauseActiveRun() == null || input.pauseActiveRun();
		TaskClarification created = clarifications.create(new CreateClarification(
			companyId,
			task.summary().id(),
			msg.id(),
			requesterType,
			reqUserId,
			reqAgentId,
			input.requestedByRunId(),
			reqLabel,
			addresseeType,
			targetUserId,
			targetAgentId,
			policy,
			question,
			TextUtils.truncate(TextUtils.stripToNull(input.nextAction()), 500),
			pauseActive,
			input.expiresAt()
		));

		streams.emitTaskClarification(threadId, created);
		audit.record(companyId, reqAgentId, input.requestedByRunId(), reqUserId,
			AuditAction.TASK_CLARIFICATION_REQUESTED, "TASK", task.summary().id(),
			"Requested clarification: " + TextUtils.truncate(question.question(), 120));

		// If the addressee is an agent on a task without waiting conflicts, notify or wake if configured
		if (addresseeType == TaskClarificationAddresseeType.AGENT && targetAgentId != null && wakeupServiceProvider != null) {
			TaskWakeupService wakeupService = wakeupServiceProvider.getIfAvailable();
			if (wakeupService != null) {
				wakeupService.evaluateAndScheduleWakeup(
					companyId, task.summary().id(), targetAgentId, TaskWakeupReason.MENTION,
					requesterType, reqUserId, reqAgentId, msg.id(), input.requestedByRunId(), created.id(),
					null, input.requestedByRunId(), 0,
					"clarification-ask:" + created.id(),
					"Clarification addressed to you: " + question.question(), false);
			}
		}

		return created;
	}

	public ClarificationAnswerResult answer(AuthenticatedUser user, UUID companyId, UUID taskId,
		UUID clarificationId, ClarificationAnswer answer, UUID actingAgentId) {
		ClarificationAnswerResult result = runInTransaction(() -> {
			UUID actorUserId = companies.requireOwner(user, companyId);
			TaskRepository.Detail taskBefore = tasks.get(user, companyId, taskId, false);
			return answerInternal(user, actorUserId, companyId, taskBefore, clarificationId, answer, actingAgentId, null);
		});
		return hydrateAfterCommit(companyId, clarificationId, result);
	}

	public ClarificationAnswerResult answerFromAgent(UUID ownerUserId, UUID companyId, UUID agentId, UUID runId,
		UUID taskId, UUID clarificationId, ClarificationAnswer answer) {
		ClarificationAnswerResult result = runInTransaction(() -> {
			TaskRepository.Detail taskBefore = tasks.runtimeTask(companyId, taskId, null);
			return answerInternal(null, ownerUserId, companyId, taskBefore, clarificationId, answer, agentId, runId);
		});
		return hydrateAfterCommit(companyId, clarificationId, result);
	}

	private <T> T runInTransaction(java.util.function.Supplier<T> work) {
		if (txTemplate == null) {
			return work.get();
		}
		return txTemplate.execute(status -> work.get());
	}

	private ClarificationAnswerResult hydrateAfterCommit(
		UUID companyId, UUID clarificationId, ClarificationAnswerResult result) {
		if (result == null || result.delivery() != null) {
			return result;
		}
		List<TaskClarificationDelivery> deliveries = clarifications.listDeliveries(clarificationId);
		if (deliveries.isEmpty()) {
			return result;
		}
		TaskClarificationDelivery latest = deliveries.get(deliveries.size() - 1);
		TaskClarification hydrated = clarifications.find(companyId, clarificationId, false).orElse(result.clarification());
		return new ClarificationAnswerResult(hydrated, latest, latest.runId(), result.taskUnblocked());
	}

	private ClarificationAnswerResult answerInternal(AuthenticatedUser user, UUID actorUserId, UUID companyId,
		TaskRepository.Detail taskBefore, UUID clarificationId, ClarificationAnswer answer,
		UUID actingAgentId, UUID actingRunId) {
		UUID taskId = taskBefore.summary().id();
		TaskClarification existing = clarifications.find(companyId, clarificationId, true)
			.filter(c -> taskId.equals(c.taskId()))
			.orElseThrow(ApiException::notFound);

		if (existing.status() != TaskClarificationStatus.PENDING) {
			throw ApiException.conflict("CLARIFICATION_ALREADY_RESOLVED",
				"Clarification is already " + existing.status().name());
		}
		if (answer == null || (TextUtils.isBlank(answer.answerText()) && TextUtils.isBlank(answer.selectedOption()))) {
			throw ApiException.invalid("INVALID_ANSWER", "Clarification answer requires answerText or selectedOption");
		}
		if (!TextUtils.isBlank(answer.selectedOption())
			&& existing.questionPayload().options() != null
			&& !existing.questionPayload().options().isEmpty()
			&& !existing.questionPayload().options().contains(answer.selectedOption())) {
			throw ApiException.invalid("INVALID_OPTION", "Selected option is not among clarification choices");
		}
		if (TextUtils.isBlank(answer.selectedOption()) && !existing.questionPayload().allowFreeText()) {
			throw ApiException.invalid("OPTION_REQUIRED", "Free-text answers are disabled for this clarification");
		}

		TaskActorType resolverType;
		UUID resolvedByUserId = null;
		UUID resolvedByAgentId = null;
		String resolvedByLabel;

		if (actingAgentId != null) {
			AgentProfile agent = agents.runtimeAgent(companyId, actingAgentId);
			if (agent.settings().status() != AgentStatus.ACTIVE) {
				throw ApiException.invalid("AGENT_NOT_ACTIVE", "Acting agent must be ACTIVE");
			}
			enforceResolverPolicyForAgent(existing, actingAgentId);
			resolverType = TaskActorType.AGENT;
			resolvedByAgentId = actingAgentId;
			resolvedByLabel = agent.settings().name();
		} else {
			enforceResolverPolicyForHuman(existing, actorUserId);
			resolverType = TaskActorType.USER;
			resolvedByUserId = actorUserId;
			resolvedByLabel = resolveMemberName(user, companyId, actorUserId);
		}

		TaskClarification answered = clarifications.answer(
			companyId, clarificationId, answer, resolverType, resolvedByUserId, resolvedByAgentId, resolvedByLabel);
		TaskRepository.Detail taskAfter = tasks.runtimeTask(companyId, taskId, actorUserId);
		boolean unblocked = taskBefore.summary().status() == TaskStatus.BLOCKED
			&& taskAfter.summary().status() != TaskStatus.BLOCKED;

		UUID threadOwner = taskAfter.responsibleUserId() != null ? taskAfter.responsibleUserId() : actorUserId;
		UUID threadId = chat.findOrCreateTaskThread(companyId, threadOwner, taskId,
			taskAfter.summary().issueKey() + " · " + taskAfter.summary().title(), List.of()).thread().id();

		String formattedAnswer = !TextUtils.isBlank(answer.selectedOption())
			? (!TextUtils.isBlank(answer.answerText())
				? answer.selectedOption() + " (" + answer.answerText().strip() + ")"
				: answer.selectedOption())
			: answer.answerText().strip();

		String msgText = "Clarification answered: " + formattedAnswer;
		ChatMessage replyMsg = resolverType == TaskActorType.AGENT
			? chat.appendAgentMessage(companyId, threadId, resolvedByAgentId, existing.chatMessageId(), actingRunId, 0, msgText, null)
			: chat.appendHumanMessageIdempotent(companyId, threadId, actorUserId, msgText, existing.chatMessageId(), null).message();
		streams.emitMessage(threadId, replyMsg);
		streams.emitTaskClarification(threadId, answered);

		audit.record(companyId, resolvedByAgentId, actingRunId, resolvedByUserId,
			AuditAction.TASK_CLARIFICATION_ANSWERED, "TASK", taskId,
			"Answered clarification: " + TextUtils.truncate(formattedAnswer, 120));

		// Deliver answer via 3-mode resume (STEERED -> COALESCED -> WAKE_FALLBACK)
		TaskClarificationDelivery delivery = null;
		UUID triggeredRunId = null;

		UUID resumeAgentId = existing.requestedByAgentId() != null
			? existing.requestedByAgentId()
			: taskAfter.summary().assignedAgentId();
		boolean taskCanResume = taskAfter.summary().status() != TaskStatus.BLOCKED
			&& taskAfter.summary().status() != TaskStatus.DONE
			&& taskAfter.summary().status() != TaskStatus.CANCELLED;

		if (resumeAgentId != null && taskCanResume) {
			String deliveryPayload = "Clarification answered by " + resolvedByLabel + "\n"
				+ "Question: " + existing.questionPayload().question() + "\n"
				+ "Answer: " + formattedAnswer;
			String payloadSha256 = CryptoUtils.sha256Hex(deliveryPayload);

			Optional<TaskRunRepository.ActiveTaskRunInfo> activeOpt = runs.findActiveRunForTask(companyId, taskId);
			TaskClarificationDeliveryMode mode = null;

			if (activeOpt.isPresent() && resumeAgentId.equals(activeOpt.get().agentId())) {
				var active = activeOpt.get();
				if (active.status() == RunStatus.RUNNING && runs.steerActiveRun(active.runId(), deliveryPayload)) {
					mode = TaskClarificationDeliveryMode.STEERED;
					triggeredRunId = active.runId();
				} else if ((active.status() == RunStatus.QUEUED
					|| active.status() == RunStatus.AWAITING_LOCAL_RUNNER
					|| active.status() == RunStatus.QUEUED_NO_CONNECTION
					|| active.status() == RunStatus.AWAITING_MANUAL)
					&& runs.appendContextToQueuedTaskRun(companyId, taskId, resumeAgentId,
						"Clarification Answered", deliveryPayload).isPresent()) {
					mode = TaskClarificationDeliveryMode.COALESCED;
					triggeredRunId = active.runId();
				}
			}

			if (mode == null && wakeupServiceProvider != null) {
				TaskWakeupService wakeupService = wakeupServiceProvider.getIfAvailable();
				if (wakeupService != null) {
					var outcome = wakeupService.evaluateAndScheduleWakeup(
						companyId, taskId, resumeAgentId, TaskWakeupReason.CLARIFICATION_ANSWERED,
						resolverType, resolvedByUserId, resolvedByAgentId,
						replyMsg.id(), actingRunId, clarificationId,
						null, actingRunId, 0,
						"clarification-answer:" + clarificationId + ":" + payloadSha256,
						deliveryPayload, resolverType == TaskActorType.USER, payloadSha256);
					triggeredRunId = outcome.triggeredRunId();
					if (triggeredRunId != null) {
						mode = outcome.coalesced()
							? TaskClarificationDeliveryMode.COALESCED
							: TaskClarificationDeliveryMode.WAKE_FALLBACK;
					}
				}
			}

			if (mode != null && triggeredRunId != null) {
				delivery = clarifications.recordDelivery(companyId, clarificationId, triggeredRunId, mode, payloadSha256)
					.orElse(null);
			}
		}

		TaskClarification hydrated = delivery != null
			? clarifications.find(companyId, clarificationId, false).orElse(answered)
			: answered;
		return new ClarificationAnswerResult(hydrated, delivery, triggeredRunId, unblocked);
	}

	@Transactional
	public void recordDeliveryFromWakeup(UUID companyId, UUID clarificationId, UUID runId, String payloadSha256) {
		if (companyId == null || clarificationId == null || runId == null || TextUtils.isBlank(payloadSha256)) return;
		clarifications.recordDelivery(companyId, clarificationId, runId,
			TaskClarificationDeliveryMode.WAKE_FALLBACK, payloadSha256);
	}

	@Transactional
	public TaskClarification dismiss(AuthenticatedUser user, UUID companyId, UUID taskId, UUID clarificationId) {
		UUID actorUserId = companies.requireOwner(user, companyId);
		tasks.get(user, companyId, taskId, false);
		TaskClarification existing = clarifications.find(companyId, clarificationId, true)
			.filter(c -> taskId.equals(c.taskId()))
			.orElseThrow(ApiException::notFound);
		if (existing.status() != TaskClarificationStatus.PENDING) {
			throw ApiException.conflict("CLARIFICATION_ALREADY_RESOLVED",
				"Clarification is already " + existing.status().name());
		}
		String label = resolveMemberName(user, companyId, actorUserId);
		TaskClarification dismissed = clarifications.dismiss(
			companyId, clarificationId, TaskActorType.USER, actorUserId, null, label)
			.orElseThrow(ApiException::notFound);

		chat.findTaskThread(companyId, taskId)
			.ifPresent(thread -> streams.emitTaskClarification(thread.id(), dismissed));
		audit.record(companyId, null, null, actorUserId,
			AuditAction.TASK_CLARIFICATION_DISMISSED, "TASK", taskId,
			"Dismissed clarification " + clarificationId);
		return dismissed;
	}

	@Transactional
	public TaskRepository.Detail blockTask(AuthenticatedUser user, UUID companyId, UUID taskId,
		TaskWaitingOnType waitingOnType, UUID waitingOnUserId, UUID waitingOnAgentId,
		TaskBlockedReason blockedReason, String nextAction) {
		return tasks.blockTask(user, companyId, taskId, waitingOnType, waitingOnUserId, waitingOnAgentId,
			blockedReason, nextAction);
	}

	@Transactional
	public TaskRepository.Detail unblockTask(AuthenticatedUser user, UUID companyId, UUID taskId,
		TaskStatus targetStatus) {
		UUID actorUserId = companies.requireOwner(user, companyId);
		TaskRepository.Detail saved = tasks.unblockTask(user, companyId, taskId, targetStatus);
		if (saved.summary().assignedAgentId() != null && wakeupServiceProvider != null) {
			TaskWakeupService wakeupService = wakeupServiceProvider.getIfAvailable();
			if (wakeupService != null) {
				wakeupService.evaluateAndScheduleWakeup(
					companyId, taskId, saved.summary().assignedAgentId(), TaskWakeupReason.BLOCKERS_RESOLVED,
					TaskActorType.USER, actorUserId, null, null, null, null,
					null, null, 0, null,
					"Task unblocked by user; blockers resolved.", true);
			}
		}
		return saved;
	}

	@Transactional
	public int escalateForUnavailableAgent(UUID companyId, UUID unavailableAgentId, String reason) {
		List<EscalatedClarification> escalated = clarifications.escalateAgentClarifications(
			companyId, unavailableAgentId, reason);
		for (EscalatedClarification item : escalated) {
			TaskClarification clar = item.clarification();
			TaskRepository.Detail task = tasks.runtimeTask(companyId, clar.taskId(), null);
			UUID owner = task.responsibleUserId();
			if (owner != null) {
				UUID threadId = chat.findOrCreateTaskThread(companyId, owner, clar.taskId(),
					task.summary().issueKey() + " · " + task.summary().title(),
					item.targetAgentId() != null ? List.of(item.targetAgentId()) : List.of()).thread().id();
				String note = "Auto-escalated clarification (" + reason + ") -> now waiting on " + item.targetLabel()
					+ (item.targetType() == TaskClarificationAddresseeType.USER ? " (HUMAN_ONLY)." : ".");
				ChatMessage sysMsg = chat.appendSystemMessage(companyId, threadId, clar.chatMessageId(), null, 0, note);
				streams.emitMessage(threadId, sysMsg);
				streams.emitTaskClarification(threadId, clar);
				if (item.targetType() == TaskClarificationAddresseeType.AGENT
					&& item.targetAgentId() != null
					&& wakeupServiceProvider != null) {
					TaskWakeupService wakeupService = wakeupServiceProvider.getIfAvailable();
					if (wakeupService != null) {
						wakeupService.evaluateAndScheduleWakeup(
							companyId, clar.taskId(), item.targetAgentId(), TaskWakeupReason.MENTION,
							TaskActorType.SYSTEM, null, null, sysMsg.id(), null, clar.id(),
							null, null, 0, "clarification-escalation:" + clar.id(), note, false);
					}
				}
			}
			audit.record(companyId, item.targetAgentId(), null, item.targetUserId(),
				AuditAction.TASK_CLARIFICATION_ESCALATED, "TASK", clar.taskId(),
				"Escalated clarification " + clar.id() + " from unavailable agent " + unavailableAgentId);
		}
		return escalated.size();
	}

	@Transactional
	public int escalatePendingUnavailableAgents(int limit) {
		int total = 0;
		for (UUID agentId : clarifications.findUnavailableAgentsWithPendingClarifications(limit)) {
			UUID companyId = agents.companyForAgent(agentId);
			if (companyId != null) {
				total += escalateForUnavailableAgent(companyId, agentId, "Addressee agent unavailable");
			}
		}
		return total;
	}

	private void enforceResolverPolicyForHuman(TaskClarification existing, UUID actorUserId) {
		switch (existing.resolverPolicy()) {
			case ANYONE, HUMAN_ONLY -> {}
			case NOT_CREATOR -> {
				if (existing.requestedByType() == TaskActorType.USER && actorUserId.equals(existing.requestedByUserId())) {
					throw new ApiException(HttpStatus.FORBIDDEN, "CLARIFICATION_SELF_RESOLVE_FORBIDDEN",
						"The clarification requester cannot resolve their own clarification");
				}
			}
		}
	}

	private void enforceResolverPolicyForAgent(TaskClarification existing, UUID actingAgentId) {
		switch (existing.resolverPolicy()) {
			case HUMAN_ONLY -> throw new ApiException(HttpStatus.FORBIDDEN, "CLARIFICATION_HUMAN_ONLY",
				"Only a human company member can resolve this clarification");
			case NOT_CREATOR -> {
				if (existing.requestedByType() == TaskActorType.AGENT
					&& actingAgentId.equals(existing.requestedByAgentId())) {
					throw new ApiException(HttpStatus.FORBIDDEN, "CLARIFICATION_SELF_RESOLVE_FORBIDDEN",
						"An agent cannot resolve its own clarification");
				}
			}
			case ANYONE -> {}
		}
	}

	private String resolveMemberName(AuthenticatedUser user, UUID companyId, UUID userId) {
		try {
			for (CompanyRepository.CompanyMember m : companies.listMembers(user, companyId)) {
				if (userId.equals(m.userId())) {
					return TextUtils.defaultIfBlank(m.displayName(), TextUtils.defaultIfBlank(m.email(), "Owner"));
				}
			}
		} catch (RuntimeException ignored) {
		}
		return "Owner";
	}

	private static String formatClarificationQuestionMessage(ClarificationQuestion q,
		TaskClarificationAddresseeType addresseeType, TaskClarificationResolverPolicy policy) {
		StringBuilder sb = new StringBuilder("[Clarification Needed] ").append(q.question());
		if (!q.options().isEmpty()) {
			sb.append("\nOptions: ").append(String.join(" | ", q.options()));
		}
		if (policy == TaskClarificationResolverPolicy.HUMAN_ONLY) {
			sb.append("\n(Human resolution required)");
		} else if (addresseeType == TaskClarificationAddresseeType.ANY_HUMAN) {
			sb.append("\n(Waiting on any human team member)");
		}
		return sb.toString();
	}
}
