package com.shiftwork.task;

import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswer;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswerResult;
import com.shiftwork.domain.TaskPhase2Models.TaskClarification;
import com.shiftwork.domain.TaskPhase3Models.AgentTaskCreationStatus;
import com.shiftwork.domain.TaskPhase3Models.TaskRelation;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.security.AgentToolPrincipal;
import com.shiftwork.task.AgentTaskToolService.AgentReadyTaskItem;
import com.shiftwork.task.AgentTaskToolService.AgentTaskContextView;
import com.shiftwork.task.AgentTaskToolService.CreateTaskInput;
import com.shiftwork.task.AgentTaskToolService.CreateTaskResult;
import com.shiftwork.task.AgentTaskToolService.UpdateTaskInput;
import com.shiftwork.tool.tasks.ShiftworkTaskToolCatalog;
import com.shiftwork.tool.tasks.ShiftworkTaskToolCatalog.TaskToolSpec;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/agent-tools/companies/{companyId}")
class AgentTaskToolController {

	private final AgentTaskToolService service;

	AgentTaskToolController(AgentTaskToolService service) {
		this.service = service;
	}

	record AgentCreateTaskRequest(
		@NotBlank @Size(max = 240) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String description,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		@Size(max = 16000) @Pattern(regexp = "[^\\x00]*") String acceptanceCriteria,
		@Size(max = 20) List<@NotNull UUID> linkedDocIds,
		@Size(max = 20) List<@NotNull UUID> labelIds,
		UUID parentTaskId,
		@Size(max = 160) String idempotencyKey,
		Boolean allowDuplicate,
		Boolean strictDepthRejection,
		@Size(max = 60) String taskType,
		@Size(max = 64) String taskTypeKey,
		Map<String, Object> customFields
	) {}

	record AgentUpdateTaskRequest(
		@Size(max = 240) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String description,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		@Size(max = 16000) @Pattern(regexp = "[^\\x00]*") String acceptanceCriteria,
		Integer expectedVersion,
		Map<String, Object> customFields
	) {}

	record AgentCommentRequest(
		@NotBlank @Size(max = 16000) @Pattern(regexp = "[^\\x00]*") String body,
		List<@NotNull UUID> mentionAgentIds,
		List<@NotNull UUID> mentionUserIds,
		UUID replyToMessageId,
		@Size(max = 120) String clientRequestId
	) {}

	record AgentClarificationRequest(
		@NotBlank @Size(max = 2000) @Pattern(regexp = "[^\\x00]*") String question,
		@Size(max = 10) List<@NotBlank @Size(max = 200) String> options,
		Boolean allowFreeText,
		TaskClarificationAddresseeType addresseeType,
		UUID addresseeUserId,
		UUID addresseeAgentId,
		TaskClarificationResolverPolicy resolverPolicy,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String nextAction,
		Boolean pauseActiveRun,
		Instant expiresAt
	) {}

	record AgentLinkRelationRequest(
		@NotNull UUID targetTaskId,
		@NotNull TaskRelationType relationType,
		@Size(max = 16) String direction
	) {}

	@GetMapping("/tools")
	List<TaskToolSpec> toolCatalog(@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId) {
		// Validate scope cleanly through empty-limit call or let listReady validate; reuse listReady check via catalog?
		// Enforce same company boundary check:
		service.listReady(principal, companyId, false, false, 1);
		return ShiftworkTaskToolCatalog.all();
	}

	@GetMapping("/tasks/ready")
	List<AgentReadyTaskItem> listReady(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@RequestParam(required = false) Boolean unassignedOnly,
		@RequestParam(required = false) Boolean mineOnly,
		@RequestParam(required = false) Integer limit
	) {
		return service.listReady(principal, companyId,
			Boolean.TRUE.equals(unassignedOnly), Boolean.TRUE.equals(mineOnly), limit);
	}

	@GetMapping("/tasks/{taskId}/context")
	AgentTaskContextView getContext(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId
	) {
		return service.getContext(principal, companyId, taskId);
	}

	record AgentCreateTaskResponse(
		AgentTaskCreationStatus outcomeStatus,
		TaskController.TaskDetail task,
		com.shiftwork.domain.ApprovalModels.ApprovalRequest approval,
		UUID flattenedFromParentId,
		UUID effectiveParentTaskId,
		int effectiveHierarchyDepth
	) {
		static AgentCreateTaskResponse from(CreateTaskResult r) {
			return new AgentCreateTaskResponse(
				r.outcomeStatus(),
				r.task() == null ? null : TaskController.TaskDetail.from(r.task()),
				r.approval(),
				r.flattenedFromParentId(),
				r.effectiveParentTaskId(),
				r.effectiveHierarchyDepth());
		}
	}

