package com.shiftwork.run;

import com.shiftwork.database.repository.Phase4HarnessRepository;
import com.shiftwork.database.repository.Phase4HarnessRepository.FeatureMilestoneInput;
import com.shiftwork.domain.Phase4HarnessModels.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owning service for Phase 4 persistence (Reference Graph, Thread Subscriptions,
 * Initializer Feature Milestones, Router Decisions, Full-Duplex Steering Queue,
 * and Read-Only Speculative Execution sessions).
 */
@Service
public class Phase4HarnessService {

	private final Phase4HarnessRepository repo;

	public Phase4HarnessService(Phase4HarnessRepository repo) {
		this.repo = repo;
	}

	@Transactional
	public EntityLink linkEntities(
		UUID companyId,
		EntityLinkType sourceType,
		String sourceId,
		EntityLinkType targetType,
		String targetId,
		String relation,
		Map<String, Object> metadata,
		EntityActorType createdByType,
		UUID createdById
	) {
		return repo.upsertEntityLink(companyId, sourceType, sourceId, targetType, targetId,
			relation, metadata, createdByType, createdById);
	}

	public ReferenceGraphLookup traverseReferenceGraph(
		UUID companyId,
		EntityLinkType rootType,
		String rootId,
		int maxDepth
	) {
		int bounded = Math.max(1, Math.min(maxDepth, 5));
		List<EntityLink> links = repo.traverseGraph(companyId, rootType, rootId, bounded);
		return new ReferenceGraphLookup(rootType, rootId, bounded, links);
	}

	@Transactional
	public ThreadSubscription subscribe(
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
	) {
		return repo.upsertThreadSubscription(companyId, threadId, taskId, agentId, runId,
			acpSessionId, branchName, mode, channelContext, ttlExpiresAt);
	}

	public List<ThreadSubscription> findActiveSubscriptions(UUID companyId, UUID threadId, UUID taskId) {
		return repo.findActiveThreadSubscriptions(companyId, threadId, taskId);
	}

	@Transactional
	public void touchSubscriptionWoken(UUID subscriptionId, UUID newRunId) {
		repo.touchSubscriptionWoken(subscriptionId, newRunId);
	}

	@Transactional
	public void updateSubscriptionMode(UUID companyId, UUID subscriptionId, SubscriptionMode mode) {
		repo.updateSubscriptionMode(companyId, subscriptionId, mode);
	}

	@Transactional
	public FeatureMilestoneProgress upsertFeatureMilestones(
		UUID companyId,
		UUID taskId,
		UUID runId,
		String initScriptPath,
		List<FeatureMilestoneInput> items
	) {
		if (initScriptPath != null && !initScriptPath.isBlank()) {
			repo.updateRunPhase4Metadata(runId, RunExecutionMode.INITIALIZER, true, initScriptPath, null);
		}
		List<FeatureMilestone> saved = repo.upsertFeatureMilestones(companyId, taskId, runId, items);
		int passed = (int) saved.stream().filter(FeatureMilestone::passes).count();
		String script = initScriptPath != null ? initScriptPath : repo.findRunInitScriptPath(runId).orElse(null);
		return new FeatureMilestoneProgress(runId, taskId, saved.size(), passed, script, saved);
	}

	@Transactional
	public Optional<FeatureMilestone> markMilestonePass(
		UUID companyId,
		UUID runId,
		String featureKey,
		boolean passes,
		String verifiedCommitSha
	) {
		Optional<FeatureMilestone> updated = repo.updateFeatureMilestonePass(
			companyId, runId, featureKey, passes, verifiedCommitSha);
		if (updated.isPresent() && verifiedCommitSha != null && !verifiedCommitSha.isBlank()) {
			repo.upsertEntityLink(companyId, EntityLinkType.RUN, runId.toString(),
				EntityLinkType.COMMIT, verifiedCommitSha, "VERIFIED_MILESTONE_COMMIT",
				Map.of("featureKey", featureKey, "passes", passes),
				EntityActorType.AGENT, null);
		}
		return updated;
	}

