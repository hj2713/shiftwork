package com.shiftwork.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TaskPhase2Models {

	private TaskPhase2Models() {}

	public enum BlackboardFilter {
		ALL, DISCUSSION, ACTIVITY, CLARIFICATIONS
	}

	public enum BlackboardItemKind {
		MESSAGE, ACTIVITY, CLARIFICATION
	}

	public record UnblockDescriptor(
		TaskWaitingOnType waitingOnType,
		UUID waitingOnUserId,
		String waitingOnUserName,
		UUID waitingOnAgentId,
		String waitingOnAgentName,
		TaskBlockedReason reasonCode,
		String nextAction,
		UUID clarificationId,
		Instant blockedTransitionAt,
		Instant blockedOwnerNotifiedAt
	) {}

	public record ClarificationQuestion(
		String question,
		List<String> options,
		boolean allowFreeText
	) {
		public ClarificationQuestion {
			options = options == null ? List.of() : List.copyOf(options);
		}
	}

	public record ClarificationAnswer(
		String answerText,
		String selectedOption,
		Map<String, Object> extra
	) {
		public ClarificationAnswer {
			extra = extra == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
		}
	}

	public record TaskClarification(
		UUID id,
		UUID companyId,
		UUID taskId,
		UUID chatMessageId,
		TaskActorType requestedByType,
		UUID requestedByUserId,
		UUID requestedByAgentId,
		UUID requestedByRunId,
		String requestedByLabel,
		TaskClarificationAddresseeType addresseeType,
		UUID addresseeUserId,
		String addresseeUserName,
		UUID addresseeAgentId,
		String addresseeAgentName,
		TaskClarificationResolverPolicy resolverPolicy,
		ClarificationQuestion questionPayload,
		TaskClarificationStatus status,
		ClarificationAnswer answerPayload,
		TaskActorType resolvedByType,
		UUID resolvedByUserId,
		UUID resolvedByAgentId,
		String resolvedByLabel,
		Instant resolvedAt,
		Instant escalatedAt,
		UUID escalatedFromAgentId,
		String escalatedFromAgentName,
		String escalationReason,
		Instant expiresAt,
		Instant createdAt,
		Instant updatedAt,
		TaskClarificationDeliveryMode deliveryMode,
		UUID resumedRunId
	) {
		public TaskClarification(UUID id, UUID companyId, UUID taskId, UUID chatMessageId,
			TaskActorType requestedByType, UUID requestedByUserId, UUID requestedByAgentId, UUID requestedByRunId,
			String requestedByLabel, TaskClarificationAddresseeType addresseeType, UUID addresseeUserId,
			String addresseeUserName, UUID addresseeAgentId, String addresseeAgentName,
			TaskClarificationResolverPolicy resolverPolicy, ClarificationQuestion questionPayload,
			TaskClarificationStatus status, ClarificationAnswer answerPayload, TaskActorType resolvedByType,
			UUID resolvedByUserId, UUID resolvedByAgentId, String resolvedByLabel, Instant resolvedAt,
			Instant escalatedAt, UUID escalatedFromAgentId, String escalatedFromAgentName,
			String escalationReason, Instant expiresAt, Instant createdAt, Instant updatedAt) {
			this(id, companyId, taskId, chatMessageId, requestedByType, requestedByUserId, requestedByAgentId,
				requestedByRunId, requestedByLabel, addresseeType, addresseeUserId, addresseeUserName,
				addresseeAgentId, addresseeAgentName, resolverPolicy, questionPayload, status, answerPayload,
				resolvedByType, resolvedByUserId, resolvedByAgentId, resolvedByLabel, resolvedAt,
				escalatedAt, escalatedFromAgentId, escalatedFromAgentName, escalationReason,
				expiresAt, createdAt, updatedAt, null, null);
		}
	}

	public record TaskClarificationDelivery(
		UUID id,
		UUID clarificationId,
		UUID runId,
		TaskClarificationDeliveryMode deliveryMode,
		String payloadSha256,
		Instant deliveredAt
	) {}

	public record ClarificationAnswerResult(
		TaskClarification clarification,
		TaskClarificationDelivery delivery,
		UUID triggeredRunId,
		boolean taskUnblocked
	) {}

	public record TaskWakeupRequest(
		UUID id,
		UUID companyId,
		UUID taskId,
		UUID agentId,
		String agentName,
		TaskWakeupReason wakeReason,
		String idempotencyKey,
		UUID sourceMessageId,
		UUID sourceClarificationId,
		TaskWakeupStatus status,
		int coalescedCount,
		int noProgressStreak,
		String suppressionReason,
		UUID runId,
		List<String> contextNotes,
		Instant eligibleAt,
		Instant dispatchedAt,
		Instant createdAt,
		Instant updatedAt,
		UUID traceId,
		UUID parentRunId,
		int hopDepth,
		String clarificationPayloadSha256
	) {
		public TaskWakeupRequest {
			contextNotes = contextNotes == null ? List.of() : List.copyOf(contextNotes);
		}

		public TaskWakeupRequest(
			UUID id,
			UUID companyId,
			UUID taskId,
			UUID agentId,
			String agentName,
			TaskWakeupReason wakeReason,
			String idempotencyKey,
			UUID sourceMessageId,
			UUID sourceClarificationId,
			TaskWakeupStatus status,
			int coalescedCount,
			int noProgressStreak,
			String suppressionReason,
			UUID runId,
			List<String> contextNotes,
			Instant eligibleAt,
			Instant dispatchedAt,
			Instant createdAt,
			Instant updatedAt
		) {
			this(id, companyId, taskId, agentId, agentName, wakeReason, idempotencyKey, sourceMessageId,
				sourceClarificationId, status, coalescedCount, noProgressStreak, suppressionReason, runId,
				contextNotes, eligibleAt, dispatchedAt, createdAt, updatedAt, null, null, 0, null);
		}
	}

	public record TaskWakeupStatusSummary(
		UUID taskId,
		UUID agentId,
		String agentName,
		int noProgressStreak,
		boolean throttled,
		Instant throttledUntil,
		String suppressionReason,
		TaskWakeupRequest activeWakeup
	) {}

	public record TaskRadarSummary(
		int needsInputCount,
		int assignedToMeCount,
		int waitingOnUserCount,
		int pendingClarificationsCount,
		int blockedCount
	) {}

	public record BlackboardItem(
		BlackboardItemKind kind,
		UUID id,
		Instant createdAt,
		Long seq,
		ChatModels.ChatMessage message,
		TaskModels.TaskActivityEntry activity,
		TaskClarification clarification
	) {}

	public record TaskBlackboardResponse(
		UUID threadId,
		List<BlackboardItem> items,
		List<TaskClarification> pendingClarifications,
		TaskWakeupStatusSummary wakeupStatus,
		boolean hasMore,
		String nextBeforeCursor,
		Long nextBeforeSeq
	) {
		public TaskBlackboardResponse {
			items = items == null ? List.of() : List.copyOf(items);
			pendingClarifications = pendingClarifications == null ? List.of() : List.copyOf(pendingClarifications);
		}

		public TaskBlackboardResponse(UUID threadId, List<BlackboardItem> items,
			List<TaskClarification> pendingClarifications, TaskWakeupStatusSummary wakeupStatus) {
			this(threadId, items, pendingClarifications, wakeupStatus, false, null, null);
		}
	}
}
