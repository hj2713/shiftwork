package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.RunCheckpointRepository;
import com.shiftwork.domain.Phase5HarnessModels.RunCheckpoint;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresRunCheckpointRepository implements RunCheckpointRepository {

	private static final TypeReference<List<Map<String, Object>>> MAP_LIST = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresRunCheckpointRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public RunCheckpoint insertCheckpoint(
		UUID companyId,
		UUID runId,
		int turnNumber,
		String treeSha,
		String baseCommitSha,
		String engineId,
		List<Map<String, Object>> featureMilestones,
		String handoffSummary,
		String workspaceBundleKey,
		long tokensUsed,
		BigDecimal costCents
	) {
		UUID id = UUID.randomUUID();
		String milestonesJson = json.writeValueAsString(featureMilestones == null ? List.of() : featureMilestones);
		Record row = db.fetchOne("""
			insert into shiftwork_work.run_checkpoints (
			  id, company_id, run_id, turn_number, tree_sha, base_commit_sha,
			  engine_id, feature_milestones_json, handoff_summary, workspace_bundle_key,
			  tokens_used, cost_cents
			) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?)
			returning *
			""", id, companyId, runId, turnNumber, treeSha, baseCommitSha,
			engineId == null ? "" : engineId, milestonesJson,
			handoffSummary == null ? "" : handoffSummary, workspaceBundleKey,
			tokensUsed, costCents == null ? BigDecimal.ZERO : costCents);
		RunCheckpoint checkpoint = toCheckpoint(row);
		db.execute("""
			update shiftwork_work.task_runs
			set latest_checkpoint_id = ?,
			    mid_run_tokens_used = greatest(mid_run_tokens_used, ?)
			where id = ?
			""", checkpoint.id(), tokensUsed, runId);
		return checkpoint;
	}

	@Override
	public Optional<RunCheckpoint> findLatestByRun(UUID runId) {
		Record row = db.fetchOne("""
			select * from shiftwork_work.run_checkpoints
			where run_id = ?
			order by turn_number desc, created_at desc
			limit 1
			""", runId);
		return Optional.ofNullable(row).map(this::toCheckpoint);
	}

	@Override
	public Optional<RunCheckpoint> findById(UUID checkpointId) {
		Record row = db.fetchOne("""
			select * from shiftwork_work.run_checkpoints
			where id = ?
			""", checkpointId);
		return Optional.ofNullable(row).map(this::toCheckpoint);
	}

	@Override
	public List<RunCheckpoint> listByRun(UUID runId, int limit) {
		return db.fetch("""
			select * from shiftwork_work.run_checkpoints
			where run_id = ?
			order by turn_number desc, created_at desc
			limit ?
			""", runId, Math.max(1, limit)).map(this::toCheckpoint);
	}

	@Override
	public void updateRunCheckpointAndTokens(UUID runId, UUID latestCheckpointId, long midRunTokensUsed, String fallbackEngineId) {
		db.execute("""
			update shiftwork_work.task_runs
			set latest_checkpoint_id = coalesce(?, latest_checkpoint_id),
			    mid_run_tokens_used = greatest(mid_run_tokens_used, ?),
			    fallback_engine_id = coalesce(?, fallback_engine_id)
			where id = ?
			""", latestCheckpointId, midRunTokensUsed, fallbackEngineId, runId);
	}

	private RunCheckpoint toCheckpoint(Record r) {
		return new RunCheckpoint(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("turn_number", Integer.class),
			r.get("tree_sha", String.class),
			r.get("base_commit_sha", String.class),
			r.get("engine_id", String.class),
			readMapList(r.get("feature_milestones_json")),
			r.get("handoff_summary", String.class),
			r.get("workspace_bundle_key", String.class),
			r.get("tokens_used", Long.class),
			r.get("cost_cents", BigDecimal.class),
			toInstant(r.get("created_at", OffsetDateTime.class))
		);
	}

	private List<Map<String, Object>> readMapList(Object raw) {
		if (raw == null) return List.of();
		String text = raw instanceof JSONB j ? j.data() : raw.toString();
		if (text == null || text.isBlank()) return List.of();
		try {
			return json.readValue(text, MAP_LIST);
		} catch (Exception ignored) {
			return List.of();
		}
	}

	private static Instant toInstant(OffsetDateTime odt) {
		return odt == null ? null : odt.toInstant();
	}
}
