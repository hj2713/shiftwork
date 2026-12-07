package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.CloudSandboxRepository;
import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxJob;
import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxStatus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;

@Repository
class PostgresCloudSandboxRepository implements CloudSandboxRepository {

	private final DSLContext db;

	PostgresCloudSandboxRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public CloudSandboxJob upsertJob(
		UUID companyId,
		UUID runId,
		String providerName,
		String sandboxRef,
		String authKind,
		CloudSandboxStatus status,
		String inputBundleKey,
		String outputBundleKey,
		String errorMessage
	) {
		UUID id = UUID.randomUUID();
		Record row = db.fetchOne("""
			insert into shiftwork_work.cloud_sandbox_jobs (
			  id, company_id, run_id, provider_name, sandbox_ref, auth_kind, status,
			  input_bundle_key, output_bundle_key, error_message, started_at, finished_at
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
			  case when ? in ('RUNNING') then current_timestamp else null end,
			  case when ? in ('COMPLETED', 'FAILED', 'DESTROYED') then current_timestamp else null end
			)
			on conflict (run_id) do update set
			  provider_name = excluded.provider_name,
			  sandbox_ref = coalesce(excluded.sandbox_ref, shiftwork_work.cloud_sandbox_jobs.sandbox_ref),
			  status = excluded.status,
			  input_bundle_key = coalesce(excluded.input_bundle_key, shiftwork_work.cloud_sandbox_jobs.input_bundle_key),
			  output_bundle_key = coalesce(excluded.output_bundle_key, shiftwork_work.cloud_sandbox_jobs.output_bundle_key),
			  error_message = excluded.error_message,
			  started_at = coalesce(shiftwork_work.cloud_sandbox_jobs.started_at, excluded.started_at),
			  finished_at = coalesce(excluded.finished_at, shiftwork_work.cloud_sandbox_jobs.finished_at)
			returning *
			""", id, companyId, runId, providerName, sandboxRef, authKind, status.name(),
			inputBundleKey, outputBundleKey, errorMessage, status.name(), status.name());
		return toJob(row);
	}

	@Override
	public Optional<CloudSandboxJob> findByRun(UUID runId) {
		Record row = db.fetchOne("""
			select * from shiftwork_work.cloud_sandbox_jobs
			where run_id = ?
			""", runId);
		return Optional.ofNullable(row).map(this::toJob);
	}

	@Override
	public List<CloudSandboxJob> listByCompany(UUID companyId, int limit) {
		return db.fetch("""
			select * from shiftwork_work.cloud_sandbox_jobs
			where company_id = ?
			order by created_at desc
			limit ?
			""", companyId, Math.max(1, limit)).map(this::toJob);
	}

	private CloudSandboxJob toJob(Record r) {
		return new CloudSandboxJob(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("provider_name", String.class),
			r.get("sandbox_ref", String.class),
			r.get("auth_kind", String.class),
			CloudSandboxStatus.valueOf(r.get("status", String.class)),
			r.get("input_bundle_key", String.class),
			r.get("output_bundle_key", String.class),
			r.get("error_message", String.class),
			toInstant(r.get("started_at", OffsetDateTime.class)),
			toInstant(r.get("finished_at", OffsetDateTime.class)),
			toInstant(r.get("created_at", OffsetDateTime.class))
		);
	}

	private static Instant toInstant(OffsetDateTime odt) {
		return odt == null ? null : odt.toInstant();
	}
}
