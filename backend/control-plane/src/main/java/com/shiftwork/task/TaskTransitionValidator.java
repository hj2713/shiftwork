package com.shiftwork.task;

import com.shiftwork.api.ApiException;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.TaskAssigneeType;
import com.shiftwork.domain.TaskFieldRequiredAt;
import com.shiftwork.domain.TaskPhase4Models.MissingRequiredField;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.domain.TaskStatus;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Enforces Two-Stage "Capture vs. Dispatch" validation gates (Idea 3):
 * fast {@code BACKLOG} capture checks only {@code CREATE} rules, while promoting to
 * {@code TODO}/{@code IN_PROGRESS}/{@code IN_REVIEW} or starting a run validates {@code READY}
 * and {@code IN_PROGRESS} mandatory core and custom fields, returning structured {@code 422 MISSING_REQUIRED_FIELDS}.
 */
@Component
public class TaskTransitionValidator {

	public record CandidateSnapshot(
		TaskStatus status,
		String description,
		String acceptanceCriteria,
		TaskAssigneeType assigneeType,
		Object priority,
		Instant dueAt,
		List<UUID> linkedDocIds,
		Map<String, Object> customFields
	) {}

	public void validate(TaskTypeDefinition taskType, CandidateSnapshot snapshot, boolean startingRun) {
		if (snapshot == null || taskType == null) return;
		TaskStatus target = snapshot.status() == null ? TaskStatus.TODO : snapshot.status();
		if (!startingRun && (target == TaskStatus.BLOCKED || target == TaskStatus.CANCELLED)) {
			return;
		}
		Set<TaskFieldRequiredAt> activeStages = startingRun
			? EnumSet.of(TaskFieldRequiredAt.CREATE, TaskFieldRequiredAt.READY, TaskFieldRequiredAt.IN_PROGRESS)
			: switch (target) {
				case BACKLOG -> EnumSet.of(TaskFieldRequiredAt.CREATE);
				case TODO -> EnumSet.of(TaskFieldRequiredAt.CREATE, TaskFieldRequiredAt.READY);
				case IN_PROGRESS, IN_REVIEW, DONE -> EnumSet.of(
					TaskFieldRequiredAt.CREATE, TaskFieldRequiredAt.READY, TaskFieldRequiredAt.IN_PROGRESS);
				default -> EnumSet.noneOf(TaskFieldRequiredAt.class);
			};

		List<MissingRequiredField> missing = new ArrayList<>();

		// Core structural & configured rules
		checkCoreField("description", "Description", "MARKDOWN",
			!TextUtils.isBlank(snapshot.description()),
			taskType.coreFieldRules().get("description"), activeStages, missing, target, startingRun);
		checkCoreField("acceptanceCriteria", "Acceptance criteria", "MARKDOWN",
			!TextUtils.isBlank(snapshot.acceptanceCriteria()),
			taskType.coreFieldRules().get("acceptanceCriteria"), activeStages, missing, target, startingRun);
		checkCoreField("priority", "Priority", "SELECT",
			snapshot.priority() != null,
			taskType.coreFieldRules().get("priority"), activeStages, missing, target, startingRun);
		checkCoreField("dueAt", "Due date", "DATETIME",
			snapshot.dueAt() != null,
			taskType.coreFieldRules().get("dueAt"), activeStages, missing, target, startingRun);
		checkCoreField("linkedDocIds", "Linked documents", "DOCUMENT_LIST",
			snapshot.linkedDocIds() != null && !snapshot.linkedDocIds().isEmpty(),
			taskType.coreFieldRules().get("linkedDocIds"), activeStages, missing, target, startingRun);

		// Structural invariant: assignee required for IN_PROGRESS or starting a run (or when configured in coreFieldRules)
		TaskFieldRequiredAt effectiveAssigneeStage = taskType.coreFieldRules().get("assignee");
		if (effectiveAssigneeStage == null || effectiveAssigneeStage == TaskFieldRequiredAt.NEVER) {
			effectiveAssigneeStage = TaskFieldRequiredAt.IN_PROGRESS;
		}
		boolean requireAssigneeNow = startingRun
			|| target == TaskStatus.IN_PROGRESS
			|| (taskType.coreFieldRules().get("assignee") != null
				&& activeStages.contains(taskType.coreFieldRules().get("assignee")));
		if (requireAssigneeNow) {
			checkCoreField("assignee", "Assignee", "ASSIGNEE",
				snapshot.assigneeType() != null && snapshot.assigneeType() != TaskAssigneeType.NONE,
				effectiveAssigneeStage,
				EnumSet.allOf(TaskFieldRequiredAt.class), missing, target, startingRun);
		}

		// Custom JSONB schema fields
		Map<String, Object> custom = snapshot.customFields() == null ? Map.of() : snapshot.customFields();
		for (TaskFieldSchemaEntry entry : taskType.fieldSchema()) {
			if (entry.requiredAt() == null || entry.requiredAt() == TaskFieldRequiredAt.NEVER) continue;
			if (!activeStages.contains(entry.requiredAt())) continue;
			Object val = custom.get(entry.key());
			if (isPresent(val)) continue;
			missing.add(new MissingRequiredField(
				entry.key(),
				entry.key(),
				entry.label(),
				"CUSTOM",
				entry.type().name(),
				entry.options(),
				buildReason(entry.label(), taskType.key(), entry.requiredAt(), target, startingRun),
				entry.requiredAt()
			));
		}

		if (!missing.isEmpty()) {
			String names = missing.stream().map(MissingRequiredField::label)
				.reduce((a, b) -> a + ", " + b).orElse("required fields");
			String contextLabel = startingRun ? "starting a run" : "moving to " + target.name();
			throw new ApiException(
				HttpStatus.UNPROCESSABLE_CONTENT,
				"MISSING_REQUIRED_FIELDS",
				"Complete required fields before " + contextLabel + ": " + names,
				Map.of(
					"targetStatus", target.name(),
					"taskTypeKey", taskType.key(),
					"missingFields", missing
				)
			);
		}
	}

	private static void checkCoreField(
		String fieldKey,
		String label,
		String fieldType,
		boolean satisfied,
		TaskFieldRequiredAt configuredAt,
		Set<TaskFieldRequiredAt> activeStages,
		List<MissingRequiredField> missing,
		TaskStatus target,
		boolean startingRun
	) {
		if (satisfied || configuredAt == null || configuredAt == TaskFieldRequiredAt.NEVER) return;
		if (!activeStages.contains(configuredAt)) return;
		missing.add(new MissingRequiredField(
			fieldKey,
			fieldKey,
			label,
			"CORE",
			fieldType,
			List.of(),
			buildReason(label, null, configuredAt, target, startingRun),
			configuredAt
		));
	}

	private static String buildReason(String label, String taskTypeKey, TaskFieldRequiredAt requiredAt,
		TaskStatus target, boolean startingRun) {
		String action = startingRun ? "starting a run" : "moving to " + target.name();
		if (taskTypeKey != null) {
			return label + " is required for " + taskTypeKey + " tasks at stage " + requiredAt.name()
				+ " before " + action + ".";
		}
		return label + " is required before " + action + ".";
	}

	private static boolean isPresent(Object val) {
		if (val == null) return false;
		if (val instanceof String s) return !s.isBlank();
		if (val instanceof Collection<?> col) return !col.isEmpty();
		return true;
	}
}
