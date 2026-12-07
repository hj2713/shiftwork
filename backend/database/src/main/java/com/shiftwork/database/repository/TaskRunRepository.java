package com.shiftwork.database.repository;

import com.shiftwork.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskRunRepository extends ShiftworkRepository {
	record TaskInput(UUID id, UUID agentId, UUID connectionOverrideId, UUID activeRunId, String issueKey, String title,
		String description, String companyGoal, Instant dueAt, TaskStatus status,
		TaskAssigneeType assigneeType, int contractVersion, String acceptanceCriteria) {
		public TaskInput(UUID id, UUID agentId, UUID connectionOverrideId, UUID activeRunId, String issueKey, String title,
			String description, String companyGoal, Instant dueAt, TaskStatus status) {
			this(id, agentId, connectionOverrideId, activeRunId, issueKey, title, description, companyGoal, dueAt, status,
				agentId != null ? TaskAssigneeType.AGENT : TaskAssigneeType.NONE, 1, null);
		}
	}

	record LinkedDocument(String title, String excerpt, boolean truncated) {}

	record Start(UUID id, UUID companyId, UUID taskId, UUID agentId, UUID userId, UUID targetUserId, UUID connectionId,
		UUID runnerId, ProviderKind provider, ConnectionAuthKind authKind, BillingModel billingModel, RunStatus status, RunTrigger trigger,
		RunFailureKind failureKind, String modelId, TaskRun.ManualPacket manualPacket, RunnerProtocol.RunPayload localPayload, Instant createdAt, UUID requestedConnectionId, Instant scheduledFor,
		UUID chatThreadId, UUID chatMessageId, UUID parentRunId, UUID traceId, int hopDepth, Integer taskContractVersion) {
		public Start(UUID id, UUID companyId, UUID taskId, UUID agentId, UUID userId, UUID targetUserId, UUID connectionId,
			UUID runnerId, ProviderKind provider, ConnectionAuthKind authKind, BillingModel billingModel, RunStatus status, RunTrigger trigger,
			RunFailureKind failureKind, String modelId, TaskRun.ManualPacket manualPacket, RunnerProtocol.RunPayload localPayload, Instant createdAt, UUID requestedConnectionId, Instant scheduledFor,
			UUID chatThreadId, UUID chatMessageId, UUID parentRunId, UUID traceId, int hopDepth) {
			this(id, companyId, taskId, agentId, userId, targetUserId, connectionId, runnerId, provider, authKind, billingModel,
				status, trigger, failureKind, modelId, manualPacket, localPayload, createdAt, requestedConnectionId, scheduledFor,
				chatThreadId, chatMessageId, parentRunId, traceId, hopDepth, null);
		}

		public Start(UUID id, UUID companyId, UUID taskId, UUID agentId, UUID userId, UUID targetUserId, UUID connectionId,
			UUID runnerId, ProviderKind provider, ConnectionAuthKind authKind, BillingModel billingModel, RunStatus status, RunTrigger trigger,
			RunFailureKind failureKind, String modelId, TaskRun.ManualPacket manualPacket, RunnerProtocol.RunPayload localPayload, Instant createdAt, UUID requestedConnectionId, Instant scheduledFor) {
			this(id, companyId, taskId, agentId, userId, targetUserId, connectionId, runnerId, provider, authKind, billingModel,
				status, trigger, failureKind, modelId, manualPacket, localPayload, createdAt, requestedConnectionId, scheduledFor,
				null, null, null, null, 0, null);
		}
	}

	record DispatchCandidate(UUID companyId, UUID runId, UUID taskId, UUID agentId) {}
	record PendingDispatch(UUID responsibleUserId, UUID overrideConnectionId, RunnerProtocol.RunPayload payload) {}
	record ScheduledTask(UUID companyId, UUID taskId) {}
	record Schedule(int intervalSec, int cooldownSec, int maxConcurrentRuns) {}

	List<DispatchCandidate> pendingDispatches(int limit);
	Optional<PendingDispatch> lockPendingDispatch(UUID runId);
	void activateDispatch(UUID run, UUID connection, UUID runner, RunStatus status, BillingModel billingModel, RunnerProtocol.RunPayload payload);
	List<ScheduledTask> dueTasks(int limit);
	Optional<Schedule> lockDueSchedule(UUID company, UUID agent, UUID task, Instant dueAt);
	void advanceSchedule(UUID agent, Schedule schedule);

	Optional<TaskInput> lockTask(UUID companyId, UUID taskId);
	AgentStatus lockAgent(UUID companyId, UUID agentId);
	UUID companyForAgent(UUID agentId);
	UUID companyForRun(UUID runId);
	Optional<UUID> activeSmokeRun(UUID companyId, UUID agentId);
	Optional<TaskRun> find(UUID companyId, UUID runId);
	List<TaskRun> list(UUID companyId, UUID agentId, RunStatus status, int limit, UUID cursor);
	List<AgentProfile.Instruction> instructions(UUID agentId);
	List<LinkedDocument> linkedDocuments(UUID companyId, UUID taskId);
	record Overview(int eventsThisWeek, int recentRunsTotal, int recentRunsFailed) {}
	Overview overview(UUID company, UUID agent);

	boolean lockRunner(RunnerProtocol.Principal runner);
	List<RunnerProtocol.RunPayload> claim(UUID runnerId, int limit, List<ProviderKind> providers);
	record ServerRunClaim(UUID runId, UUID companyId, UUID taskId, UUID connectionId, UUID ownerUserId,
		RunnerProtocol.RunPayload payload, UUID claimId) {
		public ServerRunClaim(UUID runId, UUID companyId, UUID taskId, UUID connectionId, UUID ownerUserId,
			RunnerProtocol.RunPayload payload) {
			this(runId, companyId, taskId, connectionId, ownerUserId, payload, null);
		}
	}
	record ReapedServerRun(UUID runId, UUID companyId, UUID agentId, UUID taskId, String failureMessage) {}
	List<ServerRunClaim> claimServerRuns(int limit, boolean localChatGpt, boolean localCli, boolean cloudSiwc,
		boolean serverApiKey);
	default List<ServerRunClaim> claimServerRuns(int limit, boolean localCodex, boolean cloudSiwc, boolean serverApiKey) {
		return claimServerRuns(limit, localCodex, localCodex, cloudSiwc, serverApiKey);
	}
	default List<ServerRunClaim> claimServerRuns(int limit, boolean localCodex, boolean cloudSiwc) {
		return claimServerRuns(limit, localCodex, localCodex, cloudSiwc, false);
	}
	default int renewServerRunLeases(java.util.Map<UUID, UUID> activeRunClaims, int leaseSeconds) {
		return 0;
	}
	default List<ReapedServerRun> reapExpiredServerRuns(int limit) {
		return List.of();
	}
	boolean isCancelRequested(UUID companyId, UUID runId);
	RunStatus completeServerRun(UUID runId, UUID companyId, UUID taskId, BillingModel billingModel, Result result);
	default Optional<RunStatus> completeServerRunIfClaimed(UUID runId, UUID companyId, UUID taskId,
		UUID expectedClaimId, BillingModel billingModel, Result result) {
		return Optional.of(completeServerRun(runId, companyId, taskId, billingModel, result));
	}
	record StreamEvent(long cursor, int sequence, String eventType, String payloadJson) {}
	Optional<RunStatus> streamStatus(UUID company, UUID run);
	List<StreamEvent> streamEvents(UUID company, UUID run, long after, int limit);

	record Lease(UUID companyId, UUID taskId, RunStatus status, boolean cancelRequested) {}
	record Event(int sequence, String eventType, String payloadJson, Instant occurredAt) {}
	record Result(RunStatus status, RunFailureKind failureKind, String summary, String output, String message,
		Long retryAfterSec, Long inputTokens, Long cachedInputTokens, Long outputTokens) {}
	record CancelOutcome(UUID runId, UUID companyId, UUID taskId, UUID agentId, UUID chatThreadId,
		RunStatus statusAfter, boolean newlyCancelled, boolean newlyRequestedCancel, String failureMessage) {}
	record ThreadCancelBatchResult(List<CancelOutcome> outcomes, List<UUID> remainingQueuedRunIds) {}

	Optional<Lease> lockLease(UUID runner, UUID run);
	void saveEvents(UUID run, List<Event> events);
	RunStatus complete(UUID run, Lease lease, Result result);

	default void markRunWorkspaceProvisioned(UUID runId, String baseBranch, String baseCommitSha, String runBranch,
		String worktreeKey) {}

	default void markRunWorkspaceCompleted(UUID runId, RunWorkspaceState state, String headCommitSha, Instant cleanedAt) {}

	default void markRunWorkspaceFailed(UUID runId, String reason) {}

	record RunWorkspaceMetadata(
		UUID runId,
		UUID companyId,
		UUID taskId,
		UUID agentId,
		String baseBranch,
		String baseCommitSha,
		String runBranch,
		String headCommitSha,
		RunWorkspaceState workspaceState
	) {}

	default Optional<RunWorkspaceMetadata> findWorkspaceMetadata(UUID companyId, UUID runId) {
		return Optional.empty();
	}

	default void markRunWorkspaceMerged(UUID companyId, UUID runId, String mergeCommitSha) {}

	default boolean hasCompanyAccessForRunner(UUID companyId, UUID ownerUserId) {
		return false;
	}

	default void updateAcpMetadata(UUID runId, String engineId, String sessionId, AcpModels.RuntimePhase phase) {}

	default boolean pauseRunForApproval(UUID companyId, UUID runId, UUID approvalId, boolean inPlace) {
		return false;
	}

	default Optional<String> findAcpSessionId(UUID runId) {
		return Optional.empty();
	}

	default int nextServerStatusSequence(UUID runId) {
		return 1_000_000_000;
	}

	default void recordLateUsage(UUID runId, Long inputTokens, Long cachedInputTokens, Long outputTokens) {}

	TaskRun insert(Start start);
	boolean submit(UUID companyId, UUID runId, UUID taskId, String output, String summary, boolean done);
	void cancel(UUID companyId, UUID runId);
	Optional<CancelOutcome> cancelRun(UUID companyId, UUID runId, String reason);
	ThreadCancelBatchResult cancelChatThreadRuns(UUID companyId, UUID threadId, List<UUID> runIds,
		boolean cancelQueued, String reason);
	default List<CancelOutcome> cancelCompanyRuns(UUID companyId, String reason) {
		return List.of();
	}

	record ActiveTaskRunInfo(UUID runId, UUID agentId, RunStatus status, ConnectionAuthKind authKind) {}

	default Optional<ActiveTaskRunInfo> findActiveRunForTask(UUID companyId, UUID taskId) {
		return Optional.empty();
	}

	default Optional<UUID> appendContextToQueuedTaskRun(UUID companyId, UUID taskId, UUID agentId,
		String heading, String extraText) {
		return Optional.empty();
	}

	default Optional<UUID> appendContextToQueuedRun(UUID companyId, UUID runId, String heading, String extraText) {
		return Optional.empty();
	}
}
