package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.connection.OpenAiSiwcOAuthService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.WorkspaceRef;
import com.shiftwork.tools.GoogleGmailOAuthService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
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
class Phase1WorkspaceAndSandboxIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static Path storageRoot;
	private static HttpServer mockOAuth;
	private static final AtomicInteger siwcRefreshCalls = new AtomicInteger();
	private static final AtomicInteger gmailRefreshCalls = new AtomicInteger();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private TaskRunRepository taskRuns;

	@Autowired
	private CompanyWorkspaceService workspaceService;

	@Autowired
	private OpenAiSiwcOAuthService siwcOAuthService;

	@Autowired
	private GoogleGmailOAuthService gmailOAuthService;

	@Autowired
	private PostgreSQLContainer postgres;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		storageRoot = Files.createTempDirectory("shiftwork-phase1-it-");
		mockOAuth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		mockOAuth.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		mockOAuth.createContext("/oauth/token", exchange -> {
			try (exchange) {
				String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				byte[] body;
				if (req.contains("grant_type=refresh_token")) {
					siwcRefreshCalls.incrementAndGet();
					body = "{\"access_token\":\"siwc-rotated-9001\",\"refresh_token\":\"siwc-refresh-9002\",\"expires_in\":3600}"
						.getBytes(StandardCharsets.UTF_8);
				} else {
					body = "{\"access_token\":\"siwc-initial-1001\",\"refresh_token\":\"siwc-refresh-1002\",\"expires_in\":30}"
						.getBytes(StandardCharsets.UTF_8);
				}
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		mockOAuth.createContext("/gmail/oauth/token", exchange -> {
			try (exchange) {
				String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				byte[] body;
				if (req.contains("grant_type=refresh_token")) {
					gmailRefreshCalls.incrementAndGet();
					body = "{\"access_token\":\"gmail-rotated-7001\",\"refresh_token\":\"gmail-refresh-7002\",\"expires_in\":3600}"
						.getBytes(StandardCharsets.UTF_8);
				} else {
					body = "{\"access_token\":\"gmail-initial-2001\",\"refresh_token\":\"gmail-refresh-2002\",\"expires_in\":30}"
						.getBytes(StandardCharsets.UTF_8);
				}
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		mockOAuth.createContext("/gmail/v1/users/me/profile", exchange -> {
			try (exchange) {
				byte[] body = "{\"emailAddress\":\"phase1@shiftwork.test\"}".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		mockOAuth.start();

		String base = "http://127.0.0.1:" + mockOAuth.getAddress().getPort();
		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 11);

		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("shiftwork.storage-dir", () -> storageRoot.toAbsolutePath().toString());
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(vaultBytes));
		registry.add("shiftwork.openai-siwc.client-id", () -> "oaiapp_test_client");
		registry.add("shiftwork.openai-siwc.authorize-url", () -> base + "/oauth/authorize");
		registry.add("shiftwork.openai-siwc.token-url", () -> base + "/oauth/token");
		registry.add("shiftwork.google-gmail.client-id", () -> "gmail_test_client");
		registry.add("shiftwork.google-gmail.client-secret", () -> "gmail_test_secret");
		registry.add("shiftwork.google-gmail.auth-url", () -> base + "/gmail/oauth/authorize");
		registry.add("shiftwork.google-gmail.token-url", () -> base + "/gmail/oauth/token");
		registry.add("shiftwork.google-gmail.api-base-url", () -> base);
	}

	@AfterAll
	static void stopAll() throws Exception {
		if (mockOAuth != null) mockOAuth.stop(0);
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
	void autoProvisionsCompanyGitWorkspaceAndLazyLegacyBackfillWithTenantIsolation() throws Exception {
		String ownerA = bearer("owner-a@shiftwork.test");
		String ownerB = bearer("owner-b@shiftwork.test");

		// Creating a company after Google sign-in provisions a READY Git repo on main automatically.
		JsonNode created = postJson("/api/companies", ownerA, "{\"name\":\"Alpha Workspace\",\"goal\":\"Ship\"}", 201);
		UUID companyId = UUID.fromString(created.get("id").asString());

		JsonNode companyDetail = getJson("/api/companies/" + companyId, ownerA);
		assertEquals("SHIFTWORK_MANAGED", companyDetail.get("workspace").get("mode").asString());
		assertEquals("READY", companyDetail.get("workspace").get("readiness").asString());
		assertEquals("main", companyDetail.get("workspace").get("defaultBranch").asString());
		assertEquals(3, companyDetail.get("workspace").get("maxConcurrentRuns").asInt());

		JsonNode ws = getJson("/api/companies/" + companyId + "/workspace", ownerA);
		assertEquals("SHIFTWORK_MANAGED", ws.get("mode").asString());
		assertEquals("READY", ws.get("readiness").asString());
		assertEquals("main", ws.get("defaultBranch").asString());
		assertTrue(ws.get("commitCount").asInt() >= 1);
		assertFalse(ws.get("headCommitSha").asString().isBlank());
		assertFalse(ws.toString().contains(storageRoot.toString()), "Raw host storage path must not leak");

		// Owner B cannot inspect or prune Owner A's workspace.
		mvc.perform(get("/api/companies/" + companyId + "/workspace").header(HttpHeaders.AUTHORIZATION, ownerB))
			.andExpect(status().isNotFound());
		mvc.perform(post("/api/companies/" + companyId + "/workspace/prune").header(HttpHeaders.AUTHORIZATION, ownerB))
			.andExpect(status().isNotFound());

		// Simulate a legacy company created before V14 (delete workspace row + on-disk repo), then concurrently inspect.
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var stmt = jdbc.prepareStatement("delete from shiftwork_company.company_workspaces where company_id = ?")) {
			stmt.setObject(1, companyId);
			stmt.executeUpdate();
		}
		ProcessUtils.deleteRecursively(storageRoot.resolve("workspaces").resolve(companyId.toString()));

		try (var pool = Executors.newFixedThreadPool(4)) {
			CountDownLatch gate = new CountDownLatch(1);
			Callable<String> lazyOpen = () -> {
				gate.await();
				return mvc.perform(get("/api/companies/" + companyId + "/workspace").header(HttpHeaders.AUTHORIZATION, ownerA))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString();
			};
			Future<String> r1 = pool.submit(lazyOpen);
			Future<String> r2 = pool.submit(lazyOpen);
			Future<String> r3 = pool.submit(lazyOpen);
			Future<String> r4 = pool.submit(lazyOpen);
			gate.countDown();
			String sha1 = json.readTree(r1.get()).get("headCommitSha").asString();
			assertEquals(sha1, json.readTree(r2.get()).get("headCommitSha").asString());
			assertEquals(sha1, json.readTree(r3.get()).get("headCommitSha").asString());
			assertEquals(sha1, json.readTree(r4.get()).get("headCommitSha").asString());
		}
	}

	@Test
	void enforcesCompanyConcurrencyCapIsolatesConcurrentWorktreesAndSyncsRunnerBundles() throws Exception {
		String ownerA = bearer("conc-a@shiftwork.test");
		String ownerB = bearer("conc-b@shiftwork.test");

		JsonNode company = postJson("/api/companies", ownerA, "{\"name\":\"Concurrency Co\"}", 201);
		UUID companyId = UUID.fromString(company.get("id").asString());

		// Cap company concurrency at 2 parallel runs.
		mvc.perform(patch("/api/companies/" + companyId + "/workspace")
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxConcurrentRuns\":2}"))
			.andExpect(status().isOk());

		// Shared company server API key connection.
		postJson("/api/companies/" + companyId + "/connections", ownerA,
			"{\"label\":\"Org OpenAI\",\"provider\":\"OPENAI\",\"authKind\":\"SERVER_API_KEY\",\"scope\":\"COMPANY_SHARED_ORG_API\",\"secretValue\":\"sk-org-key-12345\",\"isDefault\":true}",
			201);

		// Create 3 active agents + 3 tasks.
		UUID[] taskIds = new UUID[3];
		UUID[] runIds = new UUID[3];
		for (int i = 0; i < 3; i++) {
			JsonNode agent = postJson("/api/companies/" + companyId + "/agents", ownerA,
				"{\"name\":\"Agent " + i + "\",\"jobTitle\":\"Builder\"}", 201);
			JsonNode task = postJson("/api/companies/" + companyId + "/tasks", ownerA,
				"{\"title\":\"Parallel Task " + i + "\",\"assignedAgentId\":\"" + agent.get("id").asString() + "\"}", 201);
			taskIds[i] = UUID.fromString(task.get("id").asString());
			JsonNode run = postJson("/api/companies/" + companyId + "/tasks/" + taskIds[i] + "/start", ownerA, "{}", 201);
			runIds[i] = UUID.fromString(run.get("id").asString());
		}

		// Claim up to 5 server runs: only 2 must be claimed because company concurrency cap is 2.
		List<TaskRunRepository.ServerRunClaim> claims = taskRuns.claimServerRuns(5, false, true, true);
		assertEquals(2, claims.size());

		// 3rd run must be marked WAITING_SLOT while remaining QUEUED.
		JsonNode run3 = getJson("/api/companies/" + companyId + "/runs/" + runIds[2], ownerA);
		assertEquals("QUEUED", run3.get("status").asString());
		assertEquals("WAITING_SLOT", run3.get("workspace").get("state").asString());

		// Provision isolated worktrees for both active runs and write conflicting filenames concurrently.
		WorkspaceRef wt1 = workspaceService.prepareRunWorktree(companyId, claims.get(0).runId());
		WorkspaceRef wt2 = workspaceService.prepareRunWorktree(companyId, claims.get(1).runId());
		taskRuns.markRunWorkspaceProvisioned(claims.get(0).runId(), wt1.baseBranch(), wt1.baseCommitSha(),
			wt1.branchName(), "workspaces/" + companyId + "/worktrees/" + claims.get(0).runId());
		taskRuns.markRunWorkspaceProvisioned(claims.get(1).runId(), wt2.baseBranch(), wt2.baseCommitSha(),
			wt2.branchName(), "workspaces/" + companyId + "/worktrees/" + claims.get(1).runId());

		Files.writeString(Path.of(wt1.rootPath(), "index.html"), "<html>run-1</html>", StandardCharsets.UTF_8);
		Files.writeString(Path.of(wt2.rootPath(), "index.html"), "<html>run-2</html>", StandardCharsets.UTF_8);
		assertEquals("<html>run-1</html>", Files.readString(Path.of(wt1.rootPath(), "index.html")));
		assertEquals("<html>run-2</html>", Files.readString(Path.of(wt2.rootPath(), "index.html")));

		// Complete first run -> slot opens and 3rd run can now be claimed!
		taskRuns.completeServerRunIfClaimed(claims.get(0).runId(), companyId, claims.get(0).taskId(),
			claims.get(0).claimId(), BillingModel.API_METERED,
			new TaskRunRepository.Result(RunStatus.SUCCEEDED, null, "Done", "Result 1", null, null, 10L, null, 5L));

		JsonNode finishedRun1 = getJson("/api/companies/" + companyId + "/runs/" + claims.get(0).runId(), ownerA);
		assertEquals("COMPLETED_UNMERGED", finishedRun1.get("workspace").get("state").asString());
		assertEquals("shiftwork/run/" + claims.get(0).runId(), finishedRun1.get("workspace").get("runBranch").asString());

		List<TaskRunRepository.ServerRunClaim> nextClaims = taskRuns.claimServerRuns(5, false, true, true);
		assertEquals(1, nextClaims.size());
		assertEquals(runIds[2], nextClaims.get(0).runId());

		// Complete the other two runs so company slots return to 0 and test paired local runner bundle + claim.
		taskRuns.completeServerRunIfClaimed(claims.get(1).runId(), companyId, claims.get(1).taskId(),
			claims.get(1).claimId(), BillingModel.API_METERED,
			new TaskRunRepository.Result(RunStatus.SUCCEEDED, null, "Done", "Result 2", null, null, 10L, null, 5L));
		taskRuns.completeServerRunIfClaimed(nextClaims.get(0).runId(), companyId, nextClaims.get(0).taskId(),
			nextClaims.get(0).claimId(), BillingModel.API_METERED,
			new TaskRunRepository.Result(RunStatus.SUCCEEDED, null, "Done", "Result 3", null, null, 10L, null, 5L));

		// Paired local runner flow + tenant-isolated bundle fetch.
		JsonNode pairA = postJson("/api/runners/pairing-codes", ownerA,
			"{\"runnerLabel\":\"Mac A\",\"companyId\":\"" + companyId + "\"}", 201);
		JsonNode runnerA = postJson("/api/runner/pair", null,
			"{\"pairingCode\":\"" + pairA.get("pairingCode").asString()
				+ "\",\"name\":\"Mac A\",\"hostname\":\"mac-a.local\",\"osLabel\":\"macOS\",\"cliVersion\":\"1.0.0\",\"detectedProviders\":[\"OPENAI\"],\"supportedAuthKinds\":[\"LOCAL_API_KEY\"]}",
			201);
		String runnerAToken = "Bearer " + runnerA.get("runnerToken").asString();
		String runnerAId = runnerA.get("runnerId").asString();
		postJson("/api/runner/heartbeat", runnerAToken,
			"{\"cliVersion\":\"1.0.0\",\"detectedProviders\":[\"OPENAI\"],\"supportedAuthKinds\":[\"LOCAL_API_KEY\"]}", 200);

		// Foreign runner B cannot read Company A's workspace bundle.
		JsonNode companyB = postJson("/api/companies", ownerB, "{\"name\":\"Other Co\"}", 201);
		JsonNode pairB = postJson("/api/runners/pairing-codes", ownerB,
			"{\"runnerLabel\":\"Mac B\",\"companyId\":\"" + companyB.get("id").asString() + "\"}", 201);
		JsonNode runnerB = postJson("/api/runner/pair", null,
			"{\"pairingCode\":\"" + pairB.get("pairingCode").asString()
				+ "\",\"name\":\"Mac B\",\"hostname\":\"mac-b.local\",\"osLabel\":\"macOS\",\"cliVersion\":\"1.0.0\",\"detectedProviders\":[\"OPENAI\"],\"supportedAuthKinds\":[\"LOCAL_API_KEY\"]}",
			201);
		String runnerBToken = "Bearer " + runnerB.get("runnerToken").asString();
		mvc.perform(get("/api/runner/companies/" + companyId + "/workspace/bundle")
				.header(HttpHeaders.AUTHORIZATION, runnerBToken))
			.andExpect(status().isNotFound());

		// Runner A fetches bundle & claims a local run with workspace context.
		byte[] bundle = mvc.perform(get("/api/runner/companies/" + companyId + "/workspace/bundle")
				.header(HttpHeaders.AUTHORIZATION, runnerAToken))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsByteArray();
		assertTrue(new String(bundle, 0, Math.min(20, bundle.length), StandardCharsets.UTF_8).contains("git bundle"));

		JsonNode localConn = postJson("/api/me/connections", ownerA,
			"{\"label\":\"Local Key\",\"provider\":\"OPENAI\",\"authKind\":\"LOCAL_API_KEY\",\"scope\":\"USER_PERSONAL\",\"runnerId\":\"" + runnerAId + "\"}",
			201);
		JsonNode localAgent = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Local Bot\",\"jobTitle\":\"Coder\"}", 201);
		JsonNode localTask = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Runner Task\",\"assignedAgentId\":\"" + localAgent.get("id").asString()
				+ "\",\"overrideConnectionId\":\"" + localConn.get("id").asString() + "\"}",
			201);
		postJson("/api/companies/" + companyId + "/tasks/" + localTask.get("id").asString() + "/start", ownerA, "{}", 201);

		JsonNode runnerClaimed = postJson("/api/runner/runs/claim", runnerAToken,
			"{\"maxRuns\":1,\"detectedProviders\":[\"OPENAI\"]}", 200);
		assertEquals(1, runnerClaimed.size());
		String runnerRunId = runnerClaimed.get(0).get("runId").asString();
		assertEquals("SHIFTWORK_MANAGED", runnerClaimed.get(0).get("workspace").get("mode").asString());
		assertEquals("main", runnerClaimed.get(0).get("workspace").get("baseBranch").asString());
		assertEquals("shiftwork/run/" + runnerRunId, runnerClaimed.get(0).get("workspace").get("runBranch").asString());

		postJson("/api/runner/runs/" + runnerRunId + "/complete", runnerAToken,
			"{\"terminalStatus\":\"SUCCEEDED\",\"outputText\":\"Runner done\",\"workspace\":{\"runBranch\":\"shiftwork/run/"
				+ runnerRunId + "\",\"headCommitSha\":\"abcdef0123456789abcdef0123456789abcdef01\",\"hasChanges\":true}}",
			200);
		JsonNode completedRunnerRun = getJson("/api/companies/" + companyId + "/runs/" + runnerRunId, ownerA);
		assertEquals("COMPLETED_UNMERGED", completedRunnerRun.get("workspace").get("state").asString());
		assertEquals("LOCAL_API_KEY", completedRunnerRun.get("authKind").asString());
		assertEquals("abcdef0123456789abcdef0123456789abcdef01",
			completedRunnerRun.get("workspace").get("headCommitSha").asString());

		// Verify local connection recovery: NEEDS_REAUTH is cleared to HEALTHY on verify while preserving connectionId.
		String localConnId = localConn.get("id").asString();
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var stmt = jdbc.prepareStatement("update shiftwork_runtime.ai_connections set health = 'NEEDS_REAUTH' where id = ?")) {
			stmt.setObject(1, UUID.fromString(localConnId));
			stmt.executeUpdate();
		}
		JsonNode verified = postJson("/api/me/connections/" + localConnId + "/verify", ownerA, "{}", 200);
		assertEquals("HEALTHY", verified.get("health").asString());
	}

	@Test
	void serializesConcurrentOAuthRefreshesWithRowLocksAndMonotonicTokenGeneration() throws Exception {
		String owner = bearer("oauth-race@shiftwork.test");
		JsonNode company = postJson("/api/companies", owner, "{\"name\":\"OAuth Co\"}", 201);
		String companyId = company.get("id").asString();

		// 1. OpenAI SIWC concurrent refresh serialization + monotonic oauth_token_generation.
		JsonNode startSiwc = postJson("/api/me/connections/siwc/start", owner,
			"{\"label\":\"SIWC Race\",\"returnOrigin\":\"http://localhost:5173\"}", 200);
		String siwcState = extractQueryParam(startSiwc.get("authorizeUrl").asString(), "state");
		mvc.perform(get("/api/oauth/openai-siwc/callback").param("state", siwcState).param("code", "code-1"))
			.andExpect(status().isFound());

		UUID siwcConnId = UUID.fromString(getJson("/api/me/connections", owner).get(0).get("id").asString());
		siwcRefreshCalls.set(0);
		try (var pool = Executors.newFixedThreadPool(4)) {
			CountDownLatch gate = new CountDownLatch(1);
			Callable<String> refresh = () -> {
				gate.await();
				return siwcOAuthService.resolveValidAccessToken(siwcConnId);
			};
			List<Future<String>> futures = List.of(
				pool.submit(refresh), pool.submit(refresh), pool.submit(refresh), pool.submit(refresh));
			gate.countDown();
			for (Future<String> future : futures) {
				assertEquals("siwc-rotated-9001", future.get());
			}
		}
		assertEquals(1, siwcRefreshCalls.get(), "Rotating SIWC refresh must run exactly once across 4 racing threads");

		// 2. Gmail tool OAuth concurrent refresh serialization + monotonic token_generation.
		JsonNode startGmail = postJson("/api/companies/" + companyId + "/tools/gmail/start", owner,
			"{\"returnOrigin\":\"http://localhost:5173\"}", 200);
		String gmailState = extractQueryParam(startGmail.get("authorizeUrl").asString(), "state");
		mvc.perform(get("/api/oauth/google-gmail/callback").param("state", gmailState).param("code", "gmail-code-1"))
			.andExpect(status().isFound());

		JsonNode gmailConns = getJson("/api/companies/" + companyId + "/tools/connections", owner);
		UUID gmailConnId = UUID.fromString(gmailConns.get(0).get("id").asString());
		UUID ownerUserId;
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
			try (var s1 = jdbc.prepareStatement("select owner_user_id from shiftwork_runtime.user_tool_connections where id = ?")) {
				s1.setObject(1, gmailConnId);
				var rs = s1.executeQuery();
				assertTrue(rs.next());
				ownerUserId = (UUID) rs.getObject(1);
			}
			try (var s2 = jdbc.prepareStatement("select oauth_token_generation from shiftwork_runtime.ai_connections where id = ?")) {
				s2.setObject(1, siwcConnId);
				var rs = s2.executeQuery();
				assertTrue(rs.next());
				assertEquals(2L, rs.getLong(1));
			}
		}

		gmailRefreshCalls.set(0);
		try (var pool = Executors.newFixedThreadPool(4)) {
			CountDownLatch gate = new CountDownLatch(1);
			Callable<String> refresh = () -> {
				gate.await();
				return gmailOAuthService.resolveValidAccessToken(gmailConnId, ownerUserId);
			};
			List<Future<String>> futures = List.of(
				pool.submit(refresh), pool.submit(refresh), pool.submit(refresh), pool.submit(refresh));
			gate.countDown();
			for (Future<String> future : futures) {
				assertEquals("gmail-rotated-7001", future.get());
			}
		}
		assertEquals(1, gmailRefreshCalls.get(), "Gmail refresh must run exactly once across 4 racing threads");

		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var s3 = jdbc.prepareStatement("select token_generation from shiftwork_runtime.user_tool_connections where id = ?")) {
			s3.setObject(1, gmailConnId);
			var rs = s3.executeQuery();
			assertTrue(rs.next());
			assertEquals(2L, rs.getLong(1));
		}
	}

	private String bearer(String email) throws Exception {
		return "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", email));
	}

	private JsonNode getJson(String path, String auth) throws Exception {
		String body = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return json.readTree(body);
	}

	private JsonNode postJson(String path, String auth, String body, int expected) throws Exception {
		var req = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
		if (auth != null) req.header(HttpHeaders.AUTHORIZATION, auth);
		String resp = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
		return resp.isBlank() ? json.nullNode() : json.readTree(resp);
	}

	private static String extractQueryParam(String url, String key) {
		for (String part : URI.create(url).getQuery().split("&")) {
			int eq = part.indexOf('=');
			if (eq > 0 && part.substring(0, eq).equals(key)) return part.substring(eq + 1);
		}
		return null;
	}
}
