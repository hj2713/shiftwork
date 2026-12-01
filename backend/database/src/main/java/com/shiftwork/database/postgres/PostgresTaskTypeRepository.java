package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.TaskTypeRepository;
import com.shiftwork.domain.TaskCustomFieldType;
import com.shiftwork.domain.TaskFieldRequiredAt;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.domain.TaskReviewPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresTaskTypeRepository implements TaskTypeRepository {

	private static final TypeReference<List<TaskFieldSchemaEntry>> SCHEMA_TYPE = new TypeReference<>() {};
	private static final TypeReference<Map<String, TaskFieldRequiredAt>> CORE_RULES_TYPE = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresTaskTypeRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	@Transactional
	public void ensureDefaults(UUID companyId) {
		Integer count = db.fetchSingle(
			"select count(*) from shiftwork_work.task_types where company_id = ?",
			companyId).get(0, Integer.class);
		if (count != null && count > 0) {
			return;
		}
		seedBuiltIns(companyId);
	}

	private void seedBuiltIns(UUID companyId) {
		List<SeedSpec> seeds = List.of(
			new SeedSpec("GENERAL", "General",
				"Flexible default task for fast backlog capture and day-to-day execution.", "layers",
				List.of(), TaskReviewPolicy.NONE, true),
			new SeedSpec("CODE_CHANGE", "Code Change",
				"Engineering implementation work tracked with branches, commits, and diffs.", "git-branch",
				List.of(
					new TaskFieldSchemaEntry("target_repo_area", "Target repo area",
						TaskCustomFieldType.TEXT, List.of(), null, TaskFieldRequiredAt.READY, true),
					new TaskFieldSchemaEntry("branch_strategy", "Branch strategy",
						TaskCustomFieldType.SELECT, List.of("WORKTREE_BRANCH", "PR_REQUIRED"),
						"WORKTREE_BRANCH", TaskFieldRequiredAt.NEVER, false)
				),
				TaskReviewPolicy.NONE, false),
			new SeedSpec("RESEARCH", "Research",
				"Discovery or analysis deliverable with structured output expectations.", "search",
				List.of(
					new TaskFieldSchemaEntry("expected_output_format", "Expected output format",
						TaskCustomFieldType.SELECT,
						List.of("MARKDOWN_MEMO", "COMPARISON_TABLE", "EXECUTIVE_SUMMARY", "RAW_NOTES"),
						"MARKDOWN_MEMO", TaskFieldRequiredAt.READY, true),
					new TaskFieldSchemaEntry("sources_scope", "Sources scope",
						TaskCustomFieldType.TEXT, List.of(), null, TaskFieldRequiredAt.NEVER, false)
				),
				TaskReviewPolicy.NONE, false),
			new SeedSpec("BUG", "Bug",
				"Defect investigation and fix requiring reproduction context before dispatch.", "bug",
				List.of(
					new TaskFieldSchemaEntry("repro_steps", "Repro steps",
						TaskCustomFieldType.MARKDOWN, List.of(), null, TaskFieldRequiredAt.READY, true),
					new TaskFieldSchemaEntry("severity", "Severity",
						TaskCustomFieldType.SELECT, List.of("LOW", "MEDIUM", "HIGH", "CRITICAL"),
						"MEDIUM", TaskFieldRequiredAt.READY, false)
				),
				TaskReviewPolicy.NONE, false),
			new SeedSpec("REVIEW", "Review",
				"Focused verification or sign-off task requiring explicit reviewer approval.", "check-circle",
				List.of(
					new TaskFieldSchemaEntry("review_scope", "Review scope",
						TaskCustomFieldType.MARKDOWN, List.of(), null, TaskFieldRequiredAt.READY, true)
				),
				TaskReviewPolicy.ANY_REVIEWER, false)
		);
		for (SeedSpec spec : seeds) {
			db.execute("""
				insert into shiftwork_work.task_types (
				  company_id, key, name, description, icon, field_schema_json,
				  core_field_rules_json, review_policy, is_default)
				values (?, ?, ?, ?, ?, cast(? as jsonb), '{}'::jsonb, ?, ?)
				on conflict (company_id, key) do nothing
				""",
				companyId, spec.key(), spec.name(), spec.description(), spec.icon(),
				json.writeValueAsString(spec.schema()), spec.reviewPolicy().name(), spec.isDefault());
		}
	}

	private record SeedSpec(
		String key,
		String name,
		String description,
		String icon,
		List<TaskFieldSchemaEntry> schema,
		TaskReviewPolicy reviewPolicy,
		boolean isDefault
	) {}

	@Override
	@Transactional
	public List<TaskTypeDefinition> list(UUID companyId, boolean includeArchived) {
		ensureDefaults(companyId);
		return db.fetch("""
			select id, company_id, key, name, description, icon,
			       field_schema_json, core_field_rules_json, review_policy,
			       is_default, archived_at, created_at, updated_at
			  from shiftwork_work.task_types
			 where company_id = ?
			   and (? or archived_at is null)
			 order by is_default desc, archived_at nulls first, name asc, id asc
			""", companyId, includeArchived).map(this::mapRow);
	}

	@Override
	public Optional<TaskTypeDefinition> findById(UUID companyId, UUID typeId) {
		return db.fetchOptional("""
			select id, company_id, key, name, description, icon,
			       field_schema_json, core_field_rules_json, review_policy,
			       is_default, archived_at, created_at, updated_at
			  from shiftwork_work.task_types
			 where company_id = ? and id = ?
			""", companyId, typeId).map(this::mapRow);
	}

	@Override
	@Transactional
	public Optional<TaskTypeDefinition> findByKey(UUID companyId, String key) {
		if (key == null || key.isBlank()) return Optional.empty();
		ensureDefaults(companyId);
		String normalized = key.strip().toUpperCase(Locale.ROOT);
		return db.fetchOptional("""
			select id, company_id, key, name, description, icon,
			       field_schema_json, core_field_rules_json, review_policy,
			       is_default, archived_at, created_at, updated_at
			  from shiftwork_work.task_types
			 where company_id = ? and upper(key) = ?
			""", companyId, normalized).map(this::mapRow);
	}

	@Override
	@Transactional
	public TaskTypeDefinition findDefaultOrGeneral(UUID companyId) {
		ensureDefaults(companyId);
		Optional<TaskTypeDefinition> def = db.fetchOptional("""
			select id, company_id, key, name, description, icon,
			       field_schema_json, core_field_rules_json, review_policy,
			       is_default, archived_at, created_at, updated_at
			  from shiftwork_work.task_types
			 where company_id = ? and archived_at is null
			 order by is_default desc, case when key = 'GENERAL' then 0 else 1 end, created_at asc
			 limit 1
			""", companyId).map(this::mapRow);
		if (def.isPresent()) return def.get();
		seedBuiltIns(companyId);
		return findByKey(companyId, "GENERAL").orElseThrow();
	}

	@Override
	@Transactional
	public TaskTypeDefinition create(UUID companyId, String key, String name, String description, String icon,
		List<TaskFieldSchemaEntry> fieldSchema, Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy, boolean isDefault) {
		ensureDefaults(companyId);
		if (isDefault) {
			db.execute("update shiftwork_work.task_types set is_default = false, updated_at = clock_timestamp() where company_id = ? and is_default",
				companyId);
		}
		UUID id = UUID.randomUUID();
		try {
			db.execute("""
				insert into shiftwork_work.task_types (
				  id, company_id, key, name, description, icon,
				  field_schema_json, core_field_rules_json, review_policy, is_default)
				values (?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?, ?)
				""",
				id, companyId, key.strip().toUpperCase(Locale.ROOT), name.strip(),
				description, icon,
				json.writeValueAsString(fieldSchema == null ? List.of() : fieldSchema),
				json.writeValueAsString(coreFieldRules == null ? Map.of() : coreFieldRules),
				(reviewPolicy == null ? TaskReviewPolicy.NONE : reviewPolicy).name(),
				isDefault);
		} catch (DataIntegrityViolationException ex) {
			throw new DuplicateTaskTypeKeyException("A task type with key '" + key + "' already exists");
		}
		return findById(companyId, id).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<TaskTypeDefinition> update(UUID companyId, UUID typeId, String name, String description,
		String icon, List<TaskFieldSchemaEntry> fieldSchema, Map<String, TaskFieldRequiredAt> coreFieldRules,
		TaskReviewPolicy reviewPolicy, Boolean isDefault, Boolean archived) {
		Optional<TaskTypeDefinition> existingOpt = findById(companyId, typeId);
		if (existingOpt.isEmpty()) return Optional.empty();
		TaskTypeDefinition existing = existingOpt.get();

		boolean nextArchived = archived != null ? archived : existing.archivedAt() != null;
		boolean nextDefault = isDefault != null ? isDefault : existing.isDefault();
		if (nextArchived) {
			nextDefault = false;
		}
		if (nextDefault && !existing.isDefault()) {
			db.execute("""
				update shiftwork_work.task_types
				   set is_default = false, updated_at = clock_timestamp()
				 where company_id = ? and id <> ? and is_default
				""", companyId, typeId);
		}

		String nextName = name != null && !name.isBlank() ? name.strip() : existing.name();
		String nextDesc = description != null ? (description.isBlank() ? null : description.strip()) : existing.description();
		String nextIcon = icon != null ? (icon.isBlank() ? null : icon.strip()) : existing.icon();
		List<TaskFieldSchemaEntry> nextSchema = fieldSchema != null ? fieldSchema : existing.fieldSchema();
		Map<String, TaskFieldRequiredAt> nextCoreRules = coreFieldRules != null ? coreFieldRules : existing.coreFieldRules();
		TaskReviewPolicy nextPolicy = reviewPolicy != null ? reviewPolicy : existing.reviewPolicy();
		Instant nextArchivedAt = archived == null
			? existing.archivedAt()
			: (archived ? (existing.archivedAt() == null ? Instant.now() : existing.archivedAt()) : null);

		db.execute("""
			update shiftwork_work.task_types
			   set name = ?,
			       description = ?,
			       icon = ?,
			       field_schema_json = cast(? as jsonb),
			       core_field_rules_json = cast(? as jsonb),
			       review_policy = ?,
			       is_default = ?,
			       archived_at = cast(? as timestamptz),
			       updated_at = clock_timestamp()
			 where company_id = ? and id = ?
			""",
			nextName, nextDesc, nextIcon,
			json.writeValueAsString(nextSchema),
			json.writeValueAsString(nextCoreRules),
			nextPolicy.name(), nextDefault, nextArchivedAt,
			companyId, typeId);

		// Ensure company retains a default active type if its old default was archived or unset.
		if (existing.isDefault() && !nextDefault) {
			Integer activeDefaultCount = db.fetchSingle(
				"select count(*) from shiftwork_work.task_types where company_id = ? and is_default and archived_at is null",
				companyId).get(0, Integer.class);
			if (activeDefaultCount == null || activeDefaultCount == 0) {
				db.execute("""
					update shiftwork_work.task_types
					   set is_default = true, updated_at = clock_timestamp()
					 where id = (
					     select id from shiftwork_work.task_types
					      where company_id = ? and archived_at is null
					      order by case when key = 'GENERAL' then 0 else 1 end, created_at asc
					      limit 1
					 )
					""", companyId);
			}
		}

		return findById(companyId, typeId);
	}

	private TaskTypeDefinition mapRow(Record r) {
		List<TaskFieldSchemaEntry> schema = List.of();
		JSONB schemaJson = r.get("field_schema_json", JSONB.class);
		if (schemaJson != null && schemaJson.data() != null && !schemaJson.data().isBlank()) {
			try {
				schema = json.readValue(schemaJson.data(), SCHEMA_TYPE);
			} catch (RuntimeException ignored) {}
		}
		Map<String, TaskFieldRequiredAt> coreRules = Map.of();
		JSONB coreJson = r.get("core_field_rules_json", JSONB.class);
		if (coreJson != null && coreJson.data() != null && !coreJson.data().isBlank()) {
			try {
				coreRules = json.readValue(coreJson.data(), CORE_RULES_TYPE);
			} catch (RuntimeException ignored) {}
		}
		return new TaskTypeDefinition(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("key", String.class),
			r.get("name", String.class),
			r.get("description", String.class),
			r.get("icon", String.class),
			schema,
			coreRules,
			r.get("review_policy", TaskReviewPolicy.class),
			Boolean.TRUE.equals(r.get("is_default", Boolean.class)),
			r.get("archived_at", Instant.class),
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class)
		);
	}
}
