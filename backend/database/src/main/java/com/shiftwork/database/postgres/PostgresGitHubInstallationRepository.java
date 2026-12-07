package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.GitHubInstallationRepository;
import com.shiftwork.domain.Phase5HarnessModels.GitHubAppInstallation;
import com.shiftwork.domain.Phase5HarnessModels.GitHubInstallationStatus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresGitHubInstallationRepository implements GitHubInstallationRepository {

	private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresGitHubInstallationRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public GitHubAppInstallation upsertInstallation(
		UUID companyId,
		long installationId,
		String accountLogin,
		String accountType,
		String repoFullName,
		String defaultBaseBranch,
		boolean openPrOnApprove,
		boolean autoPushRunBranches,
		List<String> allowedActions,
		UUID installedByUserId
	) {
		UUID id = UUID.randomUUID();
		String actionsJson = json.writeValueAsString(allowedActions == null ? List.of("READ_REPO", "CREATE_BRANCH", "OPEN_PR") : allowedActions);
		Record row = db.fetchOne("""
			insert into shiftwork_company.github_app_installations (
			  id, company_id, installation_id, account_login, account_type, repo_full_name,
			  default_base_branch, open_pr_on_approve, auto_push_run_branches,
			  allowed_actions_json, status, installed_by_user_id
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), 'ACTIVE', ?)
			on conflict (company_id) do update set
			  installation_id = excluded.installation_id,
			  account_login = excluded.account_login,
			  account_type = excluded.account_type,
			  repo_full_name = excluded.repo_full_name,
			  default_base_branch = excluded.default_base_branch,
			  open_pr_on_approve = excluded.open_pr_on_approve,
			  auto_push_run_branches = excluded.auto_push_run_branches,
			  allowed_actions_json = excluded.allowed_actions_json,
			  status = 'ACTIVE',
			  installed_by_user_id = coalesce(excluded.installed_by_user_id, shiftwork_company.github_app_installations.installed_by_user_id),
			  updated_at = current_timestamp
			returning *
			""", id, companyId, installationId,
			accountLogin == null ? "" : accountLogin,
			accountType == null ? "User" : accountType,
			repoFullName,
			defaultBaseBranch == null || defaultBaseBranch.isBlank() ? "main" : defaultBaseBranch,
			openPrOnApprove, autoPushRunBranches, actionsJson, installedByUserId);
		return toInstallation(row);
	}

	@Override
	public Optional<GitHubAppInstallation> findActiveByCompany(UUID companyId) {
		Record row = db.fetchOne("""
			select * from shiftwork_company.github_app_installations
			where company_id = ? and status = 'ACTIVE'
			""", companyId);
		return Optional.ofNullable(row).map(this::toInstallation);
	}

	@Override
	public Optional<GitHubAppInstallation> findByInstallationAndRepo(long installationId, String repoFullName) {
		Record row = db.fetchOne("""
			select * from shiftwork_company.github_app_installations
			where installation_id = ? and repo_full_name = ? and status = 'ACTIVE'
			limit 1
			""", installationId, repoFullName);
		return Optional.ofNullable(row).map(this::toInstallation);
	}

	@Override
	public void disconnectCompany(UUID companyId) {
		db.execute("""
			update shiftwork_company.github_app_installations
			set status = 'DISCONNECTED', updated_at = current_timestamp
			where company_id = ?
			""", companyId);
	}

	private GitHubAppInstallation toInstallation(Record r) {
		return new GitHubAppInstallation(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("installation_id", Long.class),
			r.get("account_login", String.class),
			r.get("account_type", String.class),
			r.get("repo_full_name", String.class),
			r.get("default_base_branch", String.class),
			Boolean.TRUE.equals(r.get("open_pr_on_approve", Boolean.class)),
			Boolean.TRUE.equals(r.get("auto_push_run_branches", Boolean.class)),
			readStringList(r.get("allowed_actions_json")),
			GitHubInstallationStatus.valueOf(r.get("status", String.class)),
			r.get("installed_by_user_id", UUID.class),
			toInstant(r.get("created_at", OffsetDateTime.class)),
			toInstant(r.get("updated_at", OffsetDateTime.class))
		);
	}

	private List<String> readStringList(Object raw) {
		if (raw == null) return List.of();
		String text = raw instanceof JSONB j ? j.data() : raw.toString();
		if (text == null || text.isBlank()) return List.of();
		try {
			return json.readValue(text, STRING_LIST);
		} catch (Exception ignored) {
			return List.of();
		}
	}

	private static Instant toInstant(OffsetDateTime odt) {
		return odt == null ? null : odt.toInstant();
	}
}
