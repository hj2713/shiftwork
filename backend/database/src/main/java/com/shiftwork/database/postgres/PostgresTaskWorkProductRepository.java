package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.TaskWorkProductRepository;
import com.shiftwork.domain.TaskActorType;
import com.shiftwork.domain.TaskPhase4Models.ExternalObjectRef;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProductSummaryCounts;
import com.shiftwork.domain.TaskWorkProductProvider;
import com.shiftwork.domain.TaskWorkProductStatus;
import com.shiftwork.domain.TaskWorkProductType;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresTaskWorkProductRepository implements TaskWorkProductRepository {

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

	private static final String SELECT = """
		select wp.id, wp.company_id, wp.task_id, wp.run_id, wp.external_object_id,
		       wp.product_type, wp.provider, wp.external_id, wp.title, wp.url,
		       wp.branch_name, wp.commit_sha, wp.base_commit_sha, wp.diff_stat_json,
		       wp.status, wp.is_primary, wp.metadata_json,
		       wp.created_by_type, wp.created_by_user_id, wp.created_by_agent_id,
		       wp.created_at, wp.updated_at,
		       eo.provider as eo_provider, eo.object_type as eo_object_type, eo.external_id as eo_external_id,
		       eo.url as eo_url, eo.title as eo_title, eo.state as eo_state,
		       eo.review_state as eo_review_state, eo.synced_at as eo_synced_at
		  from shiftwork_work.task_work_products wp
		  left join shiftwork_work.external_objects eo
		    on eo.company_id = wp.company_id and eo.id = wp.external_object_id
		 where wp.company_id = ?
		""";

	private final DSLContext db;
	private final JsonMapper json;

	PostgresTaskWorkProductRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public List<TaskWorkProduct> listByTask(UUID companyId, UUID taskId) {
		return db.fetch(SELECT + """
			   and wp.task_id = ?
			 order by wp.is_primary desc,
			          case wp.product_type
			            when 'PREVIEW_URL' then 0
			            when 'PULL_REQUEST' then 1
			            when 'BRANCH' then 2
			            when 'DOCUMENT' then 3
			            when 'COMMIT' then 4
			            else 5
			          end asc,
			          wp.updated_at desc, wp.id asc
			""", companyId, taskId).map(this::mapRow);
	}

	@Override
	public Optional<TaskWorkProduct> findById(UUID companyId, UUID taskId, UUID workProductId) {
		return db.fetchOptional(SELECT + " and wp.task_id = ? and wp.id = ?",
			companyId, taskId, workProductId).map(this::mapRow);
	}

	@Override
	public TaskWorkProductSummaryCounts summarizeByTask(UUID companyId, UUID taskId) {
		var row = db.fetchSingle("""
			select count(*) as total_count,
			       count(*) filter (where product_type = 'BRANCH') as branch_count,
			       count(*) filter (where product_type = 'COMMIT') as commit_count,
			       count(*) filter (where product_type = 'PULL_REQUEST') as pr_count,
			       count(*) filter (where product_type = 'PREVIEW_URL') as preview_count,
			       count(*) filter (where product_type = 'DOCUMENT') as doc_count,
			       count(*) filter (where product_type in ('ARTIFACT', 'RUNTIME_SERVICE')) as artifact_count
			  from shiftwork_work.task_work_products
			 where company_id = ? and task_id = ?
			""", companyId, taskId);
		return new TaskWorkProductSummaryCounts(
			row.get(0, int.class),
			row.get(1, int.class),
			row.get(2, int.class),
			row.get(3, int.class),
			row.get(4, int.class),
			row.get(5, int.class),
			row.get(6, int.class));
	}

	@Override
	@Transactional
	public ExternalObjectRef upsertExternalObject(UUID companyId, String provider, String objectType,
		String externalId, String url, String title, String state, String reviewState, Map<String, Object> rawSummary) {
		UUID id = db.fetchSingle("""
			insert into shiftwork_work.external_objects (
			  company_id, provider, object_type, external_id, url, title, state, review_state, raw_summary_json, synced_at)
			values (?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), clock_timestamp())
			on conflict (company_id, provider, object_type, external_id) do update
			   set url = coalesce(excluded.url, external_objects.url),
			       title = coalesce(excluded.title, external_objects.title),
			       state = coalesce(excluded.state, external_objects.state),
			       review_state = coalesce(excluded.review_state, external_objects.review_state),
			       raw_summary_json = case
			         when excluded.raw_summary_json = '{}'::jsonb then external_objects.raw_summary_json
			         else excluded.raw_summary_json
			       end,
			       synced_at = clock_timestamp()
			returning id, company_id, provider, object_type, external_id, url, title, state, review_state, synced_at
			""",
			companyId, provider, objectType, externalId, url, title, state, reviewState,
			json.writeValueAsString(rawSummary == null ? Map.of() : rawSummary)).get(0, UUID.class);
		return db.fetchSingle("""
			select id, company_id, provider, object_type, external_id, url, title, state, review_state, synced_at
			  from shiftwork_work.external_objects
			 where company_id = ? and id = ?
			""", companyId, id).map(r -> new ExternalObjectRef(
			r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, String.class),
			r.get(3, String.class), r.get(4, String.class), r.get(5, String.class),
			r.get(6, String.class), r.get(7, String.class), r.get(8, String.class),
			r.get(9, Instant.class)));
	}

	@Override
	@Transactional
	public TaskWorkProduct upsert(UpsertWorkProduct input) {
		if (input.isPrimary()) {
			db.fetchOptional(
				"select id from shiftwork_work.tasks where company_id = ? and id = ? for update",
				input.companyId(), input.taskId());
			db.execute("""
				update shiftwork_work.task_work_products
				   set is_primary = false, updated_at = clock_timestamp()
				 where company_id = ? and task_id = ? and is_primary
				""", input.companyId(), input.taskId());
		}
		String diffJson = input.diffStat() == null ? "{}" : json.writeValueAsString(input.diffStat());
		String metaJson = json.writeValueAsString(input.metadata() == null ? Map.of() : input.metadata());
		String statusName = (input.status() == null ? TaskWorkProductStatus.ACTIVE : input.status()).name();
		String actorTypeName = (input.createdByType() == null ? TaskActorType.SYSTEM : input.createdByType()).name();

		UUID savedId;
		if (input.externalId() != null && !input.externalId().isBlank()) {
			savedId = db.fetchSingle("""
				insert into shiftwork_work.task_work_products (
				  company_id, task_id, run_id, external_object_id, product_type, provider, external_id,
				  title, url, branch_name, commit_sha, base_commit_sha, diff_stat_json,
				  status, is_primary, metadata_json, created_by_type, created_by_user_id, created_by_agent_id,
				  created_at, updated_at)
				values (?, ?, cast(? as uuid), cast(? as uuid), ?, ?, ?,
				        ?, ?, ?, ?, ?, cast(? as jsonb),
				        ?, ?, cast(? as jsonb), ?, cast(? as uuid), cast(? as uuid),
				        clock_timestamp(), clock_timestamp())
				on conflict (company_id, task_id, product_type, provider, external_id)
				  where external_id is not null
				do update set
				  run_id = coalesce(excluded.run_id, task_work_products.run_id),
				  external_object_id = coalesce(excluded.external_object_id, task_work_products.external_object_id),
				  title = excluded.title,
				  url = coalesce(excluded.url, task_work_products.url),
				  branch_name = coalesce(excluded.branch_name, task_work_products.branch_name),
				  commit_sha = coalesce(excluded.commit_sha, task_work_products.commit_sha),
				  base_commit_sha = coalesce(excluded.base_commit_sha, task_work_products.base_commit_sha),
				  diff_stat_json = case
				    when excluded.diff_stat_json = '{}'::jsonb then task_work_products.diff_stat_json
				    else excluded.diff_stat_json
				  end,
				  status = excluded.status,
				  is_primary = (excluded.is_primary or task_work_products.is_primary),
				  metadata_json = task_work_products.metadata_json || excluded.metadata_json,
				  updated_at = clock_timestamp()
				returning id
				""",
				input.companyId(), input.taskId(), input.runId(), input.externalObjectId(),
				input.productType().name(), input.provider().name(), input.externalId().strip(),
				input.title().strip(), input.url(), input.branchName(), input.commitSha(), input.baseCommitSha(),
				diffJson, statusName, input.isPrimary(), metaJson,
				actorTypeName, input.createdByUserId(), input.createdByAgentId()).get(0, UUID.class);
		} else {
			savedId = db.fetchSingle("""
				insert into shiftwork_work.task_work_products (
				  company_id, task_id, run_id, external_object_id, product_type, provider, external_id,
				  title, url, branch_name, commit_sha, base_commit_sha, diff_stat_json,
				  status, is_primary, metadata_json, created_by_type, created_by_user_id, created_by_agent_id,
				  created_at, updated_at)
				values (?, ?, cast(? as uuid), cast(? as uuid), ?, ?, null,
				        ?, ?, ?, ?, ?, cast(? as jsonb),
				        ?, ?, cast(? as jsonb), ?, cast(? as uuid), cast(? as uuid),
				        clock_timestamp(), clock_timestamp())
				returning id
				""",
				input.companyId(), input.taskId(), input.runId(), input.externalObjectId(),
				input.productType().name(), input.provider().name(),
				input.title().strip(), input.url(), input.branchName(), input.commitSha(), input.baseCommitSha(),
				diffJson, statusName, input.isPrimary(), metaJson,
				actorTypeName, input.createdByUserId(), input.createdByAgentId()).get(0, UUID.class);
		}
		return findById(input.companyId(), input.taskId(), savedId).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<TaskWorkProduct> update(UUID companyId, UUID taskId, UUID workProductId,
		String title, String url, TaskWorkProductStatus status, Boolean isPrimary,
		TaskDiffStat diffStat, Map<String, Object> metadata) {
		Optional<TaskWorkProduct> existingOpt = findById(companyId, taskId, workProductId);
		if (existingOpt.isEmpty()) return Optional.empty();
		TaskWorkProduct existing = existingOpt.get();

		if (Boolean.TRUE.equals(isPrimary) && !existing.isPrimary()) {
			db.fetchOptional(
				"select id from shiftwork_work.tasks where company_id = ? and id = ? for update",
				companyId, taskId);
			db.execute("""
				update shiftwork_work.task_work_products
				   set is_primary = false, updated_at = clock_timestamp()
				 where company_id = ? and task_id = ? and id <> ? and is_primary
				""", companyId, taskId, workProductId);
		}
		String nextTitle = title != null && !title.isBlank() ? title.strip() : existing.title();
		String nextUrl = url != null ? (url.isBlank() ? null : url.strip()) : existing.url();
		TaskWorkProductStatus nextStatus = status != null ? status : existing.status();
		boolean nextPrimary = isPrimary != null ? isPrimary : existing.isPrimary();
		TaskDiffStat nextDiff = diffStat != null ? diffStat : existing.diffStat();
		Map<String, Object> nextMeta = new LinkedHashMap<>(existing.metadata());
		if (metadata != null) {
			nextMeta.putAll(metadata);
		}

		db.execute("""
			update shiftwork_work.task_work_products
			   set title = ?,
			       url = ?,
			       status = ?,
			       is_primary = ?,
			       diff_stat_json = cast(? as jsonb),
			       metadata_json = cast(? as jsonb),
			       updated_at = clock_timestamp()
			 where company_id = ? and task_id = ? and id = ?
			""",
			nextTitle, nextUrl, nextStatus.name(), nextPrimary,
			nextDiff == null ? "{}" : json.writeValueAsString(nextDiff),
			json.writeValueAsString(nextMeta),
			companyId, taskId, workProductId);

		return findById(companyId, taskId, workProductId);
	}

	@Override
	@Transactional
	public int updateStatusForRun(UUID companyId, UUID taskId, UUID runId, TaskWorkProductStatus status) {
		if (runId == null || status == null) return 0;
		return db.execute("""
			update shiftwork_work.task_work_products
			   set status = ?, updated_at = clock_timestamp()
			 where company_id = ? and task_id = ? and run_id = ?
			   and status not in ('MERGED', 'CLOSED')
			""", status.name(), companyId, taskId, runId);
	}

	@Override
	@Transactional
	public boolean delete(UUID companyId, UUID taskId, UUID workProductId) {
		return db.execute("""
			delete from shiftwork_work.task_work_products
			 where company_id = ? and task_id = ? and id = ?
			""", companyId, taskId, workProductId) == 1;
	}

	private TaskWorkProduct mapRow(Record r) {
		TaskDiffStat diffStat = null;
		JSONB diffJson = r.get("diff_stat_json", JSONB.class);
		if (diffJson != null && diffJson.data() != null && !diffJson.data().isBlank() && !"{}".equals(diffJson.data().strip())) {
			try {
				diffStat = json.readValue(diffJson.data(), TaskDiffStat.class);
			} catch (RuntimeException ignored) {}
		}
		Map<String, Object> metadata = Map.of();
		JSONB metaJson = r.get("metadata_json", JSONB.class);
		if (metaJson != null && metaJson.data() != null && !metaJson.data().isBlank()) {
			try {
				metadata = json.readValue(metaJson.data(), MAP_TYPE);
			} catch (RuntimeException ignored) {}
		}
		UUID eoId = r.get("external_object_id", UUID.class);
		ExternalObjectRef extRef = eoId == null ? null : new ExternalObjectRef(
			eoId,
			r.get("company_id", UUID.class),
			r.get("eo_provider", String.class),
			r.get("eo_object_type", String.class),
			r.get("eo_external_id", String.class),
			r.get("eo_url", String.class),
			r.get("eo_title", String.class),
			r.get("eo_state", String.class),
			r.get("eo_review_state", String.class),
			r.get("eo_synced_at", Instant.class)
		);
		String createdByRaw = r.get("created_by_type", String.class);
		TaskActorType createdByType = "RUNNER".equals(createdByRaw) ? TaskActorType.SYSTEM : TaskActorType.valueOf(createdByRaw);
		return new TaskWorkProduct(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("run_id", UUID.class),
			eoId,
			r.get("product_type", TaskWorkProductType.class),
			r.get("provider", TaskWorkProductProvider.class),
			r.get("external_id", String.class),
			r.get("title", String.class),
			r.get("url", String.class),
			r.get("branch_name", String.class),
			r.get("commit_sha", String.class),
			r.get("base_commit_sha", String.class),
			diffStat,
			r.get("status", TaskWorkProductStatus.class),
			Boolean.TRUE.equals(r.get("is_primary", Boolean.class)),
			metadata,
			createdByType,
			r.get("created_by_user_id", UUID.class),
			r.get("created_by_agent_id", UUID.class),
			extRef,
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class)
		);
	}
}
