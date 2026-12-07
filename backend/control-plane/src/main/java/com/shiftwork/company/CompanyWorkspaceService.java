package com.shiftwork.company;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.company.CompanyAccessAuthorizer;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.CompanyWorkspaceRepository;
import com.shiftwork.database.repository.CompanyWorkspaceRepository.CompanyWorkspaceRecord;
import com.shiftwork.domain.CompanyWorkspaceInfo;
import com.shiftwork.domain.RunnerProtocol;
import com.shiftwork.domain.WorkspaceMode;
import com.shiftwork.domain.WorkspaceReadiness;
import com.shiftwork.domain.WorkspaceRef;
import com.shiftwork.workspace.ExecutionWorkspaceManager;
import com.shiftwork.workspace.GitExecutionWorkspaceManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Manages Shiftwork company Git workspaces, lazy initialization for legacy companies,
 * ephemeral per-run worktree provisioning, and crash/TTL worktree pruning.
 */
@Service
public class CompanyWorkspaceService {

	private static final Logger LOG = LoggerFactory.getLogger(CompanyWorkspaceService.class);

	private final CompanyWorkspaceRepository workspaces;
	private final CompanyAccessAuthorizer authorizer;
	private final ExecutionWorkspaceManager workspaceManager;
	private final AuditService audit;
	private final int failedRetentionHours;

	@Autowired
	public CompanyWorkspaceService(
		CompanyWorkspaceRepository workspaces,
		CompanyAccessAuthorizer authorizer,
		ExecutionWorkspaceManager workspaceManager,
		AuditService audit,
		@Value("${shiftwork.workspace.failed-retention-hours:24}") int failedRetentionHours
	) {
		this.workspaces = workspaces;
		this.authorizer = authorizer;
		this.workspaceManager = workspaceManager;
		this.audit = audit;
		this.failedRetentionHours = Math.max(0, failedRetentionHours);
	}

	public CompanyWorkspaceInfo getForOwner(AuthenticatedUser user, UUID companyId) {
		authorizer.requireCompanyAccess(user, companyId);
		return ensureInitializedAndInspect(companyId, null);
	}

	public CompanyWorkspaceInfo updateForOwner(AuthenticatedUser user, UUID companyId,
		Integer maxConcurrentRuns, String defaultBranch) {
		UUID ownerId = authorizer.requireCompanyAccess(user, companyId);
		ensureWorkspaceRow(companyId);
		String cleanBranch = TextUtils.stripToNull(defaultBranch);
		if (cleanBranch != null && (cleanBranch.contains("..") || cleanBranch.startsWith("-")
			|| !cleanBranch.matches("[A-Za-z0-9._/-]{1,120}"))) {
			throw ApiException.invalid("INVALID_BRANCH_NAME", "Default branch must be a valid Git branch name.");
		}
		workspaces.updateSettings(companyId, maxConcurrentRuns, cleanBranch)
			.orElseThrow(ApiException::notFound);
		if (cleanBranch != null) {
			CompanyWorkspaceRecord rec = ensureWorkspaceRow(companyId);
			workspaceManager.ensureCompanyRepository(companyId, rec.companyName(), cleanBranch);
		}
		audit.record(companyId, null, null, ownerId, "workspace.updated", "WORKSPACE", companyId,
			"Updated company workspace settings");
		return ensureInitializedAndInspect(companyId, null);
	}

	public String importRunnerRunBundle(UUID companyId, UUID runId, byte[] bundleBytes) {
		CompanyWorkspaceRecord rec = ensureWorkspaceRow(companyId);
		String branch = "shiftwork/run/" + runId;
		String base = TextUtils.defaultIfBlank(rec.defaultBranch(), "main");
		String headSha = workspaceManager.importRunBundle(companyId, rec.companyName(), runId, base, branch, bundleBytes);
		ensureInitializedAndInspect(companyId, rec.companyName());
		return headSha;
	}

	public int pruneForOwner(AuthenticatedUser user, UUID companyId) {
		UUID ownerId = authorizer.requireCompanyAccess(user, companyId);
		int pruned = pruneCompanyWorktrees(companyId);
		audit.record(companyId, null, null, ownerId, "workspace.pruned", "WORKSPACE", companyId,
			"Pruned " + pruned + " stale worktrees");
		return pruned;
	}

