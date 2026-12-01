package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ChatModels {
	private ChatModels() {}

	public record ChatParticipantAgent(
		UUID id,
		String name,
		String slug,
		String jobTitle,
		AgentStatus status,
		String avatarCharacterVersion,
		String avatarPaletteId
	) {}

	public record ChatThreadSummary(
		UUID id,
		UUID companyId,
		ChatThreadKind threadKind,
		String title,
		UUID primaryAgentId,
		UUID taskId,
		List<ChatParticipantAgent> participantAgents,
		long lastMessageSeq,
		String lastMessagePreview,
		Instant updatedAt
	) {
		public ChatThreadSummary {
			participantAgents = participantAgents == null ? List.of() : List.copyOf(participantAgents);
		}
	}

	public record ChatMessage(
		UUID id,
		UUID threadId,
		long seq,
		ChatSenderKind senderKind,
		UUID senderUserId,
		UUID senderAgentId,
		String senderDisplayName,
		UUID replyToMessageId,
		UUID runId,
		int hopDepth,
		String bodyText,
		UUID handoffTargetAgentId,
		UUID linkedTaskId,
		Instant createdAt
	) {}

	public record ChatTriggeredRun(
		UUID runId,
		UUID agentId,
		String agentName,
		RunStatus status,
		int hopDepth,
		UUID traceId
	) {}

	public record ToolCallTraceSummary(
		ToolKind toolKind,
		String action,
		String accountLabel,
		boolean allowed,
		String summary
	) {}

	public record AgentTraceSpan(
		UUID runId,
		UUID parentRunId,
		UUID traceId,
		UUID chatMessageId,
		UUID agentId,
		String agentName,
		ProviderKind provider,
		ConnectionAuthKind authKind,
		BillingModel billingModel,
		RunStatus status,
		boolean cancelRequested,
		int hopDepth,
		Long durationMs,
		Long inputTokens,
		Long outputTokens,
		List<ToolCallTraceSummary> toolCallsSummary,
		boolean logAvailable,
		String failureMessage,
		Instant startedAt,
		Instant finishedAt
	) {
		public AgentTraceSpan {
			toolCallsSummary = toolCallsSummary == null ? List.of() : List.copyOf(toolCallsSummary);
		}

		public AgentTraceSpan(
			UUID runId,
			UUID parentRunId,
			UUID traceId,
			UUID chatMessageId,
			UUID agentId,
			String agentName,
			ProviderKind provider,
			ConnectionAuthKind authKind,
			BillingModel billingModel,
			RunStatus status,
			int hopDepth,
			Long durationMs,
			Long inputTokens,
			Long outputTokens,
			List<ToolCallTraceSummary> toolCallsSummary,
			boolean logAvailable,
			String failureMessage,
			Instant startedAt,
			Instant finishedAt
		) {
			this(runId, parentRunId, traceId, chatMessageId, agentId, agentName, provider, authKind, billingModel,
				status, false, hopDepth, durationMs, inputTokens, outputTokens, toolCallsSummary, logAvailable,
				failureMessage, startedAt, finishedAt);
		}
	}

	public record CancelChatRunsResponse(
		UUID threadId,
		boolean cancelQueued,
		List<AgentTraceSpan> stoppingRuns,
		List<AgentTraceSpan> cancelledRuns,
		List<AgentTraceSpan> remainingQueuedRuns,
		ChatMessage systemMessage
	) {
		public CancelChatRunsResponse {
			stoppingRuns = stoppingRuns == null ? List.of() : List.copyOf(stoppingRuns);
			cancelledRuns = cancelledRuns == null ? List.of() : List.copyOf(cancelledRuns);
			remainingQueuedRuns = remainingQueuedRuns == null ? List.of() : List.copyOf(remainingQueuedRuns);
		}
	}

	public record RunLogEntry(
		Instant timestamp,
		String eventType,
		String message
	) {}

	public record ToolConnectionSummary(
		UUID id,
		UUID companyId,
		ToolKind toolKind,
		String accountLabel,
		ToolConnectionStatus status,
		Instant createdAt
	) {}

	public record AgentToolGrantView(
		UUID id,
		UUID agentId,
		UUID toolConnectionId,
		ToolKind toolKind,
		String accountLabel,
		long capabilityMask,
		Instant updatedAt
	) {}
}
