package com.shiftwork.auth;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record CurrentUserProfile(UUID id, String email, String displayName, Instant joinedAt,
	String projectType, String workStyle, boolean onboardingCompleted, Activity activity) {

	public record Activity(int activeDaysLast7, int activeDaysLast14, int activeDaysLast90, LocalDate lastActiveOn) {
	}

}
