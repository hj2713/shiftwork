package com.shiftwork.auth;

import com.shiftwork.database.repository.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me")
public class CurrentUserController {

	private final CurrentUserService users;

	CurrentUserController(CurrentUserService users) {
		this.users = users;
	}

	@GetMapping
	CurrentUserProfile currentUser(@AuthenticationPrincipal AuthenticatedUser user) {
		return users.loadCurrentUser(user);
	}

	@PutMapping("/profile")
	CurrentUserProfile saveProfile(@AuthenticationPrincipal AuthenticatedUser user,
		@Valid @RequestBody ProfileSetupRequest request) {
		return users.saveOnboarding(user, request.displayName().strip(), request.projectType(), request.workStyle());
	}

	record ProfileSetupRequest(@NotBlank @Size(max = 120) @Pattern(regexp = "[^\\x00]*") String displayName,
		@NotNull UserRepository.ProjectType projectType,
		@NotNull UserRepository.WorkStyle workStyle) {
	}
}
