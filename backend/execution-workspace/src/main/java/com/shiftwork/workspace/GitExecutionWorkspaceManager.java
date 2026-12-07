package com.shiftwork.workspace;

import com.shiftwork.common.process.CredentialSandbox;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.CompanyWorkspaceInfo;
import com.shiftwork.domain.GitTaskTrailerParser;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffFileStat;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.WorkspaceRef;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Git-backed {@link ExecutionWorkspaceManager} storing one Shiftwork-managed repository per company
 * and provisioning ephemeral per-run {@code git worktree} checkouts under {@code shiftwork/run/<runId>}.
 */
public final class GitExecutionWorkspaceManager implements ExecutionWorkspaceManager {

	private static final String DEFAULT_BRANCH = "main";
	private static final int GIT_TIMEOUT_SEC = 30;
	private static final String RECORD_SEP = "\u001e";
	private static final String FIELD_SEP = "\u001f";

	private static final String DEFAULT_GITIGNORE = """
		.DS_Store
		node_modules/
		.env
		.env.*
		*.log
		tmp/
		.shiftwork/tmp/
		""";

	private final Path storageRoot;
	private final String gitBinary;
	private final ConcurrentHashMap<UUID, Object> companyLocks = new ConcurrentHashMap<>();

	public GitExecutionWorkspaceManager(Path storageRoot) {
		this(storageRoot, resolveGitBinary());
	}

	GitExecutionWorkspaceManager(Path storageRoot, String gitBinary) {
		this.storageRoot = storageRoot.toAbsolutePath().normalize();
		this.gitBinary = gitBinary;
	}

	private static String resolveGitBinary() {
		String resolved = ProcessUtils.resolveBinary("git");
		return resolved != null ? resolved : "git";
	}

	@Override
	public WorkspaceRef prepare(String projectId, String taskId) {
		if (TextUtils.isBlank(projectId) || TextUtils.isBlank(taskId)) {
			throw new IllegalArgumentException("projectId and taskId must not be blank");
		}
		UUID companyId = UUID.nameUUIDFromBytes(("project:" + projectId.strip()).getBytes(StandardCharsets.UTF_8));
		UUID runId = UUID.nameUUIDFromBytes(("task:" + taskId.strip()).getBytes(StandardCharsets.UTF_8));
		return prepareRunWorktree(companyId, projectId.strip(), runId, DEFAULT_BRANCH);
	}

	@Override
	public CompanyRepoState ensureCompanyRepository(UUID companyId, String companyName, String defaultBranch) {
		String branch = sanitizeBranchName(defaultBranch, DEFAULT_BRANCH);
		synchronized (companyLock(companyId)) {
			Path repoDir = companyRepoDir(companyId);
			Path gitHome = companyGitHomeDir(companyId);
			try {
				Files.createDirectories(repoDir);
				Files.createDirectories(gitHome);
				Files.createDirectories(companyWorktreesDir(companyId));
				ProcessUtils.setOwnerOnlyPermissions(gitHome, true);
			} catch (IOException ex) {
				throw new UncheckedIOException("Could not create company workspace directories", ex);
			}

			boolean hasGitDir = Files.isDirectory(repoDir.resolve(".git"));
			if (!hasGitDir) {
				GitResult init = runGit(repoDir, gitHome, "init", "-b", branch);
				if (!init.succeeded()) {
					// Fallback for git builds without init -b.
					GitResult legacyInit = requireGit(repoDir, gitHome, "init");
					if (legacyInit.succeeded()) {
						runGit(repoDir, gitHome, "symbolic-ref", "HEAD", "refs/heads/" + branch);
					}
				}
			}

			GitResult headCheck = runGit(repoDir, gitHome, "rev-parse", "--verify", "HEAD");
			if (!headCheck.succeeded()) {
				runGit(repoDir, gitHome, "symbolic-ref", "HEAD", "refs/heads/" + branch);
				seedBaselineFiles(repoDir, companyId, companyName, branch);
				requireGit(repoDir, gitHome, "add", "-A");
				requireGit(repoDir, gitHome, "commit", "-m", "Initialize Shiftwork managed workspace");
			} else {
				GitResult targetBranchCheck = runGit(repoDir, gitHome, "rev-parse", "--verify", "refs/heads/" + branch);
				if (!targetBranchCheck.succeeded()) {
					requireGit(repoDir, gitHome, "branch", branch, "HEAD");
				}
			}
			return readRepoState(companyId, repoDir, gitHome, branch, 10);
		}
	}

	@Override
	public CompanyRepoState inspectCompanyRepository(UUID companyId, String defaultBranch, int recentCommitLimit) {
		String branch = sanitizeBranchName(defaultBranch, DEFAULT_BRANCH);
		Path repoDir = companyRepoDir(companyId);
		Path gitHome = companyGitHomeDir(companyId);
		if (!Files.isDirectory(repoDir.resolve(".git"))) {
			return new CompanyRepoState(companyId, repoDir.toString(), branch, null, 0, List.of(), false, null);
		}
		GitResult headCheck = runGit(repoDir, gitHome, "rev-parse", "--verify", "HEAD");
		if (!headCheck.succeeded()) {
			return new CompanyRepoState(companyId, repoDir.toString(), branch, null, 0, List.of(), false, null);
		}
		return readRepoState(companyId, repoDir, gitHome, branch, Math.max(1, Math.min(recentCommitLimit, 25)));
	}

