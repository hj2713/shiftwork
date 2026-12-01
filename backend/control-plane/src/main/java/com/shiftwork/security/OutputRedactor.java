package com.shiftwork.security;

import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public final class OutputRedactor {

	private static final Pattern SECRET = Pattern.compile(
		"(?i:(?:authorization[ \\t]*:[ \\t]*)?bearer[ \\t]+|x-api-key[ \\t]*:[ \\t]*)[^\\s\\x22',;<>]+"
			+ "|(?:sk-|swr_|swp_|oaiapp_)[A-Za-z0-9_-]{16,}|AIza[A-Za-z0-9_-]{25,}");

	private static final String[] TOKEN_PREFIXES = {"sk-", "swr_", "swp_", "oaiapp_", "AIza"};
	private static final int MAX_HELD_SECRET_CHARS = 4096;

	public String redact(String text) {
		return text == null ? null : SECRET.matcher(text).replaceAll("[REDACTED_SECRET]");
	}

	/** Creates a stateful streaming scrubber that holds back potential split secret boundaries across chunks. */
	public StreamRedactor newStreamRedactor() {
		return new StreamRedactor();
	}

	/**
	 * Thread-safe incremental scrubber for live token/chunk streams. Buffers incomplete secret prefixes
	 * or header-token tails across chunk boundaries so partial secrets (e.g. {@code sk-} followed by the
	 * remainder in a later chunk) are never published before redaction.
	 */
	public final class StreamRedactor {
		private final StringBuilder pending = new StringBuilder();
		private boolean consumingHeaderOverflow;
		private boolean consumingTokenOverflow;

		public synchronized String process(String chunk) {
			if (chunk == null || chunk.isEmpty()) {
				return "";
			}
			int index = 0;
			if (consumingTokenOverflow) {
				while (index < chunk.length() && isTokenChar(chunk.charAt(index))) {
					index++;
				}
				if (index < chunk.length()) {
					consumingTokenOverflow = false;
				}
			} else if (consumingHeaderOverflow) {
				while (index < chunk.length() && !isHeaderValueDelimiter(chunk.charAt(index))) {
					index++;
				}
				if (index < chunk.length()) {
					consumingHeaderOverflow = false;
				}
			}
			if (index < chunk.length()) {
				pending.append(chunk, index, chunk.length());
			}
			if (pending.isEmpty()) {
				return "";
			}
			int safeEnd = findSafeFlushEnd(pending);
			if (safeEnd == 0 && pending.length() > MAX_HELD_SECRET_CHARS) {
				String tail = pending.toString();
				String lower = tail.toLowerCase(Locale.ROOT);
				if (startsWithTokenPrefix(tail)) {
					pending.setLength(0);
					consumingTokenOverflow = true;
					return "[REDACTED_SECRET]";
				}
				if (couldExtendHeaderSecret(lower)) {
					pending.setLength(0);
					consumingHeaderOverflow = true;
					return "[REDACTED_SECRET]";
				}
				safeEnd = pending.length() - 64;
			}
			if (safeEnd <= 0) {
				return "";
			}
			String safeSlice = pending.substring(0, safeEnd);
			pending.delete(0, safeEnd);
			return redact(safeSlice);
		}

		public synchronized String flush() {
			consumingTokenOverflow = false;
			consumingHeaderOverflow = false;
			if (pending.isEmpty()) {
				return "";
			}
			String out = redact(pending.toString());
			pending.setLength(0);
			return out;
		}
	}

	private static int findSafeFlushEnd(StringBuilder buf) {
		int n = buf.length();
		int lastNl = -1;
		for (int i = n - 1; i >= 0; i--) {
			char ch = buf.charAt(i);
			if (ch == '\n' || ch == '\r') {
				lastNl = i;
				break;
			}
		}
		if (lastNl == n - 1) {
			return n;
		}
		int lineStart = lastNl + 1;
		for (int k = lineStart; k < n; k++) {
			if (couldStartOrExtendSecret(buf, k, n)) {
				return k;
			}
		}
		return n;
	}

	private static boolean couldStartOrExtendSecret(StringBuilder buf, int start, int end) {
		char first = buf.charAt(start);
		String tail = buf.substring(start, end);
		for (String prefix : TOKEN_PREFIXES) {
			if (first == prefix.charAt(0) && couldExtendTokenPrefix(tail, prefix)) {
				return true;
			}
		}
		char lowerFirst = Character.toLowerCase(first);
		if (lowerFirst == 'a' || lowerFirst == 'b' || lowerFirst == 'x') {
			return couldExtendHeaderSecret(tail.toLowerCase(Locale.ROOT));
		}
		return false;
	}

	private static boolean couldExtendTokenPrefix(String tail, String prefix) {
		if (tail.length() < prefix.length()) {
			return prefix.startsWith(tail);
		}
		if (!tail.startsWith(prefix)) {
			return false;
		}
		for (int i = prefix.length(); i < tail.length(); i++) {
			if (!isTokenChar(tail.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean startsWithTokenPrefix(String text) {
		for (String prefix : TOKEN_PREFIXES) {
			if (text.startsWith(prefix)) {
				return true;
			}
		}
		return false;
	}

	private static boolean couldExtendHeaderSecret(String lowerTail) {
		if (lowerTail.startsWith("b")) {
			return matchesBearerAndValue(lowerTail, 0);
		}
		if (lowerTail.startsWith("a")) {
			int[] pos = {0};
			KeywordState auth = matchKeywordPrefix(lowerTail, pos, "authorization");
			if (auth == KeywordState.NO_MATCH) return false;
			if (auth == KeywordState.PARTIAL) return true;
			pos[0] = skipHorizontalWs(lowerTail, pos[0]);
			if (pos[0] == lowerTail.length()) return true;
			if (lowerTail.charAt(pos[0]) != ':') return false;
			pos[0] = skipHorizontalWs(lowerTail, pos[0] + 1);
			if (pos[0] == lowerTail.length()) return true;
			return matchesBearerAndValue(lowerTail, pos[0]);
		}
		if (lowerTail.startsWith("x")) {
			int[] pos = {0};
			KeywordState key = matchKeywordPrefix(lowerTail, pos, "x-api-key");
			if (key == KeywordState.NO_MATCH) return false;
			if (key == KeywordState.PARTIAL) return true;
			pos[0] = skipHorizontalWs(lowerTail, pos[0]);
			if (pos[0] == lowerTail.length()) return true;
			if (lowerTail.charAt(pos[0]) != ':') return false;
			pos[0] = skipHorizontalWs(lowerTail, pos[0] + 1);
			if (pos[0] == lowerTail.length()) return true;
			return hasNoHeaderDelimiters(lowerTail, pos[0]);
		}
		return false;
	}

	private static boolean matchesBearerAndValue(String lower, int start) {
		int[] pos = {start};
		KeywordState bearer = matchKeywordPrefix(lower, pos, "bearer");
		if (bearer == KeywordState.NO_MATCH) return false;
		if (bearer == KeywordState.PARTIAL) return true;
		if (pos[0] == lower.length()) return true;
		int afterWs = skipHorizontalWs(lower, pos[0]);
		if (afterWs == pos[0]) return false;
		if (afterWs == lower.length()) return true;
		return hasNoHeaderDelimiters(lower, afterWs);
	}

	private enum KeywordState { NO_MATCH, PARTIAL, COMPLETE }

	private static KeywordState matchKeywordPrefix(String s, int[] pos, String keyword) {
		int start = pos[0];
		int remaining = s.length() - start;
		if (remaining < keyword.length()) {
			return keyword.startsWith(s.substring(start)) ? KeywordState.PARTIAL : KeywordState.NO_MATCH;
		}
		if (s.startsWith(keyword, start)) {
			pos[0] = start + keyword.length();
			return KeywordState.COMPLETE;
		}
		return KeywordState.NO_MATCH;
	}

	private static int skipHorizontalWs(String s, int pos) {
		while (pos < s.length() && (s.charAt(pos) == ' ' || s.charAt(pos) == '\t')) {
			pos++;
		}
		return pos;
	}

	private static boolean hasNoHeaderDelimiters(String s, int pos) {
		for (int i = pos; i < s.length(); i++) {
			if (isHeaderValueDelimiter(s.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isTokenChar(char ch) {
		return (ch >= 'A' && ch <= 'Z')
			|| (ch >= 'a' && ch <= 'z')
			|| (ch >= '0' && ch <= '9')
			|| ch == '_' || ch == '-';
	}

	private static boolean isHeaderValueDelimiter(char ch) {
		return Character.isWhitespace(ch)
			|| ch == '"' || ch == '\'' || ch == ',' || ch == ';' || ch == '<' || ch == '>';
	}
}
