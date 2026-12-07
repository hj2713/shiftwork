package com.shiftwork.database.repository;

import com.shiftwork.domain.Phase5HarnessModels.GitHubAppInstallation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GitHubInstallationRepository {

	GitHubAppInstallation upsertInstallation(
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
	);

	Optional<GitHubAppInstallation> findActiveByCompany(UUID companyId);

	Optional<GitHubAppInstallation> findByInstallationAndRepo(long installationId, String repoFullName);

	void disconnectCompany(UUID companyId);
}