	@Override
	public WorkspaceRef prepareRunWorktree(UUID companyId, String companyName, UUID runId, String baseBranch) {
		if (companyId == null || runId == null) {
			throw new IllegalArgumentException("companyId and runId are required");
		}
		String branch = sanitizeBranchName(baseBranch, DEFAULT_BRANCH);
		String runBranch = runBranchName(runId);
		synchronized (companyLock(companyId)) {
			CompanyRepoState repo = ensureCompanyRepository(companyId, companyName, branch);
			Path repoDir = Path.of(repo.repoRootPath());
			Path gitHome = companyGitHomeDir(companyId);
			String baseSha = resolveCommit(repoDir, gitHome, branch);
			if (TextUtils.isBlank(baseSha)) {
				baseSha = repo.headCommitSha();
			}
			Path worktreeDir = runWorktreeDir(companyId, runId);
			runGit(repoDir, gitHome, "worktree", "prune", "--expire", "now");
			if (Files.exists(worktreeDir)) {
				runGit(repoDir, gitHome, "worktree", "remove", "--force", worktreeDir.toString());
				ProcessUtils.deleteRecursively(worktreeDir);
			}
			try {
				Files.createDirectories(worktreeDir.getParent());
			} catch (IOException ex) {
				throw new UncheckedIOException("Could not create worktree parent directory", ex);
			}
			requireGit(repoDir, gitHome, "worktree", "add", "-B", runBranch, worktreeDir.toString(), baseSha);
			return new WorkspaceRef(
				runId.toString(),
				worktreeDir.toAbsolutePath().normalize().toString(),
				runBranch,
				branch,
				baseSha,
				repoDir.toAbsolutePath().normalize().toString()
			);
		}
	}

	@Override
	public WorktreeReleaseResult releaseRunWorktree(UUID companyId, UUID runId, boolean preserveBranch,
		boolean removeWorktreeDirectory) {
		if (companyId == null || runId == null) {
			throw new IllegalArgumentException("companyId and runId are required");
		}
		String runBranch = runBranchName(runId);
		synchronized (companyLock(companyId)) {
			Path repoDir = companyRepoDir(companyId);
			Path gitHome = companyGitHomeDir(companyId);
			Path worktreeDir = runWorktreeDir(companyId, runId);
			String headSha = null;
			if (Files.isDirectory(worktreeDir)) {
				if (preserveBranch) {
					checkpointDirtyWorktree(worktreeDir, gitHome, runId);
				}
				headSha = resolveCommit(worktreeDir, gitHome, "HEAD");
			}
			if (headSha == null && Files.isDirectory(repoDir.resolve(".git"))) {
				headSha = resolveCommit(repoDir, gitHome, "refs/heads/" + runBranch);
			}
			boolean removed = false;
			if (removeWorktreeDirectory && Files.isDirectory(repoDir.resolve(".git"))) {
				if (Files.exists(worktreeDir)) {
					runGit(repoDir, gitHome, "worktree", "remove", "--force", worktreeDir.toString());
					ProcessUtils.deleteRecursively(worktreeDir);
					removed = !Files.exists(worktreeDir);
				}
				runGit(repoDir, gitHome, "worktree", "prune");
				if (!preserveBranch) {
					runGit(repoDir, gitHome, "branch", "-D", runBranch);
				}
			}
			return new WorktreeReleaseResult(runId, runBranch, headSha, removed);
		}
	}

	private void checkpointDirtyWorktree(Path worktreeDir, Path gitHome, UUID runId) {
		GitResult status = runGit(worktreeDir, gitHome, "status", "--porcelain");
		if (!status.succeeded() || TextUtils.isBlank(status.stdout())) {
			return;
		}
		runGit(worktreeDir, gitHome, "add", "-A");
		runGit(worktreeDir, gitHome, "reset", "-q", "--", ".env", ".env.*", "*.key", "*.pem");
		GitResult staged = runGit(worktreeDir, gitHome, "diff", "--cached", "--quiet");
		if (staged.exitCode() == 1) {
			runGit(worktreeDir, gitHome, "commit", "--no-verify", "-m",
				"Shiftwork checkpoint for run " + runId + "\n\nShiftwork-Run: " + runId);
		}
	}

