package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskReviewRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.TaskActivityChange;
import com.shiftwork.domain.TaskModels.TaskParticipant;
import com.shiftwork.domain.TaskPhase4Models.PendingReviewerSummary;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewStatusView;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.run.RunService;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Manages contract-bound Multi-Reviewer Sign-Off decisions ({@code APPROVED} / {@code CHANGES_REQUESTED}),
 * staleness detection across {@code contractVersion} edits, {@code NOT_AUTHOR} / {@code HUMAN_REQUIRED} checks,
 * and {@code DONE} transition gating ({@code 422 REVIEW_REQUIRED}).
 */
@Service
public class TaskReviewService {

	private final TaskReviewRepository reviews;
	private final CompanyService companies;
	private final AgentService agents;
	private final ObjectProvider<TaskService> taskServiceProvider;
	private final ObjectProvider<TaskBlackboardService> blackboardProvider;
	private final ObjectProvider<TaskWakeupService> wakeupProvider;
	private final ObjectProvider<TaskWorkProductService> workProductProvider;
	private final ObjectProvider<RunService> runServiceProvider;
	private final AuditService audit;

	@Autowired
	TaskReviewService(
		TaskReviewRepository reviews,
		CompanyService companies,
		AgentService agents,
		ObjectProvider<TaskService> taskServiceProvider,
		ObjectProvider<TaskBlackboardService> blackboardProvider,
		ObjectProvider<TaskWakeupService> wakeupProvider,
		ObjectProvider<TaskWorkProductService> workProductProvider,
		ObjectProvider<RunService> runServiceProvider,
		AuditService audit
	) {
		this.reviews = reviews;
		this.companies = companies;
		this.agents = agents;
		this.taskServiceProvider = taskServiceProvider;
		this.blackboardProvider = blackboardProvider;
		this.wakeupProvider = wakeupProvider;
		this.workProductProvider = workProductProvider;
		this.runServiceProvider = runServiceProvider;
		this.audit = audit;
	}

	TaskReviewService(
		TaskReviewRepository reviews,
		CompanyService companies,
		AgentService agents,
		ObjectProvider<TaskService> taskServiceProvider,
		ObjectProvider<TaskBlackboardService> blackboardProvider,
		ObjectProvider<TaskWakeupService> wakeupProvider,
		ObjectProvider<TaskWorkProductService> workProductProvider,
		AuditService audit
	) {
		this(reviews, companies, agents, taskServiceProvider, blackboardProvider, wakeupProvider, workProductProvider, null, audit);
	}

	public List<TaskReviewDecision> list(AuthenticatedUser user, UUID companyId, UUID taskId) {
		Detail task = taskServiceProvider.getObject().get(user, companyId, taskId, false);
		return reviews.listByTask(companyId, taskId, task.summary().contractVersion());
	}

	public TaskReviewStatusView summary(AuthenticatedUser user, UUID companyId, UUID taskId) {
		Detail task = taskServiceProvider.getObject().get(user, companyId, taskId, false);
		return evaluatePolicy(companyId, task, task.summary().reviewPolicy());
	}

	@Transactional
	public TaskReviewDecision submitHumanDecision(
		AuthenticatedUser user,
		UUID companyId,
		UUID taskId,
		TaskReviewOutcome outcome,
		String note,
		UUID runId,
		UUID workProductId,
		UUID actingAgentId
	) {
		UUID actorUserId = companies.requireOwner(user, companyId);
		if (actingAgentId != null) {
			AgentProfile agent = agents.get(user, companyId, actingAgentId);
			if (agent.settings().status() != AgentStatus.ACTIVE) {
				throw ApiException.invalid("AGENT_NOT_ACTIVE", "Acting agent must be ACTIVE");
			}
			if (runId != null && runServiceProvider != null) {
				RunService runService = runServiceProvider.getIfAvailable();
				if (runService != null) {
					TaskRun run = runService.findRuntimeRun(companyId, runId)
						.orElseThrow(() -> ApiException.invalid("INVALID_RUN_CONTEXT", "Run was not found in company"));
					if (!actingAgentId.equals(run.agentId())) {
						throw ApiException.invalid("INVALID_RUN_CONTEXT", "Run does not belong to actingAgentId");
					}
				}
			}
			return submitDecisionInternal(
				companyId, taskId, outcome, note, null, runId, workProductId,
				TaskParticipantType.AGENT, null, actingAgentId, agent.settings().name(), null);
		}
		String userLabel = !TextUtils.isBlank(user.displayName()) ? user.displayName().strip()
			: (!TextUtils.isBlank(user.email()) ? user.email().strip() : "Owner");
		return submitDecisionInternal(
			companyId, taskId, outcome, note, runId, null, workProductId,
			TaskParticipantType.USER, actorUserId, null, userLabel, actorUserId);
	}

