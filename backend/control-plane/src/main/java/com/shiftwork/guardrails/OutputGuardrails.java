package com.shiftwork.guardrails;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic output guardrails applied to agent replies before persistence or display.
 */
public final class OutputGuardrails {

	private static final String INTERNAL_PREFIX =
		"(?:[A-Za-z]:)?[^\\s)\\]\"'<>]*?(?:workspaces/[0-9a-fA-F-]+/(?:worktrees/[0-9a-fA-F-]+|repo)/)";

	private static final Pattern MARKDOWN_WORKTREE_LINK = Pattern.compile(
		"\\[([^\\]]+)]\\(" + INTERNAL_PREFIX + "([^)\\s]+)\\)"
	);

	private static final Pattern BARE_WORKTREE_PATH = Pattern.compile(
		INTERNAL_PREFIX + "([^\\s)\\]\"'<>]*)"
	);

	private OutputGuardrails() {}

	/**
	 * Strips internal Shiftwork workspace/worktree filesystem prefixes from user-facing text,
	 * preserving only the relative workspace path.
	 */
	public static String sanitizeUserFacingText(String text) {
		if (text == null || text.isEmpty()) {
			return text;
		}
		String result = replaceMarkdownLinks(text);
		result = BARE_WORKTREE_PATH.matcher(result).replaceAll(match -> {
			String rel = match.group(1);
			return (rel == null || rel.isEmpty()) ? "workspace" : Matcher.quoteReplacement(rel);
		});
		return result;
	}

	private static String replaceMarkdownLinks(String input) {
		Matcher matcher = MARKDOWN_WORKTREE_LINK.matcher(input);
		StringBuilder sb = new StringBuilder();
		while (matcher.find()) {
			String label = matcher.group(1).strip();
			String replacement = label.startsWith("`") && label.endsWith("`") ? label : "`" + label + "`";
			matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(sb);
		return sb.toString();
	}
}
