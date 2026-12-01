package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.domain.GitTaskTrailerParser;
import com.shiftwork.domain.WorkspaceRef;
import com.shiftwork.tools.ToolGrantService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.enabled=false",
	"shiftwork.local-chatgpt.enabled=false",
	"shiftwork.local-cli.enabled=false"
})
@AutoConfigureMockMvc
class Phase4TasksIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static Path storageRoot;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private PostgreSQLContainer postgres;

	@Autowired
	private CompanyWorkspaceService workspaceService;

	@Autowired
	private ToolGrantService toolGrants;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		storageRoot = Files.createTempDirectory("shiftwork-phase4-it-");
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("shiftwork.storage-dir", () -> storageRoot.toAbsolutePath().toString());
	}

	@AfterAll
	static void cleanup() {
		if (storageRoot != null) {
			ProcessUtils.deleteRecursively(storageRoot);
		}
	}

	static boolean isDockerAvailable() {
		try {
			DockerClientFactory.instance().client();
			return true;
		} catch (Throwable ex) {
			return false;
		}
	}

	@Test
	void taskTypesTwoStageGatesTriageWorkProductsAndMultiReviewerSignOffsWorkEndToEnd() throws Exception {
		String ownerToken = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "owner4@shiftwork.test").claim("user_metadata", Map.of("display_name", "Owner Four")));
		String strangerToken = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "stranger4@shiftwork.test").claim("user_metadata", Map.of("display_name", "Stranger Four")));

		String companyId = postJson("/api/companies", ownerToken,
			"{\"name\":\"Phase 4 Labs\",\"goal\":\"Deliver rigorous Jira-grade tasks\"}", 201)
			.get("id").asString();

		// Agents: Engineer (author/worker) and Reviewer (peer evaluator)
		String engineerId = postJson("/api/companies/" + companyId + "/agents", ownerToken, """
			{"name":"Dev Engineer","jobTitle":"Backend Engineer","roleType":"ENGINEER"}
			""", 201).get("id").asString();
		String reviewerAgentId = postJson("/api/companies/" + companyId + "/agents", ownerToken, """
			{"name":"Peer Evaluator","jobTitle":"Independent Reviewer","roleType":"LEAD"}
			""", 201).get("id").asString();

		// Feature 4.1: Built-in task types + custom INCIDENT task type + schema validation
		JsonNode types = getJson("/api/companies/" + companyId + "/task-types", ownerToken, 200);
		assertTrue(types.size() >= 5, "Company should auto-seed built-in task types");
		// Stranger cannot access company's task types -> 404
		getJson("/api/companies/" + companyId + "/task-types", strangerToken, 404);

		JsonNode incidentType = postJson("/api/companies/" + companyId + "/task-types", ownerToken, json.writeValueAsString(Map.of(
			"key", "INCIDENT",
			"name", "Incident",
			"description", "Production incident investigation and remediation",
			"fieldSchema", List.of(
				Map.of("key", "impact_scope", "label", "Impact Scope", "type", "TEXT",
					"options", List.of(), "requiredAt", "READY", "contractRelevant", true),
				Map.of("key", "severity_tier", "label", "Severity Tier", "type", "SELECT",
					"options", List.of("SEV1", "SEV2", "SEV3"), "defaultValue", "SEV2",
					"requiredAt", "READY", "contractRelevant", false)
			),
			"coreFieldRules", Map.of("acceptanceCriteria", "READY"),
			"reviewPolicy", "ALL_REVIEWERS"
		)), 201);
		String incidentTypeId = incidentType.get("id").asString();
		assertEquals("INCIDENT", incidentType.get("key").asString());
		assertEquals("ALL_REVIEWERS", incidentType.get("reviewPolicy").asString());

		// Invalid SELECT option fails cleanly -> 422 INVALID_CUSTOM_FIELD
		postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Invalid select option",
			"taskTypeKey", "INCIDENT",
			"status", "BACKLOG",
			"customFields", Map.of("severity_tier", "SEV99")
		)), 422);

		// Feature 4.2: Fast BACKLOG capture succeeds even when READY fields (impact_scope, acceptanceCriteria) are empty
		JsonNode backlogBug = postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Fix production auth crash bug",
			"taskTypeKey", "BUG",
			"status", "BACKLOG"
		)), 201);
		String bugTaskId = backlogBug.get("id").asString();
		String ownerUserId = backlogBug.get("createdByUserId").asString();
		assertEquals("BUG", backlogBug.get("taskTypeKey").asString());
		assertEquals("BACKLOG", backlogBug.get("status").asString());
		assertEquals("MEDIUM", backlogBug.get("customFields").get("severity").asString());

		// Promoting BACKLOG -> TODO fails with structured 422 MISSING_REQUIRED_FIELDS (repro_steps)
		JsonNode gateTodoFail = patchJson("/api/companies/" + companyId + "/tasks/" + bugTaskId, ownerToken,
			"{\"status\":\"TODO\"}", 422);
		assertEquals("MISSING_REQUIRED_FIELDS", gateTodoFail.get("code").asString());
		assertEquals("repro_steps", gateTodoFail.get("details").get("missingFields").get(0).get("fieldKey").asString());

		// Create matching company document + call non-destructive AI Triage Prep
		String docId = postJson("/api/companies/" + companyId + "/docs", ownerToken,
			"{\"title\":\"Auth Crash Runbook\",\"content\":\"Steps to recover auth crash service.\"}", 201)
			.get("id").asString();

		JsonNode suggestion = postJson("/api/companies/" + companyId + "/tasks/" + bugTaskId + "/triage-suggest",
			ownerToken, "{}", 200);
		assertFalse(suggestion.get("acceptanceCriteria").asString().isBlank());
		assertEquals(engineerId, suggestion.get("assignedAgentId").asString());
		assertEquals(docId, suggestion.get("linkedDocIds").get(0).asString());
		assertTrue(suggestion.get("customFields").hasNonNull("repro_steps"));

		// Verify triage-suggest did NOT mutate the task
		JsonNode stillBacklog = getJson("/api/companies/" + companyId + "/tasks/" + bugTaskId, ownerToken, 200);
		assertEquals("BACKLOG", stillBacklog.get("status").asString());
		assertTrue(stillBacklog.get("acceptanceCriteria").isNull());

		// Starting a run while incomplete -> 422 MISSING_REQUIRED_FIELDS
		JsonNode runGateFail = postJson("/api/companies/" + companyId + "/tasks/" + bugTaskId + "/runs", ownerToken,
			json.writeValueAsString(Map.of("agentId", engineerId, "allowManualFallback", true)), 422);
		assertEquals("MISSING_REQUIRED_FIELDS", runGateFail.get("code").asString());

		// Apply triage fields and promote to TODO -> then IN_PROGRESS
		JsonNode readyBug = patchJson("/api/companies/" + companyId + "/tasks/" + bugTaskId, ownerToken, json.writeValueAsString(Map.of(
			"status", "TODO",
			"acceptanceCriteria", suggestion.get("acceptanceCriteria").asString(),
			"linkedDocIds", List.of(docId),
			"customFields", Map.of("repro_steps", suggestion.get("customFields").get("repro_steps").asString()),
			"assignedAgentId", engineerId
		)), 200);
		assertEquals("TODO", readyBug.get("status").asString());
		int contractBeforeNonContractEdit = readyBug.get("contractVersion").asInt();

		// Non-contract field edit (severity) does NOT bump contractVersion; contract-relevant field edit (repro_steps) DOES bump contractVersion
		JsonNode afterSeverityEdit = patchJson("/api/companies/" + companyId + "/tasks/" + bugTaskId, ownerToken,
			"{\"customFields\":{\"severity\":\"HIGH\"}}", 200);
		assertEquals(contractBeforeNonContractEdit, afterSeverityEdit.get("contractVersion").asInt());
		assertEquals("HIGH", afterSeverityEdit.get("customFields").get("severity").asString());

		JsonNode afterReproEdit = patchJson("/api/companies/" + companyId + "/tasks/" + bugTaskId, ownerToken,
			"{\"customFields\":{\"repro_steps\":\"1. Call /auth/token\\n2. Observe 500 error\"}}", 200);
		assertEquals(contractBeforeNonContractEdit + 1, afterReproEdit.get("contractVersion").asInt());

		JsonNode bugRevisions = getJson("/api/companies/" + companyId + "/tasks/" + bugTaskId + "/contract-revisions", ownerToken, 200);
		assertTrue(bugRevisions.get(0).get("customFields").hasNonNull("repro_steps"));

		// Create INCIDENT task requiring ALL_REVIEWERS + run worktree commit & work-products test
		JsonNode incidentTask = postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Resolve API latency incident",
			"taskTypeId", incidentTypeId,
			"status", "TODO",
			"assignedAgentId", engineerId,
			"acceptanceCriteria", "- [ ] Add cache\n- [ ] Verify latency drops under 50ms",
			"customFields", Map.of("impact_scope", "GET /api/orders latency spike")
		)), 201);
		String incTaskId = incidentTask.get("id").asString();
		String incTaskKey = incidentTask.get("issueKey").asString();

		// Feature 4.3: Provision real Git worktree for run, commit with Shiftwork-Task trailer, complete run, verify auto-ingested work products + merge
		JsonNode runCreated = postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/runs", ownerToken,
			json.writeValueAsString(Map.of("allowManualFallback", false)), 201);
		UUID runId = UUID.fromString(runCreated.get("id").asString());

		WorkspaceRef wtRef = workspaceService.prepareRunWorktree(UUID.fromString(companyId), runId);
		Path wtPath = Path.of(wtRef.rootPath());
		Files.writeString(wtPath.resolve("latency-fix.txt"), "Enabled read-through cache for orders\n", StandardCharsets.UTF_8);
		runGit(wtPath, "add", "latency-fix.txt");
		String commitMsg = GitTaskTrailerParser.appendTrailers("Cache orders endpoint", incTaskKey, runId);
		runGit(wtPath, "-c", "user.name=Dev Engineer", "-c", "user.email=eng@shiftwork.test",
			"commit", "-m", commitMsg);
		String headSha = runGitOutput(wtPath, "rev-parse", "HEAD");
		var release = workspaceService.releaseRunWorktree(UUID.fromString(companyId), runId, true, true);
		assertEquals(headSha, release.headCommitSha());

		// Simulate runner claiming & completing the run or direct service completion -> use Runner protocol OR insertWorktree outcome?
		// Simulate server run completion via direct DB status transition or insert a local runner and post /complete!
		// Even simpler: register a runner claim/complete OR trigger runner completion payload via SQL claim + POST /complete!
		String pairingCode = postJson("/api/runners/pairing-codes", ownerToken,
			json.writeValueAsString(Map.of("runnerLabel", "Phase4 Runner", "companyId", companyId)), 201)
			.get("pairingCode").asString();
		String runnerToken = "Bearer " + postJson("/api/runner/pair", null, json.writeValueAsString(Map.of(
			"pairingCode", pairingCode,
			"name", "Mac",
			"hostname", "host",
			"osLabel", "macOS",
			"cliVersion", "1.0.0",
			"detectedProviders", List.of("OPENAI"),
			"supportedAuthKinds", List.of("LOCAL_API_KEY")
		)), 201).get("runnerToken").asString();

		// Update run row in DB to RUNNING leased by this runner so /api/runner/runs/{id}/complete works end-to-end
		UUID runnerId;
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			 var st = conn.createStatement()) {
			var rs = st.executeQuery("select id from shiftwork_runtime.local_runners where company_id = '" + companyId + "' limit 1");
			assertTrue(rs.next());
			runnerId = UUID.fromString(rs.getString(1));
			st.executeUpdate("update shiftwork_work.task_runs set status = 'RUNNING', runner_id = '" + runnerId
				+ "', base_branch = '" + wtRef.baseBranch() + "', base_commit_sha = '" + wtRef.baseCommitSha()
				+ "', run_branch = '" + wtRef.branchName() + "' where id = '" + runId + "'");
		}
		postJson("/api/runner/runs/" + runId + "/complete", runnerToken, json.writeValueAsString(Map.of(
			"terminalStatus", "SUCCEEDED",
			"summary", "Added cache layer",
			"outputText", "Latency improved",
			"workspace", Map.of(
				"runBranch", wtRef.branchName(),
				"baseCommitSha", wtRef.baseCommitSha(),
				"headCommitSha", headSha,
				"hasChanges", true
			)
		)), 200);

		JsonNode workProducts = getJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/work-products", ownerToken, 200);
		assertEquals(2, workProducts.size(), "Expected auto-ingested BRANCH + COMMIT work products");
		String branchWpId = null;
		for (JsonNode wp : workProducts) {
			if ("BRANCH".equals(wp.get("productType").asString())) {
				branchWpId = wp.get("id").asString();
				assertTrue(wp.get("isPrimary").asBoolean());
				assertEquals(1, wp.get("diffStat").get("filesChanged").asInt());
				assertEquals("READY_FOR_REVIEW", wp.get("status").asString());
			} else if ("COMMIT".equals(wp.get("productType").asString())) {
				assertEquals(headSha, wp.get("commitSha").asString());
				assertEquals(incTaskKey, wp.get("metadata").get("taskKeys").get(0).asString());
			}
		}
		assertNotNull(branchWpId);

		// Verify diff endpoint & compact counts on TaskSummary
		JsonNode diffView = getJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/work-products/" + branchWpId + "/diff",
			ownerToken, 200);
		assertTrue(diffView.get("patchText").asString().contains("Enabled read-through cache"));

		// Also link an external GitHub PR work product & verify workProductSummary counts on TaskSummary
		JsonNode prWp = postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/work-products", ownerToken, json.writeValueAsString(Map.of(
			"productType", "PULL_REQUEST",
			"provider", "GITHUB",
			"externalId", "shiftwork/core#101",
			"title", "PR #101: Cache orders endpoint",
			"url", "https://github.com/shiftwork/core/pull/101",
			"status", "READY_FOR_REVIEW"
		)), 201);
		assertNotNull(prWp.get("externalObjectId").asString());

		JsonNode incSummaryFromList = getJson("/api/companies/" + companyId + "/tasks?taskTypeKey=INCIDENT", ownerToken, 200).get(0);
		assertEquals(1, incSummaryFromList.get("workProductSummary").get("branchCount").asInt());
		assertEquals(1, incSummaryFromList.get("workProductSummary").get("commitCount").asInt());
		assertEquals(1, incSummaryFromList.get("workProductSummary").get("prCount").asInt());

		// Merge the branch work product into main cleanly!
		JsonNode mergeResult = postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/work-products/" + branchWpId + "/merge",
			ownerToken, "{\"commitMessage\":\"Approve & merge latency fix\"}", 200);
		assertEquals("MERGED", mergeResult.get("workProduct").get("status").asString());
		assertEquals("main", mergeResult.get("targetBranch").asString());

		// Feature 4.4: Multi-Reviewer Sign-Off Stages (ALL_REVIEWERS + contractVersion staleness + CHANGES_REQUESTED)
		// Designate Owner + Peer Evaluator as REVIEWER participants
		postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/participants", ownerToken, json.writeValueAsString(Map.of(
			"participantType", "USER", "userId", ownerUserId, "role", "REVIEWER"
		)), 201);
		postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/participants", ownerToken, json.writeValueAsString(Map.of(
			"participantType", "AGENT", "agentId", reviewerAgentId, "role", "REVIEWER"
		)), 201);

		// Move task to IN_REVIEW
		patchJson("/api/companies/" + companyId + "/tasks/" + incTaskId, ownerToken, "{\"status\":\"IN_REVIEW\"}", 200);

		// Marking DONE fails -> 422 REVIEW_REQUIRED listing both pending reviewers
		JsonNode reviewFail = patchJson("/api/companies/" + companyId + "/tasks/" + incTaskId, ownerToken, "{\"status\":\"DONE\"}", 422);
		assertEquals("REVIEW_REQUIRED", reviewFail.get("code").asString());
		assertEquals(2, reviewFail.get("details").get("pendingReviewers").size());

		// Author/assignee agent self-approval is forbidden -> 403 SELF_REVIEW_FORBIDDEN
		UUID engRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + bugTaskId + "/runs", ownerToken,
			"{\"allowManualFallback\":true}", 201).get("id").asString());
		String engToolToken = "Bearer " + toolGrants.mintAgentRunToken(engRunId, UUID.fromString(engineerId)).orElseThrow();
		postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + incTaskId + "/reviews", engToolToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"Looks good to me\"}", 403);

		// Peer Evaluator submits APPROVED via agent-tools D-129 endpoint
		String reviewContextTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			json.writeValueAsString(Map.of("title", "Evaluator Session Task", "assignedAgentId", reviewerAgentId)), 201)
			.get("id").asString();
		UUID revRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + reviewContextTaskId + "/runs", ownerToken,
			"{\"allowManualFallback\":true}", 201).get("id").asString());
		String revToolToken = "Bearer " + toolGrants.mintAgentRunToken(revRunId, UUID.fromString(reviewerAgentId)).orElseThrow();

		// HUMAN_REQUIRED policy forbids agent approvals -> 403 HUMAN_REVIEW_REQUIRED
		String humanOnlyTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Release signoff",
			"status", "IN_REVIEW",
			"assignedAgentId", engineerId,
			"reviewPolicy", "HUMAN_REQUIRED"
		)), 201).get("id").asString();
		postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + humanOnlyTaskId + "/reviews", revToolToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"Agent trying human-required gate\"}", 403);

		JsonNode peerApprovalV1 = postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + incTaskId + "/reviews", revToolToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"Diff and tests verified\"}", 201);
		assertEquals(1, peerApprovalV1.get("contractVersion").asInt());

		// Owner submits CHANGES_REQUESTED -> moves task back to TODO, logs task.changes_requested, wakes Engineer
		JsonNode changesReq = postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/reviews", ownerToken,
			"{\"outcome\":\"CHANGES_REQUESTED\",\"note\":\"Also verify cold cache fallback\"}", 201);
		assertEquals("CHANGES_REQUESTED", changesReq.get("outcome").asString());
		JsonNode incAfterChangesReq = getJson("/api/companies/" + companyId + "/tasks/" + incTaskId, ownerToken, 200);
		assertEquals("TODO", incAfterChangesReq.get("status").asString());

		JsonNode incActivity = getJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/activity", ownerToken, 200);
		assertTrue(incActivity.get("items").toString().contains("task.changes_requested"));

		// Spec edit bumps contractVersion to 2 -> v1 Peer approval automatically becomes stale: true
		JsonNode incV2 = patchJson("/api/companies/" + companyId + "/tasks/" + incTaskId, ownerToken,
			json.writeValueAsString(Map.of(
				"status", "IN_REVIEW",
				"acceptanceCriteria", "- [ ] Add cache\n- [ ] Handle cold cache fallback"
			)), 200);
		assertEquals(2, incV2.get("contractVersion").asInt());

		JsonNode reviewsAfterV2 = getJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/reviews", ownerToken, 200);
		assertEquals(2, reviewsAfterV2.size());
		assertTrue(reviewsAfterV2.get(0).get("stale").asBoolean(), "Prior v1 decisions must be marked stale after contract v2");
		assertTrue(reviewsAfterV2.get(1).get("stale").asBoolean());

		// Also verify /review-decisions alias returns identical data
		JsonNode reviewsAlias = getJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/review-decisions", ownerToken, 200);
		assertEquals(2, reviewsAlias.size());

		// Both reviewers approve v2 -> DONE succeeds!
		postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + incTaskId + "/reviews", revToolToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"Verified v2 fallback\"}", 201);
		// Still blocked -> Owner hasn't approved v2 yet
		patchJson("/api/companies/" + companyId + "/tasks/" + incTaskId, ownerToken, "{\"status\":\"DONE\"}", 422);

		postJson("/api/companies/" + companyId + "/tasks/" + incTaskId + "/reviews", ownerToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"Ship it\"}", 201);
		JsonNode doneTask = patchJson("/api/companies/" + companyId + "/tasks/" + incTaskId, ownerToken,
			"{\"status\":\"DONE\"}", 200);
		assertEquals("DONE", doneTask.get("status").asString());

		// Verify Flyway V19 and V21 applied cleanly
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			 var st = conn.createStatement();
			 var rs = st.executeQuery("select count(*) from flyway_schema_history where success = true and version in ('19', '21')")) {
			assertTrue(rs.next());
			assertEquals(2, rs.getInt(1));
		}
	}

	@Test
	void masterReviewRegressionGatesTypeSwitchingBlockUnblockSelfReviewAndWorkProducts() throws Exception {
		String ownerToken = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "mr4@shiftwork.test").claim("user_metadata", Map.of("display_name", "Master Reviewer Four")));
		String companyId = postJson("/api/companies", ownerToken, "{\"name\":\"MR Phase4 Labs\"}", 201).get("id").asString();
		String engId = postJson("/api/companies/" + companyId + "/agents", ownerToken,
			"{\"name\":\"Eng One\",\"jobTitle\":\"Engineer\"}", 201).get("id").asString();
		String otherEngId = postJson("/api/companies/" + companyId + "/agents", ownerToken,
			"{\"name\":\"Eng Two\",\"jobTitle\":\"Engineer Two\"}", 201).get("id").asString();
		String peerRevId = postJson("/api/companies/" + companyId + "/agents", ownerToken,
			"{\"name\":\"Peer Reviewer\",\"jobTitle\":\"Reviewer\"}", 201).get("id").asString();

		// B-03: Creating a task directly in DONE under HUMAN_REQUIRED must reject with 422 REVIEW_REQUIRED
		JsonNode createDoneFail = postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Direct done bypass",
			"status", "DONE",
			"reviewPolicy", "HUMAN_REQUIRED"
		)), 422);
		assertEquals("REVIEW_REQUIRED", createDoneFail.get("code").asString());

		// B-04 + MR-D04: Switching taskTypeKey via PATCH updates type and prunes stale customFields
		JsonNode codeTask = postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Migrate payment client",
			"taskTypeKey", "CODE_CHANGE",
			"status", "TODO",
			"assignedAgentId", engId,
			"customFields", Map.of("target_repo_area", "payments/", "branch_strategy", "WORKTREE_BRANCH")
		)), 201);
		String taskId = codeTask.get("id").asString();
		JsonNode switchedBug = patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerToken, json.writeValueAsString(Map.of(
			"taskTypeKey", "BUG",
			"customFields", Map.of("repro_steps", "1. Call checkout\n2. Observe 500")
		)), 200);
		assertEquals("BUG", switchedBug.get("taskTypeKey").asString());
		assertFalse(switchedBug.get("customFields").has("target_repo_area"), "Stale old-type key must be pruned on type switch");
		assertEquals("MEDIUM", switchedBug.get("customFields").get("severity").asString(), "New type schema default applied");

		// B-05: /block & /unblock must preserve BUG type, customFields, and NOT spuriously bump contractVersion
		int vBeforeBlock = switchedBug.get("contractVersion").asInt();
		JsonNode blocked1 = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/block", ownerToken, json.writeValueAsString(Map.of(
			"waitingOnType", "AGENT",
			"waitingOnAgentId", otherEngId,
			"blockedReason", "WAITING_ON_DEPENDENCY",
			"nextAction", "First check"
		)), 200);
		assertEquals(vBeforeBlock, blocked1.get("contractVersion").asInt(), "Blocking must not corrupt contractVersion");
		assertEquals("BUG", blocked1.get("taskTypeKey").asString());
		// Updating nextAction while already BLOCKED must persist cleanly
		JsonNode blocked2 = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/block", ownerToken, json.writeValueAsString(Map.of(
			"waitingOnType", "AGENT",
			"waitingOnAgentId", otherEngId,
			"blockedReason", "WAITING_ON_DEPENDENCY",
			"nextAction", "Updated next action"
		)), 200);
		assertEquals("Updated next action", blocked2.get("blockedDescriptor").get("nextAction").asString());

		// B-05: Unblocking straight to DONE when reviewPolicy = HUMAN_REQUIRED enforces 422 REVIEW_REQUIRED
		patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerToken,
			"{\"reviewPolicy\":\"HUMAN_REQUIRED\"}", 200);
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/unblock", ownerToken,
			"{\"targetStatus\":\"DONE\"}", 422);

		// B-02: TODO -> DONE enforces READY/IN_PROGRESS field gates
		JsonNode incompleteBug = postJson("/api/companies/" + companyId + "/tasks", ownerToken, json.writeValueAsString(Map.of(
			"title", "Incomplete Bug",
			"taskTypeKey", "BUG",
			"status", "BACKLOG"
		)), 201);
		patchJson("/api/companies/" + companyId + "/tasks/" + incompleteBug.get("id").asString(), ownerToken,
			"{\"status\":\"DONE\"}", 422);

		// B-01: Editing acceptanceCriteria AND status=DONE in same PATCH must reject with 422 REVIEW_REQUIRED even if approved on v-old
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/unblock", ownerToken,
			"{\"targetStatus\":\"IN_REVIEW\"}", 200);
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/reviews", ownerToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"Approved before spec change\"}", 201);
		JsonNode singlePatchBypassAttempt = patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerToken,
			"{\"acceptanceCriteria\":\"Changed requirement last second\",\"status\":\"DONE\"}", 422);
		assertEquals("REVIEW_REQUIRED", singlePatchBypassAttempt.get("code").asString());

		// B-12: Work products stay READY_FOR_REVIEW on partial ALL_REVIEWERS approval, and self-review stays blocked after reassignment
		JsonNode currentTask = getJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerToken, 200);
		String engRunId = (!currentTask.path("activeRunId").isNull() && !currentTask.path("activeRunId").asString().isBlank())
			? currentTask.get("activeRunId").asString()
			: postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/runs", ownerToken,
				"{\"allowManualFallback\":true}", 201).get("id").asString();
		String engToolToken = "Bearer " + toolGrants.mintAgentRunToken(UUID.fromString(engRunId), UUID.fromString(engId)).orElseThrow();
		JsonNode agentWp = postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + taskId + "/work-products",
			engToolToken, json.writeValueAsString(Map.of(
				"productType", "PREVIEW_URL",
				"title", "Staging Preview",
				"url", "/runs/preview/123",
				"status", "READY_FOR_REVIEW"
			)), 201);

		// Reassign task to Eng Two, set ALL_REVIEWERS, and update acceptanceCriteria -> v3 (makes v2 Owner approval stale)
		patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerToken,
			json.writeValueAsString(Map.of(
				"assignedAgentId", otherEngId,
				"reviewPolicy", "ALL_REVIEWERS",
				"acceptanceCriteria", "All reviewers must approve v3"
			)), 200);
		String ownerUserId = codeTask.get("createdByUserId").asString();
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants", ownerToken,
			json.writeValueAsString(Map.of("participantType", "USER", "userId", ownerUserId, "role", "REVIEWER")), 201);
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants", ownerToken,
			json.writeValueAsString(Map.of("participantType", "AGENT", "agentId", peerRevId, "role", "REVIEWER")), 201);

		// Eng One (original run/work-product author, no longer assignee) STILL cannot approve after reassignment -> 403 SELF_REVIEW_FORBIDDEN
		postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + taskId + "/reviews", engToolToken,
			json.writeValueAsString(Map.of("outcome", "APPROVED", "workProductId", agentWp.get("id").asString())), 403);

		// Peer Reviewer approves (1 of 2 under ALL_REVIEWERS): work product must NOT become APPROVED prematurely!
		String revTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			json.writeValueAsString(Map.of("title", "Rev Session", "assignedAgentId", peerRevId)), 201).get("id").asString();
		UUID revRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + revTaskId + "/runs", ownerToken,
			"{\"allowManualFallback\":true}", 201).get("id").asString());
		String revToolToken = "Bearer " + toolGrants.mintAgentRunToken(revRunId, UUID.fromString(peerRevId)).orElseThrow();
		postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + taskId + "/reviews", revToolToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"1st approval\"}", 201);
		JsonNode wpsAfterOne = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/work-products", ownerToken, 200);
		assertEquals("READY_FOR_REVIEW", wpsAfterOne.get(0).get("status").asString());

		// Second approval completes ALL_REVIEWERS -> work product transitions to APPROVED
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/reviews", ownerToken,
			"{\"outcome\":\"APPROVED\",\"note\":\"2nd approval\"}", 201);
		JsonNode wpsAfterBoth = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/work-products", ownerToken, 200);
		assertEquals("APPROVED", wpsAfterBoth.get(0).get("status").asString());

		// B-13: Block protocol-relative //evil.com and javascript: URLs on create AND update, plus block merging main into itself
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/work-products", ownerToken, json.writeValueAsString(Map.of(
			"productType", "PREVIEW_URL", "title", "Evil", "url", "//evil.example/phish"
		)), 422);
		patchJson("/api/companies/" + companyId + "/tasks/" + taskId + "/work-products/" + agentWp.get("id").asString(),
			ownerToken, "{\"url\":\"javascript:alert(1)\"}", 422);
		JsonNode mainBranchWp = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/work-products", ownerToken,
			json.writeValueAsString(Map.of("productType", "BRANCH", "title", "main", "branchName", "main")), 201);
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/work-products/" + mainBranchWp.get("id").asString() + "/merge",
			ownerToken, "{}", 422);

		// B-15 #1: Chat turn-into-task captures in BACKLOG even when default task type requires READY fields
		JsonNode generalType = getJson("/api/companies/" + companyId + "/task-types", ownerToken, 200);
		String generalTypeId = null;
		for (JsonNode t : generalType) {
			if ("GENERAL".equals(t.get("key").asString())) generalTypeId = t.get("id").asString();
		}
		assertNotNull(generalTypeId);
		patchJson("/api/companies/" + companyId + "/task-types/" + generalTypeId, ownerToken,
			json.writeValueAsString(Map.of("coreFieldRules", Map.of("acceptanceCriteria", "READY"))), 200);
		JsonNode chatThread = postJson("/api/companies/" + companyId + "/chat/threads", ownerToken,
			"{\"threadKind\":\"COMPANY_CHANNEL\",\"title\":\"Sprint Discussion\"}", 201);
		JsonNode chatMsg = postJson("/api/companies/" + companyId + "/chat/threads/" + chatThread.get("id").asString() + "/messages",
			ownerToken, "{\"body\":\"Capture this action item from discussion\"}", 201);
		String chatMsgId = chatMsg.get("userMessage").get("id").asString();
		JsonNode turnedTask = postJson("/api/companies/" + companyId + "/chat/messages/" + chatMsgId + "/turn-into-task",
			ownerToken, "{}", 201);
		assertEquals("BACKLOG", turnedTask.get("status").asString());
	}

	private static void runGit(Path dir, String... args) throws Exception {
		var cmd = new java.util.ArrayList<String>();
		cmd.add("git");
		cmd.addAll(List.of(args));
		Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
		byte[] out = p.getInputStream().readAllBytes();
		assertEquals(0, p.waitFor(), "git failed: " + new String(out, StandardCharsets.UTF_8));
	}

	private static String runGitOutput(Path dir, String... args) throws Exception {
		var cmd = new java.util.ArrayList<String>();
		cmd.add("git");
		cmd.addAll(List.of(args));
		Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
		byte[] out = p.getInputStream().readAllBytes();
		assertEquals(0, p.waitFor(), "git failed: " + new String(out, StandardCharsets.UTF_8));
		return new String(out, StandardCharsets.UTF_8).strip();
	}

	private JsonNode getJson(String path, String auth, int expectedStatus) throws Exception {
		var result = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth))
			.andExpect(status().is(expectedStatus))
			.andReturn();
		return json.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode postJson(String path, String auth, String body, int expectedStatus) throws Exception {
		var builder = post(path)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
		if (auth != null) {
			builder.header(HttpHeaders.AUTHORIZATION, auth);
		}
		var result = mvc.perform(builder)
			.andExpect(status().is(expectedStatus))
			.andReturn();
		String text = result.getResponse().getContentAsString();
		return text.isBlank() ? json.createObjectNode() : json.readTree(text);
	}

	private JsonNode patchJson(String path, String auth, String body, int expectedStatus) throws Exception {
		var result = mvc.perform(patch(path)
			.header(HttpHeaders.AUTHORIZATION, auth)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body))
			.andExpect(status().is(expectedStatus))
			.andReturn();
		return json.readTree(result.getResponse().getContentAsString());
	}
}