	@Transactional
	public TaskReviewDecision submitAgentDecision(
		UUID companyId,
		UUID agentId,
		UUID runId,
		UUID taskId,
		TaskReviewOutcome outcome,
		String note,
		UUID workProductId
	) {
		AgentProfile agent = agents.runtimeAgent(companyId, agentId);
		return submitDecisionInternal(
			companyId, taskId, outcome, note, null, runId, workProductId,
			TaskParticipantType.AGENT, null, agentId, agent.settings().name(), null);
	}

	private TaskReviewDecision submitDecisionInternal(
		UUID companyId,
		UUID taskId,
		TaskReviewOutcome outcome,
		String note,
		UUID targetWorkRunId,
		UUID reviewerSessionRunId,
		UUID workProductId,
		TaskParticipantType reviewerType,
		UUID reviewerUserId,
		UUID reviewerAgentId,
		String reviewerLabel,
		UUID viewerUserId
	) {
		if (outcome == null) {
			throw ApiException.invalid("INVALID_REVIEW_OUTCOME", "Review outcome (APPROVED or CHANGES_REQUESTED) is required");
		}
		TaskService tasks = taskServiceProvider.getObject();
		Detail task = tasks.runtimeTask(companyId, taskId, viewerUserId);
		TaskReviewPolicy policy = task.summary().reviewPolicy();
		int contractVersion = task.summary().contractVersion();
		String cleanNote = TextUtils.stripToNull(note);

		TaskWorkProductService wpCheckService = workProductProvider == null ? null : workProductProvider.getIfAvailable();
		List<TaskWorkProduct> taskWorkProducts = (wpCheckService != null && (workProductId != null || targetWorkRunId != null || outcome == TaskReviewOutcome.APPROVED))
			? wpCheckService.listRuntime(companyId, taskId)
			: List.of();
		UUID workProductRunId = null;
		if (workProductId != null) {
			workProductRunId = taskWorkProducts.stream()
				.filter(wp -> workProductId.equals(wp.id()))
				.map(TaskWorkProduct::runId)
				.filter(java.util.Objects::nonNull)
				.findFirst()
				.orElse(null);
		}
		UUID effectiveRunId = targetWorkRunId != null ? targetWorkRunId
			: (workProductRunId != null ? workProductRunId
				: (task.latestReportRunId() != null ? task.latestReportRunId() : task.latestRunId()));
		UUID activityRunId = reviewerSessionRunId != null ? reviewerSessionRunId : effectiveRunId;

		// Enforce HUMAN_REQUIRED and NOT_AUTHOR rules on APPROVED decisions
		if (outcome == TaskReviewOutcome.APPROVED) {
			if (policy == TaskReviewPolicy.HUMAN_REQUIRED && reviewerType != TaskParticipantType.USER) {
				throw new ApiException(HttpStatus.FORBIDDEN, "HUMAN_REVIEW_REQUIRED",
					"Review policy HUMAN_REQUIRED requires a human reviewer to approve.");
			}
			if (policy != TaskReviewPolicy.NONE && reviewerType == TaskParticipantType.AGENT && reviewerAgentId != null) {
				boolean isTaskAuthorAgent = reviewerAgentId.equals(task.createdByAgentId());
				boolean isTaskAssigneeAgent = reviewerAgentId.equals(task.summary().assignedAgentId());
				boolean isExecutingRunAgent = false;
				if (effectiveRunId != null && runServiceProvider != null) {
					RunService runService = runServiceProvider.getIfAvailable();
					if (runService != null) {
						isExecutingRunAgent = runService.findRuntimeRun(companyId, effectiveRunId)
							.map(r -> reviewerAgentId.equals(r.agentId()))
							.orElse(false);
					}
				}
				boolean isWorkProductAuthor = false;
				if (workProductId != null || effectiveRunId != null) {
					for (TaskWorkProduct wp : taskWorkProducts) {
						boolean relevant = (workProductId != null && workProductId.equals(wp.id()))
							|| (effectiveRunId != null && effectiveRunId.equals(wp.runId()));
						if (relevant && reviewerAgentId.equals(wp.createdByAgentId())) {
							isWorkProductAuthor = true;
							break;
						}
					}
				}
				if (isTaskAuthorAgent || isTaskAssigneeAgent || isExecutingRunAgent || isWorkProductAuthor) {
					throw new ApiException(HttpStatus.FORBIDDEN, "SELF_REVIEW_FORBIDDEN",
						"An agent cannot approve its own work under review policy " + policy.name());
				}
			}
		}

		TaskReviewDecision saved = reviews.recordDecision(
			companyId, taskId, effectiveRunId, workProductId, contractVersion,
			reviewerType, reviewerUserId, reviewerAgentId,
			TextUtils.defaultIfBlank(reviewerLabel, reviewerType == TaskParticipantType.USER ? "Owner" : "Reviewer"),
			outcome, cleanNote);

		TaskActivityActorType activityActor = reviewerType == TaskParticipantType.USER
			? TaskActivityActorType.USER : TaskActivityActorType.AGENT;
		String actionCode = outcome == TaskReviewOutcome.APPROVED
			? AuditAction.TASK_REVIEW_APPROVED : AuditAction.TASK_CHANGES_REQUESTED;
		String summaryText = outcome == TaskReviewOutcome.APPROVED
			? saved.reviewerLabel() + " approved Contract v" + contractVersion
			: saved.reviewerLabel() + " requested changes on Contract v" + contractVersion;
		tasks.recordCustomActivity(companyId, taskId, activityActor, reviewerUserId, reviewerAgentId, activityRunId,
			actionCode, TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("reviewDecision", null, outcome.name(),
				"v" + contractVersion, saved.reviewerLabel() + ": " + outcome.name())),
			summaryText,
			buildDecisionMetadata(saved, cleanNote));

