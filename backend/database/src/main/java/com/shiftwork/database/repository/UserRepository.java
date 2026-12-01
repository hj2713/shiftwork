package com.shiftwork.database.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends ShiftworkRepository {

	enum ProjectType { SOFTWARE, BUSINESS, CREATIVE_PROJECT, RESEARCH, OTHER }

	enum WorkStyle { STEP_BY_STEP, PLAN_AHEAD, FLEXIBLE }

	Optional<UUID> findUserId(String issuer, UUID subject);

	UUID ensureUser(Identity identity);

	Profile loadAndRecordActivity(Identity identity, LocalDate day);

	Profile saveOnboarding(UUID userId, String displayName, ProjectType projectType, WorkStyle workStyle);

	record Identity(String issuer, UUID subject, String email, String displayName, Instant issuedAt) {
	}

	record Profile(UUID id, String email, String displayName, Instant joinedAt, ProjectType projectType,
		WorkStyle workStyle, Instant onboardingCompletedAt, Activity activity) {
		public boolean onboardingCompleted() {
			return onboardingCompletedAt != null;
		}
	}

	record Activity(int activeDaysLast7, int activeDaysLast14, int activeDaysLast90, LocalDate lastActiveOn) {
	}

}
