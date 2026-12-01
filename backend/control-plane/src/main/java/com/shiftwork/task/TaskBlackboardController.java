package com.shiftwork.task;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.domain.TaskPhase2Models.BlackboardFilter;
import com.shiftwork.domain.TaskPhase2Models.TaskBlackboardResponse;
import com.shiftwork.domain.TaskPhase2Models.TaskWakeupStatusSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/companies/{companyId}/tasks/{taskId}")
class TaskBlackboardController {

	private final TaskBlackboardService blackboard;
	private final TaskWakeupService wakeups;

	TaskBlackboardController(TaskBlackboardService blackboard, TaskWakeupService wakeups) {
		this.blackboard = blackboard;
		this.wakeups = wakeups;
	}

	record PostCommentRequest(
		@NotBlank @Size(max = 32000) @Pattern(regexp = "[^\\x00]*") String body,
		@Size(max = 20) List<UUID> mentionAgentIds,
		@Size(max = 20) List<UUID> mentionUserIds,
		UUID replyToMessageId,
		@Size(max = 128) @Pattern(regexp = "[^\\x00]*") String clientRequestId,
		UUID actingAgentId,
		UUID actingRunId,
		Integer hopDepth
	) {}

	record ManualWakeRequest(
		UUID agentId
	) {}

	@GetMapping("/thread")
	ChatThreadSummary getOrCreateThread(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId
	) {
		return blackboard.getOrCreateThread(user, companyId, taskId);
	}

	@GetMapping("/timeline")
	TaskBlackboardResponse timeline(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@RequestParam(required = false) BlackboardFilter filter,
		@RequestParam(required = false) Long beforeSeq,
		@RequestParam(required = false) String beforeCursor,
		@RequestParam(required = false) Instant before,
		@RequestParam(required = false) Integer limit
	) {
		String effectiveCursor = (beforeCursor != null && !beforeCursor.isBlank())
			? beforeCursor : (before != null ? before.toString() : null);
		return blackboard.getTimeline(user, companyId, taskId, filter, beforeSeq, effectiveCursor, limit);
	}

	@PostMapping("/comments")
	ResponseEntity<TaskBlackboardService.PostCommentResult> postComment(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@Valid @RequestBody PostCommentRequest input
	) {
		var result = blackboard.postComment(user, companyId, taskId, new TaskBlackboardService.PostCommentInput(
			input.body(),
			input.mentionAgentIds(),
			input.mentionUserIds(),
			input.replyToMessageId(),
			input.clientRequestId(),
			input.actingAgentId(),
			input.actingRunId(),
			input.hopDepth()
		));
		return ResponseEntity.status(result.deduplicated() ? HttpStatus.OK : HttpStatus.CREATED)
			.body(result);
	}

	@GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> stream(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@RequestParam(required = false) Long afterSeq,
		@RequestHeader(value = "Last-Event-ID", required = false) String lastEventId
	) {
		long cursor = resolveCursor(afterSeq, lastEventId);
		return ResponseEntity.ok()
			.contentType(MediaType.TEXT_EVENT_STREAM)
			.header("Cache-Control", "no-store")
			.header("X-Accel-Buffering", "no")
			.body(blackboard.openStream(user, companyId, taskId, cursor));
	}

	@GetMapping("/wakeup-status")
	TaskWakeupStatusSummary wakeupStatus(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId
	) {
		return wakeups.statusForTask(user, companyId, taskId);
	}

	@PostMapping("/wake")
	@ResponseStatus(HttpStatus.ACCEPTED)
	TaskRun wakeNow(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId,
		@RequestBody(required = false) ManualWakeRequest input
	) {
		return wakeups.wakeNow(user, companyId, taskId, input == null ? null : input.agentId());
	}

	private static long resolveCursor(Long afterSeq, String lastEventId) {
		long cursor = afterSeq == null ? 0L : Math.max(0L, afterSeq);
		if (lastEventId != null && lastEventId.matches("[0-9]{1,19}")) {
			cursor = Math.max(cursor, Long.parseLong(lastEventId));
		}
		return cursor;
	}
}
