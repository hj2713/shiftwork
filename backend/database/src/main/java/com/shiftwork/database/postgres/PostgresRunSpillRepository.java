package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.RunSpillRepository;
import com.shiftwork.domain.AcpModels.RunSpillSummary;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;

@Repository
class PostgresRunSpillRepository implements RunSpillRepository {

	private final DSLContext db;

	PostgresRunSpillRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public SpillRecord insert(
		UUID id,
		UUID companyId,
		UUID runId,
		String streamKind,
		String storageKey,
		long byteSize,
		int lineCount,
		String sha256,
		String previewText,
		String stepId,
		String toolName,
		Instant expiresAt
	) {
		return db.fetchSingle("""
			insert into shiftwork_work.run_spills (
			  id, company_id, run_id, stream_kind, storage_key, byte_size, line_count,
			  sha256, preview_text, step_id, tool_name, expires_at
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as timestamptz))
			returning id, company_id, run_id, stream_kind, storage_key, byte_size, line_count,
			          sha256, preview_text, step_id, tool_name, created_at, expires_at
			""", id, companyId, runId, streamKind, storageKey, byteSize, lineCount,
			sha256, previewText, stepId, toolName, expiresAt)
			.map(PostgresRunSpillRepository::mapRow);
	}

	@Override
	public List<RunSpillSummary> listByRun(UUID companyId, UUID runId) {
		return db.fetch("""
			select id, company_id, run_id, stream_kind, storage_key, byte_size, line_count,
			       sha256, preview_text, step_id, tool_name, created_at, expires_at
			  from shiftwork_work.run_spills
			 where company_id = ? and run_id = ?
			 order by created_at asc, id asc
			""", companyId, runId).map(r -> mapRow(r).toSummary());
	}

	@Override
	public Optional<SpillRecord> findById(UUID companyId, UUID runId, UUID spillId) {
		return db.fetchOptional("""
			select id, company_id, run_id, stream_kind, storage_key, byte_size, line_count,
			       sha256, preview_text, step_id, tool_name, created_at, expires_at
			  from shiftwork_work.run_spills
			 where company_id = ? and run_id = ? and id = ?
			""", companyId, runId, spillId).map(PostgresRunSpillRepository::mapRow);
	}

	private static SpillRecord mapRow(Record r) {
		return new SpillRecord(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("stream_kind", String.class),
			r.get("storage_key", String.class),
			r.get("byte_size", long.class),
			r.get("line_count", int.class),
			r.get("sha256", String.class),
			r.get("preview_text", String.class),
			r.get("step_id", String.class),
			r.get("tool_name", String.class),
			r.get("created_at", Instant.class),
			r.get("expires_at", Instant.class)
		);
	}
}
