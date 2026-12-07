package com.shiftwork.workspace;

import com.shiftwork.domain.CompanyWorkspaceInfo;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.WorkspaceRef;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Boundary for provisioning company Git repositories and isolated per-run {@code git worktree} checkouts.
 */
public interface ExecutionWorkspaceManager {

	record CompanyRepoState(
		UUID companyId,
		String repoRootPath,
		String defaultBranch,
		String headCommitSha,
		int commitCount,
		List<CompanyWorkspaceInfo.CommitSummary> recentCommits,
		boolean initialized,
		Instant initializedAt
	) {}

	record WorktreeReleaseResult(
		UUID runId,
		String runBranch,
		String headCommitSha,
		boolean worktreeRemoved
	) {}

	record RunCommitInfo(
		String sha,
		String shortSha,
		String subject,
		String body,
		String authorName,
		Instant committedAt,
		List<String> taskKeys,
		UUID runId,
		TaskDiffStat diffStat
	) {}

	record RunDiffInspection(
		String baseCommitSha,
		String headCommitSha,
		TaskDiffStat diffStat,
		List<RunCommitInfo> commits,
		String patchText,
		boolean patchTruncated
	) {
		public static RunDiffInspection empty(String baseCommitSha, String headCommitSha) {
			return new RunDiffInspection(baseCommitSha, headCommitSha,
				new TaskDiffStat(0, 0, 0, List.of(), false), List.of(), "", false);
		}
	}

	record MergeBranchResult(
		boolean merged,
		boolean fastForward,
		boolean conflicted,
		String targetBranch,
		String mergeCommitSha,
		String conflictSummary
	) {}

	WorkspaceRef prepare(String projectId, String taskId);

	CompanyRepoState ensureCompanyRepository(UUID companyId, String companyName, String defaultBranch);

	CompanyRepoState inspectCompanyRepository(UUID companyId, String defaultBranch, int recentCommitLimit);

	WorkspaceRef prepareRunWorktree(UUID companyId, String companyName, UUID runId, String baseBranch);

	WorktreeReleaseResult releaseRunWorktree(UUID companyId, UUID runId, boolean preserveBranch, boolean removeWorktreeDirectory);

	int pruneStaleWorktrees(UUID companyId, Set<UUID> activeRunIds, Set<UUID> retainedWorktreeRunIds);

	byte[] createBranchBundle(UUID companyId, String companyName, String branch);

	default String importRunBundle(UUID companyId, String companyName, UUID runId, String defaultBranch,
		String runBranch, byte[] bundleBytes) {
		throw new UnsupportedOperationException("Bundle import is not supported by this workspace manager");
	}

	default RunDiffInspection inspectBranchDiff(UUID companyId, String baseRef, String headRef,
		boolean includePatch, int maxFiles, int maxPatchBytes) {
		return RunDiffInspection.empty(baseRef, headRef);
	}

	default MergeBranchResult mergeRunBranch(UUID companyId, UUID runId, String sourceBranch,
		String targetBranch, String commitMessage, String taskKey) {
		throw new UnsupportedOperationException("Branch merge is not supported by this workspace manager");
	}

	default byte[] readRunFile(UUID companyId, UUID runId, String refOrBranch, String relativePath) {
		return null;
	}

	default String writeCompanyFile(UUID companyId, String companyName, String defaultBranch,
		String relativePath, String content, String commitMessage) {
		throw new UnsupportedOperationException("Company file writing is not supported by this workspace manager");
	}

	default String writeWorktreeSnapshot(UUID companyId, UUID runId) {
		throw new UnsupportedOperationException("Worktree snapshot is not supported by this workspace manager");
	}

	default void restoreWorktreeSnapshot(UUID companyId, UUID runId, String treeSha) {
		throw new UnsupportedOperationException("Worktree snapshot restore is not supported by this workspace manager");
	}
}
