package com.shiftwork.domain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standardizes and parses Shiftwork Git commit trailers ({@code Shiftwork-Task: SW-42},
 * {@code Shiftwork-Run: <uuid>}) as well as task keys referenced in commit messages and branch names.
 */
public final class GitTaskTrailerParser {

	private static final Pattern TRAILER_TASK = Pattern.compile("(?im)^\\s*Shiftwork-Task\\s*:\\s*([A-Z][A-Z0-9]{1,15}-\\d+)\\s*$");
	private static final Pattern TRAILER_RUN = Pattern.compile("(?im)^\\s*Shiftwork-Run\\s*:\\s*([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})\\s*$");
	private static final Pattern INLINE_KEY = Pattern.compile("\\b([A-Z][A-Z0-9]{1,15}-\\d+)\\b");

	private GitTaskTrailerParser() {}

	public static List<String> extractTaskKeys(String commitMessage, String branchName) {
		Set<String> keys = new LinkedHashSet<>();
		if (commitMessage != null) {
			Matcher trailerMatcher = TRAILER_TASK.matcher(commitMessage);
			while (trailerMatcher.find()) {
				keys.add(trailerMatcher.group(1).toUpperCase(Locale.ROOT));
			}
			Matcher inlineMatcher = INLINE_KEY.matcher(commitMessage);
			while (inlineMatcher.find()) {
				keys.add(inlineMatcher.group(1).toUpperCase(Locale.ROOT));
			}
		}
		if (branchName != null) {
			Matcher branchMatcher = INLINE_KEY.matcher(branchName.toUpperCase(Locale.ROOT));
			while (branchMatcher.find()) {
				keys.add(branchMatcher.group(1).toUpperCase(Locale.ROOT));
			}
		}
		return new ArrayList<>(keys);
	}

	public static Optional<UUID> extractRunId(String commitMessage) {
		if (commitMessage == null) return Optional.empty();
		Matcher matcher = TRAILER_RUN.matcher(commitMessage);
		if (!matcher.find()) return Optional.empty();
		try {
			return Optional.of(UUID.fromString(matcher.group(1)));
		} catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
	}

	public static String appendTrailers(String message, String taskKey, UUID runId) {
		String base = message == null ? "" : message.stripTrailing();
		List<String> trailers = new ArrayList<>();
		if (taskKey != null && !taskKey.isBlank() && !TRAILER_TASK.matcher(base).find()) {
			trailers.add("Shiftwork-Task: " + taskKey.strip().toUpperCase(Locale.ROOT));
		}
		if (runId != null && !TRAILER_RUN.matcher(base).find()) {
			trailers.add("Shiftwork-Run: " + runId);
		}
		if (trailers.isEmpty()) return base;
		if (base.isEmpty()) return String.join("\n", trailers);
		return base + "\n\n" + String.join("\n", trailers);
	}
}
