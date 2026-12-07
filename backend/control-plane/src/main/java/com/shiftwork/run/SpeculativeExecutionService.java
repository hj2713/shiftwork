package com.shiftwork.run;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.domain.Phase4HarnessModels.SpeculativeSession;
import com.shiftwork.domain.Phase4HarnessModels.SpeculativeSessionStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enforces strictly read-only Speculative Execution while a parent run is paused
 * awaiting human approval on an explicit write/merge/external gate.
 * Any attempted file write, shell mutation, or external mutation is blocked and recorded.
 */
@Service
public class SpeculativeExecutionService {

	private final Phase4HarnessService harness;
	private final AuditService audit;

	public SpeculativeExecutionService(Phase4HarnessService harness, AuditService audit) {
		this.harness = harness;
		this.audit = audit;
	}

	@Transactional
	public SpeculativeSession startReadOnlySpeculation(
		UUID companyId,
		UUID taskId,
		UUID parentRunId,
		UUID approvalId,
		UUID agentId
	) {
		SpeculativeSession session = harness.createSpeculativeSession(
			companyId, taskId, parentRunId, approvalId, agentId, true);
		audit.record(companyId, agentId, parentRunId, null,
			"run.speculative_started", "RUN", parentRunId,
			"Started read-only speculative prep session " + session.id());
		return session;
	}

	@Transactional(noRollbackFor = ApiException.class)
	public SpeculativeSession guardAction(
		UUID companyId,
		UUID sessionId,
		String actionName,
		boolean isMutation
	) {
		SpeculativeSession session = harness.findSpeculativeSession(companyId, sessionId)
			.orElseThrow(ApiException::notFound);
		if (session.status() != SpeculativeSessionStatus.RUNNING) {
			throw ApiException.conflict("SPECULATIVE_SESSION_NOT_RUNNING",
				"Speculative session is already " + session.status().name());
		}
		if (!isMutation) {
			return session;
		}
		List<String> attempts = new ArrayList<>(session.blockedAttempts() == null ? List.of() : session.blockedAttempts());
		attempts.add(actionName == null ? "unknown_mutation" : actionName);
		harness.completeSpeculativeSession(
			companyId,
			sessionId,
			SpeculativeSessionStatus.BLOCKED_MUTATION,
			session.findingsSummary(),
			List.copyOf(attempts)
		);
		audit.record(companyId, session.agentId(), session.parentRunId(), null,
			"run.speculative_mutation_blocked", "RUN", session.parentRunId(),
			"Blocked mutation '" + actionName + "' during read-only speculative session " + sessionId);
		throw new ApiException(
			org.springframework.http.HttpStatus.FORBIDDEN,
			"SPECULATIVE_READ_ONLY_VIOLATION",
			"Mutations are strictly blocked during read-only speculative execution: " + actionName
		);
	}

	@Transactional
	public SpeculativeSession completeSpeculation(
		UUID companyId,
		UUID sessionId,
		String findingsSummary,
		boolean consumed
	) {
		SpeculativeSession existing = harness.findSpeculativeSession(companyId, sessionId)
			.orElseThrow(ApiException::notFound);
		if (existing.status() != SpeculativeSessionStatus.RUNNING) {
			throw ApiException.conflict("SPECULATIVE_SESSION_NOT_RUNNING",
				"Speculative session is already " + existing.status().name());
		}
		SpeculativeSessionStatus next = consumed
			? SpeculativeSessionStatus.CONSUMED
			: SpeculativeSessionStatus.COMPLETED;
		return harness.completeSpeculativeSession(
			companyId, sessionId, next, findingsSummary, existing.blockedAttempts()
		).orElseThrow(ApiException::notFound);
	}

	public List<SpeculativeSession> listByParentRun(UUID companyId, UUID parentRunId) {
		return harness.listSpeculativeSessions(companyId, parentRunId);
	}

	@Transactional
	public void closeRunningForRun(UUID companyId, UUID parentRunId, boolean consumed, String summary) {
		List<SpeculativeSession> sessions = harness.listSpeculativeSessions(companyId, parentRunId);
		SpeculativeSessionStatus next = consumed
			? SpeculativeSessionStatus.CONSUMED
			: SpeculativeSessionStatus.CANCELLED;
		for (SpeculativeSession session : sessions) {
			if (session.status() == SpeculativeSessionStatus.RUNNING) {
				harness.completeSpeculativeSession(
					companyId, session.id(), next,
					session.findingsSummary() != null ? session.findingsSummary() : summary,
					session.blockedAttempts()
				);
			}
		}
	}
}
