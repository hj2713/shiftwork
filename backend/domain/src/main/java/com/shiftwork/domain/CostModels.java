package com.shiftwork.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class CostModels {

	private CostModels() {}

	public enum CostWindow {
		MTD("MTD"),
		LAST_7D("7D"),
		LAST_30D("30D"),
		YTD("YTD"),
		ALL("ALL"),
		CUSTOM("CUSTOM");

		private final String wire;

		CostWindow(String wire) {
			this.wire = wire;
		}

		public String wire() {
			return wire;
		}

		public static CostWindow fromQuery(String raw) {
			if (raw == null || raw.isBlank()) return MTD;
			String clean = raw.strip().toUpperCase(Locale.ROOT);
			for (CostWindow w : values()) {
				if (w.wire.equals(clean) || w.name().equals(clean)) {
					return w;
				}
			}
			throw new IllegalArgumentException("Unsupported cost window: " + raw);
		}
	}

	public enum BudgetScope { COMPANY, USER, AGENT, DEPARTMENT }

	public record TokenBreakdown(long input, long cached, long output) {}

	public record RunSplit(int apiRuns, int subscriptionRuns, int localByoRuns, int manualRuns) {}

	public record ModelCostBucket(
		ProviderKind provider,
		String modelId,
		BillingModel billingModel,
		int runsCount,
		long totalTokens,
		BigDecimal estimatedCostUsd,
		BigDecimal sharePercent
	) {
		public ModelCostBucket {
			if (billingModel != BillingModel.API_METERED && estimatedCostUsd != null) {
				throw new IllegalArgumentException("estimatedCostUsd must be null unless billingModel is API_METERED");
			}
		}
	}

	public record AgentCostSummary(
		String window,
		BigDecimal totalUsdSpend,
		int ledgerEventCount,
		TokenBreakdown tokenBreakdown,
		RunSplit runSplit,
		List<ModelCostBucket> byModel
	) {}

	public record BudgetPolicy(
		UUID id,
		BudgetScope scope,
		UUID scopeId,
		BigDecimal monthlyLimitUsd,
		int warnPct,
		int hardPausePct,
		BigDecimal currentSpendUsd
	) {}
}
