package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.CostBudgetRepository;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.domain.CostModels.*;
import com.shiftwork.domain.ProviderKind;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresCostBudgetRepository implements CostBudgetRepository {

	private final DSLContext db;

	PostgresCostBudgetRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public AgentCostSummary summarizeAgentCosts(UUID companyId, UUID agentId, Instant from, Instant to, String windowLabel) {
		return summarize(companyId, agentId, from, to, windowLabel);
	}

	@Override
	public AgentCostSummary summarizeCompanyCosts(UUID companyId, Instant from, Instant to, String windowLabel) {
		return summarize(companyId, null, from, to, windowLabel);
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	private AgentCostSummary summarize(UUID companyId, UUID agentId, Instant from, Instant to, String windowLabel) {
		OffsetDateTime fromUtc = utc(from);
		OffsetDateTime toUtc = utc(to);
		var totals = db.fetchSingle("""
			select count(*),
			       coalesce(sum(input_tokens), 0),
			       coalesce(sum(cached_input_tokens), 0),
			       coalesce(sum(output_tokens), 0),
			       count(*) filter (where billing_model = 'API_METERED'),
			       count(*) filter (where billing_model = 'SUBSCRIPTION_ALLOWANCE'),
			       count(*) filter (where billing_model = 'LOCAL_BYO'),
			       count(*) filter (where billing_model = 'MANUAL_UNKNOWN'),
			       sum(estimated_cost_usd) filter (where billing_model = 'API_METERED')
			  from shiftwork_work.ledger_events
			 where company_id = ?
			   and (cast(? as uuid) is null or agent_id = cast(? as uuid))
			   and (cast(? as timestamptz) is null or occurred_at >= cast(? as timestamptz))
			   and (cast(? as timestamptz) is null or occurred_at <= cast(? as timestamptz))
			""", companyId, agentId, agentId, fromUtc, fromUtc, toUtc, toUtc);

		int eventCount = totals.get(0, int.class);
		long inTokens = totals.get(1, long.class);
		long cachedTokens = totals.get(2, long.class);
		long outTokens = totals.get(3, long.class);
		var split = new RunSplit(
			totals.get(4, int.class), totals.get(5, int.class),
			totals.get(6, int.class), totals.get(7, int.class));
		BigDecimal totalSpend = totals.get(8, BigDecimal.class);

		var rows = db.fetch("""
			select provider, coalesce(nullif(model_id, ''), 'unknown') as model_id, billing_model,
			       count(*) as runs_count,
			       coalesce(sum(coalesce(input_tokens, 0) + coalesce(output_tokens, 0)), 0) as total_tokens,
			       sum(estimated_cost_usd) filter (where billing_model = 'API_METERED') as bucket_cost
			  from shiftwork_work.ledger_events
			 where company_id = ?
			   and (cast(? as uuid) is null or agent_id = cast(? as uuid))
			   and (cast(? as timestamptz) is null or occurred_at >= cast(? as timestamptz))
			   and (cast(? as timestamptz) is null or occurred_at <= cast(? as timestamptz))
			 group by provider, coalesce(nullif(model_id, ''), 'unknown'), billing_model
			 order by bucket_cost desc nulls last, total_tokens desc, runs_count desc
			""", companyId, agentId, agentId, fromUtc, fromUtc, toUtc, toUtc);

		List<ModelCostBucket> buckets = new ArrayList<>();
		for (Record r : rows) {
			ProviderKind provider = r.get("provider", ProviderKind.class);
			String modelId = r.get("model_id", String.class);
			BillingModel billing = r.get("billing_model", BillingModel.class);
			int runsCount = r.get("runs_count", int.class);
			long totalTokens = r.get("total_tokens", long.class);
			BigDecimal bucketCost = billing == BillingModel.API_METERED ? r.get("bucket_cost", BigDecimal.class) : null;
			BigDecimal share = null;
			if (bucketCost != null && totalSpend != null && totalSpend.compareTo(BigDecimal.ZERO) > 0) {
				share = bucketCost.multiply(new BigDecimal("100"))
					.divide(totalSpend, 2, RoundingMode.HALF_UP);
			}
			buckets.add(new ModelCostBucket(provider, modelId, billing, runsCount, totalTokens, bucketCost, share));
		}

		return new AgentCostSummary(windowLabel, totalSpend, eventCount,
			new TokenBreakdown(inTokens, cachedTokens, outTokens), split, List.copyOf(buckets));
	}

	@Override
	public Optional<BudgetPolicy> findBudget(UUID companyId, BudgetScope scope, UUID scopeId, Instant monthStart) {
		BigDecimal currentSpend = currentMonthSpend(companyId, scope, scopeId, monthStart);
		return db.fetchOptional("""
			select id, scope_type, scope_id, monthly_limit_usd, warn_pct, hard_pause_pct
			  from shiftwork_work.budgets
			 where company_id = ? and scope_type = ? and scope_id = ?
			""", companyId, scope.name(), scopeId)
			.map(r -> new BudgetPolicy(
				r.get("id", UUID.class),
				r.get("scope_type", BudgetScope.class),
				r.get("scope_id", UUID.class),
				r.get("monthly_limit_usd", BigDecimal.class),
				r.get("warn_pct", int.class),
				r.get("hard_pause_pct", int.class),
				currentSpend));
	}

	@Override
	@Transactional
	public BudgetPolicy upsertBudget(UUID companyId, BudgetScope scope, UUID scopeId, BigDecimal monthlyLimitUsd,
		int warnPct, int hardPausePct, Instant monthStart) {
		var saved = db.fetchSingle("""
			insert into shiftwork_work.budgets(company_id, scope_type, scope_id, monthly_limit_usd, warn_pct, hard_pause_pct)
			values (?, ?, ?, ?, ?, ?)
			on conflict (company_id, scope_type, scope_id)
			do update set monthly_limit_usd = excluded.monthly_limit_usd,
			              warn_pct = excluded.warn_pct,
			              hard_pause_pct = excluded.hard_pause_pct,
			              updated_at = clock_timestamp()
			returning id, scope_type, scope_id, monthly_limit_usd, warn_pct, hard_pause_pct
			""", companyId, scope.name(), scopeId, monthlyLimitUsd, warnPct, hardPausePct);
		BigDecimal currentSpend = currentMonthSpend(companyId, scope, scopeId, monthStart);
		return new BudgetPolicy(
			saved.get("id", UUID.class),
			saved.get("scope_type", BudgetScope.class),
			saved.get("scope_id", UUID.class),
			saved.get("monthly_limit_usd", BigDecimal.class),
			saved.get("warn_pct", int.class),
			saved.get("hard_pause_pct", int.class),
			currentSpend);
	}

	@Override
	public BudgetCheckResult evaluateBudget(UUID companyId, UUID agentId, Instant monthStart) {
		BudgetCheckResult agentResult = checkScope(companyId, BudgetScope.AGENT, agentId, monthStart);
		BudgetCheckResult companyResult = checkScope(companyId, BudgetScope.COMPANY, companyId, monthStart);
		boolean hardPaused = agentResult.hardPaused() || companyResult.hardPaused();
		boolean warn = agentResult.warnThresholdReached() || companyResult.warnThresholdReached();
		boolean hard = agentResult.hardThresholdReached() || companyResult.hardThresholdReached();
		BigDecimal spend = agentResult.limitUsd() != null ? agentResult.currentSpendUsd() : companyResult.currentSpendUsd();
		BigDecimal limit = agentResult.limitUsd() != null ? agentResult.limitUsd() : companyResult.limitUsd();
		return new BudgetCheckResult(hardPaused, warn, hard, spend, limit);
	}

	@Override
	public boolean autoPauseAgentForBudget(UUID companyId, UUID agentId) {
		return db.execute("""
			update shiftwork_agent.agents
			   set status = 'PAUSED', updated_at = clock_timestamp()
			 where company_id = ? and id = ? and status = 'ACTIVE'
			""", companyId, agentId) == 1;
	}

	private BudgetCheckResult checkScope(UUID companyId, BudgetScope scope, UUID scopeId, Instant monthStart) {
		if (scopeId == null) return new BudgetCheckResult(false, false, false, null, null);
		var policyOpt = db.fetchOptional("""
			select monthly_limit_usd, warn_pct, hard_pause_pct
			  from shiftwork_work.budgets
			 where company_id = ? and scope_type = ? and scope_id = ?
			""", companyId, scope.name(), scopeId);
		if (policyOpt.isEmpty()) return new BudgetCheckResult(false, false, false, null, null);
		var policy = policyOpt.get();
		BigDecimal limit = policy.get(0, BigDecimal.class);
		if (limit == null || limit.compareTo(BigDecimal.ZERO) <= 0) {
			return new BudgetCheckResult(false, false, false, null, null);
		}
		int warnPct = policy.get(1, int.class);
		int hardPct = policy.get(2, int.class);
		BigDecimal spend = currentMonthSpend(companyId, scope, scopeId, monthStart);
		BigDecimal effectiveSpend = spend == null ? BigDecimal.ZERO : spend;
		BigDecimal pct = effectiveSpend.multiply(new BigDecimal("100")).divide(limit, 4, RoundingMode.HALF_UP);
		boolean hard = pct.compareTo(BigDecimal.valueOf(hardPct)) >= 0;
		boolean warn = pct.compareTo(BigDecimal.valueOf(warnPct)) >= 0;
		return new BudgetCheckResult(hard, warn, hard, effectiveSpend, limit);
	}

	private BigDecimal currentMonthSpend(UUID companyId, BudgetScope scope, UUID scopeId, Instant monthStart) {
		OffsetDateTime monthUtc = utc(monthStart);
		if (scope == BudgetScope.AGENT) {
			return db.fetchOptional("""
				select sum(estimated_cost_usd)
				  from shiftwork_work.ledger_events
				 where company_id = ? and agent_id = ? and billing_model = 'API_METERED'
				   and occurred_at >= cast(? as timestamptz)
				""", companyId, scopeId, monthUtc).map(r -> r.get(0, BigDecimal.class)).orElse(null);
		}
		return db.fetchOptional("""
			select sum(estimated_cost_usd)
			  from shiftwork_work.ledger_events
			 where company_id = ? and billing_model = 'API_METERED'
			   and occurred_at >= cast(? as timestamptz)
			""", companyId, monthUtc).map(r -> r.get(0, BigDecimal.class)).orElse(null);
	}
}