	@Override
	public String importRunBundle(UUID companyId, String companyName, UUID runId, String defaultBranch,
		String runBranch, byte[] bundleBytes) {
		if (companyId == null || runId == null || bundleBytes == null || bundleBytes.length == 0) {
			throw new IllegalArgumentException("companyId, runId, and non-empty bundleBytes are required");
		}
		String expectedBranch = runBranchName(runId);
		String targetBranch = sanitizeBranchName(runBranch, expectedBranch);
		if (!expectedBranch.equals(targetBranch)) {
			throw new IllegalArgumentException("Run bundle branch must match " + expectedBranch);
		}
		synchronized (companyLock(companyId)) {
			CompanyRepoState state = ensureCompanyRepository(companyId, companyName, defaultBranch);
			Path repoDir = Path.of(state.repoRootPath());
			Path gitHome = companyGitHomeDir(companyId);
			Path tempBundle = null;
			try {
				tempBundle = Files.createTempFile("shiftwork-run-upload-", ".bundle");
				Files.write(tempBundle, bundleBytes);
				requireGit(repoDir, gitHome, "bundle", "verify", tempBundle.toAbsolutePath().toString());
				requireGit(repoDir, gitHome, "fetch", "--force", tempBundle.toAbsolutePath().toString(),
					"refs/heads/" + expectedBranch + ":refs/heads/" + expectedBranch);
				return resolveCommit(repoDir, gitHome, "refs/heads/" + expectedBranch);
			} catch (IOException ex) {
				throw new UncheckedIOException("Failed to import runner Git bundle", ex);
			} finally {
				if (tempBundle != null) {
					try {
						Files.deleteIfExists(tempBundle);
					} catch (IOException ignored) {}
				}
			}
		}
	}

	@Override
	public int pruneStaleWorktrees(UUID companyId, Set<UUID> activeRunIds, Set<UUID> retainedWorktreeRunIds) {
		if (companyId == null) return 0;
		Set<UUID> active = activeRunIds == null ? Set.of() : activeRunIds;
		Set<UUID> retained = retainedWorktreeRunIds == null ? Set.of() : retainedWorktreeRunIds;
		synchronized (companyLock(companyId)) {
			Path repoDir = companyRepoDir(companyId);
			Path gitHome = companyGitHomeDir(companyId);
			Path worktreesDir = companyWorktreesDir(companyId);
			int pruned = 0;

			if (Files.isDirectory(repoDir.resolve(".git"))) {
				// Remove orphaned git worktree metadata locks if the corresponding run is no longer active.
				Path gitWorktreesMeta = repoDir.resolve(".git/worktrees");
				if (Files.isDirectory(gitWorktreesMeta)) {
					try (var stream = Files.list(gitWorktreesMeta)) {
						for (Path entry : stream.toList()) {
							String name = entry.getFileName().toString();
							UUID maybeRunId = parseUuidOrNull(name);
							if (maybeRunId != null && !active.contains(maybeRunId) && !retained.contains(maybeRunId)) {
								Files.deleteIfExists(entry.resolve("locked"));
							}
						}
					} catch (IOException ignored) {}
				}
				runGit(repoDir, gitHome, "worktree", "prune");
			}

			if (Files.isDirectory(worktreesDir)) {
				try (var stream = Files.list(worktreesDir)) {
					for (Path entry : stream.toList()) {
						String name = entry.getFileName().toString();
						UUID runId = parseUuidOrNull(name);
						if (runId != null && (active.contains(runId) || retained.contains(runId))) {
							continue;
						}
						if (Files.isDirectory(repoDir.resolve(".git"))) {
							runGit(repoDir, gitHome, "worktree", "remove", "--force", entry.toString());
						}
						ProcessUtils.deleteRecursively(entry);
						if (!Files.exists(entry)) {
							pruned++;
						}
					}
				} catch (IOException ex) {
					throw new UncheckedIOException("Failed while pruning stale worktrees", ex);
				}
				if (Files.isDirectory(repoDir.resolve(".git"))) {
					runGit(repoDir, gitHome, "worktree", "prune");
				}
			}
			return pruned;
		}
	}

	@Override
	public byte[] createBranchBundle(UUID companyId, String companyName, String branch) {
		String targetBranch = sanitizeBranchName(branch, DEFAULT_BRANCH);
		synchronized (companyLock(companyId)) {
			CompanyRepoState state = ensureCompanyRepository(companyId, companyName, targetBranch);
			Path repoDir = Path.of(state.repoRootPath());
			Path gitHome = companyGitHomeDir(companyId);
			Path tempBundle = null;
			try {
				tempBundle = Files.createTempFile("shiftwork-bundle-", ".bundle");
				Files.deleteIfExists(tempBundle);
				requireGit(repoDir, gitHome, "bundle", "create", tempBundle.toAbsolutePath().toString(), targetBranch);
				return Files.readAllBytes(tempBundle);
			} catch (IOException ex) {
				throw new UncheckedIOException("Failed to create Git bundle for company workspace", ex);
			} finally {
				if (tempBundle != null) {
					try {
						Files.deleteIfExists(tempBundle);
					} catch (IOException ignored) {}
				}
			}
		}
	}

