package com.shiftwork.domain;

import com.shiftwork.common.util.TextUtils;
import java.util.Locale;

/**
 * Supported document formats for parsing, normalization, and agent context extraction.
 */
public enum DocumentType {
	MARKDOWN("text/markdown", ".md"),
	PLAIN_TEXT("text/plain", ".txt"),
	JSON("application/json", ".json"),
	UNKNOWN("application/octet-stream", "");

	private final String mimeType;
	private final String defaultExtension;

	DocumentType(String mimeType, String defaultExtension) {
		this.mimeType = mimeType;
		this.defaultExtension = defaultExtension;
	}

	public String mimeType() { return mimeType; }

	public String defaultExtension() { return defaultExtension; }

	public static DocumentType detect(String filenameOrTitle, String contentType) {
		if (!TextUtils.isBlank(contentType)) {
			String ct = contentType.toLowerCase(Locale.ROOT);
			if (ct.contains("markdown")) return MARKDOWN;
			if (ct.contains("json")) return JSON;
			if (ct.startsWith("text/plain")) return PLAIN_TEXT;
		}
		String name = TextUtils.stripToEmpty(filenameOrTitle).toLowerCase(Locale.ROOT);
		if (name.endsWith(".md") || name.endsWith(".markdown")) return MARKDOWN;
		if (name.endsWith(".json")) return JSON;
		if (name.endsWith(".txt")) return PLAIN_TEXT;
		return MARKDOWN;
	}
}
