package com.shiftwork.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CompanyRepository extends ShiftworkRepository {

	/** Saves the company and its owner membership atomically. */
	Company createOwnedCompany(UUID ownerUserId, String name, String goal);

	List<Company> listOwnedBy(UUID ownerUserId);

	Optional<Company> findOwnedBy(UUID companyId, UUID ownerUserId);

	Optional<Company> updateOwnedBy(UUID companyId, UUID ownerUserId, String name, String goal);

	Optional<Workspace> openOwnedBy(UUID companyId, UUID ownerUserId);

	record Workspace(Company company, int agentCount, int taskCount, int documentCount) {}

	record Company(UUID id, String name, String goal, Instant createdAt,
		Instant emergencyPausedAt, String emergencyPausedReason) {
		public Company(UUID id, String name, String goal, Instant createdAt) {
			this(id, name, goal, createdAt, null, null);
		}
	}

	record EmergencyPauseState(UUID companyId, boolean paused, String reason, Instant pausedAt, int cancelledRuns) {}

	record CompanyMember(UUID id, UUID userId, String displayName, String email, String role) {
		public CompanyMember(UUID id, String displayName, String email, String role) {
			this(id, id, displayName, email, role);
		}
	}

	default boolean isEmergencyPaused(UUID companyId) {
		return false;
	}

	default Optional<EmergencyPauseState> findEmergencyPause(UUID companyId, UUID ownerUserId) {
		return Optional.empty();
	}

	default Optional<EmergencyPauseState> setEmergencyPause(UUID companyId, UUID ownerUserId, boolean paused, String reason) {
		return Optional.of(new EmergencyPauseState(companyId, paused, reason, paused ? Instant.now() : null, 0));
	}

	default List<CompanyMember> listMembers(UUID companyId) {
		return List.of();
	}

	default boolean isMember(UUID companyId, UUID userId) {
		return false;
	}
}
