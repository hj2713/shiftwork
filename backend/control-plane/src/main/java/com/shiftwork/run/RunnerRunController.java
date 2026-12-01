package com.shiftwork.run;

import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskRun;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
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

	RunnerRunController(RunService runs) {
		this.runs = runs;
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
	record EventAck(boolean cancelRequested) {}
	record Usage(ProviderKind provider, @Size(max = 120) String modelId,
		@PositiveOrZero Long inputTokens, @PositiveOrZero Long cachedInputTokens, @PositiveOrZero Long outputTokens) {}
	record Complete(@NotNull RunStatus terminalStatus, RunFailureKind failureKind,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String summary,
		@Size(max = 262144) @Pattern(regexp = "[^\\x00]*") String outputText,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String failureMessage,
		@Positive @Max(604800) Long retryAfterSec, @Valid Usage usage) {}

	@PostMapping("/api/runner/runs/{runId}/events")
	@ResponseStatus(HttpStatus.ACCEPTED)
	EventAck events(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId, @Valid @RequestBody Events input) {
		return new EventAck(runs.events(runner, runId, input.events()));
	}

	@PostMapping("/api/runner/runs/{runId}/complete")
	TaskRun complete(@AuthenticationPrincipal Principal runner, @PathVariable UUID runId, @Valid @RequestBody Complete input) {
		return runs.complete(runner, runId, input);
	}
}
