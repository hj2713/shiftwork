package com.shiftwork.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/**
 * Pure metered-cost calculator enforcing the invariant that non-metered billing modes
 * ({@code SUBSCRIPTION_ALLOWANCE}, {@code LOCAL_BYO}, {@code MANUAL_UNKNOWN}) always produce {@code null} cost.
 */
public final class MeteredCostCalculator {

	private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");

	private MeteredCostCalculator() {}

	public static BigDecimal estimateUsd(
		BillingModel billingModel,
		ProviderKind provider,
		String modelId,
		Long inputTokens,
		Long cachedInputTokens,
		Long outputTokens
	) {
		if (billingModel != BillingModel.API_METERED) {
			return null;
		}
		if (inputTokens == null && cachedInputTokens == null && outputTokens == null) {
			return null;
		}
		Rates rates = ratesFor(provider, modelId);
		long totalInput = inputTokens == null ? 0L : Math.max(0L, inputTokens);
		long cached = cachedInputTokens == null ? 0L : Math.min(totalInput, Math.max(0L, cachedInputTokens));
		long uncached = Math.max(0L, totalInput - cached);
		long output = outputTokens == null ? 0L : Math.max(0L, outputTokens);

		BigDecimal cost = BigDecimal.valueOf(uncached).multiply(rates.inputPerMillion)
			.add(BigDecimal.valueOf(cached).multiply(rates.cachedPerMillion))
			.add(BigDecimal.valueOf(output).multiply(rates.outputPerMillion))
			.divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
		return cost;
	}

	private record Rates(BigDecimal inputPerMillion, BigDecimal cachedPerMillion, BigDecimal outputPerMillion) {}

	private static Rates ratesFor(ProviderKind provider, String modelId) {
		String model = modelId == null ? "" : modelId.toLowerCase(Locale.ROOT);
		if (provider == ProviderKind.OPENAI) {
			if (model.contains("nano")) return rates("0.10", "0.025", "0.40");
			if (model.contains("mini")) return rates("0.40", "0.10", "1.60");
			if (model.contains("o3") || model.contains("gpt-5")) return rates("2.00", "0.50", "8.00");
			return rates("2.00", "0.50", "8.00");
		}
		if (provider == ProviderKind.ANTHROPIC) {
			if (model.contains("haiku")) return rates("0.80", "0.08", "4.00");
			if (model.contains("opus")) return rates("15.00", "1.50", "75.00");
			return rates("3.00", "0.30", "15.00");
		}
		if (provider == ProviderKind.GEMINI) {
			if (model.contains("pro")) return rates("1.25", "0.3125", "10.00");
			return rates("0.15", "0.0375", "0.60");
		}
		return rates("1.00", "0.25", "4.00");
	}

	private static Rates rates(String in, String cached, String out) {
		return new Rates(new BigDecimal(in), new BigDecimal(cached), new BigDecimal(out));
	}
}
