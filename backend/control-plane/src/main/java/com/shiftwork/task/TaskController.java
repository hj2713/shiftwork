package com.shiftwork.task;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.TaskRepository.Changes;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.SourceChat;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.database.repository.TaskRepository.TaskFilter;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.*;
import com.shiftwork.domain.TaskPhase2Models.TaskRadarSummary;
import com.shiftwork.domain.TaskPhase3Models.*;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewStatusView;
import com.shiftwork.domain.TaskPhase4Models.TaskTriageSuggestion;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.task.TaskWorkProductService.WorkProductDiffView;
import com.shiftwork.task.TaskWorkProductService.WorkProductMergeView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@RestController
@RequestMapping("/api/companies/{companyId}/tasks")
class TaskController {
	private final TaskService tasks;
	private final TaskTriageService triage;
	private final TaskWorkProductService workProducts;
	private final TaskReviewService reviews;

	@Autowired
	TaskController(TaskService tasks, TaskTriageService triage,
		TaskWorkProductService workProducts, TaskReviewService reviews) {
		this.tasks = tasks;
		this.triage = triage;
		this.workProducts = workProducts;
		this.reviews = reviews;
	}

	TaskController(TaskService tasks) {
		this(tasks, null, null, null);
	}

	record Create(
		@NotBlank @Size(max = 240) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String description,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		UUID overrideConnectionId,
		Instant dueAt,
		@Size(max = 20) List<@NotNull UUID> linkedDocIds,
		@Size(max = 16000) @Pattern(regexp = "[^\\x00]*") String acceptanceCriteria,
		@Size(max = 20) List<@NotNull UUID> labelIds,
		UUID parentTaskId,
		Boolean allowDelegationCycle,
		UUID taskTypeId,
		@Size(max = 64) String taskTypeKey,
		@Size(max = 64) String taskType,
		Map<String, Object> customFields,
		TaskReviewPolicy reviewPolicy
	) {}

	record TaskDetail(
		@JsonUnwrapped Summary summary,
		String description,
		String goalSnapshot,
		List<UUID> linkedDocIds,
		String latestReportText,
		UUID latestReportRunId,
		String latestReportSource,
		String createdByLabel,
		Instant createdAt,
		UUID overrideConnectionId,
		Instant dueAt,
		SourceChat sourceChat,
		UUID createdByUserId,
		UUID createdByAgentId,
		UUID createdByRunId,
		UUID responsibleUserId,
		Instant startedAt,
		Instant completedAt,
		Instant cancelledAt,
		String acceptanceCriteria,
		String contractHash,
		Instant contractUpdatedAt,
		UUID latestRunId,
		RunStatus latestRunStatus,
		Integer latestRunContractVersion,
		List<TaskParticipant> participants,
		Instant lastReadAt,
		Instant archivedFromInboxAt,
		Map<String, Object> customFields,
		List<TaskUnblockedNotice> unblockedTasks
	) {
		TaskDetail {
			unblockedTasks = unblockedTasks == null ? List.of() : List.copyOf(unblockedTasks);
		}

		static TaskDetail from(Detail detail) {
			return from(detail, List.of());
		}

		static TaskDetail from(Detail detail, List<TaskUnblockedNotice> unblockedTasks) {
			return new TaskDetail(
				detail.summary(),
				detail.description(),
				detail.goalSnapshot(),
				detail.linkedDocIds(),
				detail.latestReportText(),
				detail.latestReportRunId(),
				detail.latestReportSource(),
				detail.createdByLabel(),
				detail.createdAt(),
				detail.overrideConnectionId(),
				detail.dueAt(),
				detail.sourceChat(),
				detail.createdByUserId(),
				detail.createdByAgentId(),
				detail.createdByRunId(),
				detail.responsibleUserId(),
				detail.startedAt(),
				detail.completedAt(),
				detail.cancelledAt(),
				detail.acceptanceCriteria(),
				detail.contractHash(),
				detail.contractUpdatedAt(),
				detail.latestRunId(),
				detail.latestRunStatus(),
				detail.latestRunContractVersion(),
				detail.participants(),
				detail.lastReadAt(),
				detail.archivedFromInboxAt(),
				detail.customFields(),
				unblockedTasks
			);
		}
	}

