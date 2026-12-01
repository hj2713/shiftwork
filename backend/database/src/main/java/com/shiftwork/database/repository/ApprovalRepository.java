package com.shiftwork.database.repository;

import com.shiftwork.domain.ApprovalModels.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApprovalRepository extends ShiftworkRepository {

	record DecisionOutcome(UUID approvalId, UUID companyId, UUID agentId, UUID taskId, UUID runId,
		ApprovalActionKind actionKind, ApprovalDecision decision, boolean runResumed, boolean runCancelled) {}

	List<ApprovalRequest> list(UUID companyId, ApprovalStatus status);

	Optional<ApprovalRequest> find(UUID companyId, UUID approvalId);

	ApprovalRequest create(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, String payloadDiffJson, String riskTier);

	Optional<DecisionOutcome> decide(UUID approvalId, UUID ownerUserId, ApprovalDecision decision, String note);
}
