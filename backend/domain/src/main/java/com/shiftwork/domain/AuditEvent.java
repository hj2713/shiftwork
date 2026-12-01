package com.shiftwork.domain;

import java.time.Instant;
import java.util.UUID;

public record AuditEvent(UUID id, UUID companyId, UUID agentId, UUID runId, UUID taskId, String eventCode,
	String summary, UUID actorUserId, String actorLabel, String entityType, UUID entityId, Instant createdAt) {}
