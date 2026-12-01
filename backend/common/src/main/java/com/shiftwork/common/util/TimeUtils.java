package com.shiftwork.common.util;

import java.time.Instant;

/**
 * Time, duration, and HTTP header timing helpers.
 */
public final class TimeUtils {

	private TimeUtils() {}

	public static int clampTimeoutSeconds(int requested, int defaultSeconds, int maxSeconds) {
		return requested > 0 ? Math.min(maxSeconds, requested) : defaultSeconds;
	}

	public static long parseRetryAfterSeconds(String headerValue, long defaultSeconds, long maxSeconds) {
		if (TextUtils.isBlank(headerValue)) return defaultSeconds;
		try {
			long parsed = Long.parseLong(headerValue.strip());
			return Math.max(1L, Math.min(parsed, maxSeconds));
		} catch (NumberFormatException ex) {
			return defaultSeconds;
		}
	}

	public static Long parseRetryAfterOrNull(String headerValue, long maxSeconds) {
		if (TextUtils.isBlank(headerValue)) return null;
		String clean = headerValue.strip();
		if (!clean.matches("[0-9]{1,7}")) return null;
		long parsed = Long.parseLong(clean);
		return Math.max(1L, Math.min(parsed, maxSeconds));
	}

	public static Instant parseInstantOrDefault(String text, Instant fallback) {
		if (TextUtils.isBlank(text)) return fallback;
		try {
			return Instant.parse(text.strip());
		} catch (RuntimeException ex) {
			return fallback;
		}
	}
}
