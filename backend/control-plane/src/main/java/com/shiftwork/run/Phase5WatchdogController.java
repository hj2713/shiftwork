package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.domain.Phase5HarnessModels.RunCheckpoint;
import com.shiftwork.domain.Phase5HarnessModels.WatchdogIntervention;
import com.shiftwork.domain.RunnerProtocol;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class Phase5WatchdogController {

	private final CompanyService companies;
	private final RunService runs;
	private final RunCheckpointService checkpoints;
	private final RunWatchdogService watchdog;
	private final CrossEngineRecoveryService recovery;

	public Phase5WatchdogController(
		CompanyService companies,
		RunService runs,
		RunCheckpointService checkpoints,
		RunWatchdogService watchdog,
		CrossEngineRecoveryService recovery
	) {
		this.companies = companies;
		this.runs = runs;
		this.checkpoints = checkpoints;
		this.watchdog = watchdog;
		this.recovery = recovery;
	}

	@PostMapping("/api/runner/runs/{runId}/checkpoints")
	@ResponseStatus(HttpStatus.CREATED)
	public RunCheckpoint uploadRunnerCheckpoint(
		@AuthenticationPrincipal RunnerProtocol.Principal runner,
		@PathVariable UUID runId,
		@Valid @RequestBody CheckpointUploadInput input
	) {
		var lease = runs.requireActiveRunnerLease(runner, runId);
		return checkpoints.captureCheckpoint(
			lease.companyId(),
			runId,
			input.turnNumber() == null ? 0 : input.turnNumber(),
			input.treeSha(),
			input.baseCommitSha(),
			input.engineId(),
			input.handoffSummary(),
			input.workspaceBundleKey(),
			input.tokensUsed() == null ? 0L : input.tokensUsed(),
			input.costCents() == null ? BigDecimal.ZERO : input.costCents()
		);
	}

	@GetMapping("/api/runner/runs/{runId}/checkpoints/latest")
	public RunCheckpoint latestRunnerCheckpoint(
		@AuthenticationPrincipal RunnerProtocol.Principal runner,
		@PathVariable UUID runId
	) {
		runs.requireActiveRunnerLease(runner, runId);
		return checkpoints.findLatestByRun(runId)
			.orElseThrow(() -> new com.shiftwork.api.ApiException(HttpStatus.NOT_FOUND, "CHECKPOINT_NOT_FOUND", "No checkpoint found"));
	}

	@GetMapping("/api/companies/{companyId}/runs/{runId}/checkpoints")
	public List<RunCheckpoint> listRunCheckpoints(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@RequestParam(defaultValue = "20") int limit
	) {
		companies.requireOwner(user, companyId);
		runs.get(user, companyId, runId);
		return checkpoints.listByRun(runId, limit);
	}

	@PostMapping("/api/companies/{companyId}/runs/{runId}/checkpoints/recover")
	public CrossEngineRecoveryService.HandoffContext recoverCrossEngine(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@Valid @RequestBody RecoverRequest input
	) {
		companies.requireOwner(user, companyId);
		runs.get(user, companyId, runId);
		return recovery.prepareCheckpointHandoff(companyId, runId, input.failedEngineId(),
			input.targetEngineId(), input.reason());
	}

	@GetMapping("/api/companies/{companyId}/runs/{runId}/watchdog")
	public List<WatchdogIntervention> listRunWatchdogInterventions(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId
	) {
		companies.requireOwner(user, companyId);
		runs.get(user, companyId, runId);
		return watchdog.listByRun(runId);
	}

	@GetMapping("/api/companies/{companyId}/watchdog")
	public List<WatchdogIntervention> listCompanyWatchdogInterventions(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(defaultValue = "50") int limit
	) {
		companies.requireOwner(user, companyId);
		return watchdog.listByCompany(companyId, limit);
	}

	public record CheckpointUploadInput(
		Integer turnNumber,
		@NotBlank String treeSha,
		String baseCommitSha,
		String engineId,
		String handoffSummary,
		String workspaceBundleKey,
		Long tokensUsed,
		BigDecimal costCents
	) {}

	public record RecoverRequest(
		String failedEngineId,
		@NotBlank String targetEngineId,
		String reason
	) {}
}