	@Override
	public RunDiffInspection inspectBranchDiff(UUID companyId, String baseRef, String headRef,
		boolean includePatch, int maxFiles, int maxPatchBytes) {
		if (companyId == null || TextUtils.isBlank(headRef)) {
			return RunDiffInspection.empty(baseRef, headRef);
		}
		String cleanHead = sanitizeGitRef(headRef);
		String cleanBase = TextUtils.isBlank(baseRef) ? DEFAULT_BRANCH : sanitizeGitRef(baseRef);
		if (cleanHead == null || cleanBase == null) {
			return RunDiffInspection.empty(baseRef, headRef);
		}
		int fileLimit = Math.max(1, Math.min(maxFiles <= 0 ? 50 : maxFiles, 200));
		int patchLimit = Math.max(1024, Math.min(maxPatchBytes <= 0 ? 65536 : maxPatchBytes, 512 * 1024));
		synchronized (companyLock(companyId)) {
			Path repoDir = companyRepoDir(companyId);
			Path gitHome = companyGitHomeDir(companyId);
			if (!Files.isDirectory(repoDir.resolve(".git"))) {
				return RunDiffInspection.empty(baseRef, headRef);
			}
			String headSha = resolveCommit(repoDir, gitHome, cleanHead);
			if (TextUtils.isBlank(headSha)) {
				return RunDiffInspection.empty(baseRef, headRef);
			}
			String baseSha = resolveCommit(repoDir, gitHome, cleanBase);
			if (TextUtils.isBlank(baseSha)) {
				baseSha = headSha;
			}
			if (baseSha.equals(headSha)) {
				return RunDiffInspection.empty(baseSha, headSha);
			}
			String range = baseSha + ".." + headSha;
			TaskDiffStat rangeStat = readDiffStat(repoDir, gitHome, new String[] {"diff", "--numstat", "-M", range},
				new String[] {"diff", "--name-status", "-M", range}, fileLimit);
			List<RunCommitInfo> commits = readCommitsInRange(repoDir, gitHome, range, headRef, Math.min(fileLimit, 50));
			String patchText = "";
			boolean patchTruncated = false;
			if (includePatch) {
				GitResult patchRes = runGit(repoDir, gitHome, "diff", "--unified=3", range);
				if (patchRes.succeeded() && patchRes.stdout() != null) {
					byte[] raw = patchRes.stdout().getBytes(StandardCharsets.UTF_8);
					if (raw.length > patchLimit) {
						patchTruncated = true;
						patchText = new String(raw, 0, patchLimit, StandardCharsets.UTF_8) + "\n... [diff truncated]";
					} else {
						patchText = patchRes.stdout();
					}
				}
			}
			return new RunDiffInspection(baseSha, headSha, rangeStat, commits, patchText, patchTruncated);
		}
	}

	@Override
	public MergeBranchResult mergeRunBranch(UUID companyId, UUID runId, String sourceBranch,
		String targetBranch, String commitMessage, String taskKey) {
		if (companyId == null || TextUtils.isBlank(sourceBranch)) {
			throw new IllegalArgumentException("companyId and sourceBranch are required");
		}
		String cleanTarget = sanitizeBranchName(targetBranch, DEFAULT_BRANCH);
		String cleanSource = sanitizeBranchName(sourceBranch, null);
		if (cleanSource.equals(cleanTarget)) {
			throw new IllegalArgumentException("Cannot merge the target default branch (" + cleanTarget + ") into itself");
		}
		synchronized (companyLock(companyId)) {
			Path repoDir = companyRepoDir(companyId);
			Path gitHome = companyGitHomeDir(companyId);
			if (!Files.isDirectory(repoDir.resolve(".git"))) {
				throw new IllegalStateException("Company repository is not initialized");
			}
			String sourceSha = resolveCommit(repoDir, gitHome, cleanSource);
			if (TextUtils.isBlank(sourceSha)) {
				sourceSha = resolveCommit(repoDir, gitHome, "refs/heads/" + cleanSource);
			}
			if (TextUtils.isBlank(sourceSha)) {
				throw new IllegalStateException("Run branch was not found in repository: " + cleanSource);
			}
			requireGit(repoDir, gitHome, "checkout", "-f", cleanTarget);
			String targetSha = resolveCommit(repoDir, gitHome, cleanTarget);
			GitResult aheadCount = runGit(repoDir, gitHome, "rev-list", "--count", targetSha + ".." + sourceSha);
			if (aheadCount.succeeded() && "0".equals(aheadCount.stdout().strip())) {
				return new MergeBranchResult(true, true, false, cleanTarget, targetSha, null);
			}
			GitResult ffCheck = runGit(repoDir, gitHome, "merge-base", "--is-ancestor", targetSha, sourceSha);
			if (ffCheck.succeeded()) {
				GitResult ffMerge = runGit(repoDir, gitHome, "merge", "--ff-only", sourceSha);
				if (ffMerge.succeeded()) {
					String mergedHead = resolveCommit(repoDir, gitHome, cleanTarget);
					return new MergeBranchResult(true, true, false, cleanTarget, mergedHead, null);
				}
			}
			String baseMsg = TextUtils.isBlank(commitMessage)
				? "Merge " + cleanSource + " into " + cleanTarget
				: commitMessage.strip();
			String fullMsg = GitTaskTrailerParser.appendTrailers(baseMsg, taskKey, runId);
			GitResult mergeRes = runGit(repoDir, gitHome, "merge", "--no-ff", "--no-edit", "-m", fullMsg, cleanSource);
			if (!mergeRes.succeeded()) {
				runGit(repoDir, gitHome, "merge", "--abort");
				String conflictText = TextUtils.defaultIfBlank(mergeRes.stderr(), mergeRes.stdout());
				return new MergeBranchResult(false, false, true, cleanTarget, null,
					TextUtils.truncate(TextUtils.defaultIfBlank(conflictText, "Merge conflict detected"), 500));
			}
			String mergedHead = resolveCommit(repoDir, gitHome, cleanTarget);
			return new MergeBranchResult(true, false, false, cleanTarget, mergedHead, null);
		}
	}

