package com.shiftwork.database.repository;

import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxJob;
import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CloudSandboxRepository {

	CloudSandboxJob upsertJob(
		UUID companyId,
		UUID runId,
		String providerName,
		String sandboxRef,
		String authKind,
		CloudSandboxStatus status,
		String inputBundleKey,
		String outputBundleKey,
		String errorMessage
	);

	Optional<CloudSandboxJob> findByRun(UUID runId);

	List<CloudSandboxJob> listByCompany(UUID companyId, int limit);
}
