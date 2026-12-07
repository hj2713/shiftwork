package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.CompanyWorkspaceRepository;
import com.shiftwork.domain.WorkspaceMode;
import com.shiftwork.domain.WorkspaceReadiness;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresCompanyWorkspaceRepository implements CompanyWorkspaceRepository {

	private final DSLContext db;

	PostgresCompanyWorkspaceRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public Optional<CompanyWorkspaceRecord> findByCompanyId(UUID companyId) {
		return db.fetchOptional("""
			select w.company_id, c.name as company_name, w.workspace_mode, w.storage_key, w.default_branch,
			       w.head_commit_sha, w.readiness, w.max_concurrent_runs, w.external_remote_url,
			       w.external_repo_full_name, w.last_error, w.initialized_at, w.created_at, w.updated_at
			  from shiftwork_company.company_workspaces w
			  join shiftwork_company.companies c on c.id = w.company_id
			 where w.company_id = ?
			""", companyId).map(PostgresCompanyWorkspaceRepository::mapRow);
	}

	@Override
	@Transactional
	public Optional<CompanyWorkspaceRecord> ensureWorkspaceRow(UUID companyId, String storageKey) {
		int exists = db.fetchCount(org.jooq.impl.DSL.table("shiftwork_company.companies"),
			org.jooq.impl.DSL.field("id", UUID.class).eq(companyId));
		if (exists == 0) {
			return Optional.empty();
		}
		db.execute("""
			insert into shiftwork_company.company_workspaces (company_id, storage_key)
			values (?, ?)
			on conflict (company_id) do nothing
			""", companyId, storageKey);
		return findByCompanyId(companyId);
	}

	@Override
	public Optional<CompanyWorkspaceRecord> lockByCompanyId(UUID companyId) {
		return db.fetchOptional("""
			select w.company_id, c.name as company_name, w.workspace_mode, w.storage_key, w.default_branch,
			       w.head_commit_sha, w.readiness, w.max_concurrent_runs, w.external_remote_url,
			       w.external_repo_full_name, w.last_error, w.initialized_at, w.created_at, w.updated_at
			  from shiftwork_company.company_workspaces w
			  join shiftwork_company.companies c on c.id = w.company_id
			 where w.company_id = ?
			 for update of w
			""", companyId).map(PostgresCompanyWorkspaceRepository::mapRow);
	}

	@Override
	public void markReady(UUID companyId, String defaultBranch, String headCommitSha, Instant initializedAt) {
		db.execute("""
			update shiftwork_company.company_workspaces
			   set default_branch = ?,
			       head_commit_sha = ?,
			       readiness = 'READY',
			       last_error = null,
			       initialized_at = coalesce(initialized_at, cast(? as timestamptz)),
			       updated_at = clock_timestamp()
			 where company_id = ?
			""", defaultBranch, headCommitSha, initializedAt, companyId);
	}

	@Override
	public void markError(UUID companyId, String lastError) {
		db.execute("""
			update shiftwork_company.company_workspaces
			   set readiness = 'ERROR',
			       last_error = ?,
			       updated_at = clock_timestamp()
			 where company_id = ?
			""", lastError, companyId);
	}

	@Override
	@Transactional
	public Optional<CompanyWorkspaceRecord> updateSettings(UUID companyId, Integer maxConcurrentRuns, String defaultBranch) {
		int updated = db.execute("""
			update shiftwork_company.company_workspaces
			   set max_concurrent_runs = coalesce(?, max_concurrent_runs),
			       default_branch = coalesce(?, default_branch),
			       updated_at = clock_timestamp()
			 where company_id = ?
			""", maxConcurrentRuns, defaultBranch, companyId);
		if (updated == 0) {
			return Optional.empty();
		}
		return findByCompanyId(companyId);
	}

	@Override
	public WorkspaceRunCounts countRunWorkspaceStates(UUID companyId) {
		return db.fetchSingle("""
			select count(*) filter (where status = 'RUNNING' or (status = 'AWAITING_APPROVAL' and acp_approval_in_place)) as active_count,
			       count(*) filter (where status in ('QUEUED', 'AWAITING_LOCAL_RUNNER') and workspace_state = 'WAITING_SLOT') as waiting_count
			  from shiftwork_work.task_runs
			 where company_id = ?
			""", companyId).map(r -> new WorkspaceRunCounts(r.get(0, int.class), r.get(1, int.class)));
	}

	@Override
	public Set<UUID> findActiveRunningRunIds(UUID companyId) {
		return new HashSet<>(db.fetch("""
			select id from shiftwork_work.task_runs
			 where company_id = ?
			   and (status = 'RUNNING' or (status = 'AWAITING_APPROVAL' and acp_approval_in_place))
			""", companyId).getValues(0, UUID.class));
	}

	@Override
	public Set<UUID> findRetainedWorktreeRunIds(UUID companyId, Instant failedCutoff) {
		return new HashSet<>(db.fetch("""
			select id from shiftwork_work.task_runs
			 where company_id = ?
			   and (status = 'RUNNING'
			     or (status = 'AWAITING_APPROVAL' and acp_approval_in_place)
			     or (workspace_state = 'FAILED' and (finished_at is null or finished_at > cast(? as timestamptz))))
			""", companyId, failedCutoff).getValues(0, UUID.class));
	}

	@Override
	public List<UUID> listAllCompanyIds() {
		return db.fetch("select company_id from shiftwork_company.company_workspaces order by created_at")
			.getValues(0, UUID.class);
	}

	@Override
	public void updateExternalBinding(UUID companyId, WorkspaceMode mode, String externalRemoteUrl, String externalRepoFullName) {
		db.execute("""
			update shiftwork_company.company_workspaces
			set workspace_mode = ?,
			    external_remote_url = ?,
			    external_repo_full_name = ?,
			    updated_at = current_timestamp
			where company_id = ?
			""", (mode == null ? WorkspaceMode.SHIFTWORK_MANAGED : mode).name(),
			externalRemoteUrl, externalRepoFullName, companyId);
	}

	private static CompanyWorkspaceRecord mapRow(Record r) {
		return new CompanyWorkspaceRecord(
			r.get("company_id", UUID.class),
			r.get("company_name", String.class),
			r.get("workspace_mode", WorkspaceMode.class),
			r.get("storage_key", String.class),
			r.get("default_branch", String.class),
			r.get("head_commit_sha", String.class),
			r.get("readiness", WorkspaceReadiness.class),
			r.get("max_concurrent_runs", int.class),
			r.get("external_remote_url", String.class),
			r.get("external_repo_full_name", String.class),
			r.get("last_error", String.class),
			r.get("initialized_at", Instant.class),
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class)
		);
	}
}
