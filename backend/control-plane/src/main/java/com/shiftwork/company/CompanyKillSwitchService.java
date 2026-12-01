package com.shiftwork.company;

import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.CompanyRepository.EmergencyPauseState;
import com.shiftwork.run.RunService;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates company-wide emergency kill switch state with live run cancellation and audit trails.
 */
@Service
public class CompanyKillSwitchService {

	private final CompanyService companies;
	private final RunService runs;
	private final AuditService audit;

	public CompanyKillSwitchService(CompanyService companies, RunService runs, AuditService audit) {
		this.companies = companies;
		this.runs = runs;
		this.audit = audit;
	}

	public EmergencyPauseState getStatus(AuthenticatedUser user, UUID companyId) {
		return companies.getEmergencyPause(user, companyId);
	}

	@Transactional
	public EmergencyPauseState apply(AuthenticatedUser user, UUID companyId, boolean paused, String reason) {
		UUID ownerId = companies.requireOwner(user, companyId);
		var state = companies.setEmergencyPause(ownerId, companyId, paused, reason);
		int cancelled = 0;
		if (paused) {
			cancelled = runs.cancelCompanyActiveRuns(ownerId, companyId, reason);
		}
		audit.record(companyId, null, null, ownerId,
			paused ? AuditAction.COMPANY_EMERGENCY_PAUSED : AuditAction.COMPANY_EMERGENCY_RESUMED,
			"COMPANY", companyId,
			paused ? "Company emergency kill switch engaged" : "Company emergency kill switch cleared");
		return new EmergencyPauseState(state.companyId(), state.paused(), state.reason(), state.pausedAt(), cancelled);
	}
}
