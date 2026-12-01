package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Public workspace status and Git history summary for a company workspace.
 * Never exposes raw server host filesystem paths.
 */
public record CompanyWorkspaceInfo(
	UUID companyId,
	WorkspaceMode mode,
	WorkspaceReadiness readiness,
	String defaultBranch,
	String headCommitSha,
	int commitCount,
	List<CommitSummary> recentCommits,
	int maxConcurrentRuns,
	int activeRunCount,
	int waitingSlotCount,
	String externalRepoFullName,
	Instant initializedAt,
	String lastError
) {
	public CompanyWorkspaceInfo {
		recentCommits = recentCommits == null ? List.of() : List.copyOf(recentCommits);
	}

	public record CommitSummary(
		String sha,
		String shortSha,
		String message,
		String authorName,
		Instant committedAt
	) {}
}
