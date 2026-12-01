package com.shiftwork.chat;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.domain.ChatModels.AgentTraceSpan;
import com.shiftwork.domain.ChatModels.CancelChatRunsResponse;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.ChatModels.ChatMessageRepliesResponse;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.ChatThreadKind;
import com.shiftwork.domain.TaskPriority;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/companies/{companyId}")
class ChatController {
	private final ChatService chat;
	private final ChatRunOrchestrator orchestrator;
	private final ChatStreamService streams;

	ChatController(ChatService chat, ChatRunOrchestrator orchestrator, ChatStreamService streams) {
		this.chat = chat;
		this.orchestrator = orchestrator;
		this.streams = streams;
	}

	record CreateThreadRequest(
		ChatThreadKind threadKind,
		@Size(max = 160) @Pattern(regexp = "[^\\x00]*") String title,
		UUID primaryAgentId,
		List<UUID> participantAgentIds,
		UUID taskId,
		Boolean reuseExisting
	) {}

	record UpdateThreadRequest(
		@Size(max = 160) @Pattern(regexp = "[^\\x00]*") String title,
		List<UUID> participantAgentIds
	) {}

	record SendMessageRequest(
		@NotBlank @Size(max = 32000) @Pattern(regexp = "[^\\x00]*") String body,
		List<UUID> targetAgentIds,
		UUID replyToMessageId
	) {}

	record TurnIntoTaskRequest(
		@Size(max = 240) @Pattern(regexp = "[^\\x00]*") String title,
		UUID assignedAgentId,
		TaskPriority priority
	) {}

	record CancelThreadRunsRequest(
		@Size(max = 100) List<UUID> runIds,
		Boolean cancelQueued
	) {}

	@GetMapping("/chat/threads")
	List<ChatThreadSummary> listThreads(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false) ChatThreadKind kind,
		@RequestParam(required = false) UUID agentId
	) {
		return chat.listThreads(user, companyId, kind, agentId);
	}

	@PostMapping("/chat/threads")
	ResponseEntity<ChatThreadSummary> createThread(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody CreateThreadRequest input
	) {
		var result = chat.createThread(user, companyId, input.threadKind(), input.title(),
			input.primaryAgentId(), input.participantAgentIds(), input.taskId(),
			Boolean.TRUE.equals(input.reuseExisting()));
		return ResponseEntity.status(result.reused() ? HttpStatus.OK : HttpStatus.CREATED)
			.body(result.thread());
	}

	@GetMapping("/chat/threads/{threadId}")
	ChatThreadSummary getThread(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId
	) {
		return chat.getThread(user, companyId, threadId);
	}

	@PatchMapping("/chat/threads/{threadId}")
	ChatThreadSummary updateThread(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@Valid @RequestBody UpdateThreadRequest input
	) {
		return chat.updateThread(user, companyId, threadId, input.title(), input.participantAgentIds());
	}

	@GetMapping("/chat/threads/{threadId}/messages")
	List<ChatMessage> listMessages(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@RequestParam(required = false) Long afterSeq,
		@RequestParam(required = false) Long beforeSeq,
		@RequestParam(required = false) UUID aroundMessageId,
		@RequestParam(required = false) Integer limit
	) {
		return chat.listMessages(user, companyId, threadId, afterSeq, beforeSeq, aroundMessageId, limit);
	}

	@GetMapping("/chat/threads/{threadId}/messages/{messageId}/replies")
	ChatMessageRepliesResponse listMessageReplies(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@PathVariable UUID messageId,
		@RequestParam(required = false) Long afterSeq,
		@RequestParam(required = false) Integer limit
	) {
		return chat.listDirectReplies(user, companyId, threadId, messageId, afterSeq, limit);
	}

	@PostMapping("/chat/threads/{threadId}/messages")
	@ResponseStatus(HttpStatus.CREATED)
	ChatRunOrchestrator.PostChatMessageResponse sendMessage(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@Valid @RequestBody SendMessageRequest input
	) {
		return orchestrator.postHumanMessage(user, companyId, threadId,
			input.body(), input.targetAgentIds(), input.replyToMessageId());
	}

	@GetMapping(value = "/chat/threads/{threadId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> streamThread(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@RequestParam(required = false) Long afterSeq,
		@RequestHeader(value = "Last-Event-ID", required = false) String lastEventId
	) {
		long cursor = resolveCursor(afterSeq, lastEventId);
		List<ChatMessage> replay = chat.listMessages(user, companyId, threadId, cursor, 200);
		List<AgentTraceSpan> activeRuns = chat.listActiveThreadTraces(user, companyId, threadId);
		return ResponseEntity.ok()
			.contentType(MediaType.TEXT_EVENT_STREAM)
			.header("Cache-Control", "no-store")
			.header("X-Accel-Buffering", "no")
			.body(streams.open(threadId, replay, activeRuns, orchestrator.activeStreamedParts(threadId)));
	}

	@PostMapping("/chat/threads/{threadId}/cancel")
	CancelChatRunsResponse cancelThreadRuns(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@Valid @RequestBody(required = false) CancelThreadRunsRequest input
	) {
		List<UUID> runIds = input == null ? null : input.runIds();
		boolean cancelQueued = input == null || input.cancelQueued() == null || input.cancelQueued();
		return orchestrator.cancelThreadRuns(user, companyId, threadId, runIds, cancelQueued);
	}

	@PostMapping("/chat/messages/{messageId}/turn-into-task")
	@ResponseStatus(HttpStatus.CREATED)
	TaskRepository.Summary turnIntoTask(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID messageId,
		@Valid @RequestBody(required = false) TurnIntoTaskRequest input
	) {
		var req = input == null ? new TurnIntoTaskRequest(null, null, null) : input;
		return chat.turnIntoTask(user, companyId, messageId, req.title(), req.assignedAgentId(), req.priority());
	}

	@GetMapping("/chat/threads/{threadId}/traces")
	List<AgentTraceSpan> listTraces(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId
	) {
		return chat.listTraces(user, companyId, threadId);
	}

	@GetMapping("/runs/{runId}/log")
	ChatService.RunLogResult getRunLog(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId
	) {
		return chat.getRunExecutionLog(user, companyId, runId);
	}

	private static long resolveCursor(Long afterSeq, String lastEventId) {
		long cursor = afterSeq == null ? 0L : Math.max(0L, afterSeq);
		if (lastEventId != null && lastEventId.matches("[0-9]{1,19}")) {
			cursor = Math.max(cursor, Long.parseLong(lastEventId));
		}
		return cursor;
	}
}
