package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.ChatService;
import com.shiftwork.chat.ChatStreamService;
import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.database.repository.TaskRepository.Changes;
import com.shiftwork.database.repository.TaskRepository.DependentTaskInfo;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.IdempotencyRecord;
import com.shiftwork.database.repository.TaskRepository.ParentCompletionInfo;
import com.shiftwork.database.repository.TaskRepository.ParentNode;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.database.repository.TaskRepository.TaskFilter;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.*;
import com.shiftwork.domain.TaskPhase2Models.TaskRadarSummary;
import com.shiftwork.domain.TaskPhase3Models.*;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TaskService {
	private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");
	private static final int MAX_HUMAN_HIERARCHY_DEPTH = 10;

	private final TaskRepository tasks;
	private final CompanyService companies;
	private final AgentService agents;
	private final ConnectionService connections;
	private final AuditService audit;
	private final ObjectProvider<TaskWakeupService> wakeupServiceProvider;
	private final ObjectProvider<ChatService> chatServiceProvider;
	private final ObjectProvider<ChatStreamService> streamServiceProvider;
	private final ObjectProvider<TaskTypeService> taskTypeServiceProvider;
	private final ObjectProvider<TaskTransitionValidator> transitionValidatorProvider;
	private final ObjectProvider<TaskReviewService> reviewServiceProvider;

	@Autowired
	TaskService(TaskRepository tasks, CompanyService companies, AgentService agents, ConnectionService connections,
		AuditService audit, ObjectProvider<TaskWakeupService> wakeupServiceProvider,
		ObjectProvider<ChatService> chatServiceProvider, ObjectProvider<ChatStreamService> streamServiceProvider,
		ObjectProvider<TaskTypeService> taskTypeServiceProvider,
		ObjectProvider<TaskTransitionValidator> transitionValidatorProvider,
		ObjectProvider<TaskReviewService> reviewServiceProvider) {
		this.tasks = tasks;
		this.companies = companies;
		this.agents = agents;
		this.connections = connections;
		this.audit = audit;
		this.wakeupServiceProvider = wakeupServiceProvider;
		this.chatServiceProvider = chatServiceProvider;
		this.streamServiceProvider = streamServiceProvider;
		this.taskTypeServiceProvider = taskTypeServiceProvider;
		this.transitionValidatorProvider = transitionValidatorProvider;
		this.reviewServiceProvider = reviewServiceProvider;
	}

	TaskService(TaskRepository tasks, CompanyService companies, AgentService agents, ConnectionService connections,
		AuditService audit, ObjectProvider<TaskWakeupService> wakeupServiceProvider,
		ObjectProvider<ChatService> chatServiceProvider, ObjectProvider<ChatStreamService> streamServiceProvider) {
		this(tasks, companies, agents, connections, audit, wakeupServiceProvider, chatServiceProvider,
			streamServiceProvider, null, null, null);
	}

	TaskService(TaskRepository tasks, CompanyService companies, AgentService agents, ConnectionService connections,
		AuditService audit) {
		this(tasks, companies, agents, connections, audit, null, null, null, null, null, null);
	}

	List<Summary> list(AuthenticatedUser user, UUID company, TaskStatus status, UUID agent) {
		return list(user, company, status, agent, null);
	}

	public List<Summary> list(AuthenticatedUser user, UUID company, TaskStatus status, UUID agent, Integer limit) {
		return list(user, company, TaskFilter.simple(status, agent, limit));
	}

	public List<Summary> list(AuthenticatedUser user, UUID company, TaskFilter filter) {
		UUID viewer = companies.requireOwner(user, company);
		if (filter.assignedAgentId() != null) {
			agents.get(user, company, filter.assignedAgentId());
		}
		return tasks.list(company, viewer, filter);
	}

	public List<Summary> listReadyForAgent(UUID company, UUID agentId, boolean unassignedOnly, boolean mineOnly, Integer limit) {
		int clamped = limit == null ? 25 : Math.max(1, Math.min(limit, 100));
		TaskFilter filter = new TaskFilter(
			null, null, null, null,
			mineOnly ? agentId : null,
			unassignedOnly,
			null, null, null, null,
			false, false, false, false, false,
			true, true, null, false, "READY", null, clamped);
		return tasks.list(company, null, filter);
	}

	public Detail get(AuthenticatedUser user, UUID company, UUID id) {
		return get(user, company, id, false);
	}

	public Detail runtimeTask(UUID company, UUID id, UUID viewerUserId) {
		return tasks.find(company, id, viewerUserId, false).orElseThrow(ApiException::notFound);
	}

	public TaskRadarSummary radarSummary(AuthenticatedUser user, UUID company) {
		UUID viewer = companies.requireOwner(user, company);
		return tasks.radarSummary(company, viewer);
	}

	@Transactional
	public void autoAddParticipantFromMention(UUID company, UUID taskId, TaskParticipantType type,
		UUID userId, UUID agentId, TaskActorType addedByType, UUID addedByUserId, UUID addedByAgentId) {
		UUID actorId = type == TaskParticipantType.USER ? userId : agentId;
		if (actorId == null) return;
		for (TaskParticipant existing : tasks.listParticipants(company, taskId)) {
			if (existing.participantType() == type
				&& ((type == TaskParticipantType.USER && actorId.equals(existing.userId()))
					|| (type == TaskParticipantType.AGENT && actorId.equals(existing.agentId())))) {
				return;
			}
		}
		try {
			tasks.addParticipant(company, taskId, type, userId, agentId, TaskParticipantRole.COLLABORATOR,
				addedByType, addedByUserId, addedByAgentId);
		} catch (TaskRepository.DuplicateParticipantException ignored) {
		}
	}

	@Transactional
	public void recordMentionActivity(UUID company, UUID taskId, TaskActivityActorType actorType,
		UUID actorUserId, UUID actorAgentId, String actorLabel, String summary, Map<String, Object> metadata) {
		tasks.recordMentionActivity(company, taskId, actorType, actorUserId, actorAgentId, actorLabel, summary, metadata);
	}

	@Transactional
	public void recordCustomActivity(UUID company, UUID taskId, TaskActivityActorType actorType,
		UUID actorUserId, UUID actorAgentId, UUID runId, String actionCode, TaskActivityCategory category,
		List<TaskActivityChange> changes, String summary, Map<String, Object> metadata) {
		tasks.recordCustomActivity(company, taskId, actorType, actorUserId, actorAgentId, runId,
			actionCode, category, changes, summary, metadata);
		emitTaskActivityStream(company, taskId, actionCode, summary);
	}

	@Transactional
	public Detail get(AuthenticatedUser user, UUID company, UUID id, boolean markRead) {
		UUID viewer = companies.requireOwner(user, company);
		Detail detail = tasks.find(company, id, viewer, false).orElseThrow(ApiException::notFound);
		if (markRead) {
			tasks.markRead(company, id, viewer);
			return tasks.find(company, id, viewer, false).orElseThrow(ApiException::notFound);
		}
		return detail;
	}

	@Transactional
	public Detail create(AuthenticatedUser user, UUID company, Changes input) {
		return create(user, company, input, false);
	}

	@Transactional
	public Detail create(AuthenticatedUser user, UUID company, Changes input, boolean allowDelegationCycle) {
		UUID actor = companies.requireOwner(user, company);
		UUID responsibleUserId = validateAssignment(user, actor, company, input, null);
		validateParentForHuman(company, input.parentTaskId(), input.assignedAgentId(), allowDelegationCycle);
		validateDocuments(company, input.linkedDocIds());
		validateLabels(company, input.labelIds());
		Changes prepared = prepareAndValidateForCreate(company, input, responsibleUserId);
		try {
			var saved = tasks.create(company, TaskActorType.USER, actor, null, null, prepared);
			audit.record(company, prepared.assignedAgentId(), null, actor, AuditAction.TASK_CREATED, "TASK",
				saved.summary().id(), "Created task " + saved.summary().issueKey());
			if (prepared.parentTaskId() != null) {
				emitTaskActivityStream(company, prepared.parentTaskId(), "task.subtask_created", saved.summary().issueKey());
			}
			return saved;
		} catch (TaskRepository.HierarchyDepthException ex) {
			throw ApiException.invalid("HIERARCHY_DEPTH_EXCEEDED", ex.getMessage());
		}
	}

	@Transactional
	public Detail createFromAgent(UUID company, UUID agentId, UUID runId, Changes input) {
		validateDocuments(company, input.linkedDocIds());
		validateLabels(company, input.labelIds());
		UUID responsibleUserId = resolveResponsibleUserForCreate(company, agentId, input);
		Changes prepared = prepareAndValidateForCreate(company, input, responsibleUserId);
		try {
			var saved = tasks.create(company, TaskActorType.AGENT, null, agentId, runId, prepared);
			audit.record(company, agentId, runId, null, AuditAction.TASK_CREATED, "TASK",
				saved.summary().id(), "Agent created task " + saved.summary().issueKey());
			if (prepared.parentTaskId() != null) {
				emitTaskActivityStream(company, prepared.parentTaskId(), "task.subtask_created", saved.summary().issueKey());
			}
			return saved;
		} catch (TaskRepository.HierarchyDepthException ex) {
			throw ApiException.invalid("HIERARCHY_DEPTH_EXCEEDED", ex.getMessage());
		}
	}

	@Transactional
	public Detail createApprovedAgentTask(UUID company, UUID agentId, UUID runId, UUID approvedByUserId,
		UUID approvalId, Changes input) {
		if (input.parentTaskId() != null) {
			tasks.findParentNode(company, input.parentTaskId()).orElseThrow(ApiException::notFound);
		}
		if (input.assignedAgentId() != null) {
			AgentProfile targetAgent = agents.runtimeAgent(company, input.assignedAgentId());
			if (targetAgent.settings().status() == AgentStatus.ARCHIVED) {
				throw ApiException.invalid("AGENT_ARCHIVED", "Archived agents cannot be assigned to tasks");
			}
		}
		if (input.assigneeUserId() != null && !companies.isMember(company, input.assigneeUserId())) {
			throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Assigned user must be a member of the company");
		}
		validateDocuments(company, input.linkedDocIds());
		validateLabels(company, input.labelIds());
		UUID responsibleUserId = resolveResponsibleUserForCreate(company, agentId, input);
		Changes prepared = prepareAndValidateForCreate(company, input, responsibleUserId);
		var saved = tasks.create(company, TaskActorType.AGENT, null, agentId, runId, prepared);
		tasks.recordCustomActivity(company, saved.summary().id(), TaskActivityActorType.USER,
			approvedByUserId, null, runId, "task.approved_and_created", TaskActivityCategory.CHANGES,
			List.of(), "Approved and created proposed task " + saved.summary().issueKey(),
			Map.of("approvalId", approvalId.toString(), "proposedByAgentId", agentId.toString()));
		if (prepared.parentTaskId() != null) {
			emitTaskActivityStream(company, prepared.parentTaskId(), "task.subtask_created", saved.summary().issueKey());
		}
		return saved;
	}

	@Transactional
	Detail update(AuthenticatedUser user, UUID company, UUID id, TaskController.Patch patch) {
		UUID actor = companies.requireOwner(user, company);
		var old = tasks.find(company, id, actor, true).orElseThrow(ApiException::notFound);
		if (patch.expectedVersion() != null && !patch.expectedVersion().equals(old.summary().version())) {
			throw versionConflict(patch.expectedVersion(), old.summary().version());
		}
		var next = patch.apply(old);
		if ((next.status() == TaskStatus.IN_PROGRESS && old.summary().status() != TaskStatus.IN_PROGRESS)
			|| (next.status() == TaskStatus.DONE && old.summary().status() != TaskStatus.DONE)) {
			assertNoUnresolvedBlockers(company, id);
		}
		if (!java.util.Objects.equals(old.summary().parentTaskId(), next.parentTaskId())
			|| (next.assignedAgentId() != null && !java.util.Objects.equals(old.summary().assignedAgentId(), next.assignedAgentId()))) {
			validateParentForHuman(company, next.parentTaskId(), next.assignedAgentId(), patch.allowDelegationCycle());
		}
		validateBlockedDescriptor(user, company, next);
		validateAssignment(user, actor, company, next, old);
		validateDocuments(company, next.linkedDocIds());
		validateLabels(company, next.labelIds());
		next = prepareAndValidateForUpdate(company, old, next);
		try {
			var saved = tasks.update(company, id, actor, next, old);
			if (saved.summary().version() != old.summary().version()) {
				audit.record(company, next.assignedAgentId(), null, actor, AuditAction.TASK_UPDATED, "TASK", id,
					"Updated task " + saved.summary().issueKey());
				emitTaskActivityStream(company, id, AuditAction.TASK_UPDATED, saved.summary().issueKey());
				onTaskTransitioned(company, id, old.summary().status(), saved.summary().status(),
					TaskActivityActorType.USER, actor, null);
			}
			return saved;
		} catch (TaskRepository.VersionConflictException ex) {
			throw versionConflict(ex.expectedVersion(), ex.currentVersion());
		} catch (TaskRepository.HierarchyCycleException ex) {
			throw ApiException.conflict("HIERARCHY_CYCLE_DETECTED", ex.getMessage());
		} catch (TaskRepository.HierarchyDepthException ex) {
			throw ApiException.invalid("HIERARCHY_DEPTH_EXCEEDED", ex.getMessage());
		}
	}

	@Transactional
	public Detail updateFromAgent(UUID company, UUID agentId, UUID runId, UUID id, Changes next, Detail old) {
		if (next.expectedVersion() != null && !next.expectedVersion().equals(old.summary().version())) {
			throw versionConflict(next.expectedVersion(), old.summary().version());
		}
		if ((next.status() == TaskStatus.IN_PROGRESS && old.summary().status() != TaskStatus.IN_PROGRESS)
			|| (next.status() == TaskStatus.DONE && old.summary().status() != TaskStatus.DONE)) {
			assertNoUnresolvedBlockers(company, id);
		}
		if (next.assignedAgentId() != null && !java.util.Objects.equals(old.summary().assignedAgentId(), next.assignedAgentId())) {
			AgentProfile target = agents.runtimeAgent(company, next.assignedAgentId());
			if (target.settings().status() != AgentStatus.ACTIVE) {
				throw ApiException.invalid("TARGET_AGENT_UNAVAILABLE", "Cannot assign task to an inactive or paused agent");
			}
			if (next.parentTaskId() != null) {
				Set<UUID> openAncestors = tasks.findOpenAncestorAssigneeAgentIds(company, next.parentTaskId());
				if (openAncestors.contains(next.assignedAgentId())) {
					throw ApiException.conflict("DELEGATION_CYCLE",
						"Cannot assign subtask back to an agent that owns an open ancestor task");
				}
			}
		}
		if (next.assigneeUserId() != null && !companies.isMember(company, next.assigneeUserId())) {
			throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Assigned user must be a member of the company");
		}
		validateDocuments(company, next.linkedDocIds());
		validateLabels(company, next.labelIds());
		next = prepareAndValidateForUpdate(company, old, next);
		try {
			var saved = tasks.update(company, id, TaskActivityActorType.AGENT, null, agentId, runId, next, old);
			if (saved.summary().version() != old.summary().version()) {
				audit.record(company, agentId, runId, null, AuditAction.TASK_UPDATED, "TASK", id,
					"Agent updated task " + saved.summary().issueKey());
				emitTaskActivityStream(company, id, AuditAction.TASK_UPDATED, saved.summary().issueKey());
				onTaskTransitioned(company, id, old.summary().status(), saved.summary().status(),
					TaskActivityActorType.AGENT, null, agentId);
			}
			return saved;
		} catch (TaskRepository.VersionConflictException ex) {
			throw versionConflict(ex.expectedVersion(), ex.currentVersion());
		} catch (TaskRepository.HierarchyCycleException ex) {
			throw ApiException.conflict("HIERARCHY_CYCLE_DETECTED", ex.getMessage());
		} catch (TaskRepository.HierarchyDepthException ex) {
			throw ApiException.invalid("HIERARCHY_DEPTH_EXCEEDED", ex.getMessage());
		}
	}

	@Transactional
	public Detail blockTask(AuthenticatedUser user, UUID company, UUID taskId,
		TaskWaitingOnType waitingOnType, UUID waitingOnUserId, UUID waitingOnAgentId,
		TaskBlockedReason blockedReason, String nextAction) {
		UUID actor = companies.requireOwner(user, company);
		Detail old = tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		var s = old.summary();
		Changes next = new Changes(
			s.title(),
			old.description(),
			TaskStatus.BLOCKED,
			s.priority(),
			s.assigneeType(),
			s.assigneeUserId(),
			s.assignedAgentId(),
			old.overrideConnectionId(),
			old.dueAt(),
			old.linkedDocIds(),
			old.acceptanceCriteria(),
			s.labels().stream().map(TaskLabel::id).toList(),
			s.version(),
			waitingOnType,
			waitingOnUserId,
			waitingOnAgentId,
			blockedReason != null ? blockedReason
				: (waitingOnType == TaskWaitingOnType.EXTERNAL ? TaskBlockedReason.EXTERNAL : TaskBlockedReason.WAITING_ON_DEPENDENCY),
			nextAction,
			s.parentTaskId(),
			s.taskTypeId(),
			s.taskTypeKey(),
			old.customFields(),
			s.reviewPolicy(),
			resolveContractKeysForExisting(company, s)
		);
		validateBlockedDescriptor(user, company, next);
		Detail saved = tasks.update(company, taskId, actor, next, old);
		audit.record(company, s.assignedAgentId(), null, actor, AuditAction.TASK_UPDATED, "TASK", taskId,
			"Blocked task " + saved.summary().issueKey());
		emitTaskActivityStream(company, taskId, AuditAction.TASK_UPDATED, saved.summary().issueKey());
		return saved;
	}

	@Transactional
	public TaskStatus tryTransitionToDoneAfterMerge(AuthenticatedUser user, UUID company, UUID taskId) {
		UUID actor = companies.requireOwner(user, company);
		Detail old = tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		if (old.summary().status() == TaskStatus.DONE || old.summary().status() == TaskStatus.CANCELLED) {
			return old.summary().status();
		}
		var s = old.summary();
		try {
			assertNoUnresolvedBlockers(company, taskId);
			TaskReviewService reviewService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
			if (reviewService != null && s.reviewPolicy() != null && s.reviewPolicy() != TaskReviewPolicy.NONE) {
				reviewService.assertReadyForDone(company, old, s.reviewPolicy());
			}
		} catch (ApiException ex) {
			return s.status();
		}
		Changes next = new Changes(
			s.title(),
			old.description(),
			TaskStatus.DONE,
			s.priority(),
			s.assigneeType(),
			s.assigneeUserId(),
			s.assignedAgentId(),
			old.overrideConnectionId(),
			old.dueAt(),
			old.linkedDocIds(),
			old.acceptanceCriteria(),
			s.labels().stream().map(TaskLabel::id).toList(),
			s.version(),
			null, null, null, null, null,
			s.parentTaskId(),
			s.taskTypeId(),
			s.taskTypeKey(),
			old.customFields(),
			s.reviewPolicy(),
			resolveContractKeysForExisting(company, s)
		);
		Detail saved = tasks.update(company, taskId, actor, next, old);
		audit.record(company, s.assignedAgentId(), null, actor, AuditAction.TASK_UPDATED, "TASK", taskId,
			"Completed task " + saved.summary().issueKey() + " on Approve & Merge");
		emitTaskActivityStream(company, taskId, AuditAction.TASK_UPDATED, saved.summary().issueKey());
		return saved.summary().status();
	}

	@Transactional
	public Detail unblockTask(AuthenticatedUser user, UUID company, UUID taskId, TaskStatus targetStatus) {
		UUID actor = companies.requireOwner(user, company);
		Detail old = tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		TaskStatus resolvedTarget = targetStatus == null || targetStatus == TaskStatus.BLOCKED
			? TaskStatus.TODO : targetStatus;
		if ((resolvedTarget == TaskStatus.IN_PROGRESS && old.summary().status() != TaskStatus.IN_PROGRESS)
			|| (resolvedTarget == TaskStatus.DONE && old.summary().status() != TaskStatus.DONE)) {
			assertNoUnresolvedBlockers(company, taskId);
		}
		var s = old.summary();
		Changes next = new Changes(
			s.title(),
			old.description(),
			resolvedTarget,
			s.priority(),
			s.assigneeType(),
			s.assigneeUserId(),
			s.assignedAgentId(),
			old.overrideConnectionId(),
			old.dueAt(),
			old.linkedDocIds(),
			old.acceptanceCriteria(),
			s.labels().stream().map(TaskLabel::id).toList(),
			s.version(),
			null, null, null, null, null,
			s.parentTaskId(),
			s.taskTypeId(),
			s.taskTypeKey(),
			old.customFields(),
			s.reviewPolicy(),
			resolveContractKeysForExisting(company, s)
		);
		next = prepareAndValidateForUpdate(company, old, next);
		Detail saved = tasks.update(company, taskId, actor, next, old);
		audit.record(company, s.assignedAgentId(), null, actor, AuditAction.TASK_UPDATED, "TASK", taskId,
			"Unblocked task " + saved.summary().issueKey() + " to " + resolvedTarget.name());
		emitTaskActivityStream(company, taskId, AuditAction.TASK_UPDATED, saved.summary().issueKey());
		onTaskTransitioned(company, taskId, old.summary().status(), saved.summary().status(),
			TaskActivityActorType.USER, actor, null);
		return saved;
	}

	public List<TaskUnblockedNotice> findNewlyUnblockedNotices(UUID companyId, UUID completedTaskId) {
		return tasks.findNewlyUnblockedDependents(companyId, completedTaskId).stream()
			.map(d -> new TaskUnblockedNotice(d.taskId(), d.taskKey(), d.taskKey(), d.title()))
			.toList();
	}

	private Set<String> resolveContractKeysForExisting(UUID companyId, Summary summary) {
		TaskTypeService typeService = taskTypeServiceProvider == null ? null : taskTypeServiceProvider.getIfAvailable();
		if (typeService == null) return Set.of();
		return typeService.contractRelevantKeys(
			typeService.resolveExistingOrDefault(companyId, summary.taskTypeId(), summary.taskTypeKey()));
	}

	public List<TaskRef> findUnresolvedBlockers(UUID companyId, UUID taskId) {
		return tasks.findUnresolvedBlockers(companyId, taskId);
	}

	public void assertNoUnresolvedBlockers(UUID companyId, UUID taskId) {
		List<TaskRef> blockers = tasks.findUnresolvedBlockers(companyId, taskId);
		if (!blockers.isEmpty()) {
			List<String> keysList = blockers.stream().map(TaskRef::taskKey).toList();
			String keys = String.join(", ", keysList);
			throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BLOCKED_BY_DEPENDENCIES",
				"Task cannot move to IN_PROGRESS or start a run while blocking dependencies are not DONE: " + keys,
				Map.of("blockers", blockers, "blockingTaskKeys", keysList));
		}
	}

	public void assertReadyToStartRun(UUID companyId, UUID taskId, UUID runOverrideAgentId) {
		assertNoUnresolvedBlockers(companyId, taskId);
		TaskTypeService typeService = taskTypeServiceProvider == null ? null : taskTypeServiceProvider.getIfAvailable();
		TaskTransitionValidator validator = transitionValidatorProvider == null ? null : transitionValidatorProvider.getIfAvailable();
		if (typeService == null || validator == null) return;
		Detail detail = tasks.find(companyId, taskId, null, false).orElseThrow(ApiException::notFound);
		TaskTypeDefinition taskType = typeService.resolveExistingOrDefault(
			companyId, detail.summary().taskTypeId(), detail.summary().taskTypeKey());
		TaskAssigneeType effectiveAssignee = runOverrideAgentId != null
			? TaskAssigneeType.AGENT : detail.summary().assigneeType();
		validator.validate(taskType, new TaskTransitionValidator.CandidateSnapshot(
			detail.summary().status(),
			detail.description(),
			detail.acceptanceCriteria(),
			effectiveAssignee,
			detail.summary().priority(),
			detail.dueAt(),
			detail.linkedDocIds(),
			detail.customFields()
		), true);
	}

	public void assertReadyToDone(UUID companyId, UUID taskId) {
		TaskReviewService reviewService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
		if (reviewService == null) return;
		Detail detail = tasks.find(companyId, taskId, null, false).orElseThrow(ApiException::notFound);
		reviewService.assertReadyForDone(companyId, detail, detail.summary().reviewPolicy());
	}

	@Transactional
	public Detail returnTaskFromReviewOnChangesRequested(UUID companyId, UUID taskId,
		TaskActivityActorType actorType, UUID actorUserId, UUID actorAgentId, String reviewerLabel) {
		Detail old = tasks.find(companyId, taskId, actorUserId, true).orElseThrow(ApiException::notFound);
		if (old.summary().status() != TaskStatus.IN_REVIEW) {
			return old;
		}
		var s = old.summary();
		TaskTypeService typeService = taskTypeServiceProvider == null ? null : taskTypeServiceProvider.getIfAvailable();
		Set<String> contractKeys = typeService == null ? Set.of()
			: typeService.contractRelevantKeys(typeService.resolveExistingOrDefault(companyId, s.taskTypeId(), s.taskTypeKey()));
		Changes next = new Changes(
			s.title(), old.description(), TaskStatus.TODO, s.priority(),
			s.assigneeType(), s.assigneeUserId(), s.assignedAgentId(),
			old.overrideConnectionId(), old.dueAt(), old.linkedDocIds(),
			old.acceptanceCriteria(), s.labels().stream().map(TaskLabel::id).toList(),
			s.version(), null, null, null, null, null, s.parentTaskId(),
			s.taskTypeId(), s.taskTypeKey(), old.customFields(), s.reviewPolicy(), contractKeys);
		Detail saved = tasks.update(companyId, taskId, actorType, actorUserId, actorAgentId, null, next, old);
		if (saved.summary().version() != old.summary().version()) {
			emitTaskActivityStream(companyId, taskId, AuditAction.TASK_UPDATED, saved.summary().issueKey());
		}
		onTaskTransitioned(companyId, taskId, old.summary().status(), saved.summary().status(),
			actorType, actorUserId, actorAgentId);
		return saved;
	}

	private Changes prepareAndValidateForCreate(UUID company, Changes input, UUID responsibleUserId) {
		TaskTypeService typeService = taskTypeServiceProvider == null ? null : taskTypeServiceProvider.getIfAvailable();
		if (typeService == null) {
			if (input.status() == TaskStatus.DONE && input.reviewPolicy() != null && input.reviewPolicy() != TaskReviewPolicy.NONE) {
				TaskReviewService reviewService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
				if (reviewService != null) {
					reviewService.assertPolicyAllowsCreateAsDone(input.reviewPolicy(), responsibleUserId);
				}
			}
			return input;
		}
		TaskTypeDefinition type = typeService.resolveForTask(company, input.taskTypeId(), input.taskTypeKey());
		Map<String, Object> normalizedCustom = typeService.validateAndNormalizeCustomFields(
			type, input.customFields(), Map.of(), false);
		Set<String> contractKeys = typeService.contractRelevantKeys(type);
		TaskReviewPolicy effectivePolicy = input.reviewPolicy() != null ? input.reviewPolicy() : type.reviewPolicy();
		TaskStatus effectiveStatus = input.status() == null ? TaskStatus.TODO : input.status();
		TaskTransitionValidator validator = transitionValidatorProvider == null ? null : transitionValidatorProvider.getIfAvailable();
		if (validator != null) {
			validator.validate(type, new TaskTransitionValidator.CandidateSnapshot(
				effectiveStatus,
				input.description(),
				input.acceptanceCriteria(),
				input.assigneeType(),
				input.priority(),
				input.dueAt(),
				input.linkedDocIds(),
				normalizedCustom
			), false);
		}
		if (effectiveStatus == TaskStatus.DONE && effectivePolicy != TaskReviewPolicy.NONE) {
			TaskReviewService reviewService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
			if (reviewService != null) {
				reviewService.assertPolicyAllowsCreateAsDone(effectivePolicy, responsibleUserId);
			}
		}
		return input.withTaskTypeAndCustomFields(type.id(), type.key(), normalizedCustom, effectivePolicy, contractKeys);
	}

	private Changes prepareAndValidateForUpdate(UUID company, Detail old, Changes next) {
		TaskTypeService typeService = taskTypeServiceProvider == null ? null : taskTypeServiceProvider.getIfAvailable();
		if (typeService == null) return next;
		boolean typeExplicitlyChanged = (next.taskTypeId() != null && !next.taskTypeId().equals(old.summary().taskTypeId()))
			|| (next.taskTypeKey() != null && !next.taskTypeKey().isBlank()
				&& !next.taskTypeKey().equalsIgnoreCase(old.summary().taskTypeKey()));
		TaskTypeDefinition type = typeExplicitlyChanged
			? typeService.resolveForTask(company, next.taskTypeId(), next.taskTypeKey())
			: typeService.resolveExistingOrDefault(company, old.summary().taskTypeId(), old.summary().taskTypeKey());
		Map<String, Object> normalizedCustom = (next.customFields() != null || typeExplicitlyChanged)
			? typeService.validateAndNormalizeCustomFields(
				type, next.customFields(), old.customFields(), true, typeExplicitlyChanged)
			: old.customFields();
		Set<String> contractKeys = typeService.contractRelevantKeys(type);
		TaskReviewPolicy effectivePolicy = next.reviewPolicy() != null
			? next.reviewPolicy()
			: (typeExplicitlyChanged ? type.reviewPolicy() : old.summary().reviewPolicy());
		Changes enriched = next.withTaskTypeAndCustomFields(
			type.id(), type.key(), normalizedCustom, effectivePolicy, contractKeys);

		TaskStatus prevStatus = old.summary().status();
		TaskStatus nextStatus = enriched.status();
		List<UUID> effectiveDocs = enriched.linkedDocIds() == null ? old.linkedDocIds() : enriched.linkedDocIds();
		boolean movingIntoReadyOrWork = nextStatus == TaskStatus.IN_PROGRESS
			|| (prevStatus == TaskStatus.BACKLOG && nextStatus != TaskStatus.BACKLOG);
		boolean editingWhileActiveStage = nextStatus == TaskStatus.TODO || nextStatus == TaskStatus.IN_REVIEW;
		boolean transitioningToDone = nextStatus == TaskStatus.DONE && prevStatus != TaskStatus.CANCELLED && prevStatus != TaskStatus.DONE;
		if ((movingIntoReadyOrWork || editingWhileActiveStage || transitioningToDone)
			&& nextStatus != TaskStatus.BLOCKED && nextStatus != TaskStatus.CANCELLED) {
			TaskTransitionValidator validator = transitionValidatorProvider == null ? null : transitionValidatorProvider.getIfAvailable();
			if (validator != null) {
				validator.validate(type, new TaskTransitionValidator.CandidateSnapshot(
					nextStatus,
					enriched.description(),
					enriched.acceptanceCriteria(),
					enriched.assigneeType(),
					enriched.priority(),
					enriched.dueAt(),
					effectiveDocs,
					normalizedCustom
				), false);
			}
		}

		if (prevStatus != TaskStatus.DONE && nextStatus == TaskStatus.DONE) {
			TaskReviewService reviewService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
			if (reviewService != null) {
				Map<String, Object> contractCustom = TaskContractHash.filterContractRelevant(normalizedCustom, contractKeys);
				String projectedHash = TaskContractHash.compute(
					enriched.title(), enriched.description(), enriched.acceptanceCriteria(), effectiveDocs, contractCustom);
				boolean contractWillChange = !projectedHash.equals(old.contractHash());
				int projectedContractVersion = contractWillChange
					? old.summary().contractVersion() + 1
					: old.summary().contractVersion();
				reviewService.assertReadyForDone(company, old, effectivePolicy, projectedContractVersion);
			}
		}
		return enriched;
	}

	public List<TaskRelation> listRelations(AuthenticatedUser user, UUID companyId, UUID taskId) {
		UUID viewer = companies.requireOwner(user, companyId);
		tasks.find(companyId, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.listRelations(companyId, taskId);
	}

	public TaskDependenciesView getDependencies(AuthenticatedUser user, UUID companyId, UUID taskId) {
		UUID viewer = companies.requireOwner(user, companyId);
		tasks.find(companyId, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return getDependenciesInternal(companyId, taskId);
	}

	public TaskDependenciesView getDependenciesInternal(UUID companyId, UUID taskId) {
		Detail task = tasks.find(companyId, taskId, null, false).orElseThrow(ApiException::notFound);
		TaskRef parentRef = null;
		if (task.summary().parentTaskId() != null) {
			parentRef = tasks.find(companyId, task.summary().parentTaskId(), null, false)
				.map(p -> new TaskRef(p.summary().id(), p.summary().issueKey(), p.summary().title(),
					p.summary().status(), p.summary().priority()))
				.orElse(null);
		}
		List<TaskSubtaskSummary> subtasks = tasks.listSubtasks(companyId, taskId);
		int doneCount = 0;
		int cancelledCount = 0;
		for (TaskSubtaskSummary s : subtasks) {
			if (s.status() == TaskStatus.DONE) doneCount++;
			else if (s.status() == TaskStatus.CANCELLED) cancelledCount++;
		}
		int openCount = Math.max(0, subtasks.size() - doneCount - cancelledCount);
		TaskSubtaskProgress progress = new TaskSubtaskProgress(subtasks.size(), doneCount, cancelledCount, openCount);

		List<TaskRelation> allRelations = tasks.listRelations(companyId, taskId);
		List<TaskRelation> blockedBy = new ArrayList<>();
		List<TaskRelation> blocking = new ArrayList<>();
		List<TaskRelation> discoveredFrom = new ArrayList<>();
		List<TaskRelation> discoveredTasks = new ArrayList<>();
		List<TaskRelation> relatesTo = new ArrayList<>();
		for (TaskRelation rel : allRelations) {
			switch (rel.relationType()) {
				case BLOCKS -> {
					if (rel.targetTaskId().equals(taskId)) blockedBy.add(rel);
					else blocking.add(rel);
				}
				case DISCOVERED_FROM -> {
					if (rel.sourceTaskId().equals(taskId)) discoveredFrom.add(rel);
					else discoveredTasks.add(rel);
				}
				case RELATES_TO -> relatesTo.add(rel);
			}
		}
		return new TaskDependenciesView(taskId, parentRef, subtasks, progress,
			blockedBy, blocking, discoveredFrom, discoveredTasks, relatesTo);
	}

	public List<TaskSubtaskSummary> listSubtasks(AuthenticatedUser user, UUID companyId, UUID taskId) {
		UUID viewer = companies.requireOwner(user, companyId);
		tasks.find(companyId, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.listSubtasks(companyId, taskId);
	}

	@Transactional
	public TaskRelation addRelation(AuthenticatedUser user, UUID companyId, UUID taskId, UUID targetTaskId,
		TaskRelationType relationType, String direction) {
		UUID actor = companies.requireOwner(user, companyId);
		return addRelationInternal(companyId, taskId, targetTaskId, relationType, direction,
			TaskActorType.USER, actor, null, null);
	}

	@Transactional
	public TaskRelation addRelationFromAgent(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		UUID targetTaskId, TaskRelationType relationType, String direction) {
		return addRelationInternal(companyId, taskId, targetTaskId, relationType, direction,
			TaskActorType.AGENT, null, agentId, runId);
	}

	private TaskRelation addRelationInternal(UUID companyId, UUID pathTaskId, UUID targetTaskId,
		TaskRelationType relationType, String direction, TaskActorType actorType, UUID actorUserId,
		UUID actorAgentId, UUID actorRunId) {
		if (relationType == null || targetTaskId == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "targetTaskId and relationType are required");
		}
		boolean incoming = "INCOMING".equalsIgnoreCase(direction);
		UUID sourceId = incoming ? targetTaskId : pathTaskId;
		UUID targetId = incoming ? pathTaskId : targetTaskId;
		if (sourceId.equals(targetId)) {
			throw ApiException.invalid("INVALID_RELATION", "A task cannot be linked to itself");
		}
		tasks.find(companyId, sourceId, null, false).orElseThrow(ApiException::notFound);
		tasks.find(companyId, targetId, null, false).orElseThrow(ApiException::notFound);
		try {
			TaskRelation created = tasks.addRelation(companyId, sourceId, targetId, relationType,
				actorType, actorUserId, actorAgentId, actorRunId);
			audit.record(companyId, actorAgentId, actorRunId, actorUserId, AuditAction.TASK_RELATION_ADDED,
				"TASK", created.sourceTaskId(),
				"Linked " + created.sourceTaskKey() + " " + relationType.name() + " " + created.targetTaskKey());
			emitTaskActivityStream(companyId, sourceId, "task.relation_added", created.targetTaskKey());
			emitTaskActivityStream(companyId, targetId, "task.relation_added", created.sourceTaskKey());
			return created;
		} catch (TaskRepository.RelationCycleException ex) {
			throw ApiException.conflict("DEPENDENCY_CYCLE_DETECTED", ex.getMessage());
		} catch (TaskRepository.DuplicateRelationException ex) {
			throw ApiException.conflict("RELATION_ALREADY_EXISTS", ex.getMessage());
		} catch (IllegalArgumentException ex) {
			throw ApiException.notFound();
		}
	}

	@Transactional
	public void removeRelation(AuthenticatedUser user, UUID companyId, UUID taskId, UUID relationId) {
		UUID actor = companies.requireOwner(user, companyId);
		tasks.find(companyId, taskId, actor, false).orElseThrow(ApiException::notFound);
		TaskRelation removed = tasks.removeRelation(companyId, taskId, relationId,
			TaskActorType.USER, actor, null, null).orElseThrow(ApiException::notFound);
		audit.record(companyId, null, null, actor, AuditAction.TASK_RELATION_REMOVED, "TASK", taskId,
			"Removed " + removed.relationType().name() + " relation");
		emitTaskActivityStream(companyId, removed.sourceTaskId(), "task.relation_removed", removed.targetTaskKey());
		emitTaskActivityStream(companyId, removed.targetTaskId(), "task.relation_removed", removed.sourceTaskKey());
	}

	/**
	 * Hook executed whenever a task transitions status (via TaskController, Agent tools, or RunService manual completion).
	 * Triggers downstream blocker resolution wakeups and parent subtask completion wakeups.
	 */
	@Transactional
	public void onTaskTransitioned(UUID companyId, UUID taskId, TaskStatus previousStatus, TaskStatus newStatus,
		TaskActivityActorType actorType, UUID actorUserId, UUID actorAgentId) {
		if (newStatus == null || newStatus == previousStatus) return;

		if (newStatus == TaskStatus.DONE) {
			Detail completedTask = tasks.find(companyId, taskId, null, false).orElse(null);
			String completedKey = completedTask == null ? taskId.toString() : completedTask.summary().issueKey();
			List<DependentTaskInfo> unblocked = tasks.findNewlyUnblockedDependents(companyId, taskId);
			for (DependentTaskInfo dep : unblocked) {
				String summary = "All blocking dependencies completed (last blocker finished: " + completedKey + ")";
				tasks.recordCustomActivity(companyId, dep.taskId(), TaskActivityActorType.SYSTEM,
					null, null, null, "task.dependencies_resolved", TaskActivityCategory.CHANGES,
					List.of(), summary,
					Map.of("unblockedByTaskId", taskId.toString(), "unblockedByTaskKey", completedKey));
				audit.record(companyId, dep.assignedAgentId(), null, actorUserId,
					AuditAction.TASK_DEPENDENCIES_RESOLVED, "TASK", dep.taskId(), summary);
				emitTaskActivityStream(companyId, dep.taskId(), "task.dependencies_resolved", completedKey);

				if (dep.assigneeType() == TaskAssigneeType.AGENT && dep.assignedAgentId() != null) {
					TaskWakeupService wakeups = wakeupServiceProvider == null ? null : wakeupServiceProvider.getIfAvailable();
					if (wakeups != null) {
						afterCommit(() -> {
							try {
								wakeups.evaluateAndScheduleWakeup(
									companyId,
									dep.taskId(),
									dep.assignedAgentId(),
									TaskWakeupReason.BLOCKERS_RESOLVED,
									toTaskActorType(actorType),
									actorUserId,
									actorAgentId,
									null,
									null,
									null,
									null,
									null,
									0,
									"blockers-resolved:" + taskId + ":" + dep.taskId(),
									summary,
									actorType == TaskActivityActorType.USER
								);
							} catch (RuntimeException ignored) {
							}
						});
					}
				}
			}
		}

		if (newStatus == TaskStatus.DONE || newStatus == TaskStatus.CANCELLED) {
			Optional<ParentCompletionInfo> parentOpt = tasks.findCompletedParentIfAllSubtasksTerminal(companyId, taskId);
			if (parentOpt.isPresent()) {
				ParentCompletionInfo parent = parentOpt.get();
				String summary = "All subtasks completed (" + parent.doneSubtasks() + " done, "
					+ parent.cancelledSubtasks() + " cancelled out of " + parent.totalSubtasks() + ")";
				tasks.recordCustomActivity(companyId, parent.parentTaskId(), TaskActivityActorType.SYSTEM,
					null, null, null, "task.subtasks_completed", TaskActivityCategory.CHANGES,
					List.of(), summary,
					Map.of("completedSubtaskId", taskId.toString(), "totalSubtasks", parent.totalSubtasks()));
				audit.record(companyId, parent.assignedAgentId(), null, actorUserId,
					AuditAction.TASK_SUBTASKS_COMPLETED, "TASK", parent.parentTaskId(), summary);
				emitTaskActivityStream(companyId, parent.parentTaskId(), "task.subtasks_completed", parent.parentTaskKey());

				ChatService chat = chatServiceProvider == null ? null : chatServiceProvider.getIfAvailable();
				TaskWakeupService wakeups = wakeupServiceProvider == null ? null : wakeupServiceProvider.getIfAvailable();
				afterCommit(() -> {
					if (chat != null && parent.responsibleUserId() != null) {
						try {
							var thread = chat.findOrCreateTaskThread(companyId, parent.responsibleUserId(),
								parent.parentTaskId(), parent.parentTaskKey() + " · " + parent.parentTitle(),
								parent.assignedAgentId() == null ? List.of() : List.of(parent.assignedAgentId())).thread();
							chat.appendSystemMessage(companyId, thread.id(), null, null, 0, summary);
						} catch (RuntimeException ignored) {
						}
					}

					if (wakeups != null && parent.assigneeType() == TaskAssigneeType.AGENT && parent.assignedAgentId() != null) {
						try {
							wakeups.evaluateAndScheduleWakeup(
								companyId,
								parent.parentTaskId(),
								parent.assignedAgentId(),
								TaskWakeupReason.ALL_SUBTASKS_COMPLETED,
								toTaskActorType(actorType),
								actorUserId,
								actorAgentId,
								null,
								null,
								null,
								null,
								null,
								0,
								"subtasks-completed:" + parent.parentTaskId() + ":" + taskId,
								summary,
								actorType == TaskActivityActorType.USER
							);
						} catch (RuntimeException ignored) {
						}
					}
				});
			}
		}
	}

	public Optional<ParentNode> findParentNode(UUID companyId, UUID taskId) {
		return tasks.findParentNode(companyId, taskId);
	}

	public Set<UUID> findOpenAncestorAssigneeAgentIds(UUID companyId, UUID parentTaskId) {
		return tasks.findOpenAncestorAssigneeAgentIds(companyId, parentTaskId);
	}

	public Optional<TaskRef> findOpenDuplicateByTitle(UUID companyId, UUID parentTaskId, String normalizedTitle) {
		return tasks.findOpenDuplicateByTitle(companyId, parentTaskId, normalizedTitle);
	}

	public int countAgentTasksCreatedSince(UUID companyId, UUID agentId, Instant since) {
		return tasks.countAgentTasksCreatedSince(companyId, agentId, since);
	}

	public int countRunTasksCreated(UUID companyId, UUID agentId, UUID runId) {
		return tasks.countRunTasksCreated(companyId, agentId, runId);
	}

	public Optional<IdempotencyRecord> findCreateIdempotency(UUID companyId, UUID agentId, String key) {
		return tasks.findCreateIdempotency(companyId, agentId, key);
	}

	public void saveCreateIdempotency(UUID companyId, UUID agentId, String key, UUID taskId, UUID approvalId,
		String requestSha256) {
		tasks.saveCreateIdempotency(companyId, agentId, key, taskId, approvalId, requestSha256);
	}

	public List<TaskParticipant> listParticipants(AuthenticatedUser user, UUID company, UUID taskId) {
		UUID viewer = companies.requireOwner(user, company);
		tasks.find(company, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.listParticipants(company, taskId);
	}

	@Transactional
	TaskParticipant addParticipant(AuthenticatedUser user, UUID company, UUID taskId,
		TaskParticipantType type, UUID userId, UUID agentId, TaskParticipantRole role) {
		UUID actor = companies.requireOwner(user, company);
		tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		if (role == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Participant role is required");
		}
		TaskParticipantType resolvedType = type;
		if (resolvedType == null) {
			if (userId != null && agentId == null) resolvedType = TaskParticipantType.USER;
			else if (agentId != null && userId == null) resolvedType = TaskParticipantType.AGENT;
			else throw ApiException.invalid("INVALID_PARTICIPANT", "Specify either userId or agentId");
		}
		UUID targetActorId;
		if (resolvedType == TaskParticipantType.USER) {
			if (userId == null || agentId != null) {
				throw ApiException.invalid("INVALID_PARTICIPANT", "USER participant requires userId and no agentId");
			}
			if (!companies.isMember(company, userId)) {
				throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Participant user must be a member of the company");
			}
			targetActorId = userId;
		} else {
			if (agentId == null || userId != null) {
				throw ApiException.invalid("INVALID_PARTICIPANT", "AGENT participant requires agentId and no userId");
			}
			AgentProfile agent = agents.get(user, company, agentId);
			if (agent.settings().status() == AgentStatus.ARCHIVED) {
				throw ApiException.invalid("AGENT_ARCHIVED", "Archived agents cannot be added as task participants");
			}
			targetActorId = agentId;
		}
		if (tasks.findParticipant(company, taskId, resolvedType, targetActorId, role).isPresent()) {
			throw ApiException.conflict("PARTICIPANT_ALREADY_EXISTS", "Actor is already a " + role.name() + " on this task");
		}
		try {
			TaskParticipant added = tasks.addParticipant(company, taskId, resolvedType,
				resolvedType == TaskParticipantType.USER ? userId : null,
				resolvedType == TaskParticipantType.AGENT ? agentId : null,
				role, TaskActorType.USER, actor, null);
			audit.record(company, resolvedType == TaskParticipantType.AGENT ? agentId : null, null, actor,
				AuditAction.TASK_PARTICIPANT_ADDED, "TASK", taskId,
				"Added participant " + added.displayName() + " as " + role.name());
			emitTaskActivityStream(company, taskId, AuditAction.TASK_PARTICIPANT_ADDED, added.displayName());
			return added;
		} catch (TaskRepository.DuplicateParticipantException ex) {
			throw ApiException.conflict("PARTICIPANT_ALREADY_EXISTS", ex.getMessage());
		}
	}

	@Transactional
	void removeParticipant(AuthenticatedUser user, UUID company, UUID taskId, UUID participantId) {
		UUID actor = companies.requireOwner(user, company);
		tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		TaskParticipant existing = tasks.findParticipantById(company, taskId, participantId)
			.orElseThrow(ApiException::notFound);
		if (!tasks.removeParticipant(company, taskId, participantId, TaskActorType.USER, actor, null)) {
			throw ApiException.notFound();
		}
		audit.record(company, existing.agentId(), null, actor, AuditAction.TASK_PARTICIPANT_REMOVED, "TASK", taskId,
			"Removed participant " + existing.displayName());
		emitTaskActivityStream(company, taskId, AuditAction.TASK_PARTICIPANT_REMOVED, existing.displayName());
	}

	@Transactional
	void removeParticipantByActor(AuthenticatedUser user, UUID company, UUID taskId,
		TaskParticipantType type, UUID userId, UUID agentId, TaskParticipantRole role) {
		UUID actor = companies.requireOwner(user, company);
		tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		if (role == null) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "role is required");
		TaskParticipantType resolvedType = type;
		if (resolvedType == null) {
			if (userId != null && agentId == null) resolvedType = TaskParticipantType.USER;
			else if (agentId != null && userId == null) resolvedType = TaskParticipantType.AGENT;
			else throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Specify userId or agentId");
		}
		UUID actorId = resolvedType == TaskParticipantType.USER ? userId : agentId;
		if (actorId == null) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Actor ID is required");
		TaskParticipant existing = tasks.findParticipant(company, taskId, resolvedType, actorId, role)
			.orElseThrow(ApiException::notFound);
		if (!tasks.removeParticipant(company, taskId, existing.id(), TaskActorType.USER, actor, null)) {
			throw ApiException.notFound();
		}
		audit.record(company, existing.agentId(), null, actor, AuditAction.TASK_PARTICIPANT_REMOVED, "TASK", taskId,
			"Removed participant " + existing.displayName());
		emitTaskActivityStream(company, taskId, AuditAction.TASK_PARTICIPANT_REMOVED, existing.displayName());
	}

	@Transactional
	TaskReadState markRead(AuthenticatedUser user, UUID company, UUID taskId) {
		UUID viewer = companies.requireOwner(user, company);
		tasks.find(company, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.markRead(company, taskId, viewer);
	}

	@Transactional
	TaskReadState markUnread(AuthenticatedUser user, UUID company, UUID taskId) {
		UUID viewer = companies.requireOwner(user, company);
		tasks.find(company, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.markUnread(company, taskId, viewer);
	}

	@Transactional
	TaskReadState archiveFromInbox(AuthenticatedUser user, UUID company, UUID taskId) {
		UUID viewer = companies.requireOwner(user, company);
		tasks.find(company, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.archiveFromInbox(company, taskId, viewer);
	}

	public TaskActivityPage listActivity(AuthenticatedUser user, UUID company, UUID taskId,
		TaskActivityCategory category, Long beforeSeq, Integer limit) {
		UUID viewer = companies.requireOwner(user, company);
		tasks.find(company, taskId, viewer, false).orElseThrow(ApiException::notFound);
		int clampedLimit = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
		return tasks.listActivity(company, taskId, category, beforeSeq, clampedLimit);
	}

	public TaskActivityPage runtimeListActivity(UUID company, UUID taskId,
		TaskActivityCategory category, Long beforeSeq, Integer limit) {
		int clampedLimit = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
		return tasks.listActivity(company, taskId, category, beforeSeq, clampedLimit);
	}

	public TaskActivityPage runtimeListActivityBeforeTimestamp(UUID company, UUID taskId,
		TaskActivityCategory category, Instant beforeCreatedAt, UUID beforeId, Integer limit) {
		int clampedLimit = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
		return tasks.listActivityBeforeTimestamp(company, taskId, category, beforeCreatedAt, beforeId, clampedLimit);
	}

	List<TaskContractRevision> listContractRevisions(AuthenticatedUser user, UUID company, UUID taskId) {
		UUID viewer = companies.requireOwner(user, company);
		tasks.find(company, taskId, viewer, false).orElseThrow(ApiException::notFound);
		return tasks.listContractRevisions(company, taskId);
	}

	List<TaskLabel> listLabels(AuthenticatedUser user, UUID company) {
		companies.requireOwner(user, company);
		return tasks.listLabels(company);
	}

	@Transactional
	TaskLabel createLabel(AuthenticatedUser user, UUID company, String name, String color) {
		UUID actor = companies.requireOwner(user, company);
		String cleanName = name == null ? "" : name.strip();
		if (cleanName.isEmpty() || cleanName.length() > 60) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Label name must be 1 to 60 characters");
		}
		String slug = toSlug(cleanName);
		if (slug.isEmpty()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Label name must include alphanumeric characters");
		}
		String cleanColor = normalizeColor(color);
		try {
			TaskLabel created = tasks.createLabel(company, cleanName, slug, cleanColor);
			audit.record(company, null, null, actor, AuditAction.TASK_LABEL_CREATED, "TASK_LABEL", created.id(),
				"Created task label " + created.name());
			return created;
		} catch (TaskRepository.DuplicateLabelException ex) {
			throw ApiException.conflict("LABEL_ALREADY_EXISTS", ex.getMessage());
		}
	}

	@Transactional
	TaskLabel updateLabel(AuthenticatedUser user, UUID company, UUID labelId, String name, String color) {
		UUID actor = companies.requireOwner(user, company);
		String cleanName = null;
		String slug = null;
		if (name != null) {
			cleanName = name.strip();
			if (cleanName.isEmpty() || cleanName.length() > 60) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Label name must be 1 to 60 characters");
			}
			slug = toSlug(cleanName);
			if (slug.isEmpty()) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Label name must include alphanumeric characters");
			}
		}
		String cleanColor = color == null ? null : normalizeColor(color);
		try {
			TaskLabel updated = tasks.updateLabel(company, labelId, cleanName, slug, cleanColor)
				.orElseThrow(ApiException::notFound);
			audit.record(company, null, null, actor, AuditAction.TASK_LABEL_UPDATED, "TASK_LABEL", labelId,
				"Updated task label " + updated.name());
			return updated;
		} catch (TaskRepository.DuplicateLabelException ex) {
			throw ApiException.conflict("LABEL_ALREADY_EXISTS", ex.getMessage());
		}
	}

	@Transactional
	void deleteLabel(AuthenticatedUser user, UUID company, UUID labelId) {
		UUID actor = companies.requireOwner(user, company);
		TaskLabel existing = tasks.findLabel(company, labelId).orElseThrow(ApiException::notFound);
		if (!tasks.deleteLabel(company, labelId)) throw ApiException.notFound();
		audit.record(company, null, null, actor, AuditAction.TASK_LABEL_DELETED, "TASK_LABEL", labelId,
			"Deleted task label " + existing.name());
	}

	@Transactional
	Detail attachLabel(AuthenticatedUser user, UUID company, UUID taskId, UUID labelId) {
		UUID actor = companies.requireOwner(user, company);
		tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		if (!tasks.attachLabel(company, taskId, labelId, actor)) throw ApiException.notFound();
		audit.record(company, null, null, actor, AuditAction.TASK_LABEL_ATTACHED, "TASK", taskId, "Attached label to task");
		Detail updated = tasks.find(company, taskId, actor, false).orElseThrow(ApiException::notFound);
		emitTaskActivityStream(company, taskId, AuditAction.TASK_LABEL_ATTACHED, updated.summary().issueKey());
		return updated;
	}

	@Transactional
	Detail detachLabel(AuthenticatedUser user, UUID company, UUID taskId, UUID labelId) {
		UUID actor = companies.requireOwner(user, company);
		tasks.find(company, taskId, actor, true).orElseThrow(ApiException::notFound);
		if (!tasks.detachLabel(company, taskId, labelId, actor)) throw ApiException.notFound();
		audit.record(company, null, null, actor, AuditAction.TASK_LABEL_DETACHED, "TASK", taskId, "Removed label from task");
		Detail updated = tasks.find(company, taskId, actor, false).orElseThrow(ApiException::notFound);
		emitTaskActivityStream(company, taskId, AuditAction.TASK_LABEL_DETACHED, updated.summary().issueKey());
		return updated;
	}

	private void validateParentForHuman(UUID company, UUID parentTaskId, UUID assignedAgentId, boolean allowDelegationCycle) {
		if (parentTaskId == null) return;
		ParentNode parent = tasks.findParentNode(company, parentTaskId).orElseThrow(ApiException::notFound);
		if (parent.hierarchyDepth() + 1 > MAX_HUMAN_HIERARCHY_DEPTH) {
			throw ApiException.invalid("HIERARCHY_DEPTH_EXCEEDED",
				"Subtask hierarchy depth cannot exceed " + MAX_HUMAN_HIERARCHY_DEPTH);
		}
		if (assignedAgentId != null && !allowDelegationCycle) {
			Set<UUID> openAncestors = tasks.findOpenAncestorAssigneeAgentIds(company, parentTaskId);
			if (openAncestors.contains(assignedAgentId)) {
				throw ApiException.conflict("DELEGATION_CYCLE",
					"Cannot assign subtask back to an agent that owns an open ancestor task");
			}
		}
	}

	private void emitTaskActivityStream(UUID companyId, UUID taskId, String action, String detail) {
		ChatService chat = chatServiceProvider == null ? null : chatServiceProvider.getIfAvailable();
		ChatStreamService streams = streamServiceProvider == null ? null : streamServiceProvider.getIfAvailable();
		if (chat == null || streams == null) return;
		try {
			var latest = tasks.listActivity(companyId, taskId, null, null, 1).items();
			if (latest.isEmpty()) return;
			var entry = latest.getFirst();
			afterCommit(() -> {
				try {
					chat.findTaskThread(companyId, taskId).ifPresent(thread ->
						streams.emitTaskActivity(thread.id(), entry));
				} catch (RuntimeException ignored) {
				}
			});
		} catch (RuntimeException ignored) {
		}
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

	private static TaskActorType toTaskActorType(TaskActivityActorType type) {
		if (type == null) return TaskActorType.SYSTEM;
		return switch (type) {
			case USER -> TaskActorType.USER;
			case AGENT -> TaskActorType.AGENT;
			case RUNNER, SYSTEM -> TaskActorType.SYSTEM;
		};
	}

	private void validateBlockedDescriptor(AuthenticatedUser user, UUID company, Changes input) {
		boolean hasBlockedFields = input.waitingOnType() != null || input.waitingOnUserId() != null
			|| input.waitingOnAgentId() != null || input.blockedReason() != null
			|| (input.nextAction() != null && !input.nextAction().isBlank());
		if (!hasBlockedFields) return;
		if (input.status() != TaskStatus.BLOCKED) {
			throw ApiException.invalid("INVALID_BLOCKED_DESCRIPTOR",
				"Waiting-on and blocked reason fields can only be set when status is BLOCKED");
		}
		if (input.waitingOnUserId() != null && input.waitingOnAgentId() != null) {
			throw ApiException.invalid("INVALID_BLOCKED_DESCRIPTOR",
				"A blocked task cannot wait on both a user and an agent simultaneously");
		}
		if (input.waitingOnType() == TaskWaitingOnType.USER) {
			if (input.waitingOnUserId() == null || !companies.isMember(company, input.waitingOnUserId())) {
				throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "waitingOnUserId must belong to the company");
			}
		} else if (input.waitingOnType() == TaskWaitingOnType.AGENT) {
			if (input.waitingOnAgentId() == null) {
				throw ApiException.invalid("INVALID_BLOCKED_DESCRIPTOR", "waitingOnAgentId is required when waitingOnType is AGENT");
			}
			agents.get(user, company, input.waitingOnAgentId());
		} else if (input.waitingOnType() == TaskWaitingOnType.EXTERNAL) {
			if (input.waitingOnUserId() != null || input.waitingOnAgentId() != null) {
				throw ApiException.invalid("INVALID_BLOCKED_DESCRIPTOR", "EXTERNAL waitingOnType cannot include user or agent IDs");
			}
		}
	}

	private void validateDocuments(UUID company, List<UUID> ids) {
		if (ids == null) return;
		if (CollectionUtils.hasDuplicates(ids)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Document links must be unique");
		}
		if (!tasks.lockDocuments(company, ids)) throw ApiException.notFound();
	}

	private void validateLabels(UUID company, List<UUID> labelIds) {
		if (labelIds == null) return;
		if (CollectionUtils.hasDuplicates(labelIds)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Task labels must be unique");
		}
		if (!tasks.lockLabels(company, labelIds)) throw ApiException.notFound();
	}

	private UUID resolveResponsibleUserForCreate(UUID company, UUID creatorAgentId, Changes input) {
		if (input.assignedAgentId() != null) {
			return agents.runtimeAgent(company, input.assignedAgentId()).responsibleUserId();
		}
		if (input.assigneeUserId() != null) {
			return input.assigneeUserId();
		}
		return creatorAgentId != null ? agents.runtimeAgent(company, creatorAgentId).responsibleUserId() : null;
	}

	private UUID validateAssignment(AuthenticatedUser user, UUID actor, UUID company, Changes input, Detail old) {
		TaskAssigneeType assigneeType = input.assigneeType() != null
			? input.assigneeType()
			: input.assignedAgentId() != null ? TaskAssigneeType.AGENT
			: input.assigneeUserId() != null ? TaskAssigneeType.USER : TaskAssigneeType.NONE;

		if (input.assigneeUserId() != null && input.assignedAgentId() != null) {
			throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
				"A task cannot be assigned to both a human user and an agent at the same time");
		}

		UUID responsible = actor;
		if (assigneeType == TaskAssigneeType.AGENT) {
			if (input.assignedAgentId() == null || input.assigneeUserId() != null) {
				throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION", "AGENT assignee requires assignedAgentId and no assigneeUserId");
			}
			AgentProfile agent = agents.get(user, company, input.assignedAgentId());
			boolean changedAgent = old == null || !input.assignedAgentId().equals(old.summary().assignedAgentId());
			if (changedAgent && agent.settings().status() == AgentStatus.ARCHIVED) {
				throw ApiException.invalid("AGENT_ARCHIVED", "Archived agents cannot be assigned to tasks");
			}
			responsible = agent.responsibleUserId();
		} else if (assigneeType == TaskAssigneeType.USER) {
			if (input.assigneeUserId() == null || input.assignedAgentId() != null) {
				throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION", "USER assignee requires assigneeUserId and no assignedAgentId");
			}
			if (!companies.isMember(company, input.assigneeUserId())) {
				throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Assigned user must be a member of the company");
			}
			responsible = input.assigneeUserId();
		} else {
			if (input.assigneeUserId() != null || input.assignedAgentId() != null) {
				throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION", "NONE assignee cannot include user or agent IDs");
			}
		}

		if (input.overrideConnectionId() != null
			&& connections.eligible(responsible, company, input.overrideConnectionId()).isEmpty()) {
			throw ApiException.notFound();
		}
		return responsible;
	}

	private static ApiException versionConflict(int expected, int current) {
		return new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT",
			"Task was updated concurrently. Reload the task and retry.",
			Map.of("expectedVersion", expected, "currentVersion", current));
	}

	private static String normalizeColor(String color) {
		if (color == null || color.isBlank()) return "#6366f1";
		String trimmed = color.strip();
		if (!HEX_COLOR.matcher(trimmed).matches()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Label color must be a #RRGGBB hex value");
		}
		return trimmed.toLowerCase(Locale.ROOT);
	}

	private static String toSlug(String name) {
		String slug = name.toLowerCase(Locale.ROOT)
			.replaceAll("[^a-z0-9]+", "-")
			.replaceAll("^-+|-+$", "");
		return slug.length() > 64 ? slug.substring(0, 64).replaceAll("-+$", "") : slug;
	}
}
