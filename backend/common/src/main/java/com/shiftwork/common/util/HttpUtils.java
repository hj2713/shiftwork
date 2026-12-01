package com.shiftwork.common.util;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * URL, origin validation, and encoding helpers.
 */
public final class HttpUtils {

	private HttpUtils() {}

	public static String trimTrailingSlashes(String value, String fallback) {
		String raw = TextUtils.defaultIfBlank(value, fallback);
		return raw == null ? "" : raw.replaceAll("/+$", "");
	}

	public static String urlEncodeUtf8(String value) {
		return URLEncoder.encode(NullSafe.orEmpty(value), StandardCharsets.UTF_8);
	}

	public static boolean isLoopbackHost(String host) {
		return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
	}

	/**
	 * Validates that {@code origin} matches {@code configuredOrigin} or is an HTTP loopback origin when unconfigured.
	 */
	public static String sanitizeReturnOrigin(String origin, String configuredOrigin) {
		String fallback = TextUtils.stripToEmpty(configuredOrigin);
		if (TextUtils.isBlank(origin)) return fallback;
		try {
			URI parsed = URI.create(origin.strip());
			if (parsed.getScheme() == null || parsed.getRawAuthority() == null) return fallback;
			String normalized = parsed.getScheme() + "://" + parsed.getRawAuthority();
			if (!fallback.isEmpty() && normalized.equals(fallback)) {
				return normalized;
			}
			boolean loopback = isLoopbackHost(parsed.getHost());
			if (("https".equals(parsed.getScheme()) || ("http".equals(parsed.getScheme()) && loopback))
				&& parsed.getRawUserInfo() == null
				&& parsed.getRawQuery() == null
				&& parsed.getRawFragment() == null
				&& fallback.isEmpty()
				&& loopback) {
				return normalized;
			}
		} catch (IllegalArgumentException ignored) {
			// Fall back to configured origin on malformed input.
		}
		return fallback;
	}
}