	record AddParticipant(
		TaskParticipantType participantType,
		UUID userId,
		UUID agentId,
		@NotNull TaskParticipantRole role
	) {}

	record Patch(ObjectNode fields) {
		private static final Set<String> SUPPORTED = Set.of(
			"title", "description", "status", "priority",
			"assigneeType", "assigneeUserId", "assignedAgentId",
			"overrideConnectionId", "dueAt", "linkedDocIds",
			"acceptanceCriteria", "labelIds", "expectedVersion",
			"waitingOnType", "waitingOnUserId", "waitingOnAgentId", "blockedReason", "nextAction",
			"parentTaskId", "allowDelegationCycle",
			"taskTypeId", "taskTypeKey", "taskType", "customFields", "reviewPolicy");

		Patch {
			if (!SUPPORTED.containsAll(fields.propertyNames())) throw invalid();
		}

		boolean allowDelegationCycle() {
			JsonNode v = fields.get("allowDelegationCycle");
			return v != null && v.isBoolean() && v.asBoolean();
		}

		Integer expectedVersion() {
			JsonNode v = fields.get("expectedVersion");
			if (v == null || v.isNull()) return null;
			if (!v.isIntegralNumber() || v.asInt() < 1) throw invalid();
			return v.asInt();
		}

		Changes apply(Detail old) {
			try {
				String title = text("title", old.summary().title(), 240);
				String description = text("description", old.description(), 4000);
				var status = required("status", old.summary().status(), TaskStatus::valueOf);
				var priority = required("priority", old.summary().priority(), TaskPriority::valueOf);
				String acceptanceCriteria = text("acceptanceCriteria", old.acceptanceCriteria(), 16000);
				if (title == null || title.isBlank()) throw invalid();

				ResolvedAssignee resolved = resolveAssignee(old);
				TaskWaitingOnType waitingOnType = parse("waitingOnType", null, TaskWaitingOnType::valueOf);
				UUID waitingOnUserId = parse("waitingOnUserId", null, UUID::fromString);
				UUID waitingOnAgentId = parse("waitingOnAgentId", null, UUID::fromString);
				if (waitingOnType == null) {
					if (waitingOnUserId != null) waitingOnType = TaskWaitingOnType.USER;
					else if (waitingOnAgentId != null) waitingOnType = TaskWaitingOnType.AGENT;
				}
				boolean hasTypeId = fields.has("taskTypeId") && !fields.get("taskTypeId").isNull();
				boolean hasTypeKey = (fields.has("taskTypeKey") && !fields.get("taskTypeKey").isNull())
					|| (fields.has("taskType") && !fields.get("taskType").isNull());
				String resolvedTypeKey = hasTypeKey
					? (fields.has("taskTypeKey")
						? text("taskTypeKey", old.summary().taskTypeKey(), 64)
						: text("taskType", old.summary().taskTypeKey(), 64))
					: (hasTypeId ? null : old.summary().taskTypeKey());
				UUID resolvedTypeId = hasTypeId
					? parse("taskTypeId", old.summary().taskTypeId(), UUID::fromString)
					: (hasTypeKey ? null : old.summary().taskTypeId());
				TaskReviewPolicy resolvedPolicy = parse("reviewPolicy", old.summary().reviewPolicy(), TaskReviewPolicy::valueOf);
				Map<String, Object> customFields = customFieldsMap();
				return new Changes(
					title.strip(),
					description,
					status,
					priority,
					resolved.type(),
					resolved.userId(),
					resolved.agentId(),
					parse("overrideConnectionId", old.overrideConnectionId(), UUID::fromString),
					parse("dueAt", old.dueAt(), Instant::parse),
					uuidList("linkedDocIds"),
					acceptanceCriteria,
					uuidList("labelIds"),
					expectedVersion(),
					waitingOnType,
					waitingOnUserId,
					waitingOnAgentId,
					parse("blockedReason", null, TaskBlockedReason::valueOf),
					text("nextAction", null, 500),
					parse("parentTaskId", old.summary().parentTaskId(), UUID::fromString),
					resolvedTypeId,
					resolvedTypeKey,
					customFields,
					resolvedPolicy,
					Set.of());
			} catch (IllegalArgumentException | java.time.DateTimeException ex) {
				throw invalid();
			}
		}

