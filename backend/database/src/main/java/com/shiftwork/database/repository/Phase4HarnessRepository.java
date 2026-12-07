package com.shiftwork.database.repository;

import com.shiftwork.domain.Phase4HarnessModels.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface Phase4HarnessRepository {

	EntityLink upsertEntityLink(
		UUID companyId,
		EntityLinkType sourceType,
		String sourceId,
		EntityLinkType targetType,
		String targetId,
		String relation,
		Map<String, Object> metadata,
		EntityActorType createdByType,
		UUID createdById
	);

	List<EntityLink> findLinksFrom(UUID companyId, EntityLinkType sourceType, String sourceId);

	List<EntityLink> findLinksTo(UUID companyId, EntityLinkType targetType, String targetId);

	List<EntityLink> traverseGraph(UUID companyId, EntityLinkType rootType, String rootId, int maxDepth);

	ThreadSubscription upsertThreadSubscription(
		UUID companyId,
		UUID threadId,
		UUID taskId,
		UUID agentId,
		UUID runId,
		String acpSessionId,
		String branchName,
		SubscriptionMode mode,
		ChannelContext channelContext,
		Instant ttlExpiresAt
	);

	List<ThreadSubscription> findActiveThreadSubscriptions(UUID companyId, UUID threadId, UUID taskId);

	Optional<ThreadSubscription> findSubscriptionByThreadAndAgent(UUID companyId, UUID threadId, UUID agentId);

	Optional<ThreadSubscription> findSubscriptionByTaskAndAgent(UUID companyId, UUID taskId, UUID agentId);

	void touchSubscriptionWoken(UUID subscriptionId, UUID newRunId);

	void updateSubscriptionMode(UUID companyId, UUID subscriptionId, SubscriptionMode mode);

	List<FeatureMilestone> upsertFeatureMilestones(
		UUID companyId,
		UUID taskId,
		UUID runId,
		List<FeatureMilestoneInput> items
	);

	Optional<FeatureMilestone> updateFeatureMilestonePass(
		UUID companyId,
		UUID runId,
		String featureKey,
		boolean passes,
		String verifiedCommitSha
	);

	List<FeatureMilestone> listFeatureMilestonesByRun(UUID companyId, UUID runId);

	List<FeatureMilestone> listFeatureMilestonesByTask(UUID companyId, UUID taskId);

	void updateRunPhase4Metadata(
		UUID runId,
		RunExecutionMode executionMode,
		boolean initializerEnabled,
		String initScriptPath,
		ChannelContext channelContext
	);

	Optional<String> findRunInitScriptPath(UUID runId);

	RouterDecision recordRouterDecision(
		UUID companyId,
		UUID threadId,
		UUID taskId,
		UUID messageId,
		EventFilterStage filterStage,
		RouterAction action,
		UUID targetAgentId,
		UUID triggeredRunId,
		String reason,
		boolean llmInvoked,
		int latencyMs
	);

	List<RouterDecision> listRouterDecisions(UUID companyId, int limit);

	SteeringCommand enqueueSteeringCommand(
		UUID companyId,
		UUID runId,
		SteeringCommandKind kind,
		String message,
		UUID senderUserId,
		boolean preserveWorktree
	);

	List<SteeringCommand> listSteeringCommands(UUID companyId, UUID runId);

	List<SteeringCommand> listPendingSteeringCommands(UUID runId);

	List<SteeringCommand> listPendingSteeringCommandsForRuns(List<UUID> runIds);

	List<SteeringCommand> claimPendingSteeringCommands(UUID runId);

	void acknowledgeSteeringCommands(UUID runId, List<UUID> commandIds);

	void markSteeringCommandStatus(UUID commandId, SteeringCommandStatus status);

	SpeculativeSession createSpeculativeSession(
		UUID companyId,
		UUID taskId,
		UUID parentRunId,
		UUID approvalId,
		UUID agentId,
		boolean readOnlyEnforced
	);

	Optional<SpeculativeSession> findSpeculativeSession(UUID companyId, UUID sessionId);

	List<SpeculativeSession> listSpeculativeSessionsByParentRun(UUID companyId, UUID parentRunId);

	Optional<SpeculativeSession> completeSpeculativeSession(
		UUID companyId,
		UUID sessionId,
		SpeculativeSessionStatus status,
		String findingsSummary,
		List<String> blockedAttempts
	);

	record FeatureMilestoneInput(
		String featureKey,
		String category,
		String description,
		List<String> steps,
		boolean passes,
		String verifiedCommitSha,
		int sortOrder
	) {}
}
