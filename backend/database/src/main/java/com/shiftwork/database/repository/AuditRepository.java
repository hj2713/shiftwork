package com.shiftwork.database.repository;

import com.shiftwork.domain.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AuditRepository extends ShiftworkRepository {
	void record(UUID company, UUID agent, UUID run, UUID actor, String action, String type, UUID entity, String summary);
	List<AuditEvent> activity(UUID company, UUID agent, String action, String entityType, Instant from, Instant to, UUID user);
}