	public FeatureMilestoneProgress getRunMilestones(UUID companyId, UUID runId) {
		List<FeatureMilestone> items = repo.listFeatureMilestonesByRun(companyId, runId);
		UUID taskId = items.isEmpty() ? null : items.getFirst().taskId();
		int passed = (int) items.stream().filter(FeatureMilestone::passes).count();
		String script = repo.findRunInitScriptPath(runId).orElse(null);
		return new FeatureMilestoneProgress(runId, taskId, items.size(), passed, script, items);
	}

	public FeatureMilestoneProgress getTaskMilestones(UUID companyId, UUID taskId) {
		List<FeatureMilestone> items = repo.listFeatureMilestonesByTask(companyId, taskId);
		UUID runId = items.isEmpty() ? null : items.getFirst().runId();
		int passed = (int) items.stream().filter(FeatureMilestone::passes).count();
		String script = runId == null ? null : repo.findRunInitScriptPath(runId).orElse(null);
		return new FeatureMilestoneProgress(runId, taskId, items.size(), passed, script, items);
	}

	@Transactional
	public void setRunPhase4Metadata(
		UUID runId,
		RunExecutionMode executionMode,
		boolean initializerEnabled,
		String initScriptPath,
		ChannelContext channelContext
	) {
		repo.updateRunPhase4Metadata(runId, executionMode, initializerEnabled, initScriptPath, channelContext);
	}

	@Transactional
	public RouterDecision recordRouterDecision(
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
	) {
		return repo.recordRouterDecision(companyId, threadId, taskId, messageId, filterStage,
			action, targetAgentId, triggeredRunId, reason, llmInvoked, latencyMs);
	}

	public List<RouterDecision> listRouterDecisions(UUID companyId, int limit) {
		return repo.listRouterDecisions(companyId, limit);
	}

	@Transactional
	public SteeringCommand enqueueSteering(
		UUID companyId,
		UUID runId,
		SteeringCommandKind kind,
		String message,
		UUID senderUserId,
		boolean preserveWorktree
	) {
		return repo.enqueueSteeringCommand(companyId, runId, kind, message, senderUserId, preserveWorktree);
	}

	public List<SteeringCommand> listSteeringCommands(UUID companyId, UUID runId) {
		return repo.listSteeringCommands(companyId, runId);
	}

	public List<SteeringCommand> listPendingSteering(UUID runId) {
		return repo.listPendingSteeringCommands(runId);
	}

	public List<SteeringCommand> listPendingSteeringForRuns(List<UUID> runIds) {
		return repo.listPendingSteeringCommandsForRuns(runIds);
	}

	@Transactional
	public List<SteeringCommand> claimPendingSteering(UUID runId) {
		return repo.claimPendingSteeringCommands(runId);
	}

	@Transactional
	public void acknowledgeSteering(UUID runId, List<UUID> commandIds) {
		repo.acknowledgeSteeringCommands(runId, commandIds);
	}

	@Transactional
	public void markSteeringStatus(UUID commandId, SteeringCommandStatus status) {
		repo.markSteeringCommandStatus(commandId, status);
	}

	@Transactional
	public SpeculativeSession createSpeculativeSession(
		UUID companyId,
		UUID taskId,
		UUID parentRunId,
		UUID approvalId,
		UUID agentId,
		boolean readOnlyEnforced
	) {
		return repo.createSpeculativeSession(companyId, taskId, parentRunId, approvalId, agentId, readOnlyEnforced);
	}

	public Optional<SpeculativeSession> findSpeculativeSession(UUID companyId, UUID sessionId) {
		return repo.findSpeculativeSession(companyId, sessionId);
	}

	public List<SpeculativeSession> listSpeculativeSessions(UUID companyId, UUID parentRunId) {
		return repo.listSpeculativeSessionsByParentRun(companyId, parentRunId);
	}

	@Transactional
	public Optional<SpeculativeSession> completeSpeculativeSession(
		UUID companyId,
		UUID sessionId,
		SpeculativeSessionStatus status,
		String findingsSummary,
		List<String> blockedAttempts
	) {
		return repo.completeSpeculativeSession(companyId, sessionId, status, findingsSummary, blockedAttempts);
	}
}