	@PostMapping("/tasks")
	ResponseEntity<AgentCreateTaskResponse> createTask(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@Valid @RequestBody AgentCreateTaskRequest body
	) {
		String resolvedType = body.taskTypeKey() != null && !body.taskTypeKey().isBlank() ? body.taskTypeKey() : body.taskType();
		CreateTaskResult result = service.createTask(principal, companyId, new CreateTaskInput(
			body.title(), body.description(), body.status(), body.priority(),
			body.assigneeType(), body.assigneeUserId(), body.assignedAgentId(),
			body.acceptanceCriteria(), body.linkedDocIds(), body.labelIds(),
			body.parentTaskId(), body.idempotencyKey(), body.allowDuplicate(),
			body.strictDepthRejection(), resolvedType, body.customFields()));
		HttpStatus status = switch (result.outcomeStatus()) {
			case CREATED -> HttpStatus.CREATED;
			case PROPOSED -> HttpStatus.ACCEPTED;
			case DEDUPLICATED -> HttpStatus.OK;
		};
		return ResponseEntity.status(status).body(AgentCreateTaskResponse.from(result));
	}

	@PatchMapping("/tasks/{taskId}")
	TaskController.TaskDetail updateTask(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody AgentUpdateTaskRequest body
	) {
		Detail updated = service.updateTask(principal, companyId, taskId, new UpdateTaskInput(
			body.title(), body.description(), body.status(), body.priority(),
			body.assigneeType(), body.assigneeUserId(), body.assignedAgentId(),
			body.acceptanceCriteria(), body.expectedVersion(), body.customFields()));
		return TaskController.TaskDetail.from(updated);
	}

	@PostMapping("/tasks/{taskId}/comments")
	@ResponseStatus(HttpStatus.CREATED)
	TaskBlackboardService.PostCommentResult comment(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody AgentCommentRequest body
	) {
		return service.comment(principal, companyId, taskId, body.body(),
			body.mentionAgentIds(), body.mentionUserIds(), body.replyToMessageId(), body.clientRequestId());
	}

	@PostMapping("/tasks/{taskId}/clarifications")
	@ResponseStatus(HttpStatus.CREATED)
	TaskClarification askClarification(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody AgentClarificationRequest body
	) {
		return service.askClarification(principal, companyId, taskId,
			new TaskClarificationService.CreateInput(
				body.question(), body.options(), body.allowFreeText(),
				body.addresseeType(), body.addresseeUserId(), body.addresseeAgentId(),
				body.resolverPolicy(), null, null, body.nextAction(), body.pauseActiveRun(), body.expiresAt()));
	}

	record AgentAnswerClarificationRequest(
		@Size(max = 8000) @Pattern(regexp = "[^\\x00]*") String answerText,
		@Size(max = 200) @Pattern(regexp = "[^\\x00]*") String selectedOption,
		Map<String, Object> extra
	) {}

	@PostMapping("/tasks/{taskId}/clarifications/{clarificationId}/answer")
	ClarificationAnswerResult answerClarification(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@PathVariable UUID clarificationId,
		@Valid @RequestBody AgentAnswerClarificationRequest body
	) {
		return service.answerClarification(
			principal, companyId, taskId, clarificationId,
			new ClarificationAnswer(body.answerText(), body.selectedOption(), body.extra()));
	}

	@PostMapping("/tasks/{taskId}/relations")
	@ResponseStatus(HttpStatus.CREATED)
	TaskRelation linkRelation(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody AgentLinkRelationRequest body
	) {
		return service.linkRelation(principal, companyId, taskId,
			body.targetTaskId(), body.relationType(), body.direction());
	}

	record AgentCreateWorkProductRequest(
		@NotNull TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		@Size(max = 255) @Pattern(regexp = "[^\\x00]*") String externalId,
		@NotBlank @Size(max = 300) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String url,
		@Size(max = 200) @Pattern(regexp = "[^\\x00]*") String branchName,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String commitSha,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String baseCommitSha,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		Map<String, Object> metadata
	) {}

	@GetMapping("/tasks/{taskId}/work-products")
	List<TaskWorkProduct> listWorkProducts(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId
	) {
		return service.listWorkProducts(principal, companyId, taskId);
	}

	@PostMapping("/tasks/{taskId}/work-products")
	@ResponseStatus(HttpStatus.CREATED)
	TaskWorkProduct linkWorkProduct(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody AgentCreateWorkProductRequest body
	) {
		return service.linkWorkProduct(
			principal, companyId, taskId, body.productType(), body.provider(),
			body.externalId(), body.title(), body.url(), body.branchName(), body.commitSha(),
			body.baseCommitSha(), body.diffStat(), body.status(), body.isPrimary(), body.metadata());
	}

	record AgentSubmitReviewRequest(
		@NotNull TaskReviewOutcome outcome,
		@Size(max = 8000) @Pattern(regexp = "[^\\x00]*") String note,
		UUID workProductId
	) {}

	@PostMapping("/tasks/{taskId}/reviews")
	@ResponseStatus(HttpStatus.CREATED)
	TaskReviewDecision submitReview(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody AgentSubmitReviewRequest body
	) {
		return service.submitReview(principal, companyId, taskId, body.outcome(), body.note(), body.workProductId());
	}
}
