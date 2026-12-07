package com.shiftwork.run;

import com.shiftwork.adapter.acp.AcpEngineRegistry;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.database.repository.CloudSandboxRepository;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxJob;
import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxStatus;
import com.shiftwork.storage.StorageService;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Decouples compute/state/env for ephemeral Cloud Sandboxes:
 * packages company Git bundles into StorageService, enforces consumer OAuth ToS guardrails,
 * and imports resulting run bundles back into the managed repository on completion.
 */
@Service
public class CloudSandboxService {

	private final CloudSandboxRepository repo;
	private final CompanyService companies;
	private final CompanyWorkspaceService workspaces;
	private final StorageService storage;
	private final AuditService audit;

	public CloudSandboxService(
		CloudSandboxRepository repo,
		CompanyService companies,
		CompanyWorkspaceService workspaces,
		StorageService storage,
		AuditService audit
	) {
		this.repo = repo;
		this.companies = companies;
		this.workspaces = workspaces;
		this.storage = storage;
		this.audit = audit;
	}

	public static boolean isCloudExecutionPermitted(ConnectionAuthKind authKind) {
		if (authKind == null) return false;
		if (AcpEngineRegistry.isConsumerOAuthForbiddenOnServer(authKind)) {
			return false;
		}
		return authKind == ConnectionAuthKind.SERVER_API_KEY
			|| authKind == ConnectionAuthKind.CLOUD_SIWC_OAUTH;
	}

	public static void assertCloudExecutionPermitted(ConnectionAuthKind authKind) {
		if (!isCloudExecutionPermitted(authKind)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "CONSUMER_OAUTH_CLOUD_FORBIDDEN",
				"Cloud Sandboxes only permit SERVER_API_KEY or CLOUD_SIWC_OAUTH; consumer subscription "
					+ authKind + " must run on a local paired runner.");
		}
	}

	public CloudSandboxJob provisionAndStageBundle(
		UUID companyId,
		UUID runId,
		ConnectionAuthKind authKind,
		String providerName
	) {
		assertCloudExecutionPermitted(authKind);
		byte[] bundle = workspaces.createRunnerBundle(companyId);
		String inputKey = "sandboxes/" + companyId + "/" + runId + "/input.bundle";
		storage.put(inputKey, new ByteArrayInputStream(bundle));
		String sandboxRef = "sbx-" + runId.toString().substring(0, 8);
		String effectiveProvider = (providerName == null || providerName.isBlank()) ? "EPHEMERAL_CONTAINER" : providerName;
		CloudSandboxJob job = repo.upsertJob(
			companyId, runId, effectiveProvider, sandboxRef, authKind.name(),
			CloudSandboxStatus.RUNNING, inputKey, null, null
		);
		audit.record(companyId, null, runId, null,
			"sandbox.provisioned", "CLOUD_SANDBOX_JOB", job.id(),
			"Provisioned cloud sandbox " + sandboxRef + " (" + authKind.name() + ")");
		return job;
	}

	public CloudSandboxJob completeAndSyncBundle(
		UUID companyId,
		UUID runId,
		byte[] outputBundleBytes,
		String errorMessage
	) {
		CloudSandboxJob existing = repo.findByRun(runId)
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SANDBOX_NOT_FOUND", "Cloud sandbox job not found"));
		String outputKey = existing.outputBundleKey();
		if (outputBundleBytes != null && outputBundleBytes.length > 0) {
			outputKey = "sandboxes/" + companyId + "/" + runId + "/output.bundle";
			storage.put(outputKey, new ByteArrayInputStream(outputBundleBytes));
			workspaces.importRunnerRunBundle(companyId, runId, outputBundleBytes);
		}
		CloudSandboxStatus nextStatus = (errorMessage == null || errorMessage.isBlank())
			? CloudSandboxStatus.COMPLETED
			: CloudSandboxStatus.FAILED;
		CloudSandboxJob updated = repo.upsertJob(
			companyId, runId, existing.providerName(), existing.sandboxRef(), existing.authKind(),
			nextStatus, existing.inputBundleKey(), outputKey, errorMessage
		);
		audit.record(companyId, null, runId, null,
			"sandbox." + nextStatus.name().toLowerCase(), "CLOUD_SANDBOX_JOB", updated.id(),
			"Cloud sandbox " + nextStatus.name());
		return updated;
	}

	public Optional<CloudSandboxJob> findByRun(UUID runId) {
		return repo.findByRun(runId);
	}

	public List<CloudSandboxJob> listByCompany(AuthenticatedUser user, UUID companyId, int limit) {
		companies.requireOwner(user, companyId);
		return repo.listByCompany(companyId, limit);
	}
}
