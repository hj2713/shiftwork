package com.shiftwork.task;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswer;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswerResult;
import com.shiftwork.domain.TaskPhase2Models.TaskClarification;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/tasks/{taskId}")
class TaskClarificationController {

	private final TaskClarificationService clarifications;

	TaskClarificationController(TaskClarificationService clarifications) {
		this.clarifications = clarifications;
	}

	record CreateClarificationRequest(
		@NotBlank @Size(max = 2000) @Pattern(regexp = "[^\\x00]*") String question,
		@Size(max = 10) List<@NotBlank @Size(max = 200) String> options,
		Boolean allowFreeText,
		TaskClarificationAddresseeType addresseeType,
		UUID addresseeUserId,
		UUID addresseeAgentId,
		TaskClarificationResolverPolicy resolverPolicy,
		UUID requestedByAgentId,
		UUID requestedByRunId,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String nextAction,
		Boolean pauseActiveRun,
		Instant expiresAt
	) {}

	record AnswerClarificationRequest(
		@Size(max = 8000) @Pattern(regexp = "[^\\x00]*") String answerText,
		@Size(max = 200) @Pattern(regexp = "[^\\x00]*") String selectedOption,
		Map<String, Object> extra,
		UUID actingAgentId
	) {}

	record BlockTaskRequest(
		TaskWaitingOnType waitingOnType,
		UUID waitingOnUserId,
		UUID waitingOnAgentId,
		TaskBlockedReason blockedReason,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String nextAction
	) {}

	record UnblockTaskRequest(
		TaskStatus targetStatus
	) {}

	@GetMapping("/clarifications")
	List<TaskClarification> listClarifications(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@RequestParam(required = false) TaskClarificationStatus status
	) {
		return clarifications.list(user, companyId, taskId, status);
	}

	@PostMapping("/clarifications")
	@ResponseStatus(HttpStatus.CREATED)
	TaskClarification createClarification(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody CreateClarificationRequest input
	) {
		return clarifications.create(user, companyId, taskId, new TaskClarificationService.CreateInput(
			input.question(), input.options(), input.allowFreeText(),
			input.addresseeType(), input.addresseeUserId(), input.addresseeAgentId(),
			input.resolverPolicy(), input.requestedByAgentId(), input.requestedByRunId(),
			input.nextAction(), input.pauseActiveRun(), input.expiresAt()
		));
	}

	@PostMapping("/clarifications/{clarificationId}/answer")
	ClarificationAnswerResult answerClarification(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@PathVariable UUID clarificationId,
		@Valid @RequestBody AnswerClarificationRequest input
	) {
		return clarifications.answer(
			user, companyId, taskId, clarificationId,
			new ClarificationAnswer(input.answerText(), input.selectedOption(), input.extra()),
			input.actingAgentId());
	}

	@PostMapping("/clarifications/{clarificationId}/dismiss")
	TaskClarification dismissClarification(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@PathVariable UUID clarificationId
	) {
		return clarifications.dismiss(user, companyId, taskId, clarificationId);
	}

	@PostMapping("/block")
	TaskController.TaskDetail blockTask(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody(required = false) BlockTaskRequest input
	) {
		var req = input == null ? new BlockTaskRequest(null, null, null, null, null) : input;
		Detail saved = clarifications.blockTask(
			user, companyId, taskId,
			req.waitingOnType(), req.waitingOnUserId(), req.waitingOnAgentId(),
			req.blockedReason(), req.nextAction());
		return TaskController.TaskDetail.from(saved);
	}

	@PostMapping("/unblock")
	TaskController.TaskDetail unblockTask(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody(required = false) UnblockTaskRequest input
	) {
		Detail saved = clarifications.unblockTask(
			user, companyId, taskId, input == null ? TaskStatus.TODO : input.targetStatus());
		return TaskController.TaskDetail.from(saved);
	}
}
