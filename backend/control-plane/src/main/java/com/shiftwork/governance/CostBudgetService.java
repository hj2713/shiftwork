package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.CostBudgetRepository;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.domain.CostModels.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CostBudgetService {

	private final CostBudgetRepository repo;
	private final CompanyService companies;
	private final AgentService agents;
	private final AuditService audit;

	public CostBudgetService(CostBudgetRepository repo, CompanyService companies,
		AgentService agents, AuditService audit) {
		this.repo = repo;
		this.companies = companies;
		this.agents = agents;
		this.audit = audit;
	}

	public AgentCostSummary agentCosts(AuthenticatedUser user, UUID companyId, UUID agentId,
		String windowRaw, Instant from, Instant to) {
		UUID scopedCompany = resolveCompanyForAgent(user, companyId, agentId);
		Range range = resolveRange(windowRaw, from, to);
		return repo.summarizeAgentCosts(scopedCompany, agentId, range.from(), range.to(), range.window().wire());
	}

	public AgentCostSummary companyCosts(AuthenticatedUser user, UUID companyId,
		String windowRaw, Instant from, Instant to) {
		companies.requireOwner(user, companyId);
		Range range = resolveRange(windowRaw, from, to);
		return repo.summarizeCompanyCosts(companyId, range.from(), range.to(), range.window().wire());
	}

	public BudgetPolicy getAgentBudget(AuthenticatedUser user, UUID companyId, UUID agentId) {
		UUID scopedCompany = resolveCompanyForAgent(user, companyId, agentId);
		Instant monthStart = currentMonthStart();
		return repo.findBudget(scopedCompany, BudgetScope.AGENT, agentId, monthStart)
			.orElseGet(() -> defaultBudget(BudgetScope.AGENT, agentId, scopedCompany, monthStart));
	}

	@Transactional
	public BudgetPolicy upsertAgentBudget(AuthenticatedUser user, UUID companyId, UUID agentId,
		BigDecimal monthlyLimitUsd, int warnPct, int hardPausePct) {
		UUID scopedCompany = resolveCompanyForAgent(user, companyId, agentId);
		UUID ownerId = companies.requireOwner(user, scopedCompany);
		validateBudgetValues(monthlyLimitUsd, warnPct, hardPausePct);
		BudgetPolicy saved = repo.upsertBudget(scopedCompany, BudgetScope.AGENT, agentId,
			monthlyLimitUsd, warnPct, hardPausePct, currentMonthStart());
		audit.record(scopedCompany, agentId, null, ownerId, "budget.updated", "BUDGET", saved.id(),
			"Updated agent monthly budget");
		return saved;
	}

	public BudgetPolicy getCompanyBudget(AuthenticatedUser user, UUID companyId) {
		companies.requireOwner(user, companyId);
		Instant monthStart = currentMonthStart();
		return repo.findBudget(companyId, BudgetScope.COMPANY, companyId, monthStart)
			.orElseGet(() -> defaultBudget(BudgetScope.COMPANY, companyId, companyId, monthStart));
	}

	@Transactional
	public BudgetPolicy upsertCompanyBudget(AuthenticatedUser user, UUID companyId,
		BigDecimal monthlyLimitUsd, int warnPct, int hardPausePct) {
		UUID ownerId = companies.requireOwner(user, companyId);
		validateBudgetValues(monthlyLimitUsd, warnPct, hardPausePct);
		BudgetPolicy saved = repo.upsertBudget(companyId, BudgetScope.COMPANY, companyId,
			monthlyLimitUsd, warnPct, hardPausePct, currentMonthStart());
		audit.record(companyId, null, null, ownerId, "budget.updated", "BUDGET", saved.id(),
			"Updated company monthly budget");
		return saved;
	}

	public boolean isBudgetExceeded(UUID companyId, UUID agentId) {
		return repo.evaluateBudget(companyId, agentId, currentMonthStart()).hardPaused();
	}

	public void assertWithinBudget(UUID companyId, UUID agentId) {
		var result = repo.evaluateBudget(companyId, agentId, currentMonthStart());
		if (result.hardPaused()) {
			throw ApiException.conflict("BUDGET_EXCEEDED",
				"Monthly execution budget limit reached. Adjust budget before starting new runs.");
		}
	}

	@Transactional
	public void checkCircuitBreaker(UUID companyId, UUID agentId, BillingModel billingModel) {
		if (billingModel != BillingModel.API_METERED) return;
		var result = repo.evaluateBudget(companyId, agentId, currentMonthStart());
		if (result.hardThresholdReached()) {
			if (repo.autoPauseAgentForBudget(companyId, agentId)) {
				audit.record(companyId, agentId, null, null, "budget.hard_pause_triggered", "AGENT", agentId,
					"Auto-paused agent after reaching monthly metered budget threshold");
			}
		} else if (result.warnThresholdReached()) {
			audit.record(companyId, agentId, null, null, "budget.warning_threshold_reached", "AGENT", agentId,
				"Agent crossed monthly metered budget warning threshold");
		}
	}

	public record OverviewFinance(BigDecimal monthToDateCostUsd, BillingModel monthToDateBillingModel,
		BigDecimal monthlyBudgetLimitUsd, BigDecimal monthlyBudgetUsedUsd) {}

	public OverviewFinance agentOverviewFinance(UUID companyId, UUID agentId) {
		Instant monthStart = currentMonthStart();
		AgentCostSummary mtd = repo.summarizeAgentCosts(companyId, agentId, monthStart, Instant.now(), "MTD");
		BillingModel dominant = mtd.byModel().isEmpty() ? null : mtd.byModel().get(0).billingModel();
		BudgetPolicy policy = repo.findBudget(companyId, BudgetScope.AGENT, agentId, monthStart).orElse(null);
		return new OverviewFinance(
			mtd.totalUsdSpend(),
			dominant,
			policy == null ? null : policy.monthlyLimitUsd(),
			policy == null ? mtd.totalUsdSpend() : policy.currentSpendUsd());
	}

	private BudgetPolicy defaultBudget(BudgetScope scope, UUID scopeId, UUID companyId, Instant monthStart) {
		AgentCostSummary mtd = scope == BudgetScope.AGENT
			? repo.summarizeAgentCosts(companyId, scopeId, monthStart, Instant.now(), "MTD")
			: repo.summarizeCompanyCosts(companyId, monthStart, Instant.now(), "MTD");
		return new BudgetPolicy(scopeId, scope, scopeId, null, 80, 100, mtd.totalUsdSpend());
	}

	private UUID resolveCompanyForAgent(AuthenticatedUser user, UUID companyId, UUID agentId) {
		if (companyId != null) {
			agents.get(user, companyId, agentId);
			return companyId;
		}
		UUID resolved = agents.companyForAgent(agentId);
		if (resolved == null) throw ApiException.notFound();
		AgentProfile agent = agents.get(user, resolved, agentId);
		return agent.companyId();
	}

	private static void validateBudgetValues(BigDecimal monthlyLimitUsd, int warnPct, int hardPausePct) {
		if (monthlyLimitUsd != null && monthlyLimitUsd.compareTo(BigDecimal.ZERO) <= 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Monthly budget limit must be positive");
		}
		if (warnPct < 1 || warnPct > 100 || hardPausePct < 1 || hardPausePct > 100 || warnPct > hardPausePct) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
				"Warning and hard pause percentages must be between 1 and 100, with warn <= hardPause");
		}
	}

	private record Range(CostWindow window, Instant from, Instant to) {}

	private static Range resolveRange(String windowRaw, Instant from, Instant to) {
		CostWindow window;
		try {
			window = CostWindow.fromQuery(windowRaw);
		} catch (IllegalArgumentException ex) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", ex.getMessage());
		}
		Instant now = Instant.now();
		return switch (window) {
			case MTD -> new Range(window, currentMonthStart(), now);
			case LAST_7D -> new Range(window, now.minus(7, ChronoUnit.DAYS), now);
			case LAST_30D -> new Range(window, now.minus(30, ChronoUnit.DAYS), now);
			case YTD -> new Range(window, LocalDate.now(ZoneOffset.UTC).withDayOfYear(1).atStartOfDay(ZoneOffset.UTC).toInstant(), now);
			case ALL -> new Range(window, null, null);
			case CUSTOM -> {
				if (from == null || to == null || from.isAfter(to)) {
					throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Valid custom date range is required");
				}
				yield new Range(window, from, to);
			}
		};
	}

	private static Instant currentMonthStart() {
		return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
	}
}
