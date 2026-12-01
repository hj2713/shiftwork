package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.database.repository.TaskReviewRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.TaskActorSummary;
import com.shiftwork.domain.TaskModels.TaskParticipant;
import com.shiftwork.domain.TaskPhase4Models.TaskFieldSchemaEntry;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewStatusView;
import com.shiftwork.domain.TaskPhase4Models.TaskTypeDefinition;
import com.shiftwork.workspace.ExecutionWorkspaceManager.MergeBranchResult;
import com.shiftwork.workspace.ExecutionWorkspaceManager.RunDiffInspection;
import com.shiftwork.workspace.GitExecutionWorkspaceManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class TaskPhase4UnitTest {

	@Test
	void gitTrailerParserExtractsTaskKeysRunIdAndAppendsIdempotently() {
		UUID runId = UUID.randomUUID();
		String formatted = GitTaskTrailerParser.appendTrailers("Implement Phase 4 endpoints", "sw-42", runId);
		assertTrue(formatted.contains("Shiftwork-Task: SW-42"));
		assertTrue(formatted.contains("Shiftwork-Run: " + runId));
		// Re-appending does not duplicate trailers
		assertEquals(formatted, GitTaskTrailerParser.appendTrailers(formatted, "SW-42", runId));

		List<String> keys = GitTaskTrailerParser.extractTaskKeys(formatted + "\nAlso relates to SW-7", "feat/sw-99-work");
		assertEquals(List.of("SW-42", "SW-7", "SW-99"), keys);
		assertEquals(runId, GitTaskTrailerParser.extractRunId(formatted).orElseThrow());
	}

	@Test
	void contractHashIncludesContractRelevantCustomFieldsOnly() {
		UUID docId = UUID.randomUUID();
		String base = TaskContractHash.compute("Title", "Desc", "- [ ] Pass", List.of(docId));
		assertEquals(base, TaskContractHash.compute("Title", "Desc", "- [ ] Pass", List.of(docId), Map.of()));
		String withField = TaskContractHash.compute("Title", "Desc", "- [ ] Pass", List.of(docId),
			Map.of("repro_steps", "1. Click button"));
		assertNotEquals(base, withField);
	}

	@Test
	void transitionValidatorSupportsFastBacklogAndBlocksIncompleteReadyOrRun() {
		TaskTransitionValidator validator = new TaskTransitionValidator();
		TaskTypeDefinition bugType = new TaskTypeDefinition(
			UUID.randomUUID(),
			UUID.randomUUID(),
			"BUG",
			"Bug",
			"Defect ticket",
			"bug",
			List.of(
				new TaskFieldSchemaEntry("repro_steps", "Repro steps", TaskCustomFieldType.MARKDOWN,
					List.of(), null, TaskFieldRequiredAt.READY, true),
				new TaskFieldSchemaEntry("severity", "Severity", TaskCustomFieldType.SELECT,
					List.of("LOW", "HIGH"), "LOW", TaskFieldRequiredAt.READY, false)
			),
			Map.of("acceptanceCriteria", TaskFieldRequiredAt.IN_PROGRESS),
			TaskReviewPolicy.NONE,
			false,
			null,
			Instant.now(),
			Instant.now()
		);

		// Stage 1: BACKLOG brain-dump with only title succeeds even when READY/IN_PROGRESS fields are empty
		assertDoesNotThrow(() -> validator.validate(bugType,
			new TaskTransitionValidator.CandidateSnapshot(
				TaskStatus.BACKLOG, null, null, TaskAssigneeType.NONE,
				TaskPriority.MEDIUM, null, List.of(), Map.of("severity", "LOW")),
			false));

		// Stage 2: Moving BACKLOG -> TODO fails with structured 422 MISSING_REQUIRED_FIELDS for repro_steps
		ApiException readyEx = assertThrows(ApiException.class, () -> validator.validate(bugType,
			new TaskTransitionValidator.CandidateSnapshot(
				TaskStatus.TODO, null, null, TaskAssigneeType.NONE,
				TaskPriority.MEDIUM, null, List.of(), Map.of("severity", "LOW")),
			false));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, readyEx.status());
		assertEquals("MISSING_REQUIRED_FIELDS", readyEx.code());
		List<?> missingReady = (List<?>) readyEx.details().get("missingFields");
		assertEquals(1, missingReady.size());

		// Stage 2: Starting run checks assignee + acceptanceCriteria + repro_steps
		ApiException runEx = assertThrows(ApiException.class, () -> validator.validate(bugType,
			new TaskTransitionValidator.CandidateSnapshot(
				TaskStatus.TODO, null, null, TaskAssigneeType.NONE,
				TaskPriority.MEDIUM, null, List.of(), Map.of("severity", "LOW")),
			true));
		List<?> missingRun = (List<?>) runEx.details().get("missingFields");
		assertEquals(3, missingRun.size());

		// BLOCKED / CANCELLED always allowed without READY gates
		assertDoesNotThrow(() -> validator.validate(bugType,
			new TaskTransitionValidator.CandidateSnapshot(
				TaskStatus.CANCELLED, null, null, TaskAssigneeType.NONE,
				TaskPriority.MEDIUM, null, List.of(), Map.of()),
			false));
	}

	@Test
	void gitExecutionWorkspaceManagerInspectsBranchDiffAndMergesSafely(@TempDir Path tempDir) throws Exception {
		GitExecutionWorkspaceManager manager = new GitExecutionWorkspaceManager(tempDir);
		UUID companyId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		var ref = manager.prepareRunWorktree(companyId, "Test Co", runId, "main");
		Path wt = Path.of(ref.rootPath());

		Files.writeString(wt.resolve("README.md"), "# Portfolio Deliverable\nBuilt by Shiftwork\n", StandardCharsets.UTF_8);
		runGit(wt, "add", "README.md");
		String msg = GitTaskTrailerParser.appendTrailers("Add portfolio readme", "SW-12", runId);
		runGit(wt, "-c", "user.name=Shiftwork Agent", "-c", "user.email=agent@shiftwork.test",
			"commit", "-m", msg);

		var released = manager.releaseRunWorktree(companyId, runId, true, true);
		assertNotNull(released.headCommitSha());
		assertNotEquals(ref.baseCommitSha(), released.headCommitSha());

		RunDiffInspection diff = manager.inspectBranchDiff(companyId, ref.baseCommitSha(), released.headCommitSha(),
			true, 20, 32768);
		assertEquals(1, diff.diffStat().filesChanged());
		assertEquals(2, diff.diffStat().insertions());
		assertEquals(1, diff.commits().size());
		assertEquals(List.of("SW-12"), diff.commits().getFirst().taskKeys());
		assertEquals(runId, diff.commits().getFirst().runId());
		assertTrue(diff.patchText().contains("Portfolio Deliverable"));

		MergeBranchResult merged = manager.mergeRunBranch(companyId, runId, ref.branchName(), "main",
			"Merge SW-12 branch", "SW-12");
		assertTrue(merged.merged());
		assertFalse(merged.conflicted());
		assertEquals("main", merged.targetBranch());
		assertNotNull(merged.mergeCommitSha());
	}

	@Test
	void reviewPolicySkipsAlreadyDecidedAnyReviewerAndSurfacesChangesRequestedOnAllReviewers() {
		assertTrue(RunStatus.SUCCEEDED.isTerminal());
		assertFalse(RunStatus.RUNNING.isTerminal());

		TaskReviewRepository reviews = Mockito.mock(TaskReviewRepository.class);
		TaskReviewService service = new TaskReviewService(
			reviews,
			Mockito.mock(CompanyService.class),
			Mockito.mock(AgentService.class),
			null, null, null, null,
			Mockito.mock(AuditService.class));

		UUID companyId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		UUID user1 = UUID.randomUUID();
		UUID agent2 = UUID.randomUUID();

		Summary summaryAny = new Summary(
			taskId, companyId, "SW-100", "Review test", TaskStatus.IN_REVIEW, TaskPriority.MEDIUM,
			TaskActorType.USER, new TaskActorSummary(user1, TaskActorType.USER, "Owner", null, null, null),
			TaskAssigneeType.NONE, null, null, null, null, null, null,
			null, null, false, 1, false, 1, List.of(), 2, Instant.now(),
			null, 0, null, null, 0, 0, 0, 0, false,
			null, "GENERAL", "General", TaskReviewPolicy.ANY_REVIEWER, null);
		List<TaskParticipant> designated = List.of(
			new TaskParticipant(UUID.randomUUID(), TaskParticipantType.USER, user1, null, "Alice", null,
				TaskParticipantRole.REVIEWER, null, null, null, TaskActorType.USER, "Owner", Instant.now()),
			new TaskParticipant(UUID.randomUUID(), TaskParticipantType.AGENT, null, agent2, "Eval Agent", null,
				TaskParticipantRole.REVIEWER, null, null, AgentStatus.ACTIVE, TaskActorType.USER, "Owner", Instant.now())
		);
		Detail taskAny = new Detail(
			summaryAny, "Desc", "Goal", List.of(), null, null, null, "Owner", Instant.now(),
			null, null, null, user1, null, null, user1, null, null, null,
			"- [ ] Check", "hash", Instant.now(), null, null, null, designated, null, null, Map.of());

		when(reviews.listByTask(companyId, taskId, 1)).thenReturn(List.of(
			new TaskReviewDecision(UUID.randomUUID(), companyId, taskId, null, null, 1,
				TaskParticipantType.USER, user1, null, "Alice", TaskReviewOutcome.APPROVED, "LGTM", false, Instant.now()),
			new TaskReviewDecision(UUID.randomUUID(), companyId, taskId, null, null, 1,
				TaskParticipantType.AGENT, null, agent2, "Eval Agent", TaskReviewOutcome.CHANGES_REQUESTED, "Fix edge", false, Instant.now())
		));

		TaskReviewStatusView anyView = service.evaluatePolicy(companyId, taskAny, TaskReviewPolicy.ANY_REVIEWER, 1);
		assertFalse(anyView.satisfied());
		// B-12: Alice already approved and Eval Agent already has CHANGES_REQUESTED -> zero duplicate or bogus PENDING rows
		assertEquals(1, anyView.pendingReviewers().size());
		assertEquals("CHANGES_REQUESTED", anyView.pendingReviewers().getFirst().status());
		assertEquals("Eval Agent", anyView.pendingReviewers().getFirst().name());

		// B-12: ALL_REVIEWERS with empty designatedReviewers surfaces explicit CHANGES_REQUESTED reviewer
		Detail taskNoDesignated = new Detail(
			summaryAny, "Desc", "Goal", List.of(), null, null, null, "Owner", Instant.now(),
			null, null, null, user1, null, null, user1, null, null, null,
			"- [ ] Check", "hash", Instant.now(), null, null, null, List.of(), null, null, Map.of());
		TaskReviewStatusView allView = service.evaluatePolicy(companyId, taskNoDesignated, TaskReviewPolicy.ALL_REVIEWERS, 1);
		assertFalse(allView.satisfied());
		assertEquals(1, allView.pendingReviewers().size());
		assertEquals("Eval Agent", allView.pendingReviewers().getFirst().name());
		assertEquals("CHANGES_REQUESTED", allView.pendingReviewers().getFirst().status());
	}

	private static void runGit(Path dir, String... args) throws Exception {
		var cmd = new java.util.ArrayList<String>();
		cmd.add("git");
		cmd.addAll(List.of(args));
		Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
		byte[] out = p.getInputStream().readAllBytes();
		assertEquals(0, p.waitFor(), "git failed: " + new String(out, StandardCharsets.UTF_8));
	}
}