	@Override
	public String writeCompanyFile(UUID companyId, String companyName, String defaultBranch,
		String relativePath, String content, String commitMessage) {
		if (companyId == null || TextUtils.isBlank(relativePath)) {
			throw new IllegalArgumentException("companyId and relativePath are required");
		}
		String cleanRel = relativePath.replace('\\', '/').replaceAll("^/+", "");
		if (cleanRel.contains("..") || cleanRel.startsWith(".git/") || cleanRel.equals(".git")) {
			throw new IllegalArgumentException("Invalid relative workspace path: " + relativePath);
		}
		synchronized (companyLock(companyId)) {
			CompanyRepoState state = ensureCompanyRepository(companyId, companyName, defaultBranch);
			Path repoDir = Path.of(state.repoRootPath()).toAbsolutePath().normalize();
			Path gitHome = companyGitHomeDir(companyId);
			Path target = repoDir.resolve(cleanRel).normalize();
			if (!target.startsWith(repoDir)) {
				throw new IllegalArgumentException("Path escapes company repository: " + relativePath);
			}
			try {
				Files.createDirectories(target.getParent());
				Files.writeString(target, content == null ? "" : content, java.nio.charset.StandardCharsets.UTF_8);
			} catch (IOException e) {
				throw new IllegalStateException("Failed writing company workspace file " + cleanRel, e);
			}
			requireGit(repoDir, gitHome, "checkout", "-f", state.defaultBranch());
			runGit(repoDir, gitHome, "add", "--", cleanRel);
			GitResult staged = runGit(repoDir, gitHome, "diff", "--cached", "--quiet");
			if (staged.exitCode() == 1) {
				String msg = TextUtils.isBlank(commitMessage) ? "Update " + cleanRel : commitMessage.strip();
				requireGit(repoDir, gitHome, "commit", "--no-verify", "-m", msg);
			}
			return resolveCommit(repoDir, gitHome, state.defaultBranch());
		}
	}

	@Override
	public String writeWorktreeSnapshot(UUID companyId, UUID runId) {
		if (companyId == null || runId == null) {
			throw new IllegalArgumentException("companyId and runId are required");
		}
		synchronized (companyLock(companyId)) {
			Path worktreeDir = runWorktreeDir(companyId, runId);
			Path gitHome = companyGitHomeDir(companyId);
			if (!Files.isDirectory(worktreeDir)) {
				Path repoDir = companyRepoDir(companyId);
				return resolveCommit(repoDir, gitHome, "refs/heads/" + runBranchName(runId) + "^{tree}");
			}
			runGit(worktreeDir, gitHome, "add", "-A");
			runGit(worktreeDir, gitHome, "reset", "-q", "--", ".env", ".env.*", "*.key", "*.pem");
			GitResult treeRes = requireGit(worktreeDir, gitHome, "write-tree");
			return treeRes.stdout().strip();
		}
	}

	@Override
	public void restoreWorktreeSnapshot(UUID companyId, UUID runId, String treeSha) {
		if (companyId == null || runId == null || TextUtils.isBlank(treeSha)) {
			throw new IllegalArgumentException("companyId, runId, and treeSha are required");
		}
		String cleanTree = treeSha.strip();
		if (!cleanTree.matches("[0-9a-fA-F]{7,64}")) {
			throw new IllegalArgumentException("Invalid git tree SHA: " + treeSha);
		}
		synchronized (companyLock(companyId)) {
			Path worktreeDir = runWorktreeDir(companyId, runId);
			Path gitHome = companyGitHomeDir(companyId);
			if (!Files.isDirectory(worktreeDir)) {
				throw new IllegalStateException("Worktree not provisioned for run " + runId);
			}
			requireGit(worktreeDir, gitHome, "read-tree", "--reset", "-u", cleanTree);
		}
	}

