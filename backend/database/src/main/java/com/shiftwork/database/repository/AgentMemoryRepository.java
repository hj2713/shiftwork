package com.shiftwork.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AgentMemoryRepository extends ShiftworkRepository {

	record MemoryEntry(UUID id, UUID agentId, String memoryKey, String content, Instant updatedAt) {}

	List<MemoryEntry> list(UUID companyId, UUID agentId);

	MemoryEntry upsert(UUID companyId, UUID agentId, String memoryKey, String content, UUID updatedByUserId);

	boolean delete(UUID companyId, UUID agentId, String memoryKey);

	default boolean deleteById(UUID companyId, UUID agentId, UUID entryId) {
		return false;
	}
}
