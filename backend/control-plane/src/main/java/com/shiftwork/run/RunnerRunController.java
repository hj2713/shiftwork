package com.shiftwork.run;

import com.shiftwork.domain.AcpModels.RunSpillPage;
import com.shiftwork.domain.AcpModels.RunSpillSummary;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.task.TaskWorkProductService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import com.shiftwork.domain.RunnerProtocol.Principal;
import com.shiftwork.domain.RunnerProtocol.RunPayload;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RunnerRunController {
	private final RunService runs;
	private final RunSpillService spills;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private Phase4HarnessService phase4Harness;

	RunnerRunController(RunService runs) {
		this(runs, null);
	}

	@Autowired
	RunnerRunController(RunService runs, RunSpillService spills) {
		this.runs = runs;
		this.spills = spills;
	}

	record Claim(@Min(1) @Max(5) Integer maxRuns, @Size(max = 8) List<@NotNull ProviderKind> detectedProviders) {}

	@PostMapping("/api/runner/runs/claim")
	List<RunPayload> claim(@AuthenticationPrincipal Principal runner, @Valid @RequestBody(required = false) Claim input) {
		int limit = input == null || input.maxRuns() == null ? 1 : input.maxRuns();
		return runs.claim(runner, limit, input == null ? null : input.detectedProviders());
	}

	record Event(@Positive int sequence,
		@NotBlank @Pattern(regexp = "status|token|tool_call|tool_result|artifact|warning|error") String eventType,
		@NotBlank @Size(max = 65536) String payloadJson, @NotNull Instant occurredAt) {}
	record Events(@NotNull @Size(min = 1, max = 50) List<@NotNull @Valid Event> events) {}
	record EventAck(
		boolean cancelRequested,
		List<com.shiftwork.domain.Phase4HarnessModels.SteeringCommand> steeringCommands
	) {
		EventAck(boolean cancelRequested) {
			this(cancelRequested, List.of());
		}
	}
	record Usage(ProviderKind provider, @Size(max = 120) String modelId,
		@PositiveOrZero Long inputTokens, @PositiveOrZero Long cachedInputTokens, @PositiveOrZero Long outputTokens) {}
	record WorkspaceOutcome(
		@Size(max = 200) @Pattern(regexp = "[^\\x00]*") String runBranch,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String baseCommitSha,
		@Size(max = 64) @Pattern(regexp = "[^\\x00]*") String headCommitSha,
		Boolean hasChanges,
		@Size(max = 50) List<TaskWorkProductService.ReportedCommit> commits,
		TaskDiffStat diffStat
	) {
		WorkspaceOutcome(String runBranch, String baseCommitSha, String headCommitSha, Boolean hasChanges) {
			this(runBranch, baseCommitSha, headCommitSha, hasChanges, null, null);
		}
	}
	record Complete(@NotNull RunStatus terminalStatus, RunFailureKind failureKind,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String summary,
		@Size(max = 262144) @Pattern(regexp = "[^\\x00]*") String outputText,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String failureMessage,
		@Positive @Max(604800) Long retryAfterSec, @Valid Usage usage, @Valid WorkspaceOutcome workspace) {
		Complete(RunStatus terminalStatus, RunFailureKind failureKind, String summary, String outputText,
			String failureMessage, Long retryAfterSec, Usage usage) {
			this(terminalStatus, failureKind, summary, outputText, failureMessage, retryAfterSec, usage, null);
		}
	}

	@PostMapping("/api/runner/runs/{runId}/events")
	@ResponseStatus(HttpStatus.ACCEPTED)
	EventAck events(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId, @Valid @RequestBody Events input) {
		boolean cancelRequested = runs.events(runner, runId, input.events());
		List<com.shiftwork.domain.Phase4HarnessModels.SteeringCommand> pending = phase4Harness == null
			? List.of()
			: phase4Harness.listPendingSteering(runId);
		return new EventAck(cancelRequested, pending);
	}

	record SteerAckRequest(@jakarta.validation.constraints.NotEmpty @Size(max = 50) List<@NotNull UUID> commandIds) {}

	@PostMapping("/api/runner/runs/{runId}/steer-ack")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void steerAck(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId,
		@Valid @RequestBody SteerAckRequest input) {
		runs.requireActiveRunnerLease(runner, runId);
		if (phase4Harness != null) {
			phase4Harness.acknowledgeSteering(runId, input.commandIds());
		}
	}

	record CreateSpillRequest(
		@Pattern(regexp = "stdout|stderr|combined|tool_output") String streamKind,
		@NotNull @Size(max = 16_777_216) String content,
		@Size(max = 160) String stepId,
		@Size(max = 160) String toolName
	) {}

	record UpdateAcpSessionRequest(
		@Size(max = 80) @Pattern(regexp = "[^\\x00]*") String engineId,
		@Size(max = 200) @Pattern(regexp = "[^\\x00]*") String acpSessionId,
		com.shiftwork.domain.AcpModels.RuntimePhase runtimePhase
	) {}

	record CreateRunnerApprovalRequest(
		@NotBlank @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String summary,
		Object payload,
		@Size(max = 32) String riskTier,
		@Size(max = 120) @Pattern(regexp = "[^\\x00]*") String acpPermissionRequestId,
		Boolean inPlace
	) {}

	@PostMapping("/api/runner/runs/{runId}/session")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void updateSession(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId,
		@Valid @RequestBody UpdateAcpSessionRequest input) {
		runs.updateRunnerAcpSession(runner, runId, input.engineId(), input.acpSessionId(), input.runtimePhase());
	}

	@PostMapping("/api/runner/runs/{runId}/approvals")
	@ResponseStatus(HttpStatus.CREATED)
	com.shiftwork.domain.ApprovalModels.ApprovalRequest createApproval(@AuthenticationPrincipal Principal runner,
		@PathVariable UUID runId, @Valid @RequestBody CreateRunnerApprovalRequest input) {
		return runs.requestRunnerApproval(runner, runId, input);
	}

	@GetMapping("/api/runner/runs/{runId}/approvals/{approvalId}")
	com.shiftwork.domain.ApprovalModels.ApprovalRequest getApproval(@AuthenticationPrincipal Principal runner,
		@PathVariable UUID runId, @PathVariable UUID approvalId) {
		return runs.getRunnerApproval(runner, runId, approvalId);
	}

	@PostMapping("/api/runner/runs/{runId}/spills")
	@ResponseStatus(HttpStatus.CREATED)
	RunSpillSummary createSpill(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId,
		@Valid @RequestBody CreateSpillRequest input) {
		var lease = runs.requireActiveRunnerLease(runner, runId);
		return spills.createSpill(lease.companyId(), runId, input.streamKind(), input.content(),
			input.stepId(), input.toolName());
	}

	@PostMapping(value = "/api/runner/runs/{runId}/spills/stream", consumes = MediaType.TEXT_PLAIN_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	RunSpillSummary createSpillStream(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId,
		@RequestParam(required = false) String streamKind,
		@RequestParam(required = false) String stepId,
		@RequestParam(required = false) String toolName,
		@RequestHeader(value = "X-Shiftwork-Spill-StreamKind", required = false) String headerStreamKind,
		@RequestHeader(value = "X-Shiftwork-Spill-StepId", required = false) String headerStepId,
		@RequestHeader(value = "X-Shiftwork-Spill-ToolName", required = false) String headerToolName,
		HttpServletRequest request) throws IOException {
		var lease = runs.requireActiveRunnerLease(runner, runId);
		String resolvedStreamKind = headerStreamKind != null && !headerStreamKind.isBlank() ? headerStreamKind : streamKind;
		String resolvedStepId = headerStepId != null && !headerStepId.isBlank() ? headerStepId : stepId;
		String resolvedToolName = headerToolName != null && !headerToolName.isBlank() ? headerToolName : toolName;
		return spills.createSpillFromStream(lease.companyId(), runId, resolvedStreamKind,
			request.getInputStream(), resolvedStepId, resolvedToolName);
	}

	@GetMapping("/api/runner/runs/{runId}/spills")
	List<RunSpillSummary> listSpills(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId) {
		var lease = runs.requireActiveRunnerLease(runner, runId);
		return spills.listByCompanyRun(lease.companyId(), runId);
	}

	@GetMapping("/api/runner/runs/{runId}/spills/{spillId}")
	RunSpillPage readSpill(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId,
		@PathVariable UUID spillId,
		@RequestParam(required = false) String cursor,
		@RequestParam(required = false) Integer startLine,
		@RequestParam(required = false) Integer limit,
		@RequestParam(required = false) String grep,
		@RequestParam(required = false) Long byteOffset,
		@RequestParam(required = false) Integer maxBytes) {
		var lease = runs.requireActiveRunnerLease(runner, runId);
		return spills.readSpillPageDirect(lease.companyId(), runId, spillId, cursor, startLine, limit, grep,
			byteOffset, maxBytes);
	}

	@PostMapping("/api/runner/runs/{runId}/complete")
	TaskRun complete(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId, @Valid @RequestBody Complete input) {
		return runs.complete(runner, runId, input);
	}
}