		audit.record(companyId, reviewerAgentId, activityRunId, reviewerUserId, actionCode, "TASK", taskId, summaryText);

		TaskWorkProductService wpService = workProductProvider == null ? null : workProductProvider.getIfAvailable();
		if (wpService != null && effectiveRunId != null) {
			if (outcome == TaskReviewOutcome.CHANGES_REQUESTED) {
				wpService.updateStatusForRun(companyId, taskId, effectiveRunId, TaskWorkProductStatus.CHANGES_REQUESTED);
			} else if (outcome == TaskReviewOutcome.APPROVED) {
				Detail refreshedTask = tasks.runtimeTask(companyId, taskId, viewerUserId);
				if (evaluatePolicy(companyId, refreshedTask, policy).satisfied()) {
					wpService.updateStatusForRun(companyId, taskId, effectiveRunId, TaskWorkProductStatus.APPROVED);
				}
			}
		}

		if (outcome == TaskReviewOutcome.CHANGES_REQUESTED && task.summary().status() == TaskStatus.IN_REVIEW) {
			tasks.returnTaskFromReviewOnChangesRequested(companyId, taskId, activityActor,
				reviewerUserId, reviewerAgentId, saved.reviewerLabel());
		}

		TaskBlackboardService blackboard = blackboardProvider == null ? null : blackboardProvider.getIfAvailable();
		TaskWakeupService wakeups = wakeupProvider == null ? null : wakeupProvider.getIfAvailable();
		afterCommit(() -> {
			if (blackboard != null) {
				String commentBody = outcome == TaskReviewOutcome.APPROVED
					? "**Approved** against Contract v" + contractVersion + (cleanNote != null ? "\n\n" + cleanNote : "")
					: "**Changes Requested** against Contract v" + contractVersion + (cleanNote != null ? "\n\n" + cleanNote : "");
				try {
					if (reviewerType == TaskParticipantType.USER && reviewerUserId != null) {
						blackboard.postSystemOrActorTaskNote(companyId, taskId, TaskActorType.USER,
							reviewerUserId, null, effectiveRunId, commentBody);
					} else {
						blackboard.postSystemOrActorTaskNote(companyId, taskId, TaskActorType.AGENT,
							null, reviewerAgentId, effectiveRunId, commentBody);
					}
				} catch (RuntimeException ignored) {}
			}
			if (outcome == TaskReviewOutcome.CHANGES_REQUESTED && wakeups != null
				&& task.summary().assigneeType() == TaskAssigneeType.AGENT
				&& task.summary().assignedAgentId() != null) {
				boolean humanSubmitted = reviewerType == TaskParticipantType.USER;
				String wakeNote = "Changes requested on Contract v" + contractVersion + " by " + saved.reviewerLabel()
					+ (cleanNote != null ? ": " + cleanNote : "");
				try {
					wakeups.evaluateAndScheduleWakeup(
						companyId,
						taskId,
						task.summary().assignedAgentId(),
						TaskWakeupReason.CHANGES_REQUESTED,
						reviewerType == TaskParticipantType.USER ? TaskActorType.USER : TaskActorType.AGENT,
						reviewerUserId,
						reviewerAgentId,
						null,
						effectiveRunId,
						null,
						null,
						null,
						0,
						"changes-requested:" + saved.id(),
						wakeNote,
						humanSubmitted);
				} catch (RuntimeException ignored) {}
			}
		});
		return saved;
	}

	private static void afterCommit(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					action.run();
				}
			});
		} else {
			action.run();
		}
	}

	public void assertPolicyAllowsCreateAsDone(TaskReviewPolicy policy, UUID responsibleUserId) {
		TaskReviewPolicy effectivePolicy = policy == null ? TaskReviewPolicy.NONE : policy;
		if (effectivePolicy == TaskReviewPolicy.NONE) {
			return;
		}
		List<PendingReviewerSummary> pending = List.of(new PendingReviewerSummary(
			TaskParticipantType.USER,
			responsibleUserId,
			null,
			effectivePolicy == TaskReviewPolicy.HUMAN_REQUIRED ? "Human Reviewer" : "Reviewer",
			"PENDING",
			"Cannot create task directly in DONE before required sign-off (" + effectivePolicy.name() + ")"
		));
		throw new ApiException(
			HttpStatus.UNPROCESSABLE_CONTENT,
			"REVIEW_REQUIRED",
			"Required review sign-off for Contract v1 is incomplete or stale (" + effectivePolicy.name() + ")",
			Map.of(
				"reviewPolicy", effectivePolicy.name(),
				"contractVersion", 1,
				"pendingReviewers", pending
			)
		);
	}

	public void assertReadyForDone(UUID companyId, Detail task, TaskReviewPolicy policy) {
		assertReadyForDone(companyId, task, policy, task.summary().contractVersion());
	}

	public void assertReadyForDone(UUID companyId, Detail task, TaskReviewPolicy policy, int effectiveContractVersion) {
		TaskReviewPolicy effectivePolicy = policy == null ? TaskReviewPolicy.NONE : policy;
		if (effectivePolicy == TaskReviewPolicy.NONE) {
			return;
		}
		TaskReviewStatusView view = evaluatePolicy(companyId, task, effectivePolicy, effectiveContractVersion);
		if (!view.satisfied()) {
			String pendingNames = view.pendingReviewers().stream()
				.map(PendingReviewerSummary::name)
				.reduce((a, b) -> a + ", " + b)
				.orElse("required reviewer(s)");
			throw new ApiException(
				HttpStatus.UNPROCESSABLE_CONTENT,
				"REVIEW_REQUIRED",
				"Required review sign-off for Contract v" + effectiveContractVersion
					+ " is incomplete or stale (" + effectivePolicy.name() + "): " + pendingNames,
				Map.of(
					"reviewPolicy", effectivePolicy.name(),
					"contractVersion", effectiveContractVersion,
					"pendingReviewers", view.pendingReviewers()
				)
			);
		}
	}

	public TaskReviewStatusView evaluatePolicy(UUID companyId, Detail task, TaskReviewPolicy policy) {
		return evaluatePolicy(companyId, task, policy, task.summary().contractVersion());
	}

	public TaskReviewStatusView evaluatePolicy(UUID companyId, Detail task, TaskReviewPolicy policy, int contractVersion) {
		TaskReviewPolicy effectivePolicy = policy == null ? TaskReviewPolicy.NONE : policy;
		List<TaskReviewDecision> decisions = reviews.listByTask(companyId, task.summary().id(), contractVersion);
		if (effectivePolicy == TaskReviewPolicy.NONE) {
			return new TaskReviewStatusView(task.summary().id(), effectivePolicy, contractVersion, true, decisions, List.of());
		}

		// Latest decision per reviewer across all versions and for target contractVersion.
		Map<String, TaskReviewDecision> latestOverallByActor = new LinkedHashMap<>();
		Map<String, TaskReviewDecision> latestCurrentByActor = new LinkedHashMap<>();
		for (TaskReviewDecision d : decisions) {
			String key = actorKey(d.reviewerType(), d.reviewerUserId(), d.reviewerAgentId());
			latestOverallByActor.putIfAbsent(key, d);
			if (d.contractVersion() == contractVersion) {
				latestCurrentByActor.putIfAbsent(key, d);
			}
		}

		List<TaskParticipant> designatedReviewers = task.participants().stream()
			.filter(p -> p.role() == TaskParticipantRole.REVIEWER)
			.toList();

		List<PendingReviewerSummary> pending = new ArrayList<>();
		boolean satisfied = false;

		switch (effectivePolicy) {
			case HUMAN_REQUIRED -> {
				List<TaskParticipant> humanDesignated = designatedReviewers.stream()
					.filter(p -> p.participantType() == TaskParticipantType.USER)
					.toList();
				boolean hasCurrentChangesRequested = latestCurrentByActor.values().stream()
					.anyMatch(d -> d.outcome() == TaskReviewOutcome.CHANGES_REQUESTED);
				boolean hasHumanApproval = latestCurrentByActor.values().stream()
					.anyMatch(d -> d.reviewerType() == TaskParticipantType.USER && d.outcome() == TaskReviewOutcome.APPROVED);
				if (hasHumanApproval && !hasCurrentChangesRequested) {
					satisfied = true;
				} else {
					satisfied = false;
					for (TaskReviewDecision d : latestCurrentByActor.values()) {
						if (d.outcome() == TaskReviewOutcome.CHANGES_REQUESTED) {
							pending.add(new PendingReviewerSummary(
								d.reviewerType(), d.reviewerUserId(), d.reviewerAgentId(),
								d.reviewerLabel(), "CHANGES_REQUESTED", "Changes requested on v" + contractVersion));
						}
					}
					if (!humanDesignated.isEmpty()) {
						for (TaskParticipant p : humanDesignated) {
							String key = actorKey(p.participantType(), p.userId(), p.agentId());
							TaskReviewDecision cur = latestCurrentByActor.get(key);
							if (cur == null) {
								TaskReviewDecision prev = latestOverallByActor.get(key);
								pending.add(new PendingReviewerSummary(
									TaskParticipantType.USER, p.userId(), null, p.displayName(),
									prev != null && prev.outcome() == TaskReviewOutcome.APPROVED ? "STALE" : "PENDING",
									prev != null ? "Prior approval on v" + prev.contractVersion() + " is stale"
										: "Awaiting human review on v" + contractVersion));
							}
						}
					} else if (pending.isEmpty()) {
						pending.add(new PendingReviewerSummary(
							TaskParticipantType.USER, task.responsibleUserId(), null,
							"Human Reviewer", "PENDING", "Human sign-off required on Contract v" + contractVersion));
					}
				}
			}
			case ALL_REVIEWERS -> {
				if (designatedReviewers.isEmpty()) {
					boolean hasCurrentApproval = latestCurrentByActor.values().stream()
						.anyMatch(d -> d.outcome() == TaskReviewOutcome.APPROVED);
					boolean hasCurrentChangesReq = latestCurrentByActor.values().stream()
						.anyMatch(d -> d.outcome() == TaskReviewOutcome.CHANGES_REQUESTED);
					satisfied = hasCurrentApproval && !hasCurrentChangesReq;
					if (!satisfied) {
						for (TaskReviewDecision d : latestCurrentByActor.values()) {
							if (d.outcome() == TaskReviewOutcome.CHANGES_REQUESTED) {
								pending.add(new PendingReviewerSummary(
									d.reviewerType(), d.reviewerUserId(), d.reviewerAgentId(),
									d.reviewerLabel(), "CHANGES_REQUESTED", "Changes requested on v" + contractVersion));
							}
						}
						if (pending.isEmpty()) {
							pending.add(new PendingReviewerSummary(
								TaskParticipantType.USER, task.responsibleUserId(), null,
								"Assigned Reviewer", "PENDING", "Awaiting reviewer approval on Contract v" + contractVersion));
						}
					}
				} else {
					for (TaskParticipant p : designatedReviewers) {
						String key = actorKey(p.participantType(), p.userId(), p.agentId());
						TaskReviewDecision cur = latestCurrentByActor.get(key);
						if (cur != null && cur.outcome() == TaskReviewOutcome.APPROVED) {
							continue;
						}
						TaskReviewDecision prev = latestOverallByActor.get(key);
						String st;
						String reason;
						if (cur != null && cur.outcome() == TaskReviewOutcome.CHANGES_REQUESTED) {
							st = "CHANGES_REQUESTED";
							reason = "Requested changes on Contract v" + contractVersion;
						} else if (prev != null && prev.outcome() == TaskReviewOutcome.APPROVED) {
							st = "STALE";
							reason = "Approval on v" + prev.contractVersion() + " is stale (current v" + contractVersion + ")";
						} else {
							st = "PENDING";
							reason = "Awaiting sign-off on Contract v" + contractVersion;
						}
						pending.add(new PendingReviewerSummary(
							p.participantType(), p.userId(), p.agentId(), p.displayName(), st, reason));
					}
					satisfied = pending.isEmpty();
				}
			}
			case ANY_REVIEWER -> {
				boolean hasChangesRequested = latestCurrentByActor.values().stream()
					.anyMatch(d -> d.outcome() == TaskReviewOutcome.CHANGES_REQUESTED);
				boolean hasValidApproval;
				if (!designatedReviewers.isEmpty()) {
					Set<String> designatedKeys = new HashSet<>();
					for (TaskParticipant p : designatedReviewers) {
						designatedKeys.add(actorKey(p.participantType(), p.userId(), p.agentId()));
					}
					hasValidApproval = latestCurrentByActor.entrySet().stream()
						.anyMatch(e -> designatedKeys.contains(e.getKey())
							&& e.getValue().outcome() == TaskReviewOutcome.APPROVED);
				} else {
					hasValidApproval = latestCurrentByActor.values().stream()
						.anyMatch(d -> d.outcome() == TaskReviewOutcome.APPROVED);
				}
				satisfied = hasValidApproval && !hasChangesRequested;
				if (!satisfied) {
					for (TaskReviewDecision d : latestCurrentByActor.values()) {
						if (d.outcome() == TaskReviewOutcome.CHANGES_REQUESTED) {
							pending.add(new PendingReviewerSummary(
								d.reviewerType(), d.reviewerUserId(), d.reviewerAgentId(),
								d.reviewerLabel(), "CHANGES_REQUESTED", "Changes requested on v" + contractVersion));
						}
					}
					if (!designatedReviewers.isEmpty()) {
						for (TaskParticipant p : designatedReviewers) {
							String key = actorKey(p.participantType(), p.userId(), p.agentId());
							TaskReviewDecision cur = latestCurrentByActor.get(key);
							if (cur != null) {
								// Already recorded either APPROVED or CHANGES_REQUESTED on current version.
								continue;
							}
							TaskReviewDecision prev = latestOverallByActor.get(key);
							pending.add(new PendingReviewerSummary(
								p.participantType(), p.userId(), p.agentId(), p.displayName(),
								prev != null && prev.outcome() == TaskReviewOutcome.APPROVED ? "STALE" : "PENDING",
								prev != null && prev.outcome() == TaskReviewOutcome.APPROVED
									? "Approval on v" + prev.contractVersion() + " is stale"
									: "Awaiting reviewer sign-off on v" + contractVersion));
						}
					} else if (pending.isEmpty()) {
						pending.add(new PendingReviewerSummary(
							TaskParticipantType.USER, task.responsibleUserId(), null,
							"Reviewer", "PENDING", "At least one approval required on Contract v" + contractVersion));
					}
				}
			}
			case NONE -> satisfied = true;
		}
		return new TaskReviewStatusView(task.summary().id(), effectivePolicy, contractVersion, satisfied, decisions, pending);
	}

	private static String actorKey(TaskParticipantType type, UUID userId, UUID agentId) {
		return type.name() + ":" + (type == TaskParticipantType.USER ? userId : agentId);
	}

	private static Map<String, Object> buildDecisionMetadata(TaskReviewDecision decision, String note) {
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("decisionId", decision.id().toString());
		meta.put("outcome", decision.outcome().name());
		meta.put("contractVersion", decision.contractVersion());
		meta.put("reviewerType", decision.reviewerType().name());
		if (note != null) meta.put("note", note);
		return meta;
	}
}
