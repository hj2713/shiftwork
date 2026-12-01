package com.shiftwork.task;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.TaskTypeRepository;
import com.shiftwork.domain.TaskCustomFieldType;
import com.shiftwork.domain.TaskFieldRequiredAt;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.domain.TaskReviewPolicy;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages company-scoped Task Types, declarative JSONB field schemas, and custom-field value validation.
 */
@Service
public class TaskTypeService {

	private static final Pattern TYPE_KEY_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,63}$");
	private static final Pattern FIELD_KEY_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,63}$");
	private static final Set<String> SUPPORTED_CORE_FIELDS = Set.of(
		"description", "acceptanceCriteria", "assignee", "priority", "dueAt", "linkedDocIds"
	);

	private final TaskTypeRepository types;
	private final CompanyService companies;
	private final AuditService audit;

	TaskTypeService(TaskTypeRepository types, CompanyService companies, AuditService audit) {
		this.types = types;
		this.companies = companies;
		this.audit = audit;
	}

	public List<TaskTypeDefinition> list(AuthenticatedUser user, UUID companyId, boolean includeArchived) {
		companies.requireOwner(user, companyId);
		return types.list(companyId, includeArchived);
	}

	public List<TaskTypeDefinition> runtimeList(UUID companyId, boolean includeArchived) {
		return types.list(companyId, includeArchived);
	}

	@Transactional
	public TaskTypeDefinition create(
		AuthenticatedUser user,
		UUID companyId,
		String key,
		String name,
		String description,
		String icon,
		List<TaskFieldSchemaEntry> fieldSchema,
		Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy,
		Boolean isDefault
	) {
		UUID actor = companies.requireOwner(user, companyId);
		String cleanKey = normalizeTypeKey(key);
		String cleanName = requireNonBlank(name, "Task type name is required", 120);
		List<TaskFieldSchemaEntry> validatedSchema = validateFieldSchema(fieldSchema);
		Map<String, TaskFieldRequiredAt> validatedCore = validateCoreFieldRules(coreFieldRules);
		TaskReviewPolicy policy = reviewPolicy == null ? TaskReviewPolicy.NONE : reviewPolicy;
		try {
			TaskTypeDefinition created = types.create(
				companyId, cleanKey, cleanName, TextUtils.stripToNull(description),
				TextUtils.stripToNull(icon), validatedSchema, validatedCore, policy,
				Boolean.TRUE.equals(isDefault));
			audit.record(companyId, null, null, actor, AuditAction.TASK_TYPE_CREATED, "TASK_TYPE", created.id(),
				"Created task type " + created.key());
			return created;
		} catch (TaskTypeRepository.DuplicateTaskTypeKeyException ex) {
			throw ApiException.conflict("TASK_TYPE_KEY_EXISTS", ex.getMessage());
		}
	}

	@Transactional
	public TaskTypeDefinition update(
		AuthenticatedUser user,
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
	) {
		UUID actor = companies.requireOwner(user, companyId);
		List<TaskFieldSchemaEntry> validatedSchema = fieldSchema == null ? null : validateFieldSchema(fieldSchema);
		Map<String, TaskFieldRequiredAt> validatedCore = coreFieldRules == null ? null : validateCoreFieldRules(coreFieldRules);
		if (name != null && name.isBlank()) {
			throw ApiException.invalid("INVALID_TASK_TYPE", "Task type name cannot be blank");
		}
		TaskTypeDefinition updated = types.update(
			companyId, typeId, name, description, icon, validatedSchema, validatedCore,
			reviewPolicy, isDefault, archived).orElseThrow(ApiException::notFound);
		audit.record(companyId, null, null, actor, AuditAction.TASK_TYPE_UPDATED, "TASK_TYPE", typeId,
			"Updated task type " + updated.key());
		return updated;
	}

	public TaskTypeDefinition resolveForTask(UUID companyId, UUID taskTypeId, String taskTypeKey) {
		types.ensureDefaults(companyId);
		if (taskTypeId != null) {
			TaskTypeDefinition byId = types.findById(companyId, taskTypeId)
				.orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "TASK_TYPE_NOT_FOUND",
					"Task type was not found in this company"));
			if (byId.archivedAt() != null) {
				throw ApiException.invalid("TASK_TYPE_ARCHIVED", "Cannot assign an archived task type");
			}
			return byId;
		}
		if (taskTypeKey != null && !taskTypeKey.isBlank()) {
			String normalized = taskTypeKey.strip().toUpperCase(Locale.ROOT);
			TaskTypeDefinition byKey = types.findByKey(companyId, normalized)
				.orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "TASK_TYPE_NOT_FOUND",
					"Unknown task type key: " + normalized));
			if (byKey.archivedAt() != null) {
				throw ApiException.invalid("TASK_TYPE_ARCHIVED", "Cannot assign an archived task type");
			}
			return byKey;
		}
		return types.findDefaultOrGeneral(companyId);
	}

	public TaskTypeDefinition resolveExistingOrDefault(UUID companyId, UUID taskTypeId, String taskTypeKey) {
		if (taskTypeId != null) {
			Optional<TaskTypeDefinition> byId = types.findById(companyId, taskTypeId);
			if (byId.isPresent()) return byId.get();
		}
		if (taskTypeKey != null && !taskTypeKey.isBlank()) {
			Optional<TaskTypeDefinition> byKey = types.findByKey(companyId, taskTypeKey);
			if (byKey.isPresent()) return byKey.get();
		}
		return types.findDefaultOrGeneral(companyId);
	}

	public Map<String, Object> validateAndNormalizeCustomFields(
		TaskTypeDefinition taskType,
		Map<String, Object> submitted,
		Map<String, Object> existing,
		boolean mergeWithExisting
	) {
		return validateAndNormalizeCustomFields(taskType, submitted, existing, mergeWithExisting, false);
	}

	public Map<String, Object> validateAndNormalizeCustomFields(
		TaskTypeDefinition taskType,
		Map<String, Object> submitted,
		Map<String, Object> existing,
		boolean mergeWithExisting,
		boolean pruneUnknownExisting
	) {
		Map<String, TaskFieldSchemaEntry> schemaByKey = new LinkedHashMap<>();
		for (TaskFieldSchemaEntry entry : taskType.fieldSchema()) {
			schemaByKey.put(entry.key(), entry);
		}
		Map<String, Object> result = new LinkedHashMap<>();
		if (mergeWithExisting && existing != null) {
			for (var entry : existing.entrySet()) {
				String key = entry.getKey();
				Object val = entry.getValue();
				if (key == null || val == null) continue;
				if (pruneUnknownExisting) {
					TaskFieldSchemaEntry targetSpec = schemaByKey.get(key);
					if (targetSpec == null) continue;
					try {
						Object coerced = coerceValue(targetSpec, val);
						if (coerced != null) result.put(key, coerced);
					} catch (RuntimeException ignored) {
						// Drop incompatible values from previous task type cleanly on type switch.
					}
				} else {
					result.put(key, val);
				}
			}
			if (pruneUnknownExisting) {
				for (TaskFieldSchemaEntry entry : taskType.fieldSchema()) {
					if (!result.containsKey(entry.key()) && entry.defaultValue() != null) {
						result.put(entry.key(), coerceValue(entry, entry.defaultValue()));
					}
				}
			}
		} else {
			for (TaskFieldSchemaEntry entry : taskType.fieldSchema()) {
				if (entry.defaultValue() != null) {
					result.put(entry.key(), coerceValue(entry, entry.defaultValue()));
				}
			}
		}
		if (submitted != null) {
			for (var entry : submitted.entrySet()) {
				String key = entry.getKey() == null ? "" : entry.getKey().strip();
				if (key.isEmpty()) {
					throw ApiException.invalid("INVALID_CUSTOM_FIELD", "Custom field key must not be blank");
				}
				Object val = entry.getValue();
				if (val == null) {
					result.remove(key);
					continue;
				}
				TaskFieldSchemaEntry spec = schemaByKey.get(key);
				if (spec == null) {
					throw ApiException.invalid("UNKNOWN_CUSTOM_FIELD",
						"Field '" + key + "' is not defined on task type " + taskType.key());
				}
				Object coerced = coerceValue(spec, val);
				if (coerced == null) {
					result.remove(key);
				} else {
					result.put(key, coerced);
				}
			}
		}
		return Map.copyOf(result);
	}

	public Set<String> contractRelevantKeys(TaskTypeDefinition taskType) {
		if (taskType == null) return Set.of();
		Set<String> keys = new LinkedHashSet<>();
		for (TaskFieldSchemaEntry entry : taskType.fieldSchema()) {
			if (entry.contractRelevant()) {
				keys.add(entry.key());
			}
		}
		return Set.copyOf(keys);
	}

	private static String normalizeTypeKey(String key) {
		if (key == null || key.isBlank()) {
			throw ApiException.invalid("INVALID_TASK_TYPE", "Task type key is required");
		}
		String clean = key.strip().toUpperCase(Locale.ROOT);
		if (!TYPE_KEY_PATTERN.matcher(clean).matches()) {
			throw ApiException.invalid("INVALID_TASK_TYPE",
				"Task type key must match [A-Z][A-Z0-9_]{1,63}");
		}
		return clean;
	}

	private static String requireNonBlank(String value, String message, int maxLen) {
		if (value == null || value.isBlank() || value.strip().length() > maxLen) {
			throw ApiException.invalid("INVALID_TASK_TYPE", message);
		}
		return value.strip();
	}

	private static List<TaskFieldSchemaEntry> validateFieldSchema(List<TaskFieldSchemaEntry> entries) {
		if (entries == null || entries.isEmpty()) return List.of();
		if (entries.size() > 40) {
			throw ApiException.invalid("INVALID_TASK_TYPE", "Task type cannot define more than 40 custom fields");
		}
		Set<String> seenKeys = new LinkedHashSet<>();
		List<TaskFieldSchemaEntry> clean = new ArrayList<>(entries.size());
		for (TaskFieldSchemaEntry entry : entries) {
			if (entry == null || entry.key() == null || !FIELD_KEY_PATTERN.matcher(entry.key().strip()).matches()) {
				throw ApiException.invalid("INVALID_TASK_TYPE",
					"Custom field key must be alphanumeric/underscore starting with a letter");
			}
			String key = entry.key().strip();
			if (!seenKeys.add(key)) {
				throw ApiException.invalid("INVALID_TASK_TYPE", "Duplicate custom field key: " + key);
			}
			String label = requireNonBlank(entry.label(), "Field label is required for " + key, 120);
			TaskCustomFieldType type = entry.type() == null ? TaskCustomFieldType.TEXT : entry.type();
			List<String> options = entry.options() == null ? List.of()
				: entry.options().stream().filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
			if ((type == TaskCustomFieldType.SELECT || type == TaskCustomFieldType.MULTI_SELECT) && options.isEmpty()) {
				throw ApiException.invalid("INVALID_TASK_TYPE",
					"Field '" + key + "' of type " + type.name() + " requires non-empty options");
			}
			TaskFieldSchemaEntry normalized = new TaskFieldSchemaEntry(
				key, label, type, options, null,
				entry.requiredAt() == null ? TaskFieldRequiredAt.NEVER : entry.requiredAt(),
				entry.contractRelevant());
			Object defaultVal = entry.defaultValue() == null ? null : coerceValue(normalized, entry.defaultValue());
			clean.add(new TaskFieldSchemaEntry(
				key, label, type, options, defaultVal, normalized.requiredAt(), normalized.contractRelevant()));
		}
		return List.copyOf(clean);
	}

	private static Map<String, TaskFieldRequiredAt> validateCoreFieldRules(Map<String, TaskFieldRequiredAt> raw) {
		if (raw == null || raw.isEmpty()) return Map.of();
		Map<String, TaskFieldRequiredAt> clean = new LinkedHashMap<>();
		for (var entry : raw.entrySet()) {
			String key = entry.getKey() == null ? "" : entry.getKey().strip();
			if (!SUPPORTED_CORE_FIELDS.contains(key)) {
				throw ApiException.invalid("INVALID_TASK_TYPE", "Unsupported core field rule: " + key);
			}
			if (entry.getValue() != null) {
				clean.put(key, entry.getValue());
			}
		}
		return Map.copyOf(clean);
	}

	private static Object coerceValue(TaskFieldSchemaEntry spec, Object raw) {
		return switch (spec.type()) {
			case TEXT, MARKDOWN -> {
				String str = String.valueOf(raw).strip();
				if (str.isEmpty()) yield null;
				if (str.length() > 16000 || str.indexOf(0) >= 0) {
					throw ApiException.invalid("INVALID_CUSTOM_FIELD",
						"Field '" + spec.key() + "' exceeds maximum length");
				}
				yield str;
			}
			case URL -> {
				String str = String.valueOf(raw).strip();
				if (str.isEmpty()) yield null;
				if (str.length() > 2000 || (!str.startsWith("https://") && !str.startsWith("http://"))) {
					throw ApiException.invalid("INVALID_CUSTOM_FIELD",
						"Field '" + spec.key() + "' must be a valid http(s) URL");
				}
				yield str;
			}
			case BOOLEAN -> {
				if (raw instanceof Boolean b) yield b;
				String s = String.valueOf(raw).strip().toLowerCase(Locale.ROOT);
				if ("true".equals(s)) yield Boolean.TRUE;
				if ("false".equals(s)) yield Boolean.FALSE;
				throw ApiException.invalid("INVALID_CUSTOM_FIELD",
					"Field '" + spec.key() + "' must be a boolean");
			}
			case NUMBER -> {
				if (raw instanceof Number n) yield new BigDecimal(n.toString());
				String s = String.valueOf(raw).strip();
				if (s.isEmpty()) yield null;
				try {
					yield new BigDecimal(s);
				} catch (NumberFormatException ex) {
					throw ApiException.invalid("INVALID_CUSTOM_FIELD",
						"Field '" + spec.key() + "' must be a valid number");
				}
			}
			case SELECT -> {
				String str = String.valueOf(raw).strip();
				if (str.isEmpty()) yield null;
				if (!spec.options().contains(str)) {
					throw ApiException.invalid("INVALID_CUSTOM_FIELD",
						"Invalid option '" + str + "' for field '" + spec.key() + "'");
				}
				yield str;
			}
			case MULTI_SELECT -> {
				if (!(raw instanceof Collection<?> col)) {
					throw ApiException.invalid("INVALID_CUSTOM_FIELD",
						"Field '" + spec.key() + "' must be an array of options");
				}
				List<String> selected = new ArrayList<>();
				for (Object item : col) {
					if (item == null) continue;
					String str = String.valueOf(item).strip();
					if (str.isEmpty()) continue;
					if (!spec.options().contains(str)) {
						throw ApiException.invalid("INVALID_CUSTOM_FIELD",
							"Invalid option '" + str + "' for field '" + spec.key() + "'");
					}
					if (!selected.contains(str)) selected.add(str);
				}
				yield selected.isEmpty() ? null : List.copyOf(selected);
			}
		};
	}
}