	private TaskDiffStat readDiffStat(Path repoDir, Path gitHome, String[] numstatCmd, String[] statusCmd, int maxFiles) {
		Map<String, String> statusByPath = new LinkedHashMap<>();
		if (statusCmd != null) {
			GitResult stRes = runGit(repoDir, gitHome, statusCmd);
			if (stRes.succeeded() && !stRes.stdout().isBlank()) {
				for (String line : stRes.stdout().split("\n")) {
					String[] parts = line.split("\t");
					if (parts.length >= 2) {
						String code = parts[0].strip();
						String path = parts[parts.length - 1].strip();
						statusByPath.put(path, switch (code.isEmpty() ? 'M' : code.charAt(0)) {
							case 'A' -> "ADDED";
							case 'D' -> "DELETED";
							case 'R' -> "RENAMED";
							default -> "MODIFIED";
						});
					}
				}
			}
		}
		GitResult numRes = runGit(repoDir, gitHome, numstatCmd);
		if (!numRes.succeeded() || numRes.stdout().isBlank()) {
			return new TaskDiffStat(0, 0, 0, List.of(), false);
		}
		int totalFiles = 0;
		int totalInsertions = 0;
		int totalDeletions = 0;
		List<TaskDiffFileStat> files = new ArrayList<>();
		for (String line : numRes.stdout().split("\n")) {
			String trimmed = line.strip();
			if (trimmed.isEmpty()) continue;
			String[] parts = line.split("\t", 3);
			if (parts.length < 3) continue;
			int ins = parseDiffNum(parts[0]);
			int del = parseDiffNum(parts[1]);
			String path = parts[2].strip();
			totalFiles++;
			totalInsertions += ins;
			totalDeletions += del;
			if (files.size() < maxFiles) {
				files.add(new TaskDiffFileStat(path, ins, del, statusByPath.getOrDefault(path, "MODIFIED")));
			}
		}
		return new TaskDiffStat(totalFiles, totalInsertions, totalDeletions, files, totalFiles > maxFiles);
	}

	private List<RunCommitInfo> readCommitsInRange(Path repoDir, Path gitHome, String range, String branchName, int maxCommits) {
		GitResult logRes = runGit(repoDir, gitHome, "log", "--reverse", "-n", Integer.toString(maxCommits),
			"--format=%H%x1f%h%x1f%s%x1f%b%x1f%an%x1f%cI%x1e", range);
		if (!logRes.succeeded() || logRes.stdout().isBlank()) {
			return List.of();
		}
		List<RunCommitInfo> commits = new ArrayList<>();
		for (String record : logRes.stdout().split(RECORD_SEP)) {
			String trimmed = record.strip();
			if (trimmed.isEmpty()) continue;
			String[] parts = trimmed.split(FIELD_SEP, -1);
			if (parts.length < 6) continue;
			String sha = parts[0].strip();
			String shortSha = parts[1].strip();
			String subject = parts[2].strip();
			String body = parts[3].strip();
			String authorName = parts[4].strip();
			Instant committedAt = parseInstantOrNull(parts[5]);
			String fullMessage = body.isEmpty() ? subject : subject + "\n\n" + body;
			List<String> taskKeys = GitTaskTrailerParser.extractTaskKeys(fullMessage, branchName);
			UUID runId = GitTaskTrailerParser.extractRunId(fullMessage).orElse(null);
			TaskDiffStat commitStat = readDiffStat(repoDir, gitHome,
				new String[] {"diff-tree", "--no-commit-id", "--numstat", "-r", "-M", sha},
				new String[] {"diff-tree", "--no-commit-id", "--name-status", "-r", "-M", sha},
				25);
			commits.add(new RunCommitInfo(sha, shortSha, subject, body, authorName, committedAt, taskKeys, runId, commitStat));
		}
		return commits;
	}

	private static int parseDiffNum(String raw) {
		if (raw == null) return 0;
		String s = raw.strip();
		if (s.isEmpty() || "-".equals(s)) return 0;
		try {
			return Math.max(0, Integer.parseInt(s));
		} catch (NumberFormatException ex) {
			return 0;
		}
	}

	public static String runBranchName(UUID runId) {
		return "shiftwork/run/" + runId;
	}

	public static String relativeStorageKey(UUID companyId) {
		return "workspaces/" + companyId + "/repo";
	}

	public static String relativeWorktreeKey(UUID companyId, UUID runId) {
		return "workspaces/" + companyId + "/worktrees/" + runId;
	}

	private Path companyRootDir(UUID companyId) {
		Path resolved = storageRoot.resolve("workspaces").resolve(companyId.toString()).normalize();
		if (!resolved.startsWith(storageRoot)) {
			throw new IllegalArgumentException("Workspace path escapes storage root");
		}
		return resolved;
	}

	private Path companyRepoDir(UUID companyId) {
		return companyRootDir(companyId).resolve("repo");
	}

	private Path companyWorktreesDir(UUID companyId) {
		return companyRootDir(companyId).resolve("worktrees");
	}

	private Path companyGitHomeDir(UUID companyId) {
		return companyRootDir(companyId).resolve(".git-home");
	}

