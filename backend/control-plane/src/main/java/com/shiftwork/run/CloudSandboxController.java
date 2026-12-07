package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.Phase5HarnessModels.CloudSandboxJob;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/sandboxes")
public class CloudSandboxController {

	private final CompanyService companies;
	private final CloudSandboxService sandboxes;

	public CloudSandboxController(
		CompanyService companies,
		CloudSandboxService sandboxes
	) {
		this.companies = companies;
		this.sandboxes = sandboxes;
	}

	@GetMapping
	public List<CloudSandboxJob> listJobs(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(defaultValue = "20") int limit
	) {
		return sandboxes.listByCompany(user, companyId, limit);
	}

	@GetMapping("/eligibility")
	public Map<String, Object> checkEligibility(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam ConnectionAuthKind authKind
	) {
		companies.requireOwner(user, companyId);
		boolean allowed = CloudSandboxService.isCloudExecutionPermitted(authKind);
		return Map.of(
			"authKind", authKind.name(),
			"cloudSandboxAllowed", allowed,
			"reason", allowed ? "Permitted for isolated cloud sandbox execution"
				: "Consumer OAuth subscriptions must execute on a paired local runner"
		);
	}

	@PostMapping("/runs/{runId}/provision")
	@ResponseStatus(HttpStatus.CREATED)
	public CloudSandboxJob provision(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@Valid @RequestBody ProvisionRequest input
	) {
		companies.requireOwner(user, companyId);
		return sandboxes.provisionAndStageBundle(companyId, runId, input.authKind(), input.providerName());
	}

	@PostMapping("/runs/{runId}/sync")
	public CloudSandboxJob completeAndSync(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@RequestBody SyncRequest input
	) {
		companies.requireOwner(user, companyId);
		byte[] bytes = (input.outputBundleBase64() == null || input.outputBundleBase64().isBlank())
			? null
			: Base64.getDecoder().decode(input.outputBundleBase64());
		return sandboxes.completeAndSyncBundle(companyId, runId, bytes, input.errorMessage());
	}

	public record ProvisionRequest(
		@NotNull ConnectionAuthKind authKind,
		String providerName
	) {}

	public record SyncRequest(
		String outputBundleBase64,
		String errorMessage
	) {}
}
