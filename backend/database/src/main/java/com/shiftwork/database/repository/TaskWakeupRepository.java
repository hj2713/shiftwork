package com.shiftwork.database.repository;

import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskPhase2Models.TaskWakeupRequest;
import com.shiftwork.domain.TaskWakeupReason;
import com.shiftwork.domain.TaskWakeupStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskWakeupRepository extends ShiftworkRepository {

	record WakeState(int noProgressStreak, Instant throttledUntil, Instant lastProgressAt, UUID lastEvaluatedRunId) {
		public static WakeState empty() {
			return new WakeState(0, null, null, null);
		}
	}

	record EnqueueResult(TaskWakeupRequest request, boolean coalesced, boolean deduplicated) {}

	WakeState getWakeState(UUID companyId, UUID taskId, UUID agentId);

	void resetWakeState(UUID companyId, UUID taskId, UUID agentId);

	int evaluateRunProgressAndUpdateStreak(UUID companyId, UUID taskId, UUID agentId, UUID runId, RunStatus terminalStatus);

	Optional<TaskWakeupRequest> findById(UUID companyId, UUID wakeupId);

	Optional<TaskWakeupRequest> findByIdempotencyKey(UUID companyId, String idempotencyKey);

	Optional<TaskWakeupRequest> findPending(UUID companyId, UUID taskId, UUID agentId);

	Optional<TaskWakeupRequest> latestForTask(UUID companyId, UUID taskId, UUID agentId);

	default EnqueueResult enqueueOrCoalescePending(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, int streak, String note, Instant eligibleAt) {
		return enqueueOrCoalescePending(companyId, taskId, agentId, reason, idempotencyKey, sourceMessageId,
			sourceClarificationId, null, null, 0, null, streak, note, eligibleAt);
	}

	EnqueueResult enqueueOrCoalescePending(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, UUID traceId, UUID parentRunId,
		int hopDepth, String clarificationPayloadSha256, int streak, String note, Instant eligibleAt);

	EnqueueResult enqueueOrCoalesceThrottled(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, UUID traceId, UUID parentRunId,
		int hopDepth, String clarificationPayloadSha256, int streak, String suppressionReason, String note, Instant eligibleAt);

	default TaskWakeupRequest recordOutcome(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, TaskWakeupStatus status,
		int noProgressStreak, String suppressionReason, UUID runId, String note, Instant eligibleAt) {
		return recordOutcome(companyId, taskId, agentId, reason, idempotencyKey, sourceMessageId,
			sourceClarificationId, null, null, 0, null, status, noProgressStreak, suppressionReason, runId, note, eligibleAt);
	}

	TaskWakeupRequest recordOutcome(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, UUID traceId, UUID parentRunId,
		int hopDepth, String clarificationPayloadSha256, TaskWakeupStatus status, int noProgressStreak,
		String suppressionReason, UUID runId, String note, Instant eligibleAt);

	void markDispatched(UUID wakeupId, UUID runId);

	void markCancelled(UUID wakeupId, String reason);

	boolean deferRetry(UUID wakeupId, Instant nextEligibleAt, String reason, int maxRetries);

	void updateThrottleWindow(UUID companyId, UUID taskId, UUID agentId, Instant throttledUntil, int streak);

	List<TaskWakeupRequest> dueWakeups(int limit);

	List<UUID> findTraceAncestorAgents(UUID companyId, UUID traceId, UUID parentRunId);
}