	private Path runWorktreeDir(UUID companyId, UUID runId) {
		Path resolved = companyWorktreesDir(companyId).resolve(runId.toString()).normalize();
		if (!resolved.startsWith(companyWorktreesDir(companyId))) {
			throw new IllegalArgumentException("Worktree path escapes company workspace");
		}
		return resolved;
	}

	private Object companyLock(UUID companyId) {
		return companyLocks.computeIfAbsent(companyId, ignored -> new Object());
	}

	private void seedBaselineFiles(Path repoDir, UUID companyId, String companyName, String defaultBranch) {
		try {
			Path gitignore = repoDir.resolve(".gitignore");
			if (!Files.exists(gitignore)) {
				Files.writeString(gitignore, DEFAULT_GITIGNORE, StandardCharsets.UTF_8);
			}
			Path metaDir = repoDir.resolve(".shiftwork");
			Files.createDirectories(metaDir);
			Path manifest = metaDir.resolve("workspace.json");
			if (!Files.exists(manifest)) {
				String safeName = escapeJson(TextUtils.defaultIfBlank(companyName, "Shiftwork Company"));
				String content = "{\n"
					+ "  \"companyId\": \"" + companyId + "\",\n"
					+ "  \"companyName\": \"" + safeName + "\",\n"
					+ "  \"mode\": \"SHIFTWORK_MANAGED\",\n"
					+ "  \"defaultBranch\": \"" + escapeJson(defaultBranch) + "\"\n"
					+ "}\n";
				Files.writeString(manifest, content, StandardCharsets.UTF_8);
			}
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to seed company baseline workspace files", ex);
		}
	}

	private CompanyRepoState readRepoState(UUID companyId, Path repoDir, Path gitHome, String branch, int limit) {
		String headSha = resolveCommit(repoDir, gitHome, branch);
		if (TextUtils.isBlank(headSha)) {
			headSha = resolveCommit(repoDir, gitHome, "HEAD");
		}
		int count = 0;
		GitResult countRes = runGit(repoDir, gitHome, "rev-list", "--count", "HEAD");
		if (countRes.succeeded() && !countRes.stdout().isBlank()) {
			try {
				count = Integer.parseInt(countRes.stdout().strip());
			} catch (NumberFormatException ignored) {}
		}
		List<CompanyWorkspaceInfo.CommitSummary> commits = new ArrayList<>();
		GitResult logRes = runGit(repoDir, gitHome, "log", "-n", Integer.toString(limit),
			"--format=%H%x1f%h%x1f%s%x1f%an%x1f%cI%x1e");
		if (logRes.succeeded() && !logRes.stdout().isBlank()) {
			for (String record : logRes.stdout().split(RECORD_SEP)) {
				String trimmed = record.strip();
				if (trimmed.isEmpty()) continue;
				String[] parts = trimmed.split(FIELD_SEP, -1);
				if (parts.length >= 5) {
					Instant committedAt = parseInstantOrNull(parts[4]);
					commits.add(new CompanyWorkspaceInfo.CommitSummary(
						parts[0], parts[1], parts[2], parts[3], committedAt
					));
				}
			}
		}
		Instant initializedAt = commits.isEmpty() ? Instant.now() : commits.getLast().committedAt();
		return new CompanyRepoState(companyId, repoDir.toString(), branch, headSha, count, commits, true, initializedAt);
	}

	private String resolveCommit(Path dir, Path gitHome, String ref) {
		GitResult res = runGit(dir, gitHome, "rev-parse", "--verify", ref);
		return res.succeeded() ? res.stdout().strip() : null;
	}

	private GitResult requireGit(Path workDir, Path gitHome, String... args) {
		GitResult res = runGit(workDir, gitHome, args);
		if (!res.succeeded()) {
			throw new IllegalStateException("Git command failed (" + String.join(" ", args) + "): " + res.stderr());
		}
		return res;
	}

	@Override
	public byte[] readRunFile(UUID companyId, UUID runId, String refOrBranch, String relativePath) {
		if (companyId == null || TextUtils.isBlank(relativePath)) {
			return null;
		}
		String cleanRel = sanitizeRelativeSnapshotPath(relativePath);
		synchronized (companyLock(companyId)) {
			if (runId != null) {
				Path worktreeDir = runWorktreeDir(companyId, runId);
				if (Files.isDirectory(worktreeDir)) {
					try {
						Path realRoot = worktreeDir.toRealPath();
						Path candidate = realRoot.resolve(cleanRel).normalize();
						if (!candidate.startsWith(realRoot) || candidate.equals(realRoot)) {
							throw new IllegalArgumentException("Preview path escapes run worktree");
						}
						if (Files.isRegularFile(candidate)) {
							Path realTarget = candidate.toRealPath();
							if (!realTarget.startsWith(realRoot)) {
								throw new IllegalArgumentException("Preview symlink escapes run worktree");
							}
							return Files.readAllBytes(realTarget);
						}
					} catch (IOException ex) {
						throw new UncheckedIOException("Failed to read preview file from worktree", ex);
					}
				}
			}
			Path repoDir = companyRepoDir(companyId);
			Path gitHome = companyGitHomeDir(companyId);
			if (!Files.isDirectory(repoDir.resolve(".git"))) {
				return null;
			}
			String cleanRef = sanitizeGitRef(TextUtils.defaultIfBlank(refOrBranch,
				runId != null ? "shiftwork/run/" + runId : DEFAULT_BRANCH));
			if (cleanRef == null) {
				return null;
			}
			String resolvedSha = resolveCommit(repoDir, gitHome, cleanRef);
			if (TextUtils.isBlank(resolvedSha)) {
				return null;
			}
			return runGitBytes(repoDir, gitHome, "show", resolvedSha + ":" + cleanRel);
		}
	}

