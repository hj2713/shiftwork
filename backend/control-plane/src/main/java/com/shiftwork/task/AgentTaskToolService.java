package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.chat.ChatService;
import com.shiftwork.chat.ChatStreamService;
import com.shiftwork.common.security.CryptoUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.database.repository.TaskRepository.Changes;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.IdempotencyRecord;
import com.shiftwork.database.repository.TaskRepository.ParentNode;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ApprovalModels.*;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.TaskModels.*;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswer;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswerResult;
import com.shiftwork.domain.TaskPhase2Models.TaskClarification;
import com.shiftwork.domain.TaskPhase3Models.*;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.governance.ApprovalService;
import com.shiftwork.run.RunService;
import com.shiftwork.security.AgentToolPrincipal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class AgentTaskToolService {

	private final AgentService agents;
	private final CompanyService companies;
	private final TaskService tasks;
	private final TaskClarificationService clarifications;
	private final TaskBlackboardService blackboard;
	private final ChatService chat;
	private final ChatStreamService streams;
	private final ApprovalService approvals;
	private final RunService runs;
	private final AuditService audit;
	private final JsonMapper json;
	private final ObjectProvider<TaskWorkProductService> workProductServiceProvider;
	private final ObjectProvider<TaskReviewService> reviewServiceProvider;
	private final ObjectProvider<TaskTypeService> taskTypeServiceProvider;
	private final ObjectProvider<TaskTransitionValidator> transitionValidatorProvider;

	@Autowired
	AgentTaskToolService(
		AgentService agents,
		CompanyService companies,
		TaskService tasks,
		TaskClarificationService clarifications,
		TaskBlackboardService blackboard,
		ChatService chat,
		ChatStreamService streams,
		ApprovalService approvals,
		RunService runs,
		AuditService audit,
		JsonMapper json,
		ObjectProvider<TaskWorkProductService> workProductServiceProvider,
		ObjectProvider<TaskReviewService> reviewServiceProvider,
		ObjectProvider<TaskTypeService> taskTypeServiceProvider,
		ObjectProvider<TaskTransitionValidator> transitionValidatorProvider
	) {
		this.agents = agents;
		this.companies = companies;
		this.tasks = tasks;
		this.clarifications = clarifications;
		this.blackboard = blackboard;
		this.chat = chat;
		this.streams = streams;
		this.approvals = approvals;
		this.runs = runs;
		this.audit = audit;
		this.json = json;
		this.workProductServiceProvider = workProductServiceProvider;
		this.reviewServiceProvider = reviewServiceProvider;
		this.taskTypeServiceProvider = taskTypeServiceProvider;
		this.transitionValidatorProvider = transitionValidatorProvider;
	}

	AgentTaskToolService(
		AgentService agents,
		CompanyService companies,
		TaskService tasks,
		TaskClarificationService clarifications,
		TaskBlackboardService blackboard,
		ChatService chat,
		ChatStreamService streams,
		ApprovalService approvals,
		RunService runs,
		AuditService audit,
		JsonMapper json,
		ObjectProvider<TaskWorkProductService> workProductServiceProvider,
		ObjectProvider<TaskReviewService> reviewServiceProvider
	) {
		this(agents, companies, tasks, clarifications, blackboard, chat, streams, approvals, runs, audit, json,
			workProductServiceProvider, reviewServiceProvider, null, null);
	}

	AgentTaskToolService(
		AgentService agents,
		CompanyService companies,
		TaskService tasks,
		TaskClarificationService clarifications,
		TaskBlackboardService blackboard,
		ChatService chat,
		ChatStreamService streams,
		ApprovalService approvals,
		RunService runs,
		AuditService audit,
		JsonMapper json
	) {
		this(agents, companies, tasks, clarifications, blackboard, chat, streams, approvals, runs, audit, json,
			null, null, null, null);
	}

	public record AgentReadyTaskItem(
		UUID id,
		String taskKey,
		String title,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		String assigneeDisplayName,
		UUID parentTaskId,
		String parentTaskKey,
		int hierarchyDepth,
		Instant updatedAt
	) {}

	public record AgentTaskContextView(
		Summary task,
		String description,
		String acceptanceCriteria,
		int contractVersion,
		String contractHash,
		List<UUID> linkedDocIds,
		Map<String, Object> customFields,
		List<TaskWorkProduct> workProducts,
		TaskDependenciesView dependencies,
		List<TaskClarification> pendingClarifications,
		List<ChatMessage> recentMessages
	) {
		public AgentTaskContextView(Summary task, String description, String acceptanceCriteria, int contractVersion,
			String contractHash, List<UUID> linkedDocIds, TaskDependenciesView dependencies,
			List<TaskClarification> pendingClarifications, List<ChatMessage> recentMessages) {
			this(task, description, acceptanceCriteria, contractVersion, contractHash, linkedDocIds,
				Map.of(), List.of(), dependencies, pendingClarifications, recentMessages);
		}
	}

	public record CreateTaskInput(
		String title,
		String description,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		String acceptanceCriteria,
		List<UUID> linkedDocIds,
		List<UUID> labelIds,
		UUID parentTaskId,
		String idempotencyKey,
		Boolean allowDuplicate,
		Boolean strictDepthRejection,
		String taskType,
		Map<String, Object> customFields
	) {
		public CreateTaskInput(String title, String description, TaskStatus status, TaskPriority priority,
			TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId, String acceptanceCriteria,
			List<UUID> linkedDocIds, List<UUID> labelIds, UUID parentTaskId, String idempotencyKey,
			Boolean allowDuplicate, Boolean strictDepthRejection, String taskType) {
			this(title, description, status, priority, assigneeType, assigneeUserId, assignedAgentId,
				acceptanceCriteria, linkedDocIds, labelIds, parentTaskId, idempotencyKey,
				allowDuplicate, strictDepthRejection, taskType, null);
		}
	}

	public record UpdateTaskInput(
		String title,
		String description,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		String acceptanceCriteria,
		Integer expectedVersion,
		Map<String, Object> customFields
	) {
		public UpdateTaskInput(String title, String description, TaskStatus status, TaskPriority priority,
			TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId,
			String acceptanceCriteria, Integer expectedVersion) {
			this(title, description, status, priority, assigneeType, assigneeUserId, assignedAgentId,
				acceptanceCriteria, expectedVersion, null);
		}
	}

	public record CreateTaskResult(
		AgentTaskCreationStatus outcomeStatus,
		Detail task,
		ApprovalRequest approval,
		UUID flattenedFromParentId,
		UUID effectiveParentTaskId,
		int effectiveHierarchyDepth
	) {}

	public List<AgentReadyTaskItem> listReady(AgentToolPrincipal principal, UUID companyId,
		boolean unassignedOnly, boolean mineOnly, Integer limit) {
		AgentProfile caller = verifyCallerScope(principal, companyId, false);
		return tasks.listReadyForAgent(companyId, caller.id(), unassignedOnly, mineOnly, limit).stream()
			.map(s -> new AgentReadyTaskItem(
				s.id(), s.issueKey(), s.title(), s.status(), s.priority(),
				s.assigneeType(), s.assigneeUserId(), s.assignedAgentId(), s.assigneeDisplayName(),
				s.parentTaskId(), s.parentTaskKey(), s.hierarchyDepth(), s.updatedAt()))
			.toList();
	}

	public AgentTaskContextView getContext(AgentToolPrincipal principal, UUID companyId, UUID taskId) {
		verifyCallerScope(principal, companyId, false);
		Detail task = tasks.runtimeTask(companyId, taskId, null);
		TaskDependenciesView deps = tasks.getDependenciesInternal(companyId, taskId);
		List<TaskClarification> pending = clarifications.listForPrompt(companyId, taskId).stream()
			.filter(c -> c.status() == TaskClarificationStatus.PENDING)
			.toList();
		List<ChatMessage> recentMessages = chat.findTaskThread(companyId, taskId)
			.map(thread -> chat.recentMessagesForPrompt(companyId, thread.id(), 20))
			.orElse(List.of());
		TaskWorkProductService wpService = workProductServiceProvider == null ? null : workProductServiceProvider.getIfAvailable();
		List<TaskWorkProduct> workProducts = wpService == null ? List.of() : wpService.listRuntime(companyId, taskId);
		return new AgentTaskContextView(
			task.summary(),
			task.description(),
			task.acceptanceCriteria(),
			task.summary().contractVersion(),
			task.contractHash(),
			task.linkedDocIds(),
			task.customFields(),
			workProducts,
			deps,
			pending,
			recentMessages);
	}

	@Transactional
	public CreateTaskResult createTask(AgentToolPrincipal principal, UUID companyId, CreateTaskInput input) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		caller = agents.lockRuntimeAgent(companyId, caller.id());
		if (input == null || TextUtils.isBlank(input.title())) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Task title is required");
		}
		String cleanTitle = input.title().strip();
		if (cleanTitle.length() > 240 || cleanTitle.indexOf(0) >= 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid task title");
		}

		AgentSettings.Permissions perms = caller.settings().permissions();
		if (perms.taskCreationMode() == TaskCreationMode.DISABLED) {
			throw new ApiException(HttpStatus.FORBIDDEN, "AGENT_TASK_CREATION_DISABLED",
				"This agent is not permitted to create or propose tasks.");
		}
		String effectiveTaskTypeKey = TextUtils.stripToNull(input.taskType());
		if (effectiveTaskTypeKey != null) {
			effectiveTaskTypeKey = effectiveTaskTypeKey.toUpperCase(Locale.ROOT);
		}
		if (!perms.allowedTaskTypes().isEmpty()) {
			String checkType = effectiveTaskTypeKey == null ? "GENERAL" : effectiveTaskTypeKey;
			boolean allowed = perms.allowedTaskTypes().stream()
				.anyMatch(t -> t != null && t.strip().equalsIgnoreCase(checkType));
			if (!allowed) {
				throw new ApiException(HttpStatus.FORBIDDEN, "AGENT_TASK_TYPE_FORBIDDEN",
					"Agent is not permitted to create tasks of type: " + checkType);
			}
		}

		String cleanIdempotencyKey = TextUtils.stripToNull(input.idempotencyKey());
		String requestHash = computeRequestHash(cleanTitle, input, effectiveTaskTypeKey);
		if (cleanIdempotencyKey != null) {
			Optional<IdempotencyRecord> existingOpt = tasks.findCreateIdempotency(companyId, caller.id(), cleanIdempotencyKey);
			if (existingOpt.isPresent()) {
				IdempotencyRecord rec = existingOpt.get();
				if (!requestHash.equals(rec.requestSha256())) {
					throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
						"idempotencyKey was already used with a different task payload.");
				}
				Detail existingTask = rec.taskId() == null ? null : tasks.runtimeTask(companyId, rec.taskId(), null);
				ApprovalRequest existingApproval = rec.approvalId() == null ? null
					: approvals.findForCompany(companyId, rec.approvalId()).orElse(null);
				UUID effectiveParent = existingTask != null ? existingTask.summary().parentTaskId() : null;
				int effectiveDepth = existingTask != null ? existingTask.summary().hierarchyDepth() : 0;
				return new CreateTaskResult(AgentTaskCreationStatus.DEDUPLICATED,
					existingTask, existingApproval, null, effectiveParent, effectiveDepth);
			}
		}

		if (perms.maxTasksPerRun() != null && principal.runId() != null) {
			int runUsed = tasks.countRunTasksCreated(companyId, caller.id(), principal.runId())
				+ approvals.countRunTaskProposals(companyId, caller.id(), principal.runId());
			if (runUsed >= perms.maxTasksPerRun()) {
				throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "AGENT_TASK_QUOTA_EXCEEDED",
					"Agent reached per-run task creation limit (" + perms.maxTasksPerRun() + ").");
			}
		}
		if (perms.maxTasksPerHour() != null) {
			Instant oneHourAgo = Instant.now().minus(1, ChronoUnit.HOURS);
			int hourlyUsed = tasks.countAgentTasksCreatedSince(companyId, caller.id(), oneHourAgo)
				+ approvals.countUnmaterializedTaskProposalsSince(companyId, caller.id(), oneHourAgo);
			if (hourlyUsed >= perms.maxTasksPerHour()) {
				throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "AGENT_TASK_QUOTA_EXCEEDED",
					"Agent reached hourly task creation limit (" + perms.maxTasksPerHour() + ").");
			}
		}

		TaskAssigneeType resolvedType = input.assigneeType() != null
			? input.assigneeType()
			: input.assignedAgentId() != null ? TaskAssigneeType.AGENT
			: input.assigneeUserId() != null ? TaskAssigneeType.USER : TaskAssigneeType.NONE;
		validateAssigneeScope(companyId, perms, resolvedType, input.assigneeUserId(), input.assignedAgentId(), null, true);

		// Hierarchy depth flattening (Paperclip MAX_AGENT_TASK_HIERARCHY_DEPTH = 2 default)
		UUID effectiveParentTaskId = input.parentTaskId();
		UUID flattenedFromParentId = null;
		int effectiveDepth = 0;
		if (effectiveParentTaskId != null) {
			int maxDepthLimit = perms.maxAgentHierarchyDepth() == null ? 2 : perms.maxAgentHierarchyDepth();
			int maxAllowedParentDepth = maxDepthLimit - 2; // maxDepth=2 => parent depth 0 allowed (child depth 1)
			ParentNode parent = tasks.findParentNode(companyId, effectiveParentTaskId).orElseThrow(ApiException::notFound);
			if (parent.hierarchyDepth() > maxAllowedParentDepth) {
				if (Boolean.TRUE.equals(input.strictDepthRejection())) {
					throw ApiException.invalid("AGENT_HIERARCHY_DEPTH_EXCEEDED",
						"Agent cannot create subtasks deeper than depth " + maxDepthLimit);
				}
				flattenedFromParentId = effectiveParentTaskId;
				if (maxAllowedParentDepth < 0) {
					effectiveParentTaskId = null;
					effectiveDepth = 0;
				} else {
					ParentNode cursor = parent;
					while (cursor != null && cursor.hierarchyDepth() > maxAllowedParentDepth) {
						cursor = cursor.parentTaskId() == null
							? null
							: tasks.findParentNode(companyId, cursor.parentTaskId()).orElse(null);
					}
					effectiveParentTaskId = cursor == null ? null : cursor.id();
					effectiveDepth = cursor == null ? 0 : cursor.hierarchyDepth() + 1;
				}
			} else {
				effectiveDepth = parent.hierarchyDepth() + 1;
			}
		}

		// Delegation cycle check (cannot delegate subtask back to an open ancestor's assigned agent)
		if (effectiveParentTaskId != null && resolvedType == TaskAssigneeType.AGENT && input.assignedAgentId() != null) {
			Set<UUID> openAncestors = tasks.findOpenAncestorAssigneeAgentIds(companyId, effectiveParentTaskId);
			if (openAncestors.contains(input.assignedAgentId())) {
				throw ApiException.conflict("DELEGATION_CYCLE",
					"Cannot create or assign a subtask back to an agent that already owns an open ancestor task.");
			}
		}

		// Duplicate open-title guard under same parent
		if (!Boolean.TRUE.equals(input.allowDuplicate())) {
			String normalized = cleanTitle.toLowerCase(Locale.ROOT);
			var existingOpen = tasks.findOpenDuplicateByTitle(companyId, effectiveParentTaskId, normalized);
			if (existingOpen.isPresent()) {
				TaskRef dup = existingOpen.get();
				throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_OPEN_TASK",
					"An open task with the same title already exists under this parent: " + dup.taskKey(),
					Map.of("existingTaskId", dup.id(), "existingTaskKey", dup.taskKey()));
			}
			var existingProposal = approvals.findPendingOpenTitleTaskProposal(companyId, effectiveParentTaskId, normalized);
			if (existingProposal.isPresent()) {
				throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_OPEN_TASK",
					"A pending task proposal with the same title already exists under this parent.",
					Map.of("existingApprovalId", existingProposal.get().id()));
			}
		}

		TaskStatus initialStatus = input.status() == null ? TaskStatus.TODO : input.status();
		if (initialStatus == TaskStatus.IN_PROGRESS) {
			initialStatus = TaskStatus.TODO;
		}
		TaskPriority priority = input.priority() == null ? TaskPriority.MEDIUM : input.priority();
		Changes changes = new Changes(
			cleanTitle,
			TextUtils.stripToNull(input.description()),
			initialStatus,
			priority,
			resolvedType,
			input.assigneeUserId(),
			input.assignedAgentId(),
			null,
			null,
			input.linkedDocIds() == null ? List.of() : input.linkedDocIds(),
			TextUtils.stripToNull(input.acceptanceCriteria()),
			input.labelIds() == null ? List.of() : input.labelIds(),
			null,
			null, null, null, null, null,
			effectiveParentTaskId,
			null,
			effectiveTaskTypeKey,
			input.customFields(),
			null,
			Set.of());

		if (perms.taskCreationMode() == TaskCreationMode.PROPOSE_APPROVAL) {
			// Validate type schema and two-stage mandatory gates upfront before queueing proposal.
			TaskTypeService typeService = taskTypeServiceProvider == null ? null : taskTypeServiceProvider.getIfAvailable();
			Map<String, Object> normalizedCustom = input.customFields();
			if (typeService != null) {
				TaskTypeDefinition resolvedTaskType = typeService.resolveForTask(companyId, null, effectiveTaskTypeKey);
				normalizedCustom = typeService.validateAndNormalizeCustomFields(
					resolvedTaskType, input.customFields(), Map.of(), false);
				effectiveTaskTypeKey = resolvedTaskType.key();
				TaskTransitionValidator validator = transitionValidatorProvider == null
					? null : transitionValidatorProvider.getIfAvailable();
				if (validator != null) {
					validator.validate(resolvedTaskType, new TaskTransitionValidator.CandidateSnapshot(
						initialStatus,
						changes.description(),
						changes.acceptanceCriteria(),
						changes.assigneeType(),
						changes.priority(),
						changes.dueAt(),
						changes.linkedDocIds(),
						normalizedCustom
					), false);
				}
			}
			Map<String, Object> proposalPayload = new LinkedHashMap<>();
			proposalPayload.put("title", changes.title());
			if (changes.description() != null) proposalPayload.put("description", changes.description());
			proposalPayload.put("status", changes.status().name());
			proposalPayload.put("priority", changes.priority().name());
			if (effectiveTaskTypeKey != null) proposalPayload.put("taskTypeKey", effectiveTaskTypeKey);
			if (normalizedCustom != null && !normalizedCustom.isEmpty()) {
				proposalPayload.put("customFields", normalizedCustom);
			}
			proposalPayload.put("assigneeType", changes.assigneeType().name());
			if (changes.assigneeUserId() != null) proposalPayload.put("assigneeUserId", changes.assigneeUserId().toString());
			if (changes.assignedAgentId() != null) proposalPayload.put("assignedAgentId", changes.assignedAgentId().toString());
			if (changes.acceptanceCriteria() != null) proposalPayload.put("acceptanceCriteria", changes.acceptanceCriteria());
			if (!changes.linkedDocIds().isEmpty()) {
				proposalPayload.put("linkedDocIds", changes.linkedDocIds().stream().map(UUID::toString).toList());
			}
			if (!changes.labelIds().isEmpty()) {
				proposalPayload.put("labelIds", changes.labelIds().stream().map(UUID::toString).toList());
			}
			if (effectiveParentTaskId != null) {
				proposalPayload.put("parentTaskId", effectiveParentTaskId.toString());
				tasks.findParentNode(companyId, effectiveParentTaskId).ifPresent(p -> {
					proposalPayload.put("parentTaskKey", p.taskKey());
					proposalPayload.put("parentIssueKey", p.taskKey());
				});
			}
			if (flattenedFromParentId != null) {
				proposalPayload.put("flattenedFromParentId", flattenedFromParentId.toString());
			}
			ApprovalActionKind kind = effectiveParentTaskId != null
				? ApprovalActionKind.CREATE_SUBTASKS : ApprovalActionKind.CREATE_TASK;
			String summary = TextUtils.truncate((effectiveParentTaskId != null ? "Propose subtask: " : "Propose task: ")
				+ changes.title(), 500);
			ApprovalRequest approval = approvals.createAgentTaskProposal(
				companyId, caller.id(), principal.runId(), effectiveParentTaskId, kind, summary, proposalPayload, "LOW");
			if (cleanIdempotencyKey != null) {
				tasks.saveCreateIdempotency(companyId, caller.id(), cleanIdempotencyKey, null, approval.id(), requestHash);
			}
			if (effectiveParentTaskId != null) {
				tasks.recordCustomActivity(companyId, effectiveParentTaskId, TaskActivityActorType.AGENT,
					null, caller.id(), principal.runId(), "task.proposed_by_agent", TaskActivityCategory.CHANGES,
					List.of(), "Proposed subtask \"" + changes.title() + "\" for owner approval",
					Map.of("approvalId", approval.id().toString()));
				var latest = tasks.runtimeListActivity(companyId, effectiveParentTaskId, null, null, 1).items();
				if (!latest.isEmpty()) {
					chat.findTaskThread(companyId, effectiveParentTaskId).ifPresent(thread ->
						streams.emitTaskActivity(thread.id(), latest.getFirst()));
				}
			}
			audit.record(companyId, caller.id(), principal.runId(), null, AuditAction.TASK_PROPOSED_BY_AGENT,
				"APPROVAL", approval.id(), "Proposed task: " + changes.title());
			return new CreateTaskResult(AgentTaskCreationStatus.PROPOSED, null, approval,
				flattenedFromParentId, effectiveParentTaskId, effectiveDepth);
		}

		Detail created = tasks.createFromAgent(companyId, caller.id(), principal.runId(), changes);
		if (flattenedFromParentId != null) {
			tasks.recordCustomActivity(companyId, created.summary().id(), TaskActivityActorType.SYSTEM,
				null, null, principal.runId(), "task.hierarchy_flattened", TaskActivityCategory.CHANGES,
				List.of(), "Flattened subtask creation under parent depth cap (" + perms.maxAgentHierarchyDepth() + ")",
				Map.of("requestedParentTaskId", flattenedFromParentId.toString(),
					"effectiveParentTaskId", String.valueOf(effectiveParentTaskId)));
		}
		if (cleanIdempotencyKey != null) {
			tasks.saveCreateIdempotency(companyId, caller.id(), cleanIdempotencyKey, created.summary().id(), null, requestHash);
		}
		return new CreateTaskResult(AgentTaskCreationStatus.CREATED, created, null,
			flattenedFromParentId, effectiveParentTaskId, created.summary().hierarchyDepth());
	}

	@Transactional
	public Detail updateTask(AgentToolPrincipal principal, UUID companyId, UUID taskId, UpdateTaskInput input) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		Detail old = tasks.runtimeTask(companyId, taskId, null);
		if (input == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Update payload is required");
		}
		if (input.assigneeUserId() != null && input.assignedAgentId() != null) {
			throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
				"A task cannot be assigned to both a human user and an agent at the same time");
		}
		TaskAssigneeType nextType = input.assigneeType() != null
			? input.assigneeType()
			: input.assignedAgentId() != null ? TaskAssigneeType.AGENT
			: input.assigneeUserId() != null ? TaskAssigneeType.USER : old.summary().assigneeType();
		UUID nextUser = nextType == TaskAssigneeType.USER
			? (input.assigneeUserId() != null ? input.assigneeUserId() : old.summary().assigneeUserId()) : null;
		UUID nextAgent = nextType == TaskAssigneeType.AGENT
			? (input.assignedAgentId() != null ? input.assignedAgentId() : old.summary().assignedAgentId()) : null;

		AgentSettings.Permissions perms = caller.settings().permissions();
		boolean assigneeChanged = !Objects.equals(nextType, old.summary().assigneeType())
			|| !Objects.equals(nextUser, old.summary().assigneeUserId())
			|| !Objects.equals(nextAgent, old.summary().assignedAgentId());
		if (assigneeChanged) {
			validateAssigneeScope(companyId, perms, nextType, nextUser, nextAgent, old.summary().parentTaskId(), true);
		}

		Changes next = new Changes(
			TextUtils.isBlank(input.title()) ? old.summary().title() : input.title().strip(),
			input.description() != null ? input.description() : old.description(),
			input.status() != null ? input.status() : old.summary().status(),
			input.priority() != null ? input.priority() : old.summary().priority(),
			nextType,
			nextUser,
			nextAgent,
			old.overrideConnectionId(),
			old.dueAt(),
			old.linkedDocIds(),
			input.acceptanceCriteria() != null ? input.acceptanceCriteria() : old.acceptanceCriteria(),
			old.summary().labels().stream().map(TaskLabel::id).toList(),
			input.expectedVersion(),
			null, null, null, null, null,
			old.summary().parentTaskId(),
			old.summary().taskTypeId(),
			old.summary().taskTypeKey(),
			input.customFields(),
			old.summary().reviewPolicy(),
			Set.of());
		return tasks.updateFromAgent(companyId, caller.id(), principal.runId(), taskId, next, old);
	}

	private void validateAssigneeScope(UUID companyId, AgentSettings.Permissions perms,
		TaskAssigneeType resolvedType, UUID assigneeUserId, UUID assignedAgentId,
		UUID parentTaskId, boolean verifyTargetStatus) {
		if (assigneeUserId != null && assignedAgentId != null) {
			throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
				"A task cannot be assigned to both a human user and an agent at the same time");
		}
		if (resolvedType == TaskAssigneeType.AGENT) {
			if (assignedAgentId == null) {
				throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION", "assignedAgentId is required for AGENT assignee");
			}
			if (!Boolean.TRUE.equals(perms.canAssignToAgents())) {
				throw new ApiException(HttpStatus.FORBIDDEN, "AGENT_ASSIGNMENT_FORBIDDEN",
					"Agent is not allowed to assign tasks to agents.");
			}
			if (!perms.allowedAssigneeAgentIds().isEmpty()
				&& !perms.allowedAssigneeAgentIds().contains(assignedAgentId)) {
				throw new ApiException(HttpStatus.FORBIDDEN, "AGENT_ASSIGNEE_NOT_ALLOWED",
					"Target agent is outside this agent's allowed assignee scope.");
			}
			if (verifyTargetStatus) {
				AgentProfile targetAgent;
				try {
					targetAgent = agents.runtimeAgent(companyId, assignedAgentId);
				} catch (ApiException ex) {
					throw ApiException.invalid("TARGET_AGENT_NOT_FOUND", "Target assignee agent does not belong to this company");
				}
				if (targetAgent.settings().status() != AgentStatus.ACTIVE) {
					throw ApiException.invalid("TARGET_AGENT_UNAVAILABLE",
						"Cannot assign task to an inactive or paused agent (" + targetAgent.settings().status() + ")");
				}
			}
			if (parentTaskId != null) {
				Set<UUID> openAncestors = tasks.findOpenAncestorAssigneeAgentIds(companyId, parentTaskId);
				if (openAncestors.contains(assignedAgentId)) {
					throw ApiException.conflict("DELEGATION_CYCLE",
						"Cannot assign subtask back to an agent that already owns an open ancestor task.");
				}
			}
		} else if (resolvedType == TaskAssigneeType.USER) {
			if (assigneeUserId == null) {
				throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION", "assigneeUserId is required for USER assignee");
			}
			if (!Boolean.TRUE.equals(perms.canAssignToHumans())) {
				throw new ApiException(HttpStatus.FORBIDDEN, "HUMAN_ASSIGNMENT_FORBIDDEN",
					"Agent is not allowed to assign tasks to human members.");
			}
			if (!companies.isMember(companyId, assigneeUserId)) {
				throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Assigned user must belong to the company");
			}
		} else if (assigneeUserId != null || assignedAgentId != null) {
			throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION", "NONE assignee cannot include user or agent IDs");
		}
	}

	@Transactional
	public TaskBlackboardService.PostCommentResult comment(AgentToolPrincipal principal, UUID companyId, UUID taskId,
		String body, List<UUID> mentionAgentIds, List<UUID> mentionUserIds, UUID replyToMessageId,
		String clientRequestId) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		return blackboard.postAgentComment(companyId, principal.ownerUserId(), caller.id(), principal.runId(), taskId,
			new TaskBlackboardService.PostCommentInput(
				body, mentionAgentIds, mentionUserIds, replyToMessageId, clientRequestId,
				caller.id(), principal.runId(), null));
	}

	@Transactional
	public TaskClarification askClarification(AgentToolPrincipal principal, UUID companyId, UUID taskId,
		TaskClarificationService.CreateInput input) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		Detail task = tasks.runtimeTask(companyId, taskId, null);
		var agentInput = new TaskClarificationService.CreateInput(
			input.question(),
			input.options(),
			input.allowFreeText(),
			input.addresseeType(),
			input.addresseeUserId(),
			input.addresseeAgentId(),
			input.resolverPolicy(),
			caller.id(),
			principal.runId(),
			input.nextAction(),
			input.pauseActiveRun(),
			input.expiresAt());
		return clarifications.createInternal(null, principal.ownerUserId(), companyId, task, agentInput);
	}

	@Transactional
	public ClarificationAnswerResult answerClarification(AgentToolPrincipal principal, UUID companyId, UUID taskId,
		UUID clarificationId, ClarificationAnswer answer) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		return clarifications.answerFromAgent(
			principal.ownerUserId(), companyId, caller.id(), principal.runId(), taskId, clarificationId, answer);
	}

	@Transactional
	public TaskRelation linkRelation(AgentToolPrincipal principal, UUID companyId, UUID taskId,
		UUID targetTaskId, TaskRelationType relationType, String direction) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		return tasks.addRelationFromAgent(companyId, caller.id(), principal.runId(), taskId,
			targetTaskId, relationType, direction);
	}

	public List<TaskWorkProduct> listWorkProducts(AgentToolPrincipal principal, UUID companyId, UUID taskId) {
		verifyCallerScope(principal, companyId, false);
		tasks.runtimeTask(companyId, taskId, null);
		TaskWorkProductService wpService = workProductServiceProvider == null ? null : workProductServiceProvider.getIfAvailable();
		return wpService == null ? List.of() : wpService.listRuntime(companyId, taskId);
	}

	@Transactional
	public TaskWorkProduct linkWorkProduct(
		AgentToolPrincipal principal,
		UUID companyId,
		UUID taskId,
		TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		String externalId,
		String title,
		String url,
		String branchName,
		String commitSha,
		String baseCommitSha,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		Map<String, Object> metadata
	) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		TaskWorkProductService wpService = workProductServiceProvider == null ? null : workProductServiceProvider.getIfAvailable();
		if (wpService == null) throw ApiException.notFound();
		return wpService.createFromAgent(
			companyId, caller.id(), principal.runId(), taskId,
			productType, provider, externalId, title, url,
			branchName, commitSha, baseCommitSha, diffStat, status, isPrimary, metadata);
	}

	@Transactional
	public TaskReviewDecision submitReview(
		AgentToolPrincipal principal,
		UUID companyId,
		UUID taskId,
		TaskReviewOutcome outcome,
		String note,
		UUID workProductId
	) {
		AgentProfile caller = verifyCallerScope(principal, companyId, true);
		TaskReviewService revService = reviewServiceProvider == null ? null : reviewServiceProvider.getIfAvailable();
		if (revService == null) throw ApiException.notFound();
		return revService.submitAgentDecision(
			companyId, caller.id(), principal.runId(), taskId, outcome, note, workProductId);
	}

	private AgentProfile verifyCallerScope(AgentToolPrincipal principal, UUID companyId, boolean writeOperation) {
		if (principal == null || companyId == null || !companyId.equals(principal.companyId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED",
				"Capability token is not authorized for this company.");
		}
		if (writeOperation) {
			companies.requireNotEmergencyPaused(companyId);
		}
		AgentProfile agent = agents.runtimeAgent(companyId, principal.agentId());
		if (agent.settings().status() != AgentStatus.ACTIVE) {
			throw new ApiException(HttpStatus.FORBIDDEN, "AGENT_NOT_ACTIVE",
				"Agent is not active for tool execution.");
		}
		var runOpt = runs.findRuntimeRun(companyId, principal.runId());
		if (runOpt.isEmpty() || !principal.agentId().equals(runOpt.get().agentId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED",
				"Run context is invalid or does not belong to this agent.");
		}
		if (writeOperation && runOpt.get().status().isTerminal()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "RUN_NOT_ACTIVE",
				"Run has ended and can no longer mutate company tasks.");
		}
		return agent;
	}

	private String computeRequestHash(String cleanTitle, CreateTaskInput input, String effectiveTaskTypeKey) {
		Map<String, Object> canonical = new LinkedHashMap<>();
		canonical.put("title", cleanTitle.toLowerCase(Locale.ROOT));
		canonical.put("description", TextUtils.stripToNull(input.description()));
		canonical.put("status", input.status() == null ? "" : input.status().name());
		canonical.put("priority", input.priority() == null ? TaskPriority.MEDIUM.name() : input.priority().name());
		canonical.put("assigneeType", input.assigneeType() == null ? "" : input.assigneeType().name());
		canonical.put("parentTaskId", input.parentTaskId() == null ? "" : input.parentTaskId().toString());
		canonical.put("assignedAgentId", input.assignedAgentId() == null ? "" : input.assignedAgentId().toString());
		canonical.put("assigneeUserId", input.assigneeUserId() == null ? "" : input.assigneeUserId().toString());
		canonical.put("acceptanceCriteria", TextUtils.stripToNull(input.acceptanceCriteria()));
		canonical.put("linkedDocIds", input.linkedDocIds() == null ? List.of()
			: input.linkedDocIds().stream().map(UUID::toString).toList());
		canonical.put("labelIds", input.labelIds() == null ? List.of()
			: input.labelIds().stream().map(UUID::toString).toList());
		canonical.put("taskTypeKey", effectiveTaskTypeKey == null ? "" : effectiveTaskTypeKey);
		canonical.put("customFields", input.customFields() == null ? Map.of() : new TreeMap<>(input.customFields()));
		canonical.put("allowDuplicate", Boolean.TRUE.equals(input.allowDuplicate()));
		canonical.put("strictDepthRejection", Boolean.TRUE.equals(input.strictDepthRejection()));
		return CryptoUtils.sha256Hex(json.writeValueAsString(canonical));
	}
}
