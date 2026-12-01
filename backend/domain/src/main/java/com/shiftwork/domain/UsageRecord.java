package com.shiftwork.domain;

import java.math.BigDecimal;
import java.util.UUID;

public record UsageRecord(
	UUID runId,
	int sequence,
	String ledgerEventKey,   // Canonical: runId + ":" + sequence
	BillingModel billingModel,
	ProviderKind provider,
	String modelId,          // Nullable; maps to "unknown" in aggregations when null
	Long inputTokens,        // Nullable when adapter does not report tokens
	Long cachedInputTokens,  // Nullable
	Long outputTokens,       // Nullable
	BigDecimal estimatedCostUsd // STRICTLY NULL for SUBSCRIPTION_ALLOWANCE, LOCAL_BYO, MANUAL_UNKNOWN
) {
	public UsageRecord {
		if (billingModel != BillingModel.API_METERED && estimatedCostUsd != null) {
			throw new IllegalArgumentException(
				"estimatedCostUsd must be null unless billingModel is API_METERED");
		}
	}
}