		private Map<String, Object> customFieldsMap() {
			var node = fields.get("customFields");
			if (node == null || node.isNull()) return null;
			if (!node.isObject()) throw invalid();
			Map<String, Object> map = new LinkedHashMap<>();
			JsonMapper mapper = JsonMapper.builder().build();
			for (var prop : node.properties()) {
				JsonNode val = prop.getValue();
				map.put(prop.getKey(), val == null || val.isNull() ? null : mapper.convertValue(val, Object.class));
			}
			return map;
		}

		private record ResolvedAssignee(TaskAssigneeType type, UUID userId, UUID agentId) {}

		private ResolvedAssignee resolveAssignee(Detail old) {
			boolean hasType = fields.has("assigneeType");
			boolean hasUser = fields.has("assigneeUserId");
			boolean hasAgent = fields.has("assignedAgentId");
			UUID reqUser = parse("assigneeUserId", null, UUID::fromString);
			UUID reqAgent = parse("assignedAgentId", null, UUID::fromString);

			if (reqUser != null && reqAgent != null) {
				throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
					"A task cannot be assigned to both a human user and an agent at the same time");
			}

			if (hasType) {
				var typeNode = fields.get("assigneeType");
				if (typeNode == null || typeNode.isNull() || !typeNode.isString()) throw invalid();
				TaskAssigneeType reqType = TaskAssigneeType.valueOf(typeNode.asString());
				return switch (reqType) {
					case NONE -> {
						if (reqUser != null || reqAgent != null) {
							throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
								"NONE assignee cannot include user or agent IDs");
						}
						yield new ResolvedAssignee(TaskAssigneeType.NONE, null, null);
					}
					case USER -> {
						if (reqAgent != null) {
							throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
								"USER assignee cannot include assignedAgentId");
						}
						UUID userId = hasUser ? reqUser : old.summary().assigneeUserId();
						if (userId == null) {
							throw ApiException.invalid("INVALID_ASSIGNEE", "assigneeUserId is required when assigneeType is USER");
						}
						yield new ResolvedAssignee(TaskAssigneeType.USER, userId, null);
					}
					case AGENT -> {
						if (reqUser != null) {
							throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
								"AGENT assignee cannot include assigneeUserId");
						}
						UUID agentId = hasAgent ? reqAgent : old.summary().assignedAgentId();
						if (agentId == null) {
							throw ApiException.invalid("INVALID_ASSIGNEE", "assignedAgentId is required when assigneeType is AGENT");
						}
						yield new ResolvedAssignee(TaskAssigneeType.AGENT, null, agentId);
					}
				};
			}

			if (reqAgent != null) return new ResolvedAssignee(TaskAssigneeType.AGENT, null, reqAgent);
			if (reqUser != null) return new ResolvedAssignee(TaskAssigneeType.USER, reqUser, null);
			if (hasAgent && old.summary().assigneeType() == TaskAssigneeType.AGENT) {
				return new ResolvedAssignee(TaskAssigneeType.NONE, null, null);
			}
			if (hasUser && old.summary().assigneeType() == TaskAssigneeType.USER) {
				return new ResolvedAssignee(TaskAssigneeType.NONE, null, null);
			}
			return new ResolvedAssignee(
				old.summary().assigneeType(),
				old.summary().assigneeUserId(),
				old.summary().assignedAgentId());
		}

		private List<UUID> uuidList(String key) {
			var links = fields.get(key);
			if (links == null) return null;
			if (!links.isArray() || links.size() > 20) throw invalid();
			var ids = new ArrayList<UUID>(links.size());
			for (var link : links) {
				if (!link.isString()) throw invalid();
				UUID id = UUID.fromString(link.asString());
				if (!id.toString().equalsIgnoreCase(link.asString())) throw invalid();
				ids.add(id);
			}
			return ids;
		}

		private <T> T parse(String key, T fallback, java.util.function.Function<String, T> parser) {
			String value = text(key, null, 240);
			return !fields.has(key) ? fallback : value == null ? null : parser.apply(value);
		}

		private <T> T required(String key, T fallback, java.util.function.Function<String, T> parser) {
			T value = parse(key, fallback, parser);
			if (value == null) throw invalid();
			return value;
		}

		private String text(String key, String fallback, int max) {
			var value = fields.get(key);
			if (value == null) return fallback;
			if (value.isNull()) return null;
			if (!value.isString() || value.asString().length() > max || value.asString().indexOf(0) >= 0) throw invalid();
			return value.asString();
		}

		private static ApiException invalid() {
			return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid task fields");
		}
	}

	@GetMapping
	List<Summary> list(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false) TaskStatus status,
		@RequestParam(required = false) TaskPriority priority,
		@RequestParam(required = false) UUID agentId,
		@RequestParam(required = false) UUID assignedAgentId,
		@RequestParam(required = false) TaskAssigneeType assigneeType,
		@RequestParam(required = false) UUID assigneeUserId,
		@RequestParam(required = false) Boolean unassigned,
		@RequestParam(required = false) TaskActorType createdByType,
		@RequestParam(required = false) UUID labelId,
		@RequestParam(required = false) UUID participantId,
		@RequestParam(required = false) TaskParticipantRole participantRole,
		@RequestParam(required = false) Boolean involvingMe,
		@RequestParam(required = false) Boolean unread,
		@RequestParam(required = false) Boolean unreadOnly,
		@RequestParam(required = false) Boolean waitingOnMe,
		@RequestParam(required = false) Boolean blocked,
		@RequestParam(required = false) Boolean needsClarification,
		@RequestParam(required = false) Boolean readyOnly,
		@RequestParam(required = false) Boolean ready,
		@RequestParam(required = false) Boolean unblockedOnly,
		@RequestParam(required = false) UUID parentTaskId,
		@RequestParam(required = false) Boolean rootOnly,
		@RequestParam(required = false) String sort,
		@RequestParam(required = false) String taskTypeKey,
		@RequestParam(required = false) String q,
		@RequestParam(required = false) Integer limit
	) {
		if (agentId != null && assignedAgentId != null && !agentId.equals(assignedAgentId)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Conflicting agentId and assignedAgentId filters");
		}
		UUID effectiveAgentId = assignedAgentId != null ? assignedAgentId : agentId;
		boolean effectiveUnread = Boolean.TRUE.equals(unreadOnly) || Boolean.TRUE.equals(unread);
		boolean effectiveReady = Boolean.TRUE.equals(readyOnly) || Boolean.TRUE.equals(ready);
		TaskFilter filter = new TaskFilter(
			status,
			priority,
			assigneeType,
			assigneeUserId,
			effectiveAgentId,
			Boolean.TRUE.equals(unassigned),
			createdByType,
			labelId,
			participantId,
			participantRole,
			Boolean.TRUE.equals(involvingMe),
			effectiveUnread,
			Boolean.TRUE.equals(waitingOnMe),
			Boolean.TRUE.equals(blocked),
			Boolean.TRUE.equals(needsClarification),
			effectiveReady,
			Boolean.TRUE.equals(unblockedOnly),
			parentTaskId,
			Boolean.TRUE.equals(rootOnly),
			sort,
			taskTypeKey,
			q,
			limit);
		return tasks.list(user, companyId, filter);
	}

	@GetMapping("/ready")
	List<Summary> readyQueue(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false) Boolean unassignedOnly,
		@RequestParam(required = false) UUID agentId,
		@RequestParam(required = false) Integer limit
	) {
		TaskFilter filter = new TaskFilter(
			null, null, null, null, agentId,
			Boolean.TRUE.equals(unassignedOnly),
			null, null, null, null,
			false, false, false, false, false,
			true, true, null, false, "READY", null, limit);
		return tasks.list(user, companyId, filter);
	}

	@GetMapping("/radar")
	TaskRadarSummary radar(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return tasks.radarSummary(user, companyId);
	}

	@PostMapping
	ResponseEntity<TaskDetail> create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody Create input) {
		if (input.assigneeUserId() != null && input.assignedAgentId() != null) {
			throw ApiException.invalid("ASSIGNEE_MUTUAL_EXCLUSION",
				"A task cannot be assigned to both a human user and an agent at the same time");
		}
		TaskAssigneeType resolvedType = input.assigneeType() != null
			? input.assigneeType()
			: input.assignedAgentId() != null ? TaskAssigneeType.AGENT
			: input.assigneeUserId() != null ? TaskAssigneeType.USER : TaskAssigneeType.NONE;
		String effectiveTypeKey = input.taskTypeKey() != null && !input.taskTypeKey().isBlank()
			? input.taskTypeKey().strip().toUpperCase(Locale.ROOT)
			: (input.taskType() != null && !input.taskType().isBlank() ? input.taskType().strip().toUpperCase(Locale.ROOT) : null);
		var values = new Changes(
			input.title().strip(),
			input.description(),
			input.status() == null ? TaskStatus.TODO : input.status(),
			input.priority() == null ? TaskPriority.MEDIUM : input.priority(),
			resolvedType,
			input.assigneeUserId(),
			input.assignedAgentId(),
			input.overrideConnectionId(),
			input.dueAt(),
			input.linkedDocIds() == null ? List.of() : input.linkedDocIds(),
			input.acceptanceCriteria(),
			input.labelIds() == null ? List.of() : input.labelIds(),
			null,
			null, null, null, null, null,
			input.parentTaskId(),
			input.taskTypeId(),
			effectiveTypeKey,
			input.customFields(),
			input.reviewPolicy(),
			Set.of());
		var saved = tasks.create(user, companyId, values, Boolean.TRUE.equals(input.allowDelegationCycle()));
		return ResponseEntity.created(URI.create("/api/companies/" + companyId + "/tasks/" + saved.summary().id()))
			.body(TaskDetail.from(saved));
	}

	@GetMapping("/{taskId}")
	TaskDetail get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID taskId, @RequestParam(defaultValue = "false") boolean markRead) {
		return TaskDetail.from(tasks.get(user, companyId, taskId, markRead));
	}

	@PatchMapping("/{taskId}")
	TaskDetail update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID taskId,
		@RequestBody ObjectNode input) {
		Detail before = tasks.get(user, companyId, taskId, false);
		Detail updated = tasks.update(user, companyId, taskId, new Patch(input));
		List<TaskUnblockedNotice> unblocked = before.summary().status() != TaskStatus.DONE
			&& updated.summary().status() == TaskStatus.DONE
			? tasks.findNewlyUnblockedNotices(companyId, taskId)
			: List.of();
		return TaskDetail.from(updated, unblocked);
	}

	@GetMapping("/{taskId}/participants")
	List<TaskParticipant> listParticipants(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.listParticipants(user, companyId, taskId);
	}

	@PostMapping("/{taskId}/participants")
	@ResponseStatus(HttpStatus.CREATED)
	TaskParticipant addParticipant(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @Valid @RequestBody AddParticipant input) {
		return tasks.addParticipant(user, companyId, taskId, input.participantType(),
			input.userId(), input.agentId(), input.role());
	}

	@DeleteMapping("/{taskId}/participants/{participantId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeParticipant(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID participantId) {
		tasks.removeParticipant(user, companyId, taskId, participantId);
	}

	@DeleteMapping("/{taskId}/participants")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeParticipantByActor(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@RequestParam(required = false) TaskParticipantType participantType,
		@RequestParam(required = false) UUID userId,
		@RequestParam(required = false) UUID agentId,
		@RequestParam TaskParticipantRole role) {
		tasks.removeParticipantByActor(user, companyId, taskId, participantType, userId, agentId, role);
	}

	record ReadToggle(Boolean unread) {}

	@PostMapping("/{taskId}/read")
	TaskReadState markRead(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@RequestBody(required = false) ReadToggle input) {
		if (input != null && Boolean.TRUE.equals(input.unread())) {
			return tasks.markUnread(user, companyId, taskId);
		}
		return tasks.markRead(user, companyId, taskId);
	}

	@DeleteMapping("/{taskId}/read")
	TaskReadState deleteRead(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.markUnread(user, companyId, taskId);
	}

	@PostMapping("/{taskId}/unread")
	TaskReadState markUnread(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.markUnread(user, companyId, taskId);
	}

	@PostMapping("/{taskId}/archive")
	TaskReadState archive(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.archiveFromInbox(user, companyId, taskId);
	}

	@GetMapping("/{taskId}/activity")
	TaskActivityPage activity(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@RequestParam(required = false, defaultValue = "ALL") String category,
		@RequestParam(required = false) Long beforeSeq,
		@RequestParam(required = false) Integer limit) {
		TaskActivityCategory parsedCategory;
		if (category == null || category.isBlank() || "ALL".equalsIgnoreCase(category)) {
			parsedCategory = null;
		} else {
			try {
				parsedCategory = TaskActivityCategory.valueOf(category.strip().toUpperCase(java.util.Locale.ROOT));
			} catch (IllegalArgumentException ex) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid activity category");
			}
		}
		return tasks.listActivity(user, companyId, taskId, parsedCategory, beforeSeq, limit);
	}

	@GetMapping("/{taskId}/contract-revisions")
	List<TaskContractRevision> contractRevisions(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.listContractRevisions(user, companyId, taskId);
	}

	@PostMapping("/{taskId}/labels/{labelId}")
	TaskDetail attachLabel(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID labelId) {
		return TaskDetail.from(tasks.attachLabel(user, companyId, taskId, labelId));
	}

	record AddRelationRequest(
		UUID sourceTaskId,
		@NotNull UUID targetTaskId,
		@NotNull TaskRelationType relationType,
		@Size(max = 16) String direction
	) {}

	@GetMapping("/{taskId}/dependencies")
	TaskDependenciesView dependencies(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.getDependencies(user, companyId, taskId);
	}

	@GetMapping("/{taskId}/relations")
	List<TaskRelation> relations(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.listRelations(user, companyId, taskId);
	}

	@GetMapping("/{taskId}/subtasks")
	List<TaskSubtaskSummary> subtasks(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		return tasks.listSubtasks(user, companyId, taskId);
	}

	@PostMapping("/{taskId}/relations")
	@ResponseStatus(HttpStatus.CREATED)
	TaskRelation addRelation(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@Valid @RequestBody AddRelationRequest input) {
		UUID effectiveSource = input.sourceTaskId() != null ? input.sourceTaskId() : taskId;
		return tasks.addRelation(user, companyId, effectiveSource, input.targetTaskId(),
			input.relationType(), input.sourceTaskId() != null ? "OUTGOING" : input.direction());
	}

	@DeleteMapping("/{taskId}/relations/{relationId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeRelation(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID relationId) {
		tasks.removeRelation(user, companyId, taskId, relationId);
	}

	@DeleteMapping("/{taskId}/labels/{labelId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void detachLabel(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID labelId) {
		tasks.detachLabel(user, companyId, taskId, labelId);
	}

	@PostMapping("/{taskId}/triage-suggest")
	TaskTriageSuggestion triageSuggest(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		if (triage == null) throw ApiException.notFound();
		return triage.suggest(user, companyId, taskId);
	}

	record CreateWorkProductRequest(
		@NotNull TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		@Size(max = 255) @Pattern(regexp = "[^\\x00]*") String externalId,
		@NotBlank @Size(max = 300) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String url,
		@Size(max = 200) @Pattern(regexp = "[^\\x00]*") String branchName,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String commitSha,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String baseCommitSha,
		UUID runId,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		Map<String, Object> metadata,
		@Size(max = 40) String externalObjectType,
		@Size(max = 64) String externalState,
		@Size(max = 64) String externalReviewState
	) {}

	record UpdateWorkProductRequest(
		@Size(max = 300) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String url,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		TaskDiffStat diffStat,
		Map<String, Object> metadata
	) {}

	record MergeWorkProductRequest(
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String commitMessage
	) {}

	@GetMapping("/{taskId}/work-products")
	List<TaskWorkProduct> listWorkProducts(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		if (workProducts == null) return List.of();
		return workProducts.list(user, companyId, taskId);
	}

	@PostMapping("/{taskId}/work-products")
	@ResponseStatus(HttpStatus.CREATED)
	TaskWorkProduct createWorkProduct(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@Valid @RequestBody CreateWorkProductRequest body) {
		if (workProducts == null) throw ApiException.notFound();
		return workProducts.create(
			user, companyId, taskId, body.productType(), body.provider(), body.externalId(),
			body.title(), body.url(), body.branchName(), body.commitSha(), body.baseCommitSha(),
			body.runId(), body.diffStat(), body.status(), body.isPrimary(), body.metadata(),
			body.externalObjectType(), body.externalState(), body.externalReviewState());
	}

	@PatchMapping("/{taskId}/work-products/{workProductId}")
	TaskWorkProduct updateWorkProduct(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID workProductId,
		@Valid @RequestBody UpdateWorkProductRequest body) {
		if (workProducts == null) throw ApiException.notFound();
		return workProducts.update(
			user, companyId, taskId, workProductId,
			body.title(), body.url(), body.status(), body.isPrimary(), body.diffStat(), body.metadata());
	}

	@DeleteMapping("/{taskId}/work-products/{workProductId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deleteWorkProduct(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID workProductId) {
		if (workProducts == null) throw ApiException.notFound();
		workProducts.delete(user, companyId, taskId, workProductId);
	}

	@GetMapping("/{taskId}/work-products/{workProductId}/diff")
	WorkProductDiffView workProductDiff(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID workProductId,
		@RequestParam(defaultValue = "true") boolean includePatch) {
		if (workProducts == null) throw ApiException.notFound();
		return workProducts.inspectDiff(user, companyId, taskId, workProductId, includePatch);
	}

	@PostMapping("/{taskId}/work-products/{workProductId}/merge")
	WorkProductMergeView mergeWorkProduct(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId, @PathVariable UUID workProductId,
		@Valid @RequestBody(required = false) MergeWorkProductRequest body) {
		if (workProducts == null) throw ApiException.notFound();
		return workProducts.mergeBranchWorkProduct(
			user, companyId, taskId, workProductId, body == null ? null : body.commitMessage());
	}

	record SubmitReviewRequest(
		@NotNull TaskReviewOutcome outcome,
		@Size(max = 8000) @Pattern(regexp = "[^\\x00]*") String note,
		UUID runId,
		UUID workProductId,
		UUID actingAgentId
	) {}

	record ApproveAndMergeRequest(
		UUID workProductId,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String commitMessage,
		@Size(max = 8000) @Pattern(regexp = "[^\\x00]*") String note,
		@Size(max = 64) String expectedHeadCommitSha,
		Integer expectedContractVersion,
		Boolean markTaskDone
	) {}

	record RequestChangesBody(
		@Size(max = 8000) @Pattern(regexp = "[^\\x00]*") String note,
		UUID runId,
		UUID workProductId
	) {}

	@PostMapping("/{taskId}/approve-and-merge")
	TaskWorkProductService.ApproveAndMergeResult approveAndMerge(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@Valid @RequestBody(required = false) ApproveAndMergeRequest body) {
		if (workProducts == null) throw ApiException.notFound();
		return workProducts.approveAndMerge(
			user,
			companyId,
			taskId,
			body == null ? null : body.workProductId(),
			body == null ? null : body.commitMessage(),
			body == null ? null : body.note(),
			body == null ? null : body.expectedHeadCommitSha(),
			body == null ? null : body.expectedContractVersion(),
			body == null ? null : body.markTaskDone()
		);
	}

	@PostMapping("/{taskId}/request-changes")
	@ResponseStatus(HttpStatus.CREATED)
	TaskReviewDecision requestChanges(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@Valid @RequestBody(required = false) RequestChangesBody body) {
		if (reviews == null) throw ApiException.notFound();
		return reviews.submitHumanDecision(
			user,
			companyId,
			taskId,
			TaskReviewOutcome.CHANGES_REQUESTED,
			body == null ? null : body.note(),
			body == null ? null : body.runId(),
			body == null ? null : body.workProductId(),
			null
		);
	}

	@GetMapping({"/{taskId}/reviews", "/{taskId}/review-decisions"})
	List<TaskReviewDecision> listReviews(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		if (reviews == null) return List.of();
		return reviews.list(user, companyId, taskId);
	}

	@GetMapping({"/{taskId}/reviews/summary", "/{taskId}/review-decisions/summary"})
	TaskReviewStatusView reviewSummary(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId) {
		if (reviews == null) throw ApiException.notFound();
		return reviews.summary(user, companyId, taskId);
	}

	@PostMapping({"/{taskId}/reviews", "/{taskId}/review-decisions"})
	@ResponseStatus(HttpStatus.CREATED)
	TaskReviewDecision submitReview(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId, @PathVariable UUID taskId,
		@Valid @RequestBody SubmitReviewRequest body) {
		if (reviews == null) throw ApiException.notFound();
		return reviews.submitHumanDecision(
			user, companyId, taskId, body.outcome(), body.note(),
			body.runId(), body.workProductId(), body.actingAgentId());
	}
}
