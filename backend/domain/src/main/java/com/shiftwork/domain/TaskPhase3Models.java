package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TaskPhase3Models {

	private TaskPhase3Models() {}

	public record TaskRef(
		UUID id,
		String taskKey,
		String title,
		TaskStatus status,
		TaskPriority priority
	) {}

	public record TaskUnblockedNotice(
		UUID id,
		String issueKey,
		String taskKey,
		String title
	) {}

	public record TaskRelation(
		UUID id,
		UUID companyId,
		UUID sourceTaskId,
		String sourceTaskKey,
		String sourceTaskTitle,
		TaskStatus sourceTaskStatus,
		UUID targetTaskId,
		String targetTaskKey,
		String targetTaskTitle,
		TaskStatus targetTaskStatus,
		TaskRelationType relationType,
		TaskActorType createdByType,
		UUID createdByUserId,
		UUID createdByAgentId,
		String createdByLabel,
		Instant createdAt
	) {}

	public record TaskSubtaskSummary(
		UUID id,
		String taskKey,
		String title,
		TaskStatus status,
		TaskPriority priority,
		int hierarchyDepth,
		TaskAssigneeType assigneeType,
		UUID assigneeUserId,
		UUID assignedAgentId,
		String assigneeDisplayName,
		RunStatus activeRunStatus,
		int unresolvedBlockerCount,
		boolean readyToWork,
		Instant updatedAt
	) {}

	public record TaskSubtaskProgress(
		int totalCount,
		int doneCount,
		int cancelledCount,
		int openCount
	) {}

	public record TaskDependenciesView(
		UUID taskId,
		TaskRef parentTask,
		List<TaskSubtaskSummary> subtasks,
		TaskSubtaskProgress subtaskProgress,
		List<TaskRelation> blockedBy,
		List<TaskRelation> blocking,
		List<TaskRelation> discoveredFrom,
		List<TaskRelation> discoveredTasks,
		List<TaskRelation> relatesTo
	) {
		public TaskDependenciesView {
			subtasks = subtasks == null ? List.of() : List.copyOf(subtasks);
			blockedBy = blockedBy == null ? List.of() : List.copyOf(blockedBy);
			blocking = blocking == null ? List.of() : List.copyOf(blocking);
			discoveredFrom = discoveredFrom == null ? List.of() : List.copyOf(discoveredFrom);
			discoveredTasks = discoveredTasks == null ? List.of() : List.copyOf(discoveredTasks);
			relatesTo = relatesTo == null ? List.of() : List.copyOf(relatesTo);
		}
	}

	public enum AgentTaskCreationStatus {
		CREATED,
		PROPOSED,
		DEDUPLICATED
	}
}
