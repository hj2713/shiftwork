package com.shiftwork.domain;

import java.time.Instant;
import java.util.UUID;

public record AgentProfile(UUID id, UUID companyId, UUID responsibleUserId, String responsibleUserLabel,
	UUID reportsToAgentId, String reportsToAgentName, AgentSettings settings, Instant createdAt, Instant updatedAt) {

	public record Instruction(UUID id, UUID agentId, String filename, boolean isRoot, String content, String managedBy,
		int version, Instant updatedAt, String updatedByLabel) {}

	public record InstructionRevision(UUID id, UUID fileId, int version, String filename, String content,
		String authorLabel, Instant createdAt) {}
}
