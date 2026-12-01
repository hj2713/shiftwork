package com.shiftwork.workspace;

import com.shiftwork.domain.WorkspaceRef;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class GitExecutionWorkspaceManagerTest {

	@TempDir
	Path tempDir;

	@Test
	void initializesCompanyRepoIdempotentlyUnderConcurrency() throws Exception {
		GitExecutionWorkspaceManager manager = new GitExecutionWorkspaceManager(tempDir);
		UUID companyId = UUID.randomUUID();

		try (var pool = Executors.newFixedThreadPool(4)) {
			CountDownLatch gate = new CountDownLatch(1);
			Callable<ExecutionWorkspaceManager.CompanyRepoState> task = () -> {
				gate.await();
				return manager.ensureCompanyRepository(companyId, "Acme Corp", "main");
			};
			Future<ExecutionWorkspaceManager.CompanyRepoState> f1 = pool.submit(task);
			Future<ExecutionWorkspaceManager.CompanyRepoState> f2 = pool.submit(task);
			Future<ExecutionWorkspaceManager.CompanyRepoState> f3 = pool.submit(task);
			Future<ExecutionWorkspaceManager.CompanyRepoState> f4 = pool.submit(task);
			gate.countDown();

			var s1 = f1.get();
			var s2 = f2.get();
			var s3 = f3.get();
			var s4 = f4.get();

			assertTrue(s1.initialized());
			assertEquals("main", s1.defaultBranch());
			assertNotNull(s1.headCommitSha());
			assertEquals(1, s1.commitCount());
			assertEquals(s1.headCommitSha(), s2.headCommitSha());
			assertEquals(s1.headCommitSha(), s3.headCommitSha());
			assertEquals(s1.headCommitSha(), s4.headCommitSha());
			assertTrue(Files.isDirectory(Path.of(s1.repoRootPath(), ".git")));
			assertTrue(Files.isRegularFile(Path.of(s1.repoRootPath(), ".gitignore")));
			assertTrue(Files.isRegularFile(Path.of(s1.repoRootPath(), ".shiftwork", "workspace.json")));
		}
	}

	@Test
	void isolatesConcurrentRunWorktreesWritingConflictingFilesAndPrunesStaleLocks() throws Exception {
		GitExecutionWorkspaceManager manager = new GitExecutionWorkspaceManager(tempDir);
		UUID companyId = UUID.randomUUID();
		UUID run1 = UUID.randomUUID();
		UUID run2 = UUID.randomUUID();

		WorkspaceRef ref1;
		WorkspaceRef ref2;
		try (var pool = Executors.newFixedThreadPool(2)) {
			CountDownLatch gate = new CountDownLatch(1);
			Future<WorkspaceRef> f1 = pool.submit(() -> {
				gate.await();
				return manager.prepareRunWorktree(companyId, "Parallel Co", run1, "main");
			});
			Future<WorkspaceRef> f2 = pool.submit(() -> {
				gate.await();
				return manager.prepareRunWorktree(companyId, "Parallel Co", run2, "main");
			});
			gate.countDown();
			ref1 = f1.get();
			ref2 = f2.get();
		}

		assertNotEquals(ref1.rootPath(), ref2.rootPath());
		assertEquals("shiftwork/run/" + run1, ref1.branchName());
		assertEquals("shiftwork/run/" + run2, ref2.branchName());
		assertEquals(ref1.baseCommitSha(), ref2.baseCommitSha());

		// Write conflicting filenames in parallel without colliding.
		Path file1 = Path.of(ref1.rootPath(), "index.html");
		Path file2 = Path.of(ref2.rootPath(), "index.html");
		Files.writeString(file1, "<h1>Run 1</h1>", StandardCharsets.UTF_8);
		Files.writeString(file2, "<h1>Run 2</h1>", StandardCharsets.UTF_8);
		assertEquals("<h1>Run 1</h1>", Files.readString(file1));
		assertEquals("<h1>Run 2</h1>", Files.readString(file2));
		assertFalse(Files.exists(Path.of(ref1.repoRootPath(), "index.html")));

		// Simulate a stale crash lock in .git/worktrees/<run1>/locked and prune non-retained worktrees.
		Path staleLock = Path.of(ref1.repoRootPath(), ".git", "worktrees", run1.toString(), "locked");
		Files.createDirectories(staleLock.getParent());
		Files.writeString(staleLock, "crashed-pid", StandardCharsets.UTF_8);

		// Keep run2 retained, prune run1.
		int pruned = manager.pruneStaleWorktrees(companyId, Set.of(), Set.of(run2));
		assertEquals(1, pruned);
		assertFalse(Files.exists(Path.of(ref1.rootPath())));
		assertTrue(Files.exists(Path.of(ref2.rootPath())));

		// Bundle creation produces non-empty git bundle bytes.
		byte[] bundle = manager.createBranchBundle(companyId, "Parallel Co", "main");
		assertTrue(bundle.length > 0);
		assertTrue(new String(bundle, 0, Math.min(20, bundle.length), StandardCharsets.UTF_8).contains("git bundle"));
	}
}
