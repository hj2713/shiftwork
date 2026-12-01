package com.shiftwork.document.core;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Shared text-based {@link DocumentHandler} providing UTF-8 decoding, line-ending normalization,
 * and query-relevant excerpt extraction for AI Q&A.
 */
public abstract class AbstractTextDocumentHandler implements DocumentHandler {

	protected static final int DEFAULT_MAX_EXCERPT_CHARS = 8_000;

	@Override
	public ParsedDocument parse(String title, byte[] rawBytes) {
		String decoded = rawBytes == null ? "" : new String(rawBytes, StandardCharsets.UTF_8);
		String normalized = normalizeForStorage(decoded);
		return new ParsedDocument(
			supportedType(),
			TextUtils.defaultIfBlank(title, "Untitled"),
			normalized,
			normalized.length(),
			false
		);
	}

	@Override
	public String extractText(String rawContent) {
		return normalizeLineEndings(NullSafe.orEmpty(rawContent));
	}

	@Override
	public String normalizeForStorage(String rawContent) {
		return normalizeLineEndings(NullSafe.orEmpty(rawContent));
	}

	@Override
	public DocumentContextExcerpt extractContextForQuery(String title, String content, String query, int maxChars) {
		int bound = maxChars > 0 ? maxChars : DEFAULT_MAX_EXCERPT_CHARS;
		String text = extractText(content);
		if (text.length() <= bound) {
			return new DocumentContextExcerpt(title, supportedType(), text, false);
		}
		if (!TextUtils.isBlank(query)) {
			int hit = findRelevantOffset(text, query);
			if (hit >= 0) {
				int start = Math.max(0, hit - (bound / 4));
				int end = Math.min(text.length(), start + bound);
				if (end - start < bound) start = Math.max(0, end - bound);
				return new DocumentContextExcerpt(title, supportedType(), text.substring(start, end), true);
			}
		}
		return new DocumentContextExcerpt(title, supportedType(), TextUtils.truncate(text, bound), true);
	}

	protected static String normalizeLineEndings(String text) {
		return text.replace("\r\n", "\n").replace('\r', '\n');
	}

	private static int findRelevantOffset(String text, String query) {
		String lowerText = text.toLowerCase(Locale.ROOT);
		for (String token : query.toLowerCase(Locale.ROOT).split("\\s+")) {
			if (token.length() < 3) continue;
			int idx = lowerText.indexOf(token);
			if (idx >= 0) return idx;
		}
		return -1;
	}
}
