package com.shiftwork.database.repository;

import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.TaskStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskRepository extends ShiftworkRepository {
	record Summary(UUID id, UUID companyId, String issueKey, String title, TaskStatus status, TaskPriority priority,
		UUID assignedAgentId, String assignedAgentName, UUID activeRunId, RunStatus activeRunStatus, Instant updatedAt) {}

	record SourceChat(UUID threadId, UUID messageId) {}

	record Detail(Summary summary, String description, String goalSnapshot, List<UUID> linkedDocIds,
		String latestReportText, UUID latestReportRunId, String latestReportSource, String createdByLabel,
		Instant createdAt, UUID overrideConnectionId, Instant dueAt, SourceChat sourceChat) {}

	record Changes(String title, String description, TaskStatus status, TaskPriority priority, UUID assignedAgentId,
		UUID overrideConnectionId, Instant dueAt, List<UUID> linkedDocIds) {}

	boolean lockDocuments(UUID company, List<UUID> ids);

	List<Summary> list(UUID company, TaskStatus status, UUID agent, Integer limit);
	Optional<Detail> find(UUID company, UUID id, boolean lock);
	Detail create(UUID company, UUID user, Changes values);
	Detail update(UUID company, UUID id, Changes values);
}
