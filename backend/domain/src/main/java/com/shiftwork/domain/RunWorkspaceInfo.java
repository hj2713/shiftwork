package com.shiftwork.domain;

import java.time.Instant;

/**
 * Safe per-run worktree and branch metadata exposed on {@link TaskRun}.
 */
public record RunWorkspaceInfo(
	RunWorkspaceState state,
	WorkspaceMode mode,
	String baseBranch,
	String baseCommitSha,
	String runBranch,
	String headCommitSha,
	Instant slotAcquiredAt,
	Instant cleanedAt
) {}