	public CompanyWorkspace.WorkspaceStatus ensureInitializedStatus(UUID companyId, String companyName) {
		try {
			CompanyWorkspaceInfo info = ensureInitializedAndInspect(companyId, companyName);
			return new CompanyWorkspace.WorkspaceStatus(
				info.mode(), info.readiness(), info.defaultBranch(), info.headCommitSha(),
				info.commitCount(), info.maxConcurrentRuns(), info.activeRunCount(), info.waitingSlotCount()
			);
		} catch (RuntimeException ex) {
			LOG.warn("Could not inspect workspace for company {}: {}", companyId, ex.getMessage());
			return null;
		}
	}

	public void ensureInitializedBestEffort(UUID companyId, String companyName) {
		try {
			ensureInitializedAndInspect(companyId, companyName);
		} catch (RuntimeException ex) {
			LOG.warn("Best-effort workspace initialization failed for company {}: {}", companyId, ex.getMessage());
		}
	}

	public CompanyWorkspaceInfo ensureInitializedAndInspect(UUID companyId, String fallbackName) {
		CompanyWorkspaceRecord record = ensureWorkspaceRow(companyId);
		String companyName = TextUtils.defaultIfBlank(record.companyName(), fallbackName);
		String branch = TextUtils.defaultIfBlank(record.defaultBranch(), "main");
		ExecutionWorkspaceManager.CompanyRepoState state;
		try {
			state = workspaceManager.inspectCompanyRepository(companyId, branch, 10);
			if (!state.initialized() || record.readiness() != WorkspaceReadiness.READY) {
				state = workspaceManager.ensureCompanyRepository(companyId, companyName, branch);
				workspaces.markReady(companyId, state.defaultBranch(), state.headCommitSha(),
					state.initializedAt() == null ? Instant.now() : state.initializedAt());
				record = workspaces.findByCompanyId(companyId).orElse(record);
			}
		} catch (RuntimeException ex) {
			String summary = TextUtils.truncate(TextUtils.defaultIfBlank(ex.getMessage(), "Workspace initialization failed"), 480);
			workspaces.markError(companyId, summary);
			record = workspaces.findByCompanyId(companyId).orElse(record);
			var counts = workspaces.countRunWorkspaceStates(companyId);
			return new CompanyWorkspaceInfo(
				companyId, record.mode(), WorkspaceReadiness.ERROR, branch, record.headCommitSha(),
				0, List.of(), record.maxConcurrentRuns(), counts.activeRunCount(), counts.waitingSlotCount(),
				record.externalRepoFullName(), record.initializedAt(), summary
			);
		}
		var counts = workspaces.countRunWorkspaceStates(companyId);
		return new CompanyWorkspaceInfo(
			companyId,
			record.mode(),
			WorkspaceReadiness.READY,
			state.defaultBranch(),
			state.headCommitSha(),
			state.commitCount(),
			state.recentCommits(),
			record.maxConcurrentRuns(),
			counts.activeRunCount(),
			counts.waitingSlotCount(),
			record.externalRepoFullName(),
			record.initializedAt() != null ? record.initializedAt() : state.initializedAt(),
			null
		);
	}

	public WorkspaceRef prepareRunWorktree(UUID companyId, UUID runId) {
		CompanyWorkspaceRecord record = ensureWorkspaceRow(companyId);
		String branch = TextUtils.defaultIfBlank(record.defaultBranch(), "main");
		WorkspaceRef ref = workspaceManager.prepareRunWorktree(companyId, record.companyName(), runId, branch);
		workspaces.markReady(companyId, branch, ref.baseCommitSha(), Instant.now());
		return ref;
	}

	public RunnerProtocol.WorkspaceContext ensureRunnerContext(UUID companyId, UUID runId) {
		CompanyWorkspaceInfo info = ensureInitializedAndInspect(companyId, null);
		return new RunnerProtocol.WorkspaceContext(
			info.mode().name(),
			info.defaultBranch(),
			info.headCommitSha(),
			GitExecutionWorkspaceManager.runBranchName(runId),
			runId.toString()
		);
	}

	public byte[] createRunnerBundle(UUID companyId) {
		CompanyWorkspaceRecord record = ensureWorkspaceRow(companyId);
		String branch = TextUtils.defaultIfBlank(record.defaultBranch(), "main");
		byte[] bundle = workspaceManager.createBranchBundle(companyId, record.companyName(), branch);
		var state = workspaceManager.inspectCompanyRepository(companyId, branch, 1);
		if (state.initialized()) {
			workspaces.markReady(companyId, branch, state.headCommitSha(),
				state.initializedAt() == null ? Instant.now() : state.initializedAt());
		}
		return bundle;
	}

