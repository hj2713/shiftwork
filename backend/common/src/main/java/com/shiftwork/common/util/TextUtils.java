package com.shiftwork.common.util;

import java.util.Arrays;
import java.util.Locale;

/**
 * Null-safe text normalization, truncation, and slug helpers.
 */
public final class TextUtils {

	private TextUtils() {}

	public static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public static String stripToEmpty(String value) {
		return value == null ? "" : value.strip();
	}

	public static String stripToNull(String value) {
		if (value == null) return null;
		String stripped = value.strip();
		return stripped.isEmpty() ? null : stripped;
	}

	public static String defaultIfBlank(String value, String fallback) {
		return isBlank(value) ? fallback : value.strip();
	}

	public static String truncate(String value, int maxChars) {
		if (value == null || maxChars <= 0) return "";
		return value.length() <= maxChars ? value : value.substring(0, maxChars);
	}

	public static String truncateWithEllipsis(String value, int maxChars) {
		if (value == null || maxChars <= 0) return "";
		if (value.length() <= maxChars) return value;
		if (maxChars <= 3) return value.substring(0, maxChars);
		return value.substring(0, maxChars - 3) + "...";
	}

	public static String singleLine(String value) {
		if (isBlank(value)) return "";
		return value.replaceAll("\\s+", " ").strip();
	}

	public static String slugify(String value) {
		if (value == null) return "";
		return value.toLowerCase(Locale.ROOT)
			.replaceAll("[^a-z0-9]+", "-")
			.replaceAll("^-+|-+$", "");
	}

	public static boolean hasNullByte(String value) {
		return value != null && value.indexOf('\0') >= 0;
	}

	public static String joinNonBlank(String separator, String... parts) {
		if (parts == null || parts.length == 0) return "";
		String sep = separator == null ? "" : separator;
		return Arrays.stream(parts)
			.filter(p -> p != null && !p.isBlank())
			.map(String::strip)
			.reduce((a, b) -> a + sep + b)
			.orElse("");
	}
}
