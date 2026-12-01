package com.shiftwork.database.repository;

import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskPhase2Models.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskClarificationRepository extends ShiftworkRepository {

	record CreateClarification(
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
		UUID addresseeAgentId,
		TaskClarificationResolverPolicy resolverPolicy,
		ClarificationQuestion question,
		String nextAction,
		boolean pauseActiveRun,
		Instant expiresAt
	) {}

	record EscalatedClarification(
		TaskClarification clarification,
		TaskClarificationAddresseeType targetType,
		UUID targetUserId,
		UUID targetAgentId,
		String targetLabel
	) {}

	List<TaskClarification> listByTask(UUID companyId, UUID taskId, TaskClarificationStatus status);

	Optional<TaskClarification> find(UUID companyId, UUID clarificationId, boolean lock);

	TaskClarification create(CreateClarification input);

	TaskClarification answer(UUID companyId, UUID clarificationId, ClarificationAnswer answer,
		TaskActorType resolvedByType, UUID resolvedByUserId, UUID resolvedByAgentId, String resolvedByLabel);

	Optional<TaskClarification> dismiss(UUID companyId, UUID clarificationId,
		TaskActorType resolvedByType, UUID resolvedByUserId, UUID resolvedByAgentId, String resolvedByLabel);

	Optional<TaskClarificationDelivery> recordDelivery(UUID companyId, UUID clarificationId, UUID runId,
		TaskClarificationDeliveryMode mode, String payloadSha256);

	List<TaskClarificationDelivery> listDeliveries(UUID clarificationId);

	List<EscalatedClarification> escalateAgentClarifications(UUID companyId, UUID unavailableAgentId, String reason);

	List<UUID> findUnavailableAgentsWithPendingClarifications(int limit);

	int countPendingForTask(UUID companyId, UUID taskId);
}
