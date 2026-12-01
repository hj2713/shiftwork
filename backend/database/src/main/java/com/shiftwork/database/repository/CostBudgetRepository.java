package com.shiftwork.database.repository;

import com.shiftwork.domain.CostModels.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface CostBudgetRepository extends ShiftworkRepository {

	record BudgetCheckResult(boolean hardPaused, boolean warnThresholdReached, boolean hardThresholdReached,
		BigDecimal currentSpendUsd, BigDecimal limitUsd) {}

	AgentCostSummary summarizeAgentCosts(UUID companyId, UUID agentId, Instant from, Instant to, String windowLabel);

	AgentCostSummary summarizeCompanyCosts(UUID companyId, Instant from, Instant to, String windowLabel);

	Optional<BudgetPolicy> findBudget(UUID companyId, BudgetScope scope, UUID scopeId, Instant monthStart);

	BudgetPolicy upsertBudget(UUID companyId, BudgetScope scope, UUID scopeId, BigDecimal monthlyLimitUsd,
		int warnPct, int hardPausePct, Instant monthStart);

	BudgetCheckResult evaluateBudget(UUID companyId, UUID agentId, Instant monthStart);

	boolean autoPauseAgentForBudget(UUID companyId, UUID agentId);
}
