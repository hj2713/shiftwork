package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TaskModels {

	private TaskModels() {}

	public record TaskActorSummary(
		UUID id,
		TaskActorType type,
		String displayName,
		String role,
		String avatarCharacterVersion,
		String avatarPaletteId
	) {}

	public record TaskLabel(
		UUID id,
		UUID companyId,
		String name,
		String slug,
		String color,
		Instant createdAt
	) {}

	public record TaskParticipant(
		UUID id,
		TaskParticipantType participantType,
		UUID userId,
		UUID agentId,
		String displayName,
		String secondaryLabel,
		TaskParticipantRole role,
		String avatarCharacterVersion,
		String avatarPaletteId,
		AgentStatus agentStatus,
		TaskActorType addedByType,
		String addedByLabel,
		Instant createdAt
	) {}

	public record TaskReadState(
		UUID taskId,
		UUID userId,
		Instant lastReadAt,
		Instant archivedFromInboxAt,
		boolean hasUnreadUpdates
	) {}

	public record TaskActivityChange(
		String field,
		Object from,
		Object to,
		String fromLabel,
		String toLabel
	) {}

	public record TaskActivityEntry(
		UUID id,
		UUID taskId,
		long seq,
		TaskActivityActorType actorType,
		UUID actorUserId,
		UUID actorAgentId,
		String actorLabel,
		String actorDisplayName,
		String actorAvatarCharacterVersion,
		String actorAvatarPaletteId,
		UUID runId,
		String actionCode,
		TaskActivityCategory category,
		List<TaskActivityChange> changes,
		String summary,
		Object metadata,
		Instant createdAt
	) {
		public TaskActivityEntry {
			changes = changes == null ? List.of() : List.copyOf(changes);
			actorDisplayName = actorDisplayName != null ? actorDisplayName : actorLabel;
		}

		public TaskActivityEntry(UUID id, UUID taskId, long seq, TaskActivityActorType actorType,
			UUID actorUserId, UUID actorAgentId, String actorLabel, UUID runId, String actionCode,
			TaskActivityCategory category, List<TaskActivityChange> changes, String summary,
			Object metadata, Instant createdAt) {
			this(id, taskId, seq, actorType, actorUserId, actorAgentId, actorLabel, actorLabel,
				null, null, runId, actionCode, category, changes, summary, metadata, createdAt);
		}
	}

	public record TaskActivityPage(
		List<TaskActivityEntry> items,
		boolean hasMore,
		Long nextBeforeSeq
	) {
		public TaskActivityPage {
			items = items == null ? List.of() : List.copyOf(items);
		}
	}

	public record TaskContractRevision(
		UUID id,
		UUID taskId,
		int version,
		String contractHash,
		String title,
		String description,
		String acceptanceCriteria,
		List<UUID> linkedDocIds,
		Map<String, Object> customFields,
		TaskActorType authorType,
		UUID authorUserId,
		UUID authorAgentId,
		String authorLabel,
		Instant createdAt
	) {
		public TaskContractRevision {
			linkedDocIds = linkedDocIds == null ? List.of() : List.copyOf(linkedDocIds);
			customFields = customFields == null ? Map.of() : Map.copyOf(customFields);
		}

		public TaskContractRevision(
			UUID id, UUID taskId, int version, String contractHash, String title, String description,
			String acceptanceCriteria, List<UUID> linkedDocIds, TaskActorType authorType,
			UUID authorUserId, UUID authorAgentId, String authorLabel, Instant createdAt
		) {
			this(id, taskId, version, contractHash, title, description, acceptanceCriteria, linkedDocIds,
				Map.of(), authorType, authorUserId, authorAgentId, authorLabel, createdAt);
		}
	}
}
