package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class Phase4HarnessModels {

	private Phase4HarnessModels() {}

	public enum EntityLinkType {
		TASK, RUN, THREAD, MESSAGE, COMMIT, ARTIFACT, DOCUMENT, MEMORY, SKILL
	}

	public enum EntityActorType {
		USER, AGENT, SYSTEM
	}

	public enum SubscriptionMode {
		ACTIVE, PAUSED, MUTED
	}

	public enum ChannelContext {
		CHAT_CHANNEL, TASK_LOG
	}

	public enum EventFilterStage {
		STAGE_1_DETERMINISTIC, STAGE_2_SEMANTIC
	}

	public enum RouterAction {
		IGNORE, ANSWER_DIRECTLY, ROUTE_TO_SUBSCRIBER, DISPATCH_WORKER_RUN
	}

	public enum SteeringCommandKind {
		STEER, STOP
	}

	public enum SteeringCommandStatus {
		PENDING, DELIVERED, APPLIED, CANCELLED
	}

	public enum SpeculativeSessionStatus {
		RUNNING, COMPLETED, BLOCKED_MUTATION, CANCELLED, CONSUMED
	}

	public enum RunExecutionMode {
		WORKER, ROUTER, INITIALIZER, SPECULATIVE
	}

	public record EntityLink(
		UUID id,
		UUID companyId,
		EntityLinkType sourceType,
		String sourceId,
		EntityLinkType targetType,
		String targetId,
		String relation,
		Map<String, Object> metadata,
		EntityActorType createdByType,
		UUID createdById,
		Instant createdAt
	) {}

	public record ReferenceGraphLookup(
		EntityLinkType rootType,
		String rootId,
		int depth,
		List<EntityLink> links
	) {}

	public record ThreadSubscription(
		UUID id,
		UUID companyId,
		UUID threadId,
		UUID taskId,
		UUID agentId,
		UUID runId,
		String acpSessionId,
		String branchName,
		SubscriptionMode mode,
		ChannelContext channelContext,
		Instant ttlExpiresAt,
		Instant lastWokenAt,
		Instant createdAt,
		Instant updatedAt
	) {}

	public record FeatureMilestone(
		UUID id,
		UUID companyId,
		UUID taskId,
		UUID runId,
		String featureKey,
		String category,
		String description,
		List<String> steps,
		boolean passes,
		String verifiedCommitSha,
		int sortOrder,
		Instant createdAt,
		Instant updatedAt
	) {}

	public record FeatureMilestoneProgress(
		UUID runId,
		UUID taskId,
		int total,
		int passed,
		String initScriptPath,
		List<FeatureMilestone> items
	) {}

	public record RouterDecision(
		UUID id,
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
		int latencyMs,
		Instant createdAt
	) {}

	public record SteeringCommand(
		UUID id,
		UUID companyId,
		UUID runId,
		SteeringCommandKind kind,
		String message,
		UUID senderUserId,
		SteeringCommandStatus status,
		boolean preserveWorktree,
		Instant createdAt,
		Instant deliveredAt
	) {}

	public record SpeculativeSession(
		UUID id,
		UUID companyId,
		UUID taskId,
		UUID parentRunId,
		UUID approvalId,
		UUID agentId,
		SpeculativeSessionStatus status,
		boolean readOnlyEnforced,
		String findingsSummary,
		List<String> blockedAttempts,
		Instant createdAt,
		Instant completedAt
	) {}
}
