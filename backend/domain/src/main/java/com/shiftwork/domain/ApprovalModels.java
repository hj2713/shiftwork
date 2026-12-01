package com.shiftwork.domain;

import java.time.Instant;
import java.util.UUID;

public final class ApprovalModels {

	private ApprovalModels() {}

	public enum ApprovalActionKind {
		ACTIVATE_AGENT,
		EXTERNAL_SEND,
		PUBLISH_DOC,
		EXECUTE_PLAN,
		SPEND_OVERRIDE
	}

	public enum ApprovalStatus {
		PENDING,
		APPROVED,
		REJECTED,
		EXPIRED
	}

	public enum ApprovalDecision {
		APPROVED,
		REJECTED
	}

	public record ApprovalRequest(
		UUID id,
		UUID companyId,
		UUID agentId,
		String agentName,
		UUID taskId,
		UUID runId,
		ApprovalActionKind actionKind,
		String summary,
		Object payloadDiffJson,
		String riskTier,
		ApprovalStatus status,
		Instant requestedAt,
		String decidedByLabel,
		Instant decidedAt
	) {}
}
