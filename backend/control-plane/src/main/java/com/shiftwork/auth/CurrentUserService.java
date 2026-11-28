package com.shiftwork.auth;

import com.shiftwork.database.UserRepository;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;

@Service
public class CurrentUserService {

	private final UserRepository users;

	CurrentUserService(UserRepository users) {
		this.users = users;
	}

	public CurrentUserProfile loadCurrentUser(AuthenticatedUser user) {
		var profile = users.loadAndRecordActivity(identity(user), LocalDate.now(ZoneOffset.UTC));
		var activity = profile.activity();
		return toProfile(profile);
	}

	public CurrentUserProfile saveOnboarding(AuthenticatedUser user, String displayName,
		UserRepository.ProjectType projectType, UserRepository.WorkStyle workStyle) {
		UUID userId = resolveOrCreateUserId(user);
		var saved = users.saveOnboarding(userId, displayName, projectType, workStyle);
		if (saved == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return toProfile(saved);
	}

	private static CurrentUserProfile toProfile(UserRepository.Profile profile) {
		var activity = profile.activity();
		return new CurrentUserProfile(profile.id(), profile.email(), profile.displayName(), profile.joinedAt(),
			profile.projectType() == null ? null : profile.projectType().name(),
			profile.workStyle() == null ? null : profile.workStyle().name(), profile.onboardingCompleted(),
			new CurrentUserProfile.Activity(activity.activeDaysLast7(), activity.activeDaysLast14(),
				activity.activeDaysLast90(), activity.lastActiveOn()));
	}

	public Optional<UUID> findUserId(AuthenticatedUser user) {
		return users.findUserId(user.issuer(), user.subject());
	}

	public UUID resolveOrCreateUserId(AuthenticatedUser user) {
		return findUserId(user).orElseGet(() -> users.ensureUser(identity(user)));
	}

	private static UserRepository.Identity identity(AuthenticatedUser user) {
		return new UserRepository.Identity(user.issuer(), user.subject(), user.email(), user.displayName(), user.issuedAt());
	}

}
