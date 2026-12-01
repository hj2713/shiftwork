package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TaskPhase4Models {

	private TaskPhase4Models() {}

	public record TaskFieldSchemaEntry(
		String key,
		String label,
		TaskCustomFieldType type,
		List<String> options,
		Object defaultValue,
		TaskFieldRequiredAt requiredAt,
		boolean contractRelevant
	) {
		public TaskFieldSchemaEntry {
			options = options == null ? List.of() : List.copyOf(options);
			type = type == null ? TaskCustomFieldType.TEXT : type;
			requiredAt = requiredAt == null ? TaskFieldRequiredAt.NEVER : requiredAt;
		}
	}

	public record TaskTypeDefinition(
		UUID id,
		UUID companyId,
		String key,
		String name,
		String description,
		String icon,
		List<TaskFieldSchemaEntry> fieldSchema,
		Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy,
		boolean isDefault,
		Instant archivedAt,
		Instant createdAt,
		Instant updatedAt
	) {
		public TaskTypeDefinition {
			fieldSchema = fieldSchema == null ? List.of() : List.copyOf(fieldSchema);
			coreFieldRules = coreFieldRules == null ? Map.of() : Map.copyOf(coreFieldRules);
			reviewPolicy = reviewPolicy == null ? TaskReviewPolicy.NONE : reviewPolicy;
		}
	}

	public record MissingRequiredField(
		String fieldKey,
		String key,
		String label,
		String fieldSource,
		String fieldType,
		List<String> options,
		String reason,
		TaskFieldRequiredAt requiredAt
	) {
		public MissingRequiredField {
			key = key != null ? key : fieldKey;
			fieldKey = fieldKey != null ? fieldKey : key;
			options = options == null ? List.of() : List.copyOf(options);
		}
	}

	public record TaskDiffFileStat(
		String path,
		int insertions,
		int deletions,
		String status
	) {}

	public record TaskDiffStat(
		int filesChanged,
		int insertions,
		int deletions,
		List<TaskDiffFileStat> files,
		boolean truncated
	) {
		public TaskDiffStat {
			files = files == null ? List.of() : List.copyOf(files);
		}
	}

	public record TaskWorkProductSummaryCounts(
		int totalCount,
		int branchCount,
		int commitCount,
		int prCount,
		int previewCount,
		int docCount,
		int artifactCount
	) {
		public static TaskWorkProductSummaryCounts empty() {
			return new TaskWorkProductSummaryCounts(0, 0, 0, 0, 0, 0, 0);
		}
	}

	public record ExternalObjectRef(
		UUID id,
		UUID companyId,
		String provider,
		String objectType,
		String externalId,
		String url,
		String title,
		String state,
		String reviewState,
		Instant syncedAt
	) {}

	public record TaskWorkProduct(
		UUID id,
		UUID companyId,
		UUID taskId,
		UUID runId,
		UUID externalObjectId,
		TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		String externalId,
		String title,
		String url,
		String branchName,
		String commitSha,
		String baseCommitSha,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		boolean isPrimary,
		Map<String, Object> metadata,
		TaskActorType createdByType,
		UUID createdByUserId,
		UUID createdByAgentId,
		ExternalObjectRef externalObject,
		Instant createdAt,
		Instant updatedAt
	) {
		public TaskWorkProduct {
			metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
			status = status == null ? TaskWorkProductStatus.ACTIVE : status;
		}
	}

	public record TaskReviewDecision(
		UUID id,
		UUID companyId,
		UUID taskId,
		UUID runId,
		UUID workProductId,
		int contractVersion,
		TaskParticipantType reviewerType,
		UUID reviewerUserId,
		UUID reviewerAgentId,
		String reviewerLabel,
		TaskReviewOutcome outcome,
		String note,
		boolean stale,
		Instant createdAt
	) {}

	public record PendingReviewerSummary(
		TaskParticipantType reviewerType,
		UUID reviewerUserId,
		UUID reviewerAgentId,
		String name,
		String status,
		String reason
	) {}

	public record TaskReviewStatusView(
		UUID taskId,
		TaskReviewPolicy reviewPolicy,
		int contractVersion,
		boolean satisfied,
		List<TaskReviewDecision> decisions,
		List<PendingReviewerSummary> pendingReviewers
	) {
		public TaskReviewStatusView {
			decisions = decisions == null ? List.of() : List.copyOf(decisions);
			pendingReviewers = pendingReviewers == null ? List.of() : List.copyOf(pendingReviewers);
		}
	}

	public record TaskTriageSuggestion(
		String acceptanceCriteria,
		String description,
		TaskPriority priority,
		String taskTypeKey,
		TaskAssigneeType assigneeType,
		UUID assignedAgentId,
		UUID assigneeUserId,
		List<UUID> linkedDocIds,
		Map<String, Object> customFields,
		String rationale
	) {
		public TaskTriageSuggestion {
			linkedDocIds = linkedDocIds == null ? List.of() : List.copyOf(linkedDocIds);
			customFields = customFields == null ? Map.of() : Map.copyOf(customFields);
		}
	}
}
