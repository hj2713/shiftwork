package com.shiftwork.database.repository;

import com.shiftwork.domain.ApprovalModels.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApprovalRepository extends ShiftworkRepository {

	record DecisionOutcome(UUID approvalId, UUID companyId, UUID agentId, UUID taskId, UUID runId,
		ApprovalActionKind actionKind, ApprovalDecision decision, boolean runResumed, boolean runCancelled,
		UUID approvedTaskId) {
		public DecisionOutcome(UUID approvalId, UUID companyId, UUID agentId, UUID taskId, UUID runId,
			ApprovalActionKind actionKind, ApprovalDecision decision, boolean runResumed, boolean runCancelled) {
			this(approvalId, companyId, agentId, taskId, runId, actionKind, decision, runResumed, runCancelled, null);
		}
	}

	List<ApprovalRequest> list(UUID companyId, ApprovalStatus status);

	Optional<ApprovalRequest> find(UUID companyId, UUID approvalId);

	ApprovalRequest create(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, String payloadDiffJson, String riskTier);

	default ApprovalRequest createForAcp(UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, String payloadDiffJson, String riskTier,
		String acpPermissionRequestId) {
		return create(companyId, agentId, runId, taskId, actionKind, summary, payloadDiffJson, riskTier);
	}

	Optional<DecisionOutcome> decide(UUID approvalId, UUID ownerUserId, ApprovalDecision decision, String note);

	default Optional<DecisionOutcome> decide(UUID approvalId, UUID ownerUserId, ApprovalDecision decision, String note,
		String selectedOptionId) {
		return decide(approvalId, ownerUserId, decision, note);
	}

	default Optional<ApprovalRequest> findForRun(UUID companyId, UUID runId, UUID approvalId) {
		return find(companyId, approvalId).filter(a -> runId.equals(a.runId()));
	}

	default int countPendingOrApprovedTaskProposalsSince(UUID companyId, UUID agentId, java.time.Instant since) {
		return 0;
	}

	default int countUnmaterializedTaskProposalsSince(UUID companyId, UUID agentId, java.time.Instant since) {
		return countPendingOrApprovedTaskProposalsSince(companyId, agentId, since);
	}

	default int countRunTaskProposals(UUID companyId, UUID agentId, UUID runId) {
		return 0;
	}

	default Optional<ApprovalRequest> findPendingOpenTitleTaskProposal(UUID companyId, UUID parentTaskId, String normalizedTitle) {
		return Optional.empty();
	}

	default void attachApprovedTask(UUID companyId, UUID approvalId, UUID createdTaskId) {}
}
