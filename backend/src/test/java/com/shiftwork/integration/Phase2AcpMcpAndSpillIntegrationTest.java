package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.RunStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.enabled=false",
	"shiftwork.local-chatgpt.enabled=false",
	"shiftwork.local-cli.enabled=false"
})
@AutoConfigureMockMvc
class Phase2AcpMcpAndSpillIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static Path storageRoot;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private TaskRunRepository taskRuns;

	@Autowired
	private CompanyWorkspaceService workspaces;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		storageRoot = Files.createTempDirectory("shiftwork-phase2-it-");
		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 21);

		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("shiftwork.storage-dir", () -> storageRoot.toAbsolutePath().toString());
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(vaultBytes));
	}

	@AfterAll
	static void cleanup() throws Exception {
		if (tokenIssuer != null) tokenIssuer.close();
		ProcessUtils.deleteRecursively(storageRoot);
	}

	static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable ignored) {
			return false;
		}
	}

	@Test
	void acpCatalogMcpToolsSpillStoreAndInPlaceApprovalResumeEndToEnd() throws Exception {
		String ownerA = bearer("p2-owner-a@shiftwork.test");
		String ownerB = bearer("p2-owner-b@shiftwork.test");

		// 1. Runtime engine catalog lists Universal ACP engines cleanly
		JsonNode engines = getJson("/api/me/connections/engines", ownerA);
		assertTrue(engines.isArray() && engines.size() >= 3);
		assertEquals("codex-acp", engines.get(0).get("engineId").asString());

		// 2. Create company, pair runner, create local connection, agent with engineId, and task
		JsonNode company = postJson("/api/companies", ownerA, "{\"name\":\"Phase2 Co\",\"goal\":\"Build ACP\"}", 201);
		UUID companyId = UUID.fromString(company.get("id").asString());

		JsonNode companyEngines = getJson("/api/companies/" + companyId + "/runtime/engines", ownerA);
		assertTrue(companyEngines.size() >= 3);

		JsonNode pairing = postJson("/api/runners/pairing-codes", ownerA,
			"{\"runnerLabel\":\"Dev Mac\",\"companyId\":\"" + companyId + "\"}", 201);
		String pairingCode = pairing.get("pairingCode").asString();
		String runnerResBody = mvc.perform(post("/api/runner/pair")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(java.util.Map.of(
					"pairingCode", pairingCode,
					"name", "Dev Mac",
					"hostname", "macbook",
					"osLabel", "macOS",
					"cliVersion", "2.0.0",
					"detectedProviders", java.util.List.of("ANTHROPIC"),
					"supportedAuthKinds", java.util.List.of("LOCAL_CLAUDE_SUBSCRIPTION")
				))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		JsonNode pairedRunner = json.readTree(runnerResBody);
		UUID runnerId = UUID.fromString(pairedRunner.get("runnerId").asString());
		String runnerAuth = "Bearer " + pairedRunner.get("runnerToken").asString();

		mvc.perform(post("/api/runner/heartbeat")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Dev Mac\",\"hostname\":\"macbook\",\"osLabel\":\"macOS\",\"cliVersion\":\"2.0.0\",\"detectedProviders\":[\"ANTHROPIC\"],\"supportedAuthKinds\":[\"LOCAL_CLAUDE_SUBSCRIPTION\"]}"))
			.andExpect(status().isOk());

		String agentBody = mvc.perform(post("/api/companies/" + companyId + "/agents")
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(java.util.Map.of(
					"name", "ACP Engineer",
					"jobTitle", "Engineer",
					"provider", "ANTHROPIC",
					"engineId", "claude-agent-acp",
					"modelId", "claude-sonnet",
					"thinkingEffort", "MEDIUM",
					"runnerId", runnerId.toString(),
					"permissions", java.util.Map.of(
						"canPublishDocs", true,
						"canEditDocs", true,
						"canCreateTasks", true,
						"canAssignTasksWithinCompany", true,
						"canWebSearch", false,
						"requireApprovalForExternalSend", true,
						"requireApprovalForDocPublish", false,
						"taskCreationMode", "DIRECT"
					)
				))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID agentId = UUID.fromString(json.readTree(agentBody).get("id").asString());

		JsonNode conn = postJson("/api/me/connections", ownerA, json.writeValueAsString(java.util.Map.of(
			"label", "Local Claude",
			"provider", "ANTHROPIC",
			"authKind", "LOCAL_CLAUDE_SUBSCRIPTION",
			"scope", "USER_PERSONAL",
			"runnerId", runnerId.toString(),
			"isDefault", true
		)), 201);
		postJson("/api/me/connections/" + conn.get("id").asString() + "/verify", ownerA, "{}", 200);

		JsonNode task = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			json.writeValueAsString(java.util.Map.of(
				"title", "Wire ACP Runtime",
				"assignedAgentId", agentId.toString(),
				"priority", "HIGH"
			)), 201);
		UUID taskId = UUID.fromString(task.get("id").asString());

		JsonNode started = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/runs", ownerA, "{}", 201);
		UUID runId = UUID.fromString(started.get("id").asString());
		assertEquals("AWAITING_LOCAL_RUNNER", started.get("status").asString());

		// 3. Runner claims run and receives ACP context (engineId + capability mcpBridgeToken + 4KB cap)
		String claimBody = mvc.perform(post("/api/runner/runs/claim")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxRuns\":1,\"detectedProviders\":[\"ANTHROPIC\"]}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode claims = json.readTree(claimBody);
		assertEquals(1, claims.size());
		JsonNode claim = claims.get(0);
		assertEquals("claude-agent-acp", claim.path("acp").path("engineId").asString());
		assertEquals(4096, claim.path("acp").path("maxSpillInlineBytes").asInt());
		String mcpToken = claim.path("acp").path("mcpBridgeToken").asString();
		assertFalse(mcpToken.isBlank());

		// 4. Missing MCP token -> 401; valid MCP token invokes shiftwork-mcp endpoints & D-129 enforces Gmail denial
		mvc.perform(post("/api/mcp/tools/task-status")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isUnauthorized());

		mvc.perform(post("/api/mcp/tools/task-status")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isOk());

		String subBody = mvc.perform(post("/api/mcp/tools/create-subtask")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"Subtask from ACP MCP\"}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals("CREATED", json.readTree(subBody).get("outcomeStatus").asString());

		String pubBody = mvc.perform(post("/api/mcp/tools/publish-artifact")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"ACP Architecture\",\"content\":\"# Ready\"}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals("PUBLISHED", json.readTree(pubBody).get("outcomeStatus").asString());

		// Unauthorized Gmail fails deterministically with 403 TOOL_ACCESS_DENIED
		String gmailErr = mvc.perform(post("/api/mcp/tools/gmail-search")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"query\":\"from:boss\"}"))
			.andExpect(status().isForbidden())
			.andReturn().getResponse().getContentAsString();
		assertTrue(gmailErr.contains("TOOL_ACCESS_DENIED"));

		// 5. Large-Output Spill-Store >10 MB offloads cleanly, redacts secrets, supports paging + grep + MCP read + tenant ACL
		StringBuilder hugeLog = new StringBuilder(12_000_000);
		for (int i = 1; i <= 220_000; i++) {
			if (i == 80_000) {
				hugeLog.append("L80000 ERROR sk-testsecretvalue9876543210abcdef\n");
			} else {
				hugeLog.append("ok line ").append(i).append(" 0123456789abcdef0123456789abcdef\n");
			}
		}
		String spillCreatedJson = mvc.perform(post("/api/runner/runs/" + runId + "/spills")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(java.util.Map.of(
					"streamKind", "tool_output",
					"content", hugeLog.toString(),
					"stepId", "step-test-1",
					"toolName", "pytest"
				))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		JsonNode spillSummary = json.readTree(spillCreatedJson);
		UUID spillId = UUID.fromString(spillSummary.get("spillId").asString());
		assertTrue(spillSummary.get("byteSize").asLong() > 10_000_000L);
		assertTrue(spillSummary.get("previewText").asString().length() <= 2200);

		JsonNode paged = getJson("/api/companies/" + companyId + "/runs/" + runId + "/spills/" + spillId + "?startLine=79999&limit=3", ownerA);
		assertEquals(79999, paged.get("startOffset").asInt());
		assertTrue(paged.get("hasMore").asBoolean());
		assertFalse(paged.get("content").asString().contains("sk-testsecretvalue9876543210abcdef"));
		assertTrue(paged.get("content").asString().contains("[REDACTED_SECRET]"));

		JsonNode grepped = getJson("/api/companies/" + companyId + "/runs/" + runId + "/spills/" + spillId + "?grep=ERROR&limit=5", ownerA);
		assertEquals(1, grepped.get("matches").size());

		String mcpSpillPage = mvc.perform(post("/api/mcp/tools/spill-read")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"spillId\":\"" + spillId + "\",\"startLine\":1,\"limit\":2}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals(2, json.readTree(mcpSpillPage).get("endOffset").asInt());

		// Owner B cannot read Owner A's spills
		mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId + "/spills/" + spillId)
				.header(HttpHeaders.AUTHORIZATION, ownerB))
			.andExpect(status().isNotFound());

		// 6. ACP session registration + In-place Approval Escalation -> Decide -> Resume RUNNING
		mvc.perform(post("/api/runner/runs/" + runId + "/session")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"engineId\":\"claude-agent-acp\",\"acpSessionId\":\"sess-claude-99\",\"runtimePhase\":\"THINKING\"}"))
			.andExpect(status().isNoContent());

		String createdAprJson = mvc.perform(post("/api/runner/runs/" + runId + "/approvals")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"summary\":\"Allow bash test command\",\"riskTier\":\"MEDIUM\",\"acpPermissionRequestId\":\"rpc-42\",\"inPlace\":true}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID approvalId = UUID.fromString(json.readTree(createdAprJson).get("id").asString());

		var pausedRun = taskRuns.find(companyId, runId).orElseThrow();
		assertEquals(RunStatus.AWAITING_APPROVAL, pausedRun.status());
		assertEquals("sess-claude-99", pausedRun.acpSessionId());
		assertEquals(approvalId, pausedRun.pendingApprovalId());

		String decidedJson = mvc.perform(post("/api/companies/" + companyId + "/approvals/" + approvalId + "/decide")
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"decision\":\"APPROVED\",\"note\":\"Go ahead\",\"selectedOptionId\":\"allow-bash-1\"}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertTrue(json.readTree(decidedJson).get("runResumed").asBoolean());

		String runnerPollApr = mvc.perform(get("/api/runner/runs/" + runId + "/approvals/" + approvalId)
				.header(HttpHeaders.AUTHORIZATION, runnerAuth))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals("APPROVED", json.readTree(runnerPollApr).get("status").asString());
		assertEquals("allow-bash-1", json.readTree(runnerPollApr).get("acpSelectedOptionId").asString());

		var resumedRun = taskRuns.find(companyId, runId).orElseThrow();
		assertEquals(RunStatus.RUNNING, resumedRun.status());

		// Runner finishes cleanly after in-place resumption
		mvc.perform(post("/api/runner/runs/" + runId + "/complete")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"terminalStatus\":\"SUCCEEDED\",\"summary\":\"All checks green\",\"outputText\":\"Done!\"}"))
			.andExpect(status().isOk());
	}

	@Test
	void runnerBundleUploadPublishDocApprovalRejectCleanupStreamSpillAndCrossCompanyFairness() throws Exception {
		String ownerA = bearer("p2-fair-a@shiftwork.test");
		String ownerB = bearer("p2-fair-b@shiftwork.test");

		// Company A with concurrency cap 1 + Company B
		JsonNode coA = postJson("/api/companies", ownerA, "{\"name\":\"Fair Co A\",\"goal\":\"ACP\"}", 201);
		UUID companyAId = UUID.fromString(coA.get("id").asString());
		mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
				.patch("/api/companies/" + companyAId + "/workspace")
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxConcurrentRuns\":1}"))
			.andExpect(status().isOk());
		workspaces.ensureInitializedAndInspect(companyAId, "Fair Co A");

		JsonNode coB = postJson("/api/companies", ownerB, "{\"name\":\"Fair Co B\",\"goal\":\"ACP\"}", 201);
		UUID companyBId = UUID.fromString(coB.get("id").asString());
		postJson("/api/companies/" + companyBId + "/connections", ownerB,
			"{\"label\":\"Co B Key\",\"provider\":\"OPENAI\",\"authKind\":\"SERVER_API_KEY\",\"scope\":\"COMPANY_SHARED_ORG_API\",\"secretValue\":\"sk-fair-b-123456\",\"isDefault\":true}",
			201);
		postJson("/api/me/connections", ownerA,
			"{\"label\":\"A Personal Key\",\"provider\":\"OPENAI\",\"authKind\":\"SERVER_API_KEY\",\"secretValue\":\"sk-fair-a-123456\",\"isDefault\":true}",
			201);

		// Pair runner for Company A
		JsonNode pairing = postJson("/api/runners/pairing-codes", ownerA,
			"{\"runnerLabel\":\"Runner Bundle\",\"companyId\":\"" + companyAId + "\"}", 201);
		JsonNode paired = postJson("/api/runner/pair", null, json.writeValueAsString(Map.of(
			"pairingCode", pairing.get("pairingCode").asString(),
			"name", "Runner Bundle", "hostname", "mac", "osLabel", "macOS", "cliVersion", "2.0.0",
			"detectedProviders", List.of("ANTHROPIC"),
			"supportedAuthKinds", List.of("LOCAL_CLAUDE_SUBSCRIPTION")
		)), 201);
		UUID runnerId = UUID.fromString(paired.get("runnerId").asString());
		String runnerAuth = "Bearer " + paired.get("runnerToken").asString();
		mvc.perform(post("/api/runner/heartbeat").header(HttpHeaders.AUTHORIZATION, runnerAuth)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"Runner Bundle\",\"hostname\":\"mac\",\"osLabel\":\"macOS\",\"cliVersion\":\"2.0.0\",\"detectedProviders\":[\"ANTHROPIC\"],\"supportedAuthKinds\":[\"LOCAL_CLAUDE_SUBSCRIPTION\"]}"))
			.andExpect(status().isOk());
		JsonNode claudeConn = postJson("/api/me/connections", ownerA, json.writeValueAsString(Map.of(
			"label", "Local Claude A", "provider", "ANTHROPIC", "authKind", "LOCAL_CLAUDE_SUBSCRIPTION",
			"scope", "USER_PERSONAL", "runnerId", runnerId.toString(), "isDefault", true
		)), 201);
		postJson("/api/me/connections/" + claudeConn.get("id").asString() + "/verify", ownerA, "{}", 200);

		// Agent A1 (requires approval for doc publish) + Agent A2 + Agent B1
		JsonNode agentA1 = postJson("/api/companies/" + companyAId + "/agents", ownerA, json.writeValueAsString(Map.of(
			"name", "Runner Agent 1", "jobTitle", "Engineer", "provider", "ANTHROPIC", "runnerId", runnerId.toString(),
			"permissions", Map.of("canPublishDocs", true, "canEditDocs", true, "requireApprovalForDocPublish", true)
		)), 201);
		JsonNode agentA2 = postJson("/api/companies/" + companyAId + "/agents", ownerA, json.writeValueAsString(Map.of(
			"name", "Server Agent A2", "jobTitle", "Engineer", "provider", "OPENAI"
		)), 201);
		JsonNode agentB1 = postJson("/api/companies/" + companyBId + "/agents", ownerB, json.writeValueAsString(Map.of(
			"name", "Server Agent B1", "jobTitle", "Engineer", "provider", "OPENAI"
		)), 201);

		// Start run on A1 (claimed by runner, then paused in AWAITING_APPROVAL) + queued runs on A2 and B1
		JsonNode taskA1 = postJson("/api/companies/" + companyAId + "/tasks", ownerA,
			json.writeValueAsString(Map.of("title", "Bundle & Publish Doc", "assignedAgentId", agentA1.get("id").asString())), 201);
		UUID runA1 = UUID.fromString(postJson("/api/companies/" + companyAId + "/tasks/" + taskA1.get("id").asString() + "/runs", ownerA, "{}", 201).get("id").asString());
		JsonNode claimA1 = json.readTree(mvc.perform(post("/api/runner/runs/claim").header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON).content("{\"maxRuns\":1,\"detectedProviders\":[\"ANTHROPIC\"]}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0);
		String mcpToken = claimA1.path("acp").path("mcpBridgeToken").asString();

		// B-07 PUBLISH_DOC approval creates real DocumentService row upon approval + GET /approvals/{id} works
		JsonNode pubApr = json.readTree(mvc.perform(post("/api/mcp/tools/publish-artifact")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"ACP Approved Doc\",\"content\":\"Full approved body\"}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertEquals("APPROVAL_REQUIRED", pubApr.get("outcomeStatus").asString());
		String docAprId = pubApr.path("approval").path("id").asString();
		JsonNode singleApr = getJson("/api/companies/" + companyAId + "/approvals/" + docAprId, ownerA);
		assertEquals("PUBLISH_DOC", singleApr.get("actionKind").asString());
		postJson("/api/companies/" + companyAId + "/approvals/" + docAprId + "/decide", ownerA,
			"{\"decision\":\"APPROVED\",\"note\":\"Publish it\"}", 200);
		JsonNode docs = getJson("/api/companies/" + companyAId + "/docs", ownerA);
		assertTrue(docs.toString().contains("ACP Approved Doc"));

		// B-10 Streaming >16 MB spill upload via text/plain endpoint
		String hugeLinePayload = ("S".repeat(1023) + "\n").repeat(16_800);
		assertTrue(hugeLinePayload.length() > 16_777_216);
		String streamSpillRes = mvc.perform(post("/api/runner/runs/" + runA1 + "/spills/stream")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.header("X-Shiftwork-Spill-StreamKind", "tool_output")
				.header("X-Shiftwork-Spill-ToolName", "big-stream")
				.contentType(MediaType.TEXT_PLAIN)
				.content(hugeLinePayload))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		assertTrue(json.readTree(streamSpillRes).get("byteSize").asLong() > 16_777_216L);

		// B-03 Runner bundle push-back imports commit onto shiftwork/run/<runA1> in server company repo
		byte[] companyBundle = mvc.perform(get("/api/runner/companies/" + companyAId + "/workspace/bundle")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
		Path tempGit = Files.createTempDirectory("sw-runner-git-");
		try {
			Path cloned = tempGit.resolve("clone");
			Path bundleFile = tempGit.resolve("in.bundle");
			Files.write(bundleFile, companyBundle);
			var initClone = new ProcessBuilder("git", "clone", bundleFile.toString(), cloned.toString()).redirectErrorStream(true).start();
			assertEquals(0, initClone.waitFor());
			assertEquals(0, new ProcessBuilder("git", "-C", cloned.toString(), "checkout", "-b", "shiftwork/run/" + runA1).start().waitFor());
			Files.writeString(cloned.resolve("runner_artifact.txt"), "Built on local runner\n", StandardCharsets.UTF_8);
			assertEquals(0, new ProcessBuilder("git", "-C", cloned.toString(), "add", "-A").start().waitFor());
			assertEquals(0, new ProcessBuilder("git", "-C", cloned.toString(), "-c", "user.name=Runner", "-c", "user.email=r@s.local",
				"commit", "-m", "Runner work\n\nShiftwork-Run: " + runA1).start().waitFor());
			Path outBundle = tempGit.resolve("out.bundle");
			assertEquals(0, new ProcessBuilder("git", "-C", cloned.toString(), "bundle", "create", outBundle.toString(),
				"refs/heads/shiftwork/run/" + runA1).start().waitFor());

			String uploadedJson = mvc.perform(post("/api/runner/runs/" + runA1 + "/workspace/bundle")
					.header(HttpHeaders.AUTHORIZATION, runnerAuth)
					.contentType(MediaType.APPLICATION_OCTET_STREAM)
					.content(Files.readAllBytes(outBundle)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
			assertEquals("shiftwork/run/" + runA1, json.readTree(uploadedJson).get("runBranch").asString());
			var diff = workspaces.inspectBranchDiff(companyAId, null, "shiftwork/run/" + runA1, true);
			assertTrue(diff.commits().size() >= 1);
			assertTrue(diff.patchText().contains("Built on local runner"));
		} finally {
			ProcessUtils.deleteRecursively(tempGit);
		}

		// B-06 & B-07 Approval escalation with options validation, cross-company fairness, and rejection PRUNED cleanup
		String toolAprJson = mvc.perform(post("/api/runner/runs/" + runA1 + "/approvals")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"summary", "Run rm check",
					"acpPermissionRequestId", "req-opt-1",
					"inPlace", true,
					"payload", Map.of("options", List.of(
						Map.of("optionId", "opt-allow", "kind", "allow_once"),
						Map.of("optionId", "opt-reject", "kind", "reject_once")
					))
				))))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		String toolAprId = json.readTree(toolAprJson).get("id").asString();

		// Events during AWAITING_APPROVAL are accepted (no 409)
		mvc.perform(post("/api/runner/runs/" + runA1 + "/events")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"events\":[{\"sequence\":55,\"eventType\":\"token\",\"payloadJson\":\"{\\\"text\\\":\\\"waiting\\\\n\\\"}\",\"occurredAt\":\"2026-12-01T00:00:00Z\"}]}"))
			.andExpect(status().isAccepted());

		// Queue A2 and B1 while A1 holds Company A's 1 slot in AWAITING_APPROVAL -> claimServerRuns skips A2 & claims B1!
		JsonNode taskA2 = postJson("/api/companies/" + companyAId + "/tasks", ownerA,
			json.writeValueAsString(Map.of("title", "Starved Co A Task", "assignedAgentId", agentA2.get("id").asString())), 201);
		postJson("/api/companies/" + companyAId + "/tasks/" + taskA2.get("id").asString() + "/runs", ownerA, "{}", 201);
		JsonNode taskB1 = postJson("/api/companies/" + companyBId + "/tasks", ownerB,
			json.writeValueAsString(Map.of("title", "Co B Unstarved Task", "assignedAgentId", agentB1.get("id").asString())), 201);
		UUID runB1 = UUID.fromString(postJson("/api/companies/" + companyBId + "/tasks/" + taskB1.get("id").asString() + "/runs", ownerB, "{}", 201).get("id").asString());

		var claimed = taskRuns.claimServerRuns(1, false, false, false, true);
		assertEquals(1, claimed.size());
		assertEquals(runB1, claimed.get(0).runId());

		// Option validation rejects mismatched decision/option kind, then REJECTED cleans workspace_state=PRUNED & accepts late usage
		String invalidChoice = mvc.perform(post("/api/companies/" + companyAId + "/approvals/" + toolAprId + "/decide")
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"decision\":\"APPROVED\",\"selectedOptionId\":\"opt-reject\"}"))
			.andExpect(status().is(422))
			.andReturn().getResponse().getContentAsString();
		assertTrue(invalidChoice.contains("OPTION_DECISION_MISMATCH"));
		postJson("/api/companies/" + companyAId + "/approvals/" + toolAprId + "/decide", ownerA,
			"{\"decision\":\"REJECTED\",\"note\":\"No thanks\",\"selectedOptionId\":\"opt-reject\"}", 200);

		JsonNode runAfterReject = getJson("/api/companies/" + companyAId + "/runs/" + runA1, ownerA);
		assertEquals("CANCELLED", runAfterReject.get("status").asString());
		assertEquals("PRUNED", runAfterReject.path("workspace").path("state").asString());

		mvc.perform(post("/api/runner/runs/" + runA1 + "/complete")
				.header(HttpHeaders.AUTHORIZATION, runnerAuth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"terminalStatus\":\"CANCELLED\",\"usage\":{\"inputTokens\":12,\"outputTokens\":8}}"))
			.andExpect(status().isOk());
	}

	private String bearer(String email) throws Exception {
		return "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", email));
	}

	private JsonNode getJson(String uri, String auth) throws Exception {
		String body = mvc.perform(get(uri).header(HttpHeaders.AUTHORIZATION, auth))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		return json.readTree(body);
	}

	private JsonNode postJson(String uri, String auth, String payload, int expectedStatus) throws Exception {
		String body = mvc.perform(post(uri)
				.header(HttpHeaders.AUTHORIZATION, auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(payload))
			.andExpect(status().is(expectedStatus))
			.andReturn().getResponse().getContentAsString();
		return body.isBlank() ? json.createObjectNode() : json.readTree(body);
	}
}