	public ExecutionWorkspaceManager.WorktreeReleaseResult releaseRunWorktree(
		UUID companyId, UUID runId, boolean preserveBranch, boolean removeWorktreeDirectory) {
		return workspaceManager.releaseRunWorktree(companyId, runId, preserveBranch, removeWorktreeDirectory);
	}

	public ExecutionWorkspaceManager.RunDiffInspection inspectBranchDiff(
		UUID companyId, String baseRef, String headRef, boolean includePatch) {
		CompanyWorkspaceRecord record = ensureWorkspaceRow(companyId);
		String effectiveBase = TextUtils.defaultIfBlank(baseRef, TextUtils.defaultIfBlank(record.defaultBranch(), "main"));
		return workspaceManager.inspectBranchDiff(companyId, effectiveBase, headRef, includePatch, 50, 65536);
	}

	public ExecutionWorkspaceManager.MergeBranchResult mergeRunBranch(
		UUID companyId, UUID runId, String sourceBranch, String targetBranch, String commitMessage, String taskKey) {
		CompanyWorkspaceRecord record = ensureWorkspaceRow(companyId);
		String effectiveTarget = TextUtils.defaultIfBlank(targetBranch, TextUtils.defaultIfBlank(record.defaultBranch(), "main"));
		var result = workspaceManager.mergeRunBranch(companyId, runId, sourceBranch, effectiveTarget, commitMessage, taskKey);
		if (result.merged() && !TextUtils.isBlank(result.mergeCommitSha())) {
			workspaces.markReady(companyId, effectiveTarget, result.mergeCommitSha(),
				record.initializedAt() == null ? Instant.now() : record.initializedAt());
		}
		return result;
	}

	public String writeCompanyFile(UUID companyId, String relativePath, String content, String commitMessage) {
		CompanyWorkspaceRecord record = ensureWorkspaceRow(companyId);
		String branch = TextUtils.defaultIfBlank(record.defaultBranch(), "main");
		String sha = workspaceManager.writeCompanyFile(companyId, record.companyName(), branch, relativePath, content, commitMessage);
		if (!TextUtils.isBlank(sha)) {
			workspaces.markReady(companyId, branch, sha,
				record.initializedAt() == null ? Instant.now() : record.initializedAt());
		}
		return sha;
	}

	public String writeWorktreeSnapshot(UUID companyId, UUID runId) {
		return workspaceManager.writeWorktreeSnapshot(companyId, runId);
	}

	public void restoreWorktreeSnapshot(UUID companyId, UUID runId, String treeSha) {
		workspaceManager.restoreWorktreeSnapshot(companyId, runId, treeSha);
	}

	public void updateExternalGitHubBinding(UUID companyId, com.shiftwork.domain.WorkspaceMode mode,
		String externalRemoteUrl, String externalRepoFullName) {
		ensureWorkspaceRow(companyId);
		workspaces.updateExternalBinding(companyId, mode, externalRemoteUrl, externalRepoFullName);
	}

	public byte[] readRunFile(UUID companyId, UUID runId, String refOrBranch, String relativePath) {
		ensureWorkspaceRow(companyId);
		return workspaceManager.readRunFile(companyId, runId, refOrBranch, relativePath);
	}

	public int pruneCompanyWorktrees(UUID companyId) {
		Instant failedCutoff = Instant.now().minus(failedRetentionHours, ChronoUnit.HOURS);
		Set<UUID> active = workspaces.findActiveRunningRunIds(companyId);
		Set<UUID> retained = workspaces.findRetainedWorktreeRunIds(companyId, failedCutoff);
		return workspaceManager.pruneStaleWorktrees(companyId, active, retained);
	}

	@EventListener(ApplicationReadyEvent.class)
	public void pruneOnStartup() {
		pruneAllStaleWorktrees();
	}

	@Scheduled(fixedDelayString = "${shiftwork.workspace.prune-interval-ms:300000}")
	public void pruneAllStaleWorktrees() {
		try {
			for (UUID companyId : workspaces.listAllCompanyIds()) {
				try {
					pruneCompanyWorktrees(companyId);
				} catch (RuntimeException ex) {
					LOG.warn("Could not prune worktrees for company {}: {}", companyId, ex.getMessage());
				}
			}
		} catch (RuntimeException ex) {
			LOG.warn("Scheduled workspace prune skipped: {}", ex.getMessage());
		}
	}

	private CompanyWorkspaceRecord ensureWorkspaceRow(UUID companyId) {
		return workspaces.ensureWorkspaceRow(companyId, GitExecutionWorkspaceManager.relativeStorageKey(companyId))
			.orElseThrow(ApiException::notFound);
	}
}
