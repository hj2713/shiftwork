package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ApprovalRepository;
import com.shiftwork.domain.ApprovalModels.*;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.run.RunLifecycleListener;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ApprovalService {

	private final ApprovalRepository repo;
	private final CompanyService companies;
	private final AgentService agents;
	private final AuditService audit;
	private final JsonMapper json;
	private final ObjectProvider<List<RunLifecycleListener>> listeners;

	public ApprovalService(ApprovalRepository repo, CompanyService companies, AgentService agents,
		AuditService audit, JsonMapper json, ObjectProvider<List<RunLifecycleListener>> listeners) {
		this.repo = repo;
		this.companies = companies;
		this.agents = agents;
		this.audit = audit;
		this.json = json;
		this.listeners = listeners;
	}

	public List<ApprovalRequest> list(AuthenticatedUser user, UUID companyId, ApprovalStatus status) {
		companies.requireOwner(user, companyId);
		return repo.list(companyId, status == null ? ApprovalStatus.PENDING : status);
	}

	@Transactional
	public ApprovalRequest create(AuthenticatedUser user, UUID companyId, UUID agentId, UUID runId, UUID taskId,
		ApprovalActionKind actionKind, String summary, Object payloadDiff, String riskTier) {
		UUID ownerId = companies.requireOwner(user, companyId);
		agents.get(user, companyId, agentId);
		String diffJson = payloadDiff == null ? null : json.writeValueAsString(payloadDiff);
		ApprovalRequest created = repo.create(companyId, agentId, runId, taskId, actionKind, summary.strip(), diffJson, riskTier);
		audit.record(companyId, agentId, runId, ownerId, "approval.requested", "COMPANY", created.id(),
			"Approval requested: " + created.actionKind());
		return created;
	}

	@Transactional
	public ApprovalRepository.DecisionOutcome decide(AuthenticatedUser user, UUID companyId, UUID approvalId,
		ApprovalDecision decision, String note) {
		UUID ownerId = companies.requireOwnerOrCurrentUserId(user, companyId);
		try {
			var outcome = repo.decide(approvalId, ownerId, decision, note)
				.orElseThrow(ApiException::notFound);
			if (companyId != null && !companyId.equals(outcome.companyId())) {
				throw ApiException.notFound();
			}
			audit.record(outcome.companyId(), outcome.agentId(), outcome.runId(), ownerId,
				decision == ApprovalDecision.APPROVED ? "approval.approved" : "approval.rejected",
				"COMPANY", approvalId, "Approval " + decision.name().toLowerCase());
			if (outcome.runCancelled() && outcome.runId() != null) {
				notifyRunCancelled(outcome.companyId(), outcome.runId());
			}
			return outcome;
		} catch (IllegalStateException ex) {
			if ("APPROVAL_ALREADY_DECIDED".equals(ex.getMessage())) {
				throw ApiException.conflict("APPROVAL_ALREADY_DECIDED", "This approval request has already been decided.");
			}
			throw ex;
		}
	}

	private void notifyRunCancelled(UUID companyId, UUID runId) {
		if (listeners == null) return;
		var list = listeners.getIfAvailable();
		if (list == null || list.isEmpty()) return;
		Runnable notify = () -> {
			for (var l : list) {
				l.onRunCompleted(companyId, runId, RunStatus.CANCELLED, null, "Rejected in approvals inbox.", null, null);
			}
		};
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override public void afterCommit() { notify.run(); }
			});
		} else {
			notify.run();
		}
	}
}
