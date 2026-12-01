package com.shiftwork.adapter.core;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.common.util.TimeUtils;
import com.shiftwork.domain.NormalizedServiceError;
import com.shiftwork.domain.RunFailureKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extracts concise, one-line Shiftwork error summaries from verbose upstream JSON/HTML provider error responses.
 */
public final class ProviderErrorNormalizer {

	private ProviderErrorNormalizer() {}

	public static NormalizedServiceError normalizeHttpError(
		String serviceName,
		int httpStatus,
		String retryAfterHeader,
		String responseBody,
		JsonMapper json
	) {
		Long retrySec = TimeUtils.parseRetryAfterOrNull(retryAfterHeader, 604_800L);
		String extracted = extractMessage(responseBody, json);

		if (httpStatus == 401) {
			return new NormalizedServiceError(serviceName, RunFailureKind.AUTH_EXPIRED,
				TextUtils.defaultIfBlank(extracted, "Credentials expired or rejected by " + serviceName + "."),
				"HTTP_401", false, null);
		}
		if (httpStatus == 403) {
			boolean adminBlocked = NullSafe.orEmpty(responseBody).contains("disabled_by_admin");
			RunFailureKind kind = adminBlocked ? RunFailureKind.POLICY_OR_TIER_BLOCKED : RunFailureKind.AUTH_EXPIRED;
			String msg = adminBlocked
				? "Access is disabled by workspace administrator policy."
				: TextUtils.defaultIfBlank(extracted, "Access forbidden by " + serviceName + ".");
			return new NormalizedServiceError(serviceName, kind, msg, "HTTP_403", false, null);
		}
		if (httpStatus == 429) {
			return new NormalizedServiceError(serviceName, RunFailureKind.RATE_LIMITED_WINDOW,
				TextUtils.defaultIfBlank(extracted, serviceName + " rate limit reached."),
				"HTTP_429", true, retrySec != null ? retrySec : 60L);
		}
		if (httpStatus == 400 && NullSafe.orEmpty(responseBody).toLowerCase().contains("context")) {
			return new NormalizedServiceError(serviceName, RunFailureKind.CONTEXT_TOO_LONG,
				"Prompt exceeded the model context window.", "CONTEXT_TOO_LONG", false, null);
		}
		if (httpStatus >= 500 || httpStatus == 408) {
			return new NormalizedServiceError(serviceName, RunFailureKind.RETRYABLE_TRANSIENT,
				serviceName + " temporarily unavailable (HTTP " + httpStatus + ").",
				"HTTP_" + httpStatus, true, retrySec);
		}
		String fallback = TextUtils.defaultIfBlank(extracted, serviceName + " request failed (HTTP " + httpStatus + ").");
		return new NormalizedServiceError(serviceName, RunFailureKind.UNKNOWN, fallback, "HTTP_" + httpStatus, false, null);
	}

	public static String extractMessage(String body, JsonMapper json) {
		if (TextUtils.isBlank(body)) return "";
		String trimmed = body.strip();
		if (json != null && trimmed.startsWith("{")) {
			try {
				JsonNode root = json.readTree(trimmed);
				String msg = root.path("error").path("message").asString("");
				if (!msg.isBlank()) return TextUtils.truncate(TextUtils.singleLine(msg), 260);
				String topMsg = root.path("message").asString("");
				if (!topMsg.isBlank()) return TextUtils.truncate(TextUtils.singleLine(topMsg), 260);
				String detail = root.path("detail").asString("");
				if (!detail.isBlank()) return TextUtils.truncate(TextUtils.singleLine(detail), 260);
			} catch (RuntimeException ignored) {
				// Fall back to sanitized plain text below.
			}
		}
		return TextUtils.truncate(TextUtils.singleLine(trimmed), 260);
	}
}
