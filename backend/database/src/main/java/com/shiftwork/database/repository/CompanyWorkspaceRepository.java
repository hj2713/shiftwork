package com.shiftwork.database.repository;

import com.shiftwork.domain.WorkspaceMode;
import com.shiftwork.domain.WorkspaceReadiness;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface CompanyWorkspaceRepository extends ShiftworkRepository {

	record CompanyWorkspaceRecord(
		UUID companyId,
		String companyName,
		WorkspaceMode mode,
		String storageKey,
		String defaultBranch,
		String headCommitSha,
		WorkspaceReadiness readiness,
		int maxConcurrentRuns,
		String externalRemoteUrl,
		String externalRepoFullName,
		String lastError,
		Instant initializedAt,
		Instant createdAt,
		Instant updatedAt
	) {}

	record WorkspaceRunCounts(int activeRunCount, int waitingSlotCount) {}

	Optional<CompanyWorkspaceRecord> findByCompanyId(UUID companyId);

	Optional<CompanyWorkspaceRecord> ensureWorkspaceRow(UUID companyId, String storageKey);

	Optional<CompanyWorkspaceRecord> lockByCompanyId(UUID companyId);

	void markReady(UUID companyId, String defaultBranch, String headCommitSha, Instant initializedAt);

	void markError(UUID companyId, String lastError);

	Optional<CompanyWorkspaceRecord> updateSettings(UUID companyId, Integer maxConcurrentRuns, String defaultBranch);

	void updateExternalBinding(UUID companyId, WorkspaceMode mode, String externalRemoteUrl, String externalRepoFullName);

	WorkspaceRunCounts countRunWorkspaceStates(UUID companyId);

	Set<UUID> findActiveRunningRunIds(UUID companyId);

	Set<UUID> findRetainedWorktreeRunIds(UUID companyId, Instant failedCutoff);

	List<UUID> listAllCompanyIds();
}
