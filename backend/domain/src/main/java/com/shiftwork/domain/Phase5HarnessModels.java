package com.shiftwork.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class Phase5HarnessModels {

	private Phase5HarnessModels() {}

	public enum MemoryTier {
		CORE, EPISODIC, ARCHIVAL
	}

	public enum MemoryScope {
		AGENT, TASK, COMPANY
	}

	public enum SkillStatus {
		CANDIDATE, ACTIVE, ARCHIVED
	}

	public enum DreamingTriggerKind {
		SCHEDULED, MANUAL, IDLE
	}

	public enum WatchdogTriggerKind {
		NO_PROGRESS_LOOP, BUDGET_BURN, GOAL_DRIFT
	}

	public enum WatchdogAction {
		STEER_HINT, ESCALATE_PAUSE, HALT_SNAPSHOT
	}

	public enum ExecutionTarget {
		LOCAL_OR_SERVER, LOCAL_RUNNER, SERVER_HOST, CLOUD_SANDBOX
	}

	public enum PreferredExecutionTarget {
		AUTO, LOCAL_RUNNER, CLOUD_SANDBOX
	}

	public enum CloudSandboxStatus {
		PROVISIONING, RUNNING, SYNCING, COMPLETED, FAILED, DESTROYED
	}

	public enum GitHubInstallationStatus {
		ACTIVE, DISCONNECTED
	}

	public record MemoryRecord(
		UUID id,
		UUID companyId,
		UUID agentId,
		UUID taskId,
		MemoryTier tier,
		MemoryScope scope,
		String memoryKey,
		String title,
		String content,
		int byteSize,
		List<String> tags,
		int importance,
		double confidence,
		boolean pinned,
		int accessCount,
		Instant lastAccessedAt,
		UUID sourceRunId,
		String sourceCommitSha,
		UUID supersededById,
		Instant archivedAt,
		Instant createdAt,
		Instant updatedAt
	) {}

	public record LearnedSkill(
		UUID id,
		UUID companyId,
		UUID agentId,
		String slug,
		String title,
		String summary,
		String skillMarkdown,
		List<String> triggerKeywords,
		double confidence,
		UUID verifiedRunId,
		int usageCount,
		SkillStatus status,
		Instant createdAt,
		Instant updatedAt
	) {}

	public record DreamingRun(
		UUID id,
		UUID companyId,
		DreamingTriggerKind triggerKind,
		int memoriesScanned,
		int duplicatesMerged,
		int memoriesArchived,
		int skillsProposed,
		List<String> docProposals,
		String summary,
		Instant createdAt
	) {}

	public record RunCheckpoint(
		UUID id,
		UUID companyId,
		UUID runId,
		int turnNumber,
		String treeSha,
		String baseCommitSha,
		String engineId,
		List<Map<String, Object>> featureMilestones,
		String handoffSummary,
		String workspaceBundleKey,
		long tokensUsed,
		BigDecimal costCents,
		Instant createdAt
	) {}

	public record WatchdogIntervention(
		UUID id,
		UUID companyId,
		UUID runId,
		WatchdogTriggerKind triggerKind,
		WatchdogAction actionTaken,
		Map<String, Object> details,
		UUID checkpointId,
		Instant createdAt
	) {}

	public record CloudSandboxJob(
		UUID id,
		UUID companyId,
		UUID runId,
		String providerName,
		String sandboxRef,
		String authKind,
		CloudSandboxStatus status,
		String inputBundleKey,
		String outputBundleKey,
		String errorMessage,
		Instant startedAt,
		Instant finishedAt,
		Instant createdAt
	) {}

	public record GitHubAppInstallation(
		UUID id,
		UUID companyId,
		long installationId,
		String accountLogin,
		String accountType,
		String repoFullName,
		String defaultBaseBranch,
		boolean openPrOnApprove,
		boolean autoPushRunBranches,
		List<String> allowedActions,
		GitHubInstallationStatus status,
		UUID installedByUserId,
		Instant createdAt,
		Instant updatedAt
	) {}

	public record RunMemoryCitation(
		UUID runId,
		String itemKind,
		UUID itemId,
		String title,
		String keyOrSlug,
		String tier,
		Instant injectedAt
	) {}
}