	private static String sanitizeRelativeSnapshotPath(String rawPath) {
		String normalized = rawPath.strip().replaceFirst("^/+", "");
		if (normalized.isEmpty()
			|| normalized.indexOf('\0') >= 0
			|| normalized.contains("\\")
			|| normalized.startsWith("-")) {
			throw new IllegalArgumentException("Invalid preview asset path");
		}
		String[] segments = normalized.split("/");
		for (String seg : segments) {
			if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg) || ".git".equalsIgnoreCase(seg)) {
				throw new IllegalArgumentException("Preview path contains forbidden segment");
			}
		}
		String leaf = segments[segments.length - 1].toLowerCase(Locale.ROOT);
		if (leaf.startsWith(".env") || leaf.endsWith(".pem") || leaf.endsWith(".key") || leaf.endsWith(".p12")) {
			throw new IllegalArgumentException("Access to sensitive credential files in preview is forbidden");
		}
		return String.join("/", segments);
	}

	private byte[] runGitBytes(Path workDir, Path gitHome, String... args) {
		List<String> cmd = new ArrayList<>(args.length + 1);
		cmd.add(gitBinary);
		cmd.addAll(List.of(args));
		ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.directory(workDir.toFile());
		CredentialSandbox.sanitizeGitEnvironment(pb.environment(), gitHome);
		try {
			Process process = pb.start();
			process.getOutputStream().close();
			byte[] outBytes = process.getInputStream().readAllBytes();
			process.getErrorStream().readAllBytes();
			if (!process.waitFor(GIT_TIMEOUT_SEC, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return null;
			}
			return process.exitValue() == 0 ? outBytes : null;
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while running git command", ex);
		} catch (IOException ex) {
			throw new UncheckedIOException("Could not execute git", ex);
		}
	}

	private GitResult runGit(Path workDir, Path gitHome, String... args) {
		List<String> cmd = new ArrayList<>(args.length + 1);
		cmd.add(gitBinary);
		cmd.addAll(List.of(args));
		ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.directory(workDir.toFile());
		CredentialSandbox.sanitizeGitEnvironment(pb.environment(), gitHome);
		try {
			Process process = pb.start();
			process.getOutputStream().close();
			byte[] outBytes = process.getInputStream().readAllBytes();
			byte[] errBytes = process.getErrorStream().readAllBytes();
			if (!process.waitFor(GIT_TIMEOUT_SEC, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return new GitResult(-1, "", "Git command timed out");
			}
			return new GitResult(
				process.exitValue(),
				new String(outBytes, StandardCharsets.UTF_8),
				new String(errBytes, StandardCharsets.UTF_8).strip()
			);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while running git command", ex);
		} catch (IOException ex) {
			throw new UncheckedIOException("Could not execute git", ex);
		}
	}

	private static String sanitizeGitRef(String candidate) {
		if (TextUtils.isBlank(candidate)) return null;
		String clean = candidate.strip();
		if (clean.startsWith("-")
			|| clean.contains("..")
			|| clean.contains("@{")
			|| clean.endsWith("/")
			|| clean.endsWith(".")
			|| clean.contains("//")
			|| !clean.matches("[A-Za-z0-9._/-]{1,160}")) {
			return null;
		}
		return clean;
	}

	private static String sanitizeBranchName(String candidate, String fallback) {
		if (TextUtils.isBlank(candidate)) return fallback;
		String clean = candidate.strip();
		if (clean.contains("..") || clean.startsWith("-") || clean.contains("@{")
			|| !clean.matches("[A-Za-z0-9._/-]{1,120}")) {
			throw new IllegalArgumentException("Invalid git branch name");
		}
		return clean;
	}

	private static UUID parseUuidOrNull(String value) {
		try {
			return UUID.fromString(value);
		} catch (IllegalArgumentException ignored) {
			return null;
		}
	}

	private static Instant parseInstantOrNull(String value) {
		try {
			return TextUtils.isBlank(value) ? null : Instant.parse(value.strip());
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	private static String escapeJson(String value) {
		return value
			.replace("\\", "\\\\")
			.replace("\"", "\\\"")
			.replace("\n", "\\n")
			.replace("\r", "\\r")
			.replace("\t", "\\t");
	}

	private record GitResult(int exitCode, String stdout, String stderr) {
		boolean succeeded() {
			return exitCode == 0;
		}
	}
}
