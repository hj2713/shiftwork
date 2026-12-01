package com.shiftwork.database.repository;

import com.shiftwork.domain.TaskFieldRequiredAt;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.domain.TaskReviewPolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface TaskTypeRepository extends ShiftworkRepository {

	final class DuplicateTaskTypeKeyException extends RuntimeException {
		public DuplicateTaskTypeKeyException(String message) {
			super(message);
		}
	}

	void ensureDefaults(UUID companyId);

	List<TaskTypeDefinition> list(UUID companyId, boolean includeArchived);

	Optional<TaskTypeDefinition> findById(UUID companyId, UUID typeId);

	Optional<TaskTypeDefinition> findByKey(UUID companyId, String key);

	TaskTypeDefinition findDefaultOrGeneral(UUID companyId);

	TaskTypeDefinition create(
		UUID companyId,
		String key,
		String name,
		String description,
		String icon,
		List<TaskFieldSchemaEntry> fieldSchema,
		Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy,
		boolean isDefault
	);

	Optional<TaskTypeDefinition> update(
		UUID companyId,
		UUID typeId,
		String name,
		String description,
		String icon,
		List<TaskFieldSchemaEntry> fieldSchema,
		Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy,
		Boolean isDefault,
		Boolean archived
	);
}
