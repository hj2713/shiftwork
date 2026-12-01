package com.shiftwork.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AgentSecretRepository extends ShiftworkRepository {

	record SecretSummary(UUID id, UUID agentId, String alias, String maskedLast4, Instant createdAt, Instant updatedAt) {}

	List<SecretSummary> list(UUID companyId, UUID agentId);

	SecretSummary upsert(UUID companyId, UUID agentId, UUID ownerUserId, String alias,
		byte[] encryptedValue, byte[] valueIv, String last4);

	boolean delete(UUID companyId, UUID agentId, UUID secretId);
}
