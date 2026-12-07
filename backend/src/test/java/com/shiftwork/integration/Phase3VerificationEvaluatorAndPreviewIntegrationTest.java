package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ConnectionScope;
import com.shiftwork.domain.ProviderConnectionResolver;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.RuntimeCapabilities;
import com.shiftwork.domain.VerificationModels.VerificationLifecycleStatus;
import com.shiftwork.domain.VerificationModels.ViewportCheckResult;
import com.shiftwork.domain.WorkspaceRef;
import com.shiftwork.run.IndependentEvaluatorService;
import com.shiftwork.run.RunService;
import com.shiftwork.run.RunVerificationService;
import com.shiftwork.security.CapabilityTokenService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.enabled=false",
	"shiftwork.local-chatgpt.enabled=false",
	"shiftwork.local-cli.enabled=false",
	"shiftwork.evaluator.enabled=true",
	"shiftwork.evaluator.max-rounds=2"
})
@AutoConfigureMockMvc
class Phase3VerificationEvaluatorAndPreviewIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static Path storageRoot;
	private static Path workspaceRoot;
	private static Path mockEvalScript;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private CompanyWorkspaceService workspaces;

	@Autowired
	private RunService runService;

	@Autowired
	private RunVerificationService verificationService;

	@Autowired
	private IndependentEvaluatorService evaluatorService;

	@Autowired
	private CapabilityTokenService capabilityTokens;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		storageRoot = Files.createTempDirectory("shiftwork-phase3-storage-");
		workspaceRoot = Files.createTempDirectory("shiftwork-phase3-ws-");
		mockEvalScript = Files.createTempFile("shiftwork-mock-eval-", ".mjs");
		Files.writeString(mockEvalScript, """
			import { createInterface } from 'node:readline';
			const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });
			let counter = 0;
			rl.on('line', line => {
			  if (!line.trim()) return;
			  const msg = JSON.parse(line);
			  const { id, method, params } = msg;
			  if (method === 'initialize') {
			    process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, result: { protocolVersion: 1, agentCapabilities: { loadSession: false } } }) + '\\n');
			  } else if (method === 'session/new') {
			    counter++;
			    process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, result: { sessionId: 'eval-fresh-' + counter + '-' + Date.now() } }) + '\\n');
			  } else if (method === 'session/prompt') {
			    const round = /roundNumber[^0-9]{1,5}2/.test(JSON.stringify(params || {})) ? 2 : 1;
			    const verdict = round === 1
			      ? {
			          status: 'FAILED',
			          summary: 'Mobile viewport has horizontal overflow.',
			          criteriaResults: [{ criterionId: 'CRIT-01', status: 'FAILED', evidence: 'scrollWidth > innerWidth', notes: 'Fix mobile container' }],
			          findings: [{ severity: 'HIGH', route: '/', viewport: 'mobile', title: 'Horizontal overflow', reproductionSteps: 'Open / at 390x844' }]
			        }
			      : {
			          status: 'PASSED',
			          summary: 'All frozen criteria passed across desktop and mobile.',
			          criteriaResults: [{ criterionId: 'CRIT-01', status: 'PASSED', evidence: '0 errors, 0 overflow', notes: 'Verified' }],
			          findings: []
			        };
			    process.stdout.write(JSON.stringify({
			      jsonrpc: '2.0',
			      method: 'session/update',
			      params: { update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: JSON.stringify(verdict) } } }
			    }) + '\\n');
			    process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, result: { stopReason: 'end_turn' } }) + '\\n');
			  }
			});
			""", StandardCharsets.UTF_8);

		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 31);

		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("shiftwork.storage-dir", () -> storageRoot.toAbsolutePath().toString());
		registry.add("shiftwork.workspace.root-dir", () -> workspaceRoot.toAbsolutePath().toString());
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(vaultBytes));
		registry.add("shiftwork.acp.command-override", () -> "node " + mockEvalScript.toAbsolutePath());
	}

	@AfterAll
	static void cleanup() throws Exception {
		if (tokenIssuer != null) tokenIssuer.close();
		ProcessUtils.deleteRecursively(storageRoot);
		ProcessUtils.deleteRecursively(workspaceRoot);
		Files.deleteIfExists(mockEvalScript);
	}

	static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable ignored) {
			return false;
		}
	}

	@Test
	void verifyWebPreviewEvaluatorLoopSandboxedPreviewDiffAndApproveMergeEndToEnd() throws Exception {
		String owner = bearer("p3-owner@shiftwork.test");
		UUID companyId = createCompany(owner, "Phase 3 Studio");
		UUID agentId = createAgent(owner, companyId, "Builder Agent");
		UUID taskId = createTask(owner, companyId, agentId, "Build personal portfolio site",
			"- Render responsive hero section\n- Zero console or image errors");

		// Prepare a connection + run in the company's managed git workspace
		String connJson = mvc.perform(post("/api/me/connections")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"provider", "OPENAI",
					"authKind", "SERVER_API_KEY",
					"scope", "USER_PERSONAL",
					"label", "Test OpenAI Key",
					"secretValue", "sk-test-phase3-dummy-123456",
					"isDefault", true
				))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID connId = UUID.fromString(json.readTree(connJson).get("id").asString());

		String runJson = mvc.perform(post("/api/companies/{companyId}/tasks/{taskId}/start", companyId, taskId)
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID runId = UUID.fromString(json.readTree(runJson).get("id").asString());

		WorkspaceRef wsRef = workspaces.prepareRunWorktree(companyId, runId);
		Path worktreePath = Path.of(wsRef.rootPath());
		Files.writeString(worktreePath.resolve("styles.css"), "body { margin: 0; font-family: sans-serif; }\n");
		Files.writeString(worktreePath.resolve("index.html"),
			"<!doctype html><html><head><link rel=\"stylesheet\" href=\"styles.css\"></head><body><h1>Sam Altman</h1></body></html>\n");
		Files.writeString(worktreePath.resolve(".env"), "SECRET_KEY=must-never-leak\n");

		// 1. Freeze sprint contract and test verify_web_preview MCP upload + artifact retrieval
		var contract = verificationService.ensureFrozenContractForRun(companyId, runId);
		assertTrue(contract.criteria().size() >= 5);
		assertEquals("CRIT-01", contract.criteria().get(0).id());

		String mcpToken = capabilityTokens.mint(runId, companyId, UUID.randomUUID(), agentId, 1, List.of());
		byte[] pngStub = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
		String pngB64 = Base64.getEncoder().encodeToString(pngStub);

		String verifyResp = mvc.perform(post("/api/mcp/tools/verify-web-preview")
				.header("X-Shiftwork-Capability-Token", mcpToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"status", "PASSED",
					"entryPath", "index.html",
					"routes", List.of("/"),
					"checks", List.of(
						new ViewportCheckResult("/", "desktop", 1440, 900, 200, true, 0, 0, 0, 0, false, 1440, 1440, List.of(), List.of(), List.of(), null, null),
						new ViewportCheckResult("/", "mobile", 390, 844, 200, true, 0, 0, 0, 0, false, 390, 390, List.of(), List.of(), List.of(), null, null)
					),
					"summary", "Passed desktop and mobile checks.",
					"screenshots", List.of(
						Map.of("route", "/", "viewport", "desktop", "contentType", "image/png", "base64", pngB64),
						Map.of("route", "/", "viewport", "mobile", "contentType", "image/png", "base64", pngB64)
					)
				))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		JsonNode verifyNode = json.readTree(verifyResp);
		assertEquals("PASSED", verifyNode.get("status").asString());
		assertEquals(2, verifyNode.get("artifacts").size());
		String artifactUrl = verifyNode.get("artifacts").get(0).get("downloadUrl").asString();

		mvc.perform(get(artifactUrl).header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(content().contentType(MediaType.IMAGE_PNG))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"));

		// 2. Run Fresh-Context Independent Evaluator bounded loop (Round 1 FAIL -> Revision -> Round 2 PASS)
		var cred = new ProviderConnectionResolver.ResolvedCredential(
			connId, ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
			ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.USER_PERSONAL,
			BillingModel.API_METERED, UUID.randomUUID(), null, "gpt-5", "sk-dummy", null,
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY));
		AtomicInteger revisions = new AtomicInteger(0);
		var initialBuilder = new AgentRuntimeAdapter.RunExecutionResult(
			RunStatus.SUCCEEDED, null, "Initial build", "Built site", null, null, null);
		var evalOutcome = evaluatorService.evaluateWithBoundedRetries(
			companyId, runId, agentId, taskId, "SW-1", "Portfolio", "gpt-5", "codex-acp",
			cred, wsRef, Map.of("runId", runId.toString(), "companyId", companyId.toString()),
			"builder-session-99", initialBuilder, event -> {}, () -> false,
			(failedRound, roundRecord) -> {
				revisions.incrementAndGet();
				return initialBuilder;
			}
		);
		assertEquals(VerificationLifecycleStatus.PASSED, evalOutcome.finalStatus(),
			() -> "Expected PASSED but got " + evalOutcome.finalStatus() + ": " + (evalOutcome.lastRound() == null ? "null" : evalOutcome.lastRound().summary()));
		assertEquals(2, evalOutcome.roundsExecuted());
		assertEquals(1, revisions.get());

		String summaryJson = mvc.perform(get("/api/companies/{companyId}/runs/{runId}/verification", companyId, runId)
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode summaryNode = json.readTree(summaryJson);
		assertTrue(summaryNode.get("verifiedInBrowser").asBoolean());
		assertEquals("PASSED", summaryNode.get("evaluationStatus").asString());
		assertEquals(2, summaryNode.get("evaluationRounds").size());
		String r1Session = summaryNode.get("evaluationRounds").get(0).get("evaluatorSessionId").asString();
		String r2Session = summaryNode.get("evaluationRounds").get(1).get("evaluatorSessionId").asString();
		assertNotEquals("builder-session-99", r1Session);
		assertNotEquals(r1Session, r2Session);

		// 3. Auto-commit worktree into branch + link BRANCH work product & inspect Diff + Sandboxed Preview
		var released = workspaces.releaseRunWorktree(companyId, runId, true, false);
		mvc.perform(post("/api/companies/{companyId}/tasks/{taskId}/work-products", companyId, taskId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"productType", "BRANCH",
					"provider", "SHIFTWORK_GIT",
					"title", wsRef.branchName(),
					"branchName", wsRef.branchName(),
					"commitSha", released.headCommitSha(),
					"baseCommitSha", wsRef.baseCommitSha(),
					"runId", runId,
					"status", "READY_FOR_REVIEW",
					"isPrimary", true
				))))
			.andExpect(status().isCreated());

		String sessionJson = mvc.perform(post("/api/companies/{companyId}/runs/{runId}/preview-session", companyId, runId)
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode sessionNode = json.readTree(sessionJson);
		assertEquals("READY", sessionNode.get("status").asString());
		String entryUrl = sessionNode.get("entryUrl").asString();
		String baseUrl = sessionNode.get("baseUrl").asString();

		// Fetch preview HTML & CSS WITHOUT Authorization header, assert strict CSP headers
		mvc.perform(get(entryUrl))
			.andExpect(status().isOk())
			.andExpect(content().string(org.hamcrest.Matchers.containsString("Sam Altman")))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"))
			.andExpect(header().string("Referrer-Policy", "no-referrer"))
			.andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("sandbox allow-scripts")))
			.andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("connect-src 'none'")));

		mvc.perform(get(baseUrl + "styles.css"))
			.andExpect(status().isOk())
			.andExpect(content().string(org.hamcrest.Matchers.containsString("sans-serif")));

		// Path traversal, .git, .env, and invalid token security checks
		mvc.perform(get(baseUrl + "../etc/passwd")).andExpect(status().is4xxClientError());
		mvc.perform(get(baseUrl + ".git/HEAD")).andExpect(status().isForbidden());
		mvc.perform(get(baseUrl + ".env")).andExpect(status().isForbidden());
		mvc.perform(get("/api/preview/runs/" + runId + "/t/tampered.token/index.html")).andExpect(status().isUnauthorized());

		// Structured Run Diff API
		String diffJson = mvc.perform(get("/api/companies/{companyId}/runs/{runId}/diff", companyId, runId)
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode diffNode = json.readTree(diffJson);
		assertTrue(diffNode.get("diffStat").get("filesChanged").asInt() >= 2);
		assertTrue(diffNode.get("patchText").asString().contains("Sam Altman"));

		// 4. Approve & Merge: stale head returns 409 STALE_HEAD, valid call merges cleanly & marks task DONE
		mvc.perform(post("/api/companies/{companyId}/tasks/{taskId}/approve-and-merge", companyId, taskId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("expectedHeadCommitSha", "0000000deadbeef"))))
			.andExpect(status().isConflict());

		String mergeJson = mvc.perform(post("/api/companies/{companyId}/tasks/{taskId}/approve-and-merge", companyId, taskId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("note", "Looks great on desktop and mobile!"))))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode mergeNode = json.readTree(mergeJson);
		assertEquals("MERGED", mergeNode.get("merge").get("workProduct").get("status").asString());
		assertEquals("APPROVED", mergeNode.get("reviewDecision").get("outcome").asString());
		assertEquals("DONE", mergeNode.get("taskStatus").asString());
	}

	private String bearer(String email) throws Exception {
		return "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", email));
	}

	private UUID createCompany(String auth, String name) throws Exception {
		String body = mvc.perform(post("/api/companies")
				.header(HttpHeaders.AUTHORIZATION, auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", name))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		return UUID.fromString(json.readTree(body).get("id").asString());
	}

	private UUID createAgent(String auth, UUID companyId, String name) throws Exception {
		String body = mvc.perform(post("/api/companies/{companyId}/agents", companyId)
				.header(HttpHeaders.AUTHORIZATION, auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", name, "jobTitle", "Engineer", "provider", "OPENAI"))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		return UUID.fromString(json.readTree(body).get("id").asString());
	}

	private UUID createTask(String auth, UUID companyId, UUID agentId, String title, String acceptanceCriteria) throws Exception {
		String body = mvc.perform(post("/api/companies/{companyId}/tasks", companyId)
				.header(HttpHeaders.AUTHORIZATION, auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"title", title,
					"assignedAgentId", agentId,
					"acceptanceCriteria", acceptanceCriteria
				))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		return UUID.fromString(json.readTree(body).get("id").asString());
	}
}
