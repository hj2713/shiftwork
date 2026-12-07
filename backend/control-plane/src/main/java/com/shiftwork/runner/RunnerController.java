package com.shiftwork.runner;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.RunnerProtocol.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class RunnerController {
	private final RunnerService runners;
	RunnerController(RunnerService runners) { this.runners = runners; }

	record Issue(@NotBlank @Size(max=120) @Pattern(regexp="[^\\x00]*") String runnerLabel, UUID companyId) {}
	record Pair(@NotBlank @Size(max=128) String pairingCode,
		@NotBlank @Size(max=120) @Pattern(regexp="[^\\x00]*") String name,
		@NotBlank @Size(max=255) @Pattern(regexp="[^\\x00]*") String hostname,
		@NotBlank @Size(max=60) @Pattern(regexp="[^\\x00]*") String osLabel,
		@NotBlank @Size(max=40) @Pattern(regexp="[^\\x00]*") String cliVersion,
		@NotNull @Size(max=8) List<@NotNull ProviderKind> detectedProviders,
		@NotNull @Size(max=8) List<@NotNull ConnectionAuthKind> supportedAuthKinds) {
		@Override public String toString() { return "Pair[name=" + name + "]"; }
	}
	record Beat(@Size(max=40) @Pattern(regexp="[^\\x00]*") String cliVersion,
		@Size(max=8) List<@NotNull ProviderKind> detectedProviders,
		@Size(max=8) List<@NotNull ConnectionAuthKind> supportedAuthKinds, @Size(max=100) List<UUID> activeRunIds) {}

	@PostMapping("/api/runners/pairing-codes")
	ResponseEntity<RunnerService.PairingCode> issue(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody Issue input) {
		return ResponseEntity.status(201).header("Cache-Control","no-store").body(runners.issue(user, input.runnerLabel(), input.companyId()));
	}

	@GetMapping("/api/runners/pairing-codes/{id}")
	RunnerService.Status status(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id) {
		return runners.status(user, id);
	}

	@PostMapping("/api/runner/pair")
	ResponseEntity<RunnerService.Paired> pair(@Valid @RequestBody Pair input) {
		var device = new Device(input.name(), input.hostname(), input.osLabel(), input.cliVersion(),
			input.detectedProviders(), input.supportedAuthKinds());
		return ResponseEntity.status(201).header("Cache-Control","no-store").body(runners.pair(input.pairingCode(), device));
	}

	@GetMapping("/api/runners")
	List<Runner> list(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required=false) UUID companyId) {
		return runners.list(user, companyId);
	}

	@DeleteMapping("/api/runners/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revoke(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id) { runners.revoke(user, id); }

	@PostMapping("/api/runner/heartbeat")
	RunnerService.Heartbeat heartbeat(@AuthenticationPrincipal Principal runner, @Valid @RequestBody Beat input) {
		return runners.heartbeat(runner, input.cliVersion(), input.detectedProviders(), input.supportedAuthKinds(),
			input.activeRunIds());
	}
}
