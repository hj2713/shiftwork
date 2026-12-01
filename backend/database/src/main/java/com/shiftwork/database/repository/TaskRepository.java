package com.shiftwork.database.repository;

import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskActivityActorType;
import com.shiftwork.domain.TaskActivityCategory;
import com.shiftwork.domain.TaskActorType;
import com.shiftwork.domain.TaskAssigneeType;
import com.shiftwork.domain.TaskBlockedReason;
import com.shiftwork.domain.TaskModels.*;
import com.shiftwork.domain.TaskParticipantRole;
import com.shiftwork.domain.TaskParticipantType;
import com.shiftwork.domain.TaskPhase2Models.TaskRadarSummary;
import com.shiftwork.domain.TaskPhase2Models.UnblockDescriptor;
import com.shiftwork.domain.TaskPhase3Models.*;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProductSummaryCounts;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.TaskRelationType;
import com.shiftwork.domain.TaskReviewPolicy;
import com.shiftwork.domain.TaskStatus;
import com.shiftwork.domain.TaskWaitingOnType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface TaskRepository extends ShiftworkRepository {

	final class VersionConflictException extends RuntimeException {
		private final int expectedVersion;
		private final int currentVersion;

		public VersionConflictException(int expectedVersion, int currentVersion) {
			super("Task version mismatch");
			this.expectedVersion = expectedVersion;
			this.currentVersion = currentVersion;
		}

		public int expectedVersion() { return expectedVersion; }
		public int currentVersion() { return currentVersion; }
	}

	final class DuplicateLabelException extends RuntimeException {
		public DuplicateLabelException(String message) {
			super(message);
		}
	}

	final class DuplicateParticipantException extends RuntimeException {
		public DuplicateParticipantException(String message) {
			super(message);
		}
	}

	final class RelationCycleException extends RuntimeException {
		public RelationCycleException(String message) {
			super(message);
		}
	}

	final class DuplicateRelationException extends RuntimeException {
		public DuplicateRelationException(String message) {
			super(message);
		}
	}

	final class HierarchyCycleException extends RuntimeException {
		public HierarchyCycleException(String message) {
			super(message);
		}
	}

	final class HierarchyDepthException extends RuntimeException {
		public HierarchyDepthException(String message) {
			super(message);
		}
	}

	record ParentNode(UUID id, String taskKey, int hierarchyDepth, UUID parentTaskId) {}

	record IdempotencyRecord(UUID companyId, UUID actorAgentId, String idempotencyKey, UUID taskId, UUID approvalId,
		String requestSha256) {}

	record DependentTaskInfo(UUID taskId, String taskKey, String title, TaskStatus status,
		TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId, UUID responsibleUserId) {}

	record ParentCompletionInfo(UUID parentTaskId, String parentTaskKey, String parentTitle, TaskStatus parentStatus,
		TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId, UUID responsibleUserId,
		int totalSubtasks, int doneSubtasks, int cancelledSubtasks) {}

	record Summary(
		UUID id,
		UUID companyId,
		String issueKey,
		String title,
		TaskStatus status,
		TaskPriority priority,
		TaskActorType createdByType,
		TaskActorSummary createdBy,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		String assigneeUserName,
		UUID assignedAgentId,
		String assignedAgentName,
		String assigneeDisplayName,
		TaskActorSummary assignee,
		UUID activeRunId,
		RunStatus activeRunStatus,
		boolean hasUnreadUpdates,
		int contractVersion,
		boolean isContractStale,
		int version,
		List<TaskLabel> labels,
		int participantCount,
		Instant updatedAt,
		UnblockDescriptor blockedDescriptor,
		int pendingClarificationCount,
		UUID parentTaskId,
		String parentTaskKey,
		int hierarchyDepth,
		int subtaskCount,
		int completedSubtaskCount,
		int unresolvedBlockerCount,
		boolean readyToWork,
		UUID taskTypeId,
		String taskTypeKey,
		String taskTypeName,
		TaskReviewPolicy reviewPolicy,
		TaskWorkProductSummaryCounts workProductSummary
	) {
		public Summary {
			labels = labels == null ? List.of() : List.copyOf(labels);
			taskTypeKey = (taskTypeKey == null || taskTypeKey.isBlank()) ? "GENERAL" : taskTypeKey;
			taskTypeName = (taskTypeName == null || taskTypeName.isBlank()) ? "General" : taskTypeName;
			reviewPolicy = reviewPolicy == null ? TaskReviewPolicy.NONE : reviewPolicy;
			workProductSummary = workProductSummary == null ? TaskWorkProductSummaryCounts.empty() : workProductSummary;
		}

		public Summary(UUID id, UUID companyId, String issueKey, String title, TaskStatus status, TaskPriority priority,
			TaskActorType createdByType, TaskActorSummary createdBy, TaskAssigneeType assigneeType,
			UUID assigneeUserId, String assigneeUserName, UUID assignedAgentId, String assignedAgentName,
			String assigneeDisplayName, TaskActorSummary assignee, UUID activeRunId, RunStatus activeRunStatus,
			boolean hasUnreadUpdates, int contractVersion, boolean isContractStale, int version,
			List<TaskLabel> labels, int participantCount, Instant updatedAt,
			UnblockDescriptor blockedDescriptor, int pendingClarificationCount,
			UUID parentTaskId, String parentTaskKey, int hierarchyDepth, int subtaskCount,
			int completedSubtaskCount, int unresolvedBlockerCount, boolean readyToWork) {
			this(id, companyId, issueKey, title, status, priority, createdByType, createdBy, assigneeType,
				assigneeUserId, assigneeUserName, assignedAgentId, assignedAgentName, assigneeDisplayName,
				assignee, activeRunId, activeRunStatus, hasUnreadUpdates, contractVersion, isContractStale,
				version, labels, participantCount, updatedAt, blockedDescriptor, pendingClarificationCount,
				parentTaskId, parentTaskKey, hierarchyDepth, subtaskCount, completedSubtaskCount,
				unresolvedBlockerCount, readyToWork,
				null, "GENERAL", "General", TaskReviewPolicy.NONE, TaskWorkProductSummaryCounts.empty());
		}

		public Summary(UUID id, UUID companyId, String issueKey, String title, TaskStatus status, TaskPriority priority,
			TaskActorType createdByType, TaskActorSummary createdBy, TaskAssigneeType assigneeType,
			UUID assigneeUserId, String assigneeUserName, UUID assignedAgentId, String assignedAgentName,
			String assigneeDisplayName, TaskActorSummary assignee, UUID activeRunId, RunStatus activeRunStatus,
			boolean hasUnreadUpdates, int contractVersion, boolean isContractStale, int version,
			List<TaskLabel> labels, int participantCount, Instant updatedAt,
			UnblockDescriptor blockedDescriptor, int pendingClarificationCount) {
			this(id, companyId, issueKey, title, status, priority, createdByType, createdBy, assigneeType,
				assigneeUserId, assigneeUserName, assignedAgentId, assignedAgentName, assigneeDisplayName,
				assignee, activeRunId, activeRunStatus, hasUnreadUpdates, contractVersion, isContractStale,
				version, labels, participantCount, updatedAt, blockedDescriptor, pendingClarificationCount,
				null, null, 0, 0, 0, 0, false);
		}

		public Summary(UUID id, UUID companyId, String issueKey, String title, TaskStatus status, TaskPriority priority,
			TaskActorType createdByType, TaskActorSummary createdBy, TaskAssigneeType assigneeType,
			UUID assigneeUserId, String assigneeUserName, UUID assignedAgentId, String assignedAgentName,
			String assigneeDisplayName, TaskActorSummary assignee, UUID activeRunId, RunStatus activeRunStatus,
			boolean hasUnreadUpdates, int contractVersion, boolean isContractStale, int version,
			List<TaskLabel> labels, int participantCount, Instant updatedAt) {
			this(id, companyId, issueKey, title, status, priority, createdByType, createdBy, assigneeType,
				assigneeUserId, assigneeUserName, assignedAgentId, assignedAgentName, assigneeDisplayName,
				assignee, activeRunId, activeRunStatus, hasUnreadUpdates, contractVersion, isContractStale,
				version, labels, participantCount, updatedAt, null, 0);
		}

		public Summary(UUID id, UUID companyId, String issueKey, String title, TaskStatus status, TaskPriority priority,
			TaskActorType createdByType, TaskActorSummary createdBy, TaskAssigneeType assigneeType,
			UUID assigneeUserId, String assigneeUserName, UUID assignedAgentId, String assignedAgentName,
			TaskActorSummary assignee, UUID activeRunId, RunStatus activeRunStatus, boolean hasUnreadUpdates,
			int contractVersion, boolean isContractStale, int version, List<TaskLabel> labels,
			int participantCount, Instant updatedAt) {
			this(id, companyId, issueKey, title, status, priority, createdByType, createdBy, assigneeType,
				assigneeUserId, assigneeUserName, assignedAgentId, assignedAgentName,
				assignee == null ? (assignedAgentName != null ? assignedAgentName : assigneeUserName) : assignee.displayName(),
				assignee, activeRunId, activeRunStatus, hasUnreadUpdates, contractVersion, isContractStale,
				version, labels, participantCount, updatedAt, null, 0);
		}

		public Summary(UUID id, UUID companyId, String issueKey, String title, TaskStatus status, TaskPriority priority,
			UUID assignedAgentId, String assignedAgentName, UUID activeRunId, RunStatus activeRunStatus, Instant updatedAt) {
			this(id, companyId, issueKey, title, status, priority,
				TaskActorType.USER, null,
				assignedAgentId != null ? TaskAssigneeType.AGENT : TaskAssigneeType.NONE,
				null, null, assignedAgentId, assignedAgentName, assignedAgentName, null,
				activeRunId, activeRunStatus, false, 1, false, 1, List.of(), 0, updatedAt, null, 0);
		}
	}

	record SourceChat(UUID threadId, UUID messageId) {}

	record Detail(
		Summary summary,
		String description,
		String goalSnapshot,
		List<UUID> linkedDocIds,
		String latestReportText,
		UUID latestReportRunId,
		String latestReportSource,
		String createdByLabel,
		Instant createdAt,
		UUID overrideConnectionId,
		Instant dueAt,
		SourceChat sourceChat,
		UUID createdByUserId,
		UUID createdByAgentId,
		UUID createdByRunId,
		UUID responsibleUserId,
		Instant startedAt,
		Instant completedAt,
		Instant cancelledAt,
		String acceptanceCriteria,
		String contractHash,
		Instant contractUpdatedAt,
		UUID latestRunId,
		RunStatus latestRunStatus,
		Integer latestRunContractVersion,
		List<TaskParticipant> participants,
		Instant lastReadAt,
		Instant archivedFromInboxAt,
		Map<String, Object> customFields
	) {
		public Detail {
			linkedDocIds = linkedDocIds == null ? List.of() : List.copyOf(linkedDocIds);
			participants = participants == null ? List.of() : List.copyOf(participants);
			customFields = customFields == null ? Map.of() : Map.copyOf(customFields);
		}

		public Detail(Summary summary, String description, String goalSnapshot, List<UUID> linkedDocIds,
			String latestReportText, UUID latestReportRunId, String latestReportSource, String createdByLabel,
			Instant createdAt, UUID overrideConnectionId, Instant dueAt, SourceChat sourceChat,
			UUID createdByUserId, UUID createdByAgentId, UUID createdByRunId, UUID responsibleUserId,
			Instant startedAt, Instant completedAt, Instant cancelledAt, String acceptanceCriteria,
			String contractHash, Instant contractUpdatedAt, UUID latestRunId, RunStatus latestRunStatus,
			Integer latestRunContractVersion, List<TaskParticipant> participants,
			Instant lastReadAt, Instant archivedFromInboxAt) {
			this(summary, description, goalSnapshot, linkedDocIds, latestReportText, latestReportRunId,
				latestReportSource, createdByLabel, createdAt, overrideConnectionId, dueAt, sourceChat,
				createdByUserId, createdByAgentId, createdByRunId, responsibleUserId,
				startedAt, completedAt, cancelledAt, acceptanceCriteria, contractHash, contractUpdatedAt,
				latestRunId, latestRunStatus, latestRunContractVersion, participants, lastReadAt, archivedFromInboxAt, Map.of());
		}

		public Detail(Summary summary, String description, String goalSnapshot, List<UUID> linkedDocIds,
			String latestReportText, UUID latestReportRunId, String latestReportSource, String createdByLabel,
			Instant createdAt, UUID overrideConnectionId, Instant dueAt, SourceChat sourceChat) {
			this(summary, description, goalSnapshot, linkedDocIds, latestReportText, latestReportRunId,
				latestReportSource, createdByLabel, createdAt, overrideConnectionId, dueAt, sourceChat,
				null, null, null, null, null, null, null, null, null, createdAt,
				summary == null ? null : summary.activeRunId(), summary == null ? null : summary.activeRunStatus(),
				null, List.of(), null, null, Map.of());
		}
	}

	record Changes(
		String title,
		String description,
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		UUID overrideConnectionId,
		Instant dueAt,
		List<UUID> linkedDocIds,
		String acceptanceCriteria,
		List<UUID> labelIds,
		Integer expectedVersion,
		TaskWaitingOnType waitingOnType,
		UUID waitingOnUserId,
		UUID waitingOnAgentId,
		TaskBlockedReason blockedReason,
		String nextAction,
		UUID parentTaskId,
		UUID taskTypeId,
		String taskTypeKey,
		Map<String, Object> customFields,
		TaskReviewPolicy reviewPolicy,
		Set<String> contractRelevantCustomKeys
	) {
		public Changes {
			contractRelevantCustomKeys = contractRelevantCustomKeys == null ? Set.of() : Set.copyOf(contractRelevantCustomKeys);
		}

		public Changes withTaskTypeAndCustomFields(UUID nextTaskTypeId, String nextTaskTypeKey,
			Map<String, Object> nextCustomFields, TaskReviewPolicy nextReviewPolicy,
			Set<String> nextContractRelevantKeys) {
			return new Changes(
				title, description, status, priority, assigneeType, assigneeUserId, assignedAgentId,
				overrideConnectionId, dueAt, linkedDocIds, acceptanceCriteria, labelIds, expectedVersion,
				waitingOnType, waitingOnUserId, waitingOnAgentId, blockedReason, nextAction, parentTaskId,
				nextTaskTypeId, nextTaskTypeKey, nextCustomFields, nextReviewPolicy, nextContractRelevantKeys);
		}

		public Changes withStatus(TaskStatus nextStatus) {
			return new Changes(
				title, description, nextStatus, priority, assigneeType, assigneeUserId, assignedAgentId,
				overrideConnectionId, dueAt, linkedDocIds, acceptanceCriteria, labelIds, expectedVersion,
				waitingOnType, waitingOnUserId, waitingOnAgentId, blockedReason, nextAction, parentTaskId,
				taskTypeId, taskTypeKey, customFields, reviewPolicy, contractRelevantCustomKeys);
		}

		public Changes(String title, String description, TaskStatus status, TaskPriority priority,
			TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId, UUID overrideConnectionId,
			Instant dueAt, List<UUID> linkedDocIds, String acceptanceCriteria, List<UUID> labelIds,
			Integer expectedVersion, TaskWaitingOnType waitingOnType, UUID waitingOnUserId,
			UUID waitingOnAgentId, TaskBlockedReason blockedReason, String nextAction, UUID parentTaskId) {
			this(title, description, status, priority, assigneeType, assigneeUserId, assignedAgentId,
				overrideConnectionId, dueAt, linkedDocIds, acceptanceCriteria, labelIds, expectedVersion,
				waitingOnType, waitingOnUserId, waitingOnAgentId, blockedReason, nextAction, parentTaskId,
				null, null, null, null, Set.of());
		}

		public Changes(String title, String description, TaskStatus status, TaskPriority priority,
			TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId, UUID overrideConnectionId,
			Instant dueAt, List<UUID> linkedDocIds, String acceptanceCriteria, List<UUID> labelIds,
			Integer expectedVersion, TaskWaitingOnType waitingOnType, UUID waitingOnUserId,
			UUID waitingOnAgentId, TaskBlockedReason blockedReason, String nextAction) {
			this(title, description, status, priority, assigneeType, assigneeUserId, assignedAgentId,
				overrideConnectionId, dueAt, linkedDocIds, acceptanceCriteria, labelIds, expectedVersion,
				waitingOnType, waitingOnUserId, waitingOnAgentId, blockedReason, nextAction, null);
		}

		public Changes(String title, String description, TaskStatus status, TaskPriority priority,
			TaskAssigneeType assigneeType, UUID assigneeUserId, UUID assignedAgentId, UUID overrideConnectionId,
			Instant dueAt, List<UUID> linkedDocIds, String acceptanceCriteria, List<UUID> labelIds,
			Integer expectedVersion) {
			this(title, description, status, priority, assigneeType, assigneeUserId, assignedAgentId,
				overrideConnectionId, dueAt, linkedDocIds, acceptanceCriteria, labelIds, expectedVersion,
				null, null, null, null, null, null);
		}

		public Changes(String title, String description, TaskStatus status, TaskPriority priority, UUID assignedAgentId,
			UUID overrideConnectionId, Instant dueAt, List<UUID> linkedDocIds) {
			this(title, description, status, priority,
				assignedAgentId != null ? TaskAssigneeType.AGENT : TaskAssigneeType.NONE,
				null, assignedAgentId, overrideConnectionId, dueAt, linkedDocIds, null, null, null,
				null, null, null, null, null, null);
		}
	}

	record TaskFilter(
		TaskStatus status,
		TaskPriority priority,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		boolean unassigned,
		TaskActorType createdByType,
		UUID labelId,
		UUID participantId,
		TaskParticipantRole participantRole,
		boolean involvingMe,
		boolean unreadOnly,
		boolean waitingOnMe,
		boolean blockedOnly,
		boolean needsClarification,
		boolean readyOnly,
		boolean unblockedOnly,
		UUID parentTaskId,
		boolean rootOnly,
		String sortMode,
		String taskTypeKey,
		String query,
		Integer limit
	) {
		public TaskFilter(TaskStatus status, TaskPriority priority, TaskAssigneeType assigneeType,
			UUID assigneeUserId, UUID assignedAgentId, boolean unassigned, TaskActorType createdByType,
			UUID labelId, UUID participantId, TaskParticipantRole participantRole, boolean involvingMe,
			boolean unreadOnly, boolean waitingOnMe, boolean blockedOnly, boolean needsClarification,
			boolean readyOnly, boolean unblockedOnly, UUID parentTaskId, boolean rootOnly,
			String sortMode, String query, Integer limit) {
			this(status, priority, assigneeType, assigneeUserId, assignedAgentId, unassigned, createdByType,
				labelId, participantId, participantRole, involvingMe, unreadOnly, waitingOnMe, blockedOnly,
				needsClarification, readyOnly, unblockedOnly, parentTaskId, rootOnly, sortMode, null, query, limit);
		}

		public TaskFilter(TaskStatus status, TaskPriority priority, TaskAssigneeType assigneeType,
			UUID assigneeUserId, UUID assignedAgentId, boolean unassigned, TaskActorType createdByType,
			UUID labelId, UUID participantId, TaskParticipantRole participantRole, boolean involvingMe,
			boolean unreadOnly, boolean waitingOnMe, boolean blockedOnly, boolean needsClarification,
			String query, Integer limit) {
			this(status, priority, assigneeType, assigneeUserId, assignedAgentId, unassigned, createdByType,
				labelId, participantId, participantRole, involvingMe, unreadOnly, waitingOnMe, blockedOnly,
				needsClarification, false, false, null, false, null, null, query, limit);
		}

		public TaskFilter(TaskStatus status, TaskPriority priority, TaskAssigneeType assigneeType,
			UUID assigneeUserId, UUID assignedAgentId, boolean unassigned, TaskActorType createdByType,
			UUID labelId, UUID participantId, TaskParticipantRole participantRole, boolean involvingMe,
			boolean unreadOnly, String query, Integer limit) {
			this(status, priority, assigneeType, assigneeUserId, assignedAgentId, unassigned, createdByType,
				labelId, participantId, participantRole, involvingMe, unreadOnly, false, false, false, query, limit);
		}

		public static TaskFilter simple(TaskStatus status, UUID agentId, Integer limit) {
			return new TaskFilter(status, null, null, null, agentId, false, null, null, null, null,
				false, false, false, false, false, null, limit);
		}
	}

	boolean lockDocuments(UUID company, List<UUID> ids);

	default boolean lockLabels(UUID company, List<UUID> labelIds) {
		return labelIds == null || labelIds.isEmpty();
	}

	default List<Summary> list(UUID company, TaskStatus status, UUID agent, Integer limit) {
		return list(company, null, TaskFilter.simple(status, agent, limit));
	}

	default List<Summary> list(UUID company, UUID viewerUserId, TaskFilter filter) {
		return list(company, filter.status(), filter.assignedAgentId(), filter.limit());
	}

	default Optional<Detail> find(UUID company, UUID id, boolean lock) {
		return find(company, id, null, lock);
	}

	Optional<Detail> find(UUID company, UUID id, UUID viewerUserId, boolean lock);

	Detail create(UUID company, UUID user, Changes values);

	default Detail create(UUID company, TaskActorType actorType, UUID userId, UUID agentId, UUID runId, Changes values) {
		return create(company, userId, values);
	}

	Detail update(UUID company, UUID id, Changes values);

	default Detail update(UUID company, UUID id, UUID actorUserId, Changes values, Detail oldDetail) {
		return update(company, id, values);
	}

	default Detail update(UUID company, UUID id, TaskActivityActorType actorType, UUID actorUserId, UUID actorAgentId,
		UUID actorRunId, Changes values, Detail oldDetail) {
		return update(company, id, actorUserId, values, oldDetail);
	}

	default List<TaskParticipant> listParticipants(UUID company, UUID taskId) {
		return List.of();
	}

	default Optional<TaskParticipant> findParticipant(UUID company, UUID taskId, TaskParticipantType type,
		UUID actorId, TaskParticipantRole role) {
		return Optional.empty();
	}

	default Optional<TaskParticipant> findParticipantById(UUID company, UUID taskId, UUID participantId) {
		return Optional.empty();
	}

	default TaskParticipant addParticipant(UUID company, UUID taskId, TaskParticipantType type,
		UUID userId, UUID agentId, TaskParticipantRole role,
		TaskActorType addedByType, UUID addedByUserId, UUID addedByAgentId) {
		throw new UnsupportedOperationException();
	}

	default boolean removeParticipant(UUID company, UUID taskId, UUID participantId,
		TaskActorType actorType, UUID actorUserId, UUID actorAgentId) {
		return false;
	}

	default TaskReadState markRead(UUID company, UUID taskId, UUID userId) {
		throw new UnsupportedOperationException();
	}

	default TaskReadState markUnread(UUID company, UUID taskId, UUID userId) {
		throw new UnsupportedOperationException();
	}

	default TaskReadState archiveFromInbox(UUID company, UUID taskId, UUID userId) {
		throw new UnsupportedOperationException();
	}

	default TaskActivityPage listActivity(UUID company, UUID taskId, TaskActivityCategory category,
		Long beforeSeq, int limit) {
		return new TaskActivityPage(List.of(), false, null);
	}

	default TaskActivityPage listActivityBeforeTimestamp(UUID company, UUID taskId, TaskActivityCategory category,
		Instant beforeCreatedAt, UUID beforeId, int limit) {
		return listActivity(company, taskId, category, null, limit);
	}

	default List<TaskContractRevision> listContractRevisions(UUID company, UUID taskId) {
		return List.of();
	}

	default List<TaskLabel> listLabels(UUID company) {
		return List.of();
	}

	default Optional<TaskLabel> findLabel(UUID company, UUID labelId) {
		return Optional.empty();
	}

	default TaskLabel createLabel(UUID company, String name, String slug, String color) {
		throw new UnsupportedOperationException();
	}

	default Optional<TaskLabel> updateLabel(UUID company, UUID labelId, String name, String slug, String color) {
		return Optional.empty();
	}

	default boolean deleteLabel(UUID company, UUID labelId) {
		return false;
	}

	default boolean attachLabel(UUID company, UUID taskId, UUID labelId, UUID actorUserId) {
		return false;
	}

	default boolean detachLabel(UUID company, UUID taskId, UUID labelId, UUID actorUserId) {
		return false;
	}

	default TaskRadarSummary radarSummary(UUID company, UUID viewerUserId) {
		return new TaskRadarSummary(0, 0, 0, 0, 0);
	}

	default void recordMentionActivity(UUID company, UUID taskId, TaskActivityActorType actorType,
		UUID actorUserId, UUID actorAgentId, String actorLabel, String summary,
		java.util.Map<String, Object> metadata) {}

	default void recordCustomActivity(UUID company, UUID taskId, TaskActivityActorType actorType,
		UUID actorUserId, UUID actorAgentId, UUID runId, String actionCode, TaskActivityCategory category,
		List<TaskActivityChange> changes, String summary, java.util.Map<String, Object> metadata) {}

	default Optional<ParentNode> findParentNode(UUID company, UUID taskId) {
		return Optional.empty();
	}

	default Optional<UUID> findParentTaskId(UUID company, UUID taskId) {
		return Optional.empty();
	}

	default Set<UUID> findOpenAncestorAssigneeAgentIds(UUID company, UUID parentTaskId) {
		return Set.of();
	}

	default Optional<TaskRef> findOpenDuplicateByTitle(UUID company, UUID parentTaskId, String normalizedTitle) {
		return Optional.empty();
	}

	default int countAgentTasksCreatedSince(UUID company, UUID agentId, Instant since) {
		return 0;
	}

	default int countRunTasksCreated(UUID company, UUID agentId, UUID runId) {
		return 0;
	}

	default Optional<IdempotencyRecord> findCreateIdempotency(UUID company, UUID agentId, String idempotencyKey) {
		return Optional.empty();
	}

	default void saveCreateIdempotency(UUID company, UUID agentId, String idempotencyKey, UUID taskId, UUID approvalId,
		String requestSha256) {}

	default List<TaskRef> findUnresolvedBlockers(UUID company, UUID taskId) {
		return List.of();
	}

	default List<TaskRelation> listRelations(UUID company, UUID taskId) {
		return List.of();
	}

	default Optional<TaskRelation> findRelation(UUID company, UUID relationId) {
		return Optional.empty();
	}

	default TaskRelation addRelation(UUID company, UUID sourceTaskId, UUID targetTaskId, TaskRelationType relationType,
		TaskActorType actorType, UUID actorUserId, UUID actorAgentId, UUID actorRunId) {
		throw new UnsupportedOperationException();
	}

	default Optional<TaskRelation> removeRelation(UUID company, UUID taskId, UUID relationId,
		TaskActorType actorType, UUID actorUserId, UUID actorAgentId, UUID actorRunId) {
		return Optional.empty();
	}

	default List<TaskSubtaskSummary> listSubtasks(UUID company, UUID parentTaskId) {
		return List.of();
	}

	default List<DependentTaskInfo> findNewlyUnblockedDependents(UUID company, UUID completedTaskId) {
		return List.of();
	}

	default Optional<ParentCompletionInfo> findCompletedParentIfAllSubtasksTerminal(UUID company, UUID completedSubtaskId) {
		return Optional.empty();
	}
}
