package com.shiftwork.database;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CompanyRepository {

	/** Saves the company and its owner membership atomically. */
	Company createOwnedCompany(UUID ownerUserId, String name, String goal);

	List<Company> listOwnedBy(UUID ownerUserId);

	Optional<Company> findOwnedBy(UUID companyId, UUID ownerUserId);

	Optional<Company> updateOwnedBy(UUID companyId, UUID ownerUserId, String name, String goal);

	record Company(UUID id, String name, String goal, Instant createdAt) {
	}

}
