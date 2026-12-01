package com.shiftwork.company;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.CompanyRepository.EmergencyPauseState;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/companies/{companyId}/kill-switch")
class CompanyKillSwitchController {

	private final CompanyKillSwitchService killSwitch;

	CompanyKillSwitchController(CompanyKillSwitchService killSwitch) {
		this.killSwitch = killSwitch;
	}

	record KillSwitchRequest(
		@NotNull Boolean paused,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String reason) {}

	@GetMapping
	EmergencyPauseState status(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return killSwitch.getStatus(user, companyId);
	}

	@PostMapping
	EmergencyPauseState toggle(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody KillSwitchRequest request) {
		return killSwitch.apply(user, companyId, Boolean.TRUE.equals(request.paused()), request.reason());
	}
}
