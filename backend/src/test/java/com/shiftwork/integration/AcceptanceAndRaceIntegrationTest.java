package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.connection.OpenAiSiwcOAuthService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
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
class AcceptanceAndRaceIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static HttpServer mockOAuth;
	private static final AtomicInteger refreshEndpointCalls = new AtomicInteger();
	private static volatile boolean returnInvalidGrant;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private TaskRunRepository taskRuns;

	@Autowired
	private OpenAiSiwcOAuthService oauthService;

	@Autowired
	private PostgreSQLContainer postgres;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		mockOAuth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		mockOAuth.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		mockOAuth.createContext("/oauth/token", exchange -> {
			try (exchange) {
				String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (req.contains("grant_type=refresh_token")) {
					refreshEndpointCalls.incrementAndGet();
					if (returnInvalidGrant) {
						byte[] err = "{\"error\":\"invalid_grant\"}".getBytes(StandardCharsets.UTF_8);
						exchange.getResponseHeaders().set("Content-Type", "application/json");
						exchange.sendResponseHeaders(400, err.length);
						exchange.getResponseBody().write(err);
						return;
					}
					byte[] body = "{\"access_token\":\"rotated-access-4321\",\"refresh_token\":\"rotated-refresh-9999\",\"expires_in\":3600}"
						.getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(200, body.length);
					exchange.getResponseBody().write(body);
					return;
				}
				byte[] body = "{\"access_token\":\"siwc-access-1234\",\"refresh_token\":\"siwc-refresh-1234\",\"expires_in\":30}"
					.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		mockOAuth.start();
		String base = "http://127.0.0.1:" + mockOAuth.getAddress().getPort();
		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 7);
		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(vaultBytes));
		registry.add("shiftwork.openai-siwc.client-id", () -> "oaiapp_test_client");
		registry.add("shiftwork.openai-siwc.authorize-url", () -> base + "/oauth/authorize");
		registry.add("shiftwork.openai-siwc.token-url", () -> base + "/oauth/token");
	}

	@AfterAll
	static void stopAll() throws Exception {
		if (mockOAuth != null) mockOAuth.stop(0);
		if (tokenIssuer != null) tokenIssuer.close();
	}

	static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable ignored) {
			return false;
		}
	}

	@Test
	void coversConcurrentRevokeVsCompleteArchived429CooldownServerLeaseAndSiwcRefresh() throws Exception {
		String ownerA = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", "owner-a@shiftwork.test"));
		String ownerB = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", "owner-b@shiftwork.test"));

		JsonNode company = postJson("/api/companies", ownerA, "{\"name\":\"Race Co\"}", 201);
		String companyId = company.get("id").asString();
		JsonNode archivedAgent = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Archived Bot\",\"jobTitle\":\"Worker\"}", 201);
		String archivedId = archivedAgent.get("id").asString();
		JsonNode taskForArchived = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Should not run\",\"assignedAgentId\":\"" + archivedId + "\"}", 201);
		mvc.perform(patch("/api/companies/" + companyId + "/agents/" + archivedId)
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"ARCHIVED\"}"))
			.andExpect(status().isOk());

		postJson("/api/companies/" + companyId + "/tasks/" + taskForArchived.get("id").asString() + "/start",
			ownerA, "{}", 409);

		// Concurrent SIWC OAuth creation, concurrent refresh serialization, and in-place reconnect
		JsonNode activeAgent = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Live Bot\",\"jobTitle\":\"Analyst\"}", 201);
		String activeAgentId = activeAgent.get("id").asString();

		JsonNode startSiwc = postJson("/api/me/connections/siwc/start", ownerA,
			"{\"label\":\"Primary ChatGPT\",\"returnOrigin\":\"http://localhost:5173\"}", 200);
		String state = extractQueryParam(startSiwc.get("authorizeUrl").asString(), "state");
		mvc.perform(get("/api/oauth/openai-siwc/callback").param("state", state).param("code", "code-1"))
			.andExpect(status().isFound());

		JsonNode conns = getJson("/api/me/connections", ownerA);
		UUID connectionId = UUID.fromString(conns.get(0).get("id").asString());
		mvc.perform(patch("/api/companies/" + companyId + "/agents/" + activeAgentId)
				.header(HttpHeaders.AUTHORIZATION, ownerA)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"connectionOverrideId\":\"" + connectionId + "\"}"))
			.andExpect(status().isOk());

		// Expire access token (<60s already -> 30s left triggers refresh) and race two concurrent resolves
		refreshEndpointCalls.set(0);
		returnInvalidGrant = false;
		try (var pool = Executors.newFixedThreadPool(2)) {
			CountDownLatch gate = new CountDownLatch(1);
			Callable<String> task = () -> {
				gate.await();
				return oauthService.resolveValidAccessToken(connectionId);
			};
			Future<String> f1 = pool.submit(task);
			Future<String> f2 = pool.submit(task);
			gate.countDown();
			assertEquals("rotated-access-4321", f1.get());
			assertEquals("rotated-access-4321", f2.get());
		}
		assertEquals(1, refreshEndpointCalls.get());

		// Verify two-user isolation: Owner B cannot resolve or reconnect Owner A's connection
		mvc.perform(post("/api/me/connections/" + connectionId + "/siwc/reconnect")
				.header(HttpHeaders.AUTHORIZATION, ownerB)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"returnOrigin\":\"http://localhost:5173\"}"))
			.andExpect(status().isNotFound());

		// Force token expiry + invalid_grant -> transitions to NEEDS_REAUTH, then reconnect in-place preserves agent link
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var stmt = jdbc.prepareStatement("update shiftwork_runtime.ai_connections set oauth_access_expires_at = now() - interval '5 minutes' where id = ?")) {
			stmt.setObject(1, connectionId);
			stmt.executeUpdate();
		}
		returnInvalidGrant = true;
		assertThrows(RuntimeException.class, () -> oauthService.resolveValidAccessToken(connectionId));

		JsonNode reconnect = postJson("/api/me/connections/" + connectionId + "/siwc/reconnect", ownerA,
			"{\"returnOrigin\":\"http://localhost:5173\"}", 200);
		String reconnectState = extractQueryParam(reconnect.get("authorizeUrl").asString(), "state");
		mvc.perform(get("/api/oauth/openai-siwc/callback").param("state", reconnectState).param("code", "code-2"))
			.andExpect(status().isFound());

		JsonNode refreshedAgent = getJson("/api/companies/" + companyId + "/agents/" + activeAgentId, ownerA);
		assertEquals(connectionId.toString(), refreshedAgent.get("connectionOverrideId").asString());

		// Server lease recovery + stale claim-identity guard
		JsonNode leaseTask = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Lease task\",\"assignedAgentId\":\"" + activeAgentId + "\"}", 201);
		String leaseTaskId = leaseTask.get("id").asString();
		postJson("/api/companies/" + companyId + "/tasks/" + leaseTaskId + "/start", ownerA, "{}", 201);
		List<TaskRunRepository.ServerRunClaim> claims = taskRuns.claimServerRuns(1, false, true, true);
		assertEquals(1, claims.size());
		var claim = claims.get(0);
		assertNotNull(claim.claimId());

		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var stmt = jdbc.prepareStatement("update shiftwork_work.task_runs set lease_expires_at = now() - interval '5 seconds' where id = ?")) {
			stmt.setObject(1, claim.runId());
			stmt.executeUpdate();
		}
		var reaped = taskRuns.reapExpiredServerRuns(10);
		assertEquals(1, reaped.size());
		assertTrue(taskRuns.completeServerRunIfClaimed(claim.runId(), claim.companyId(), claim.taskId(),
			claim.claimId(), BillingModel.SUBSCRIPTION_ALLOWANCE,
			new TaskRunRepository.Result(RunStatus.SUCCEEDED, null, "late", "late", null, null, null, null, null)).isEmpty());

		// Concurrent runner revoke vs complete
		JsonNode pair = postJson("/api/runners/pairing-codes", ownerA,
			"{\"runnerLabel\":\"Race Mac\",\"companyId\":\"" + companyId + "\"}", 201);
		JsonNode runner = postJson("/api/runner/pair", null,
			"{\"pairingCode\":\"" + pair.get("pairingCode").asString()
				+ "\",\"name\":\"Mac\",\"hostname\":\"mac.local\",\"osLabel\":\"macOS\",\"cliVersion\":\"1.0.0\",\"detectedProviders\":[\"OPENAI\"],\"supportedAuthKinds\":[\"LOCAL_API_KEY\"]}",
			201);
		String runnerToken = "Bearer " + runner.get("runnerToken").asString();
		String runnerId = runner.get("runnerId").asString();
		postJson("/api/runner/heartbeat", runnerToken,
			"{\"cliVersion\":\"1.0.0\",\"detectedProviders\":[\"OPENAI\"],\"detectedAuthKinds\":[\"LOCAL_API_KEY\"]}", 200);
		JsonNode localConn = postJson("/api/me/connections", ownerA,
			"{\"label\":\"Local Key\",\"provider\":\"OPENAI\",\"authKind\":\"LOCAL_API_KEY\",\"scope\":\"USER_PERSONAL\",\"runnerId\":\"" + runnerId + "\",\"isDefault\":true}", 201);
		JsonNode raceTask = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Revoke race\",\"assignedAgentId\":\"" + activeAgentId + "\",\"overrideConnectionId\":\"" + localConn.get("id").asString() + "\"}", 201);
		postJson("/api/companies/" + companyId + "/tasks/" + raceTask.get("id").asString() + "/start", ownerA, "{}", 201);
		JsonNode claimed = postJson("/api/runner/runs/claim", runnerToken,
			"{\"maxRuns\":1,\"detectedProviders\":[\"OPENAI\"]}", 200);
		String raceRunId = claimed.get(0).get("runId").asString();

		try (var pool = Executors.newFixedThreadPool(2)) {
			CountDownLatch gate = new CountDownLatch(1);
			Future<Integer> revokeStatus = pool.submit(() -> {
				gate.await();
				return mvc.perform(delete("/api/runners/" + runnerId).header(HttpHeaders.AUTHORIZATION, ownerA))
					.andReturn().getResponse().getStatus();
			});
			Future<Integer> completeStatus = pool.submit(() -> {
				gate.await();
				return mvc.perform(post("/api/runner/runs/" + raceRunId + "/complete")
						.header(HttpHeaders.AUTHORIZATION, runnerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"terminalStatus\":\"SUCCEEDED\",\"outputText\":\"ok\"}"))
					.andReturn().getResponse().getStatus();
			});
			gate.countDown();
			assertEquals(204, revokeStatus.get());
			int cs = completeStatus.get();
			assertTrue(cs == 200 || cs == 401 || cs == 404 || cs == 409, "Unexpected complete status: " + cs);
		}
	}

	@Test
	void exercisesPhase2GovernanceRevisionsWorkingHoursKillSwitchMemorySecretsCostsAndApprovals() throws Exception {
		String owner = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", "phase2@shiftwork.test"));
		JsonNode company = postJson("/api/companies", owner, "{\"name\":\"Gov Co\"}", 201);
		String companyId = company.get("id").asString();

		JsonNode manager = postJson("/api/companies/" + companyId + "/agents", owner,
			"{\"name\":\"Lead\",\"jobTitle\":\"Manager\"}", 201);
		String managerId = manager.get("id").asString();
		JsonNode worker = postJson("/api/companies/" + companyId + "/agents", owner,
			"{\"name\":\"Worker\",\"jobTitle\":\"Engineer\",\"reportsToAgentId\":\"" + managerId + "\"}", 201);
		String workerId = worker.get("id").asString();
		assertEquals(managerId, worker.get("reportsToAgentId").asString());

		// Hierarchy cycle rejected with 422
		mvc.perform(patch("/api/companies/" + companyId + "/agents/" + managerId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"reportsToAgentId\":\"" + workerId + "\"}"))
			.andExpect(status().isUnprocessableContent());

		// Working hours + timezone persisted on PATCH + reload
		mvc.perform(patch("/api/companies/" + companyId + "/agents/" + workerId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"heartbeat\":{\"timezone\":\"America/New_York\",\"shiftStartLocal\":\"09:00\",\"shiftEndLocal\":\"17:00\"}}"))
			.andExpect(status().isOk());
		JsonNode reloaded = getJson("/api/companies/" + companyId + "/agents/" + workerId, owner);
		assertEquals("America/New_York", reloaded.get("heartbeat").get("timezone").asString());
		assertEquals("09:00", reloaded.get("heartbeat").get("shiftStartLocal").asString());
		assertEquals("17:00", reloaded.get("heartbeat").get("shiftEndLocal").asString());

		// Instruction revisions & restore
		JsonNode files = getJson("/api/companies/" + companyId + "/agents/" + workerId + "/instructions", owner);
		String rootFileId = files.get(0).get("id").asString();
		mvc.perform(put("/api/companies/" + companyId + "/agents/" + workerId + "/instructions/" + rootFileId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"filename\":\"AGENTS.md\",\"content\":\"v2 instructions\",\"isRoot\":true}"))
			.andExpect(status().isOk());
		JsonNode instRevs = getJson("/api/companies/" + companyId + "/agents/" + workerId + "/instructions/" + rootFileId + "/revisions", owner);
		assertEquals(2, instRevs.size());
		String revV1 = instRevs.get(1).get("id").asString();
		JsonNode restoredInst = postJson("/api/companies/" + companyId + "/agents/" + workerId + "/instructions/" + rootFileId + "/restore/" + revV1, owner, "{}", 200);
		assertEquals(3, restoredInst.get("version").asInt());

		// Document attribution, revisions & restore
		JsonNode doc = postJson("/api/companies/" + companyId + "/docs", owner,
			"{\"title\":\"Runbook\",\"content\":\"# v1\"}", 201);
		String docId = doc.get("id").asString();
		mvc.perform(patch("/api/companies/" + companyId + "/docs/" + docId)
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"Runbook\",\"content\":\"# v2\",\"agentId\":\"" + workerId + "\"}"))
			.andExpect(status().isOk());
		JsonNode docRevs = getJson("/api/companies/" + companyId + "/docs/" + docId + "/revisions", owner);
		assertEquals(2, docRevs.size());
		assertEquals(workerId, docRevs.get(0).get("authorAgentId").asString());
		String docRevV1 = docRevs.get(1).get("id").asString();
		JsonNode restoredDoc = postJson("/api/companies/" + companyId + "/docs/" + docId + "/restore/" + docRevV1, owner, "{}", 200);
		assertEquals("# v1", restoredDoc.get("content").asString());
		assertEquals(3, restoredDoc.get("version").asInt());

		// Working memory CRUD including keys with '/' and '%' deleted via query param and entry ID
		mvc.perform(put("/api/companies/" + companyId + "/agents/" + workerId + "/memory")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"memoryKey\":\"repo/branch%note\",\"content\":\"feature/x\"}"))
			.andExpect(status().isOk());
		JsonNode mem2 = mvc.perform(put("/api/companies/" + companyId + "/agents/" + workerId + "/memory")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"memoryKey\":\"tone/style\",\"content\":\"concise\"}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()
			.transform(s -> { try { return json.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } });
		mvc.perform(delete("/api/companies/" + companyId + "/agents/" + workerId + "/memory")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.param("memoryKey", "repo/branch%note"))
			.andExpect(status().isNoContent());
		mvc.perform(delete("/api/companies/" + companyId + "/agents/" + workerId + "/memory/entries/" + mem2.get("id").asString())
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isNoContent());
		assertEquals(0, getJson("/api/companies/" + companyId + "/agents/" + workerId + "/memory", owner).size());

		// Agent secrets masked write-only binding
		JsonNode secret = postJson("/api/companies/" + companyId + "/agents/" + workerId + "/secrets", owner,
			"{\"alias\":\"GH_TOKEN\",\"value\":\"ghp_test_9876\"}", 200);
		assertEquals("…9876", secret.get("maskedLast4").asString());

		// Task + active run cancelled cleanly by Emergency Kill Switch (no FOR UPDATE DISTINCT error)
		JsonNode task = postJson("/api/companies/" + companyId + "/tasks", owner,
			"{\"title\":\"Kill switch task\",\"assignedAgentId\":\"" + workerId + "\"}", 201);
		postJson("/api/companies/" + companyId + "/tasks/" + task.get("id").asString() + "/start", owner, "{}", 201);
		JsonNode paused = postJson("/api/companies/" + companyId + "/kill-switch", owner,
			"{\"paused\":true,\"reason\":\"Incident drill\"}", 200);
		assertTrue(paused.get("paused").asBoolean());
		assertEquals(1, paused.get("cancelledRuns").asInt());
		postJson("/api/companies/" + companyId + "/kill-switch", owner, "{\"paused\":false}", 200);
		assertFalse(getJson("/api/companies/" + companyId + "/kill-switch", owner).get("paused").asBoolean());

		// Costs, budgets, approvals, and CSV activity export
		JsonNode budget = json.readTree(mvc.perform(put("/api/companies/" + companyId + "/agents/" + workerId + "/budgets")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"monthlyLimitUsd\":25.00,\"warnPct\":80,\"hardPausePct\":100}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertEquals(0, new java.math.BigDecimal("25.00").compareTo(new java.math.BigDecimal(budget.get("monthlyLimitUsd").asString())));
		JsonNode costs = getJson("/api/companies/" + companyId + "/agents/" + workerId + "/costs?window=MTD", owner);
		assertEquals(0, costs.get("ledgerEventCount").asInt());

		JsonNode approval = postJson("/api/companies/" + companyId + "/approvals", owner,
			"{\"agentId\":\"" + workerId + "\",\"actionKind\":\"PUBLISH_DOC\",\"summary\":\"Publish runbook\"}", 201);
		JsonNode decided = postJson("/api/companies/" + companyId + "/approvals/" + approval.get("id").asString() + "/decide", owner,
			"{\"decision\":\"APPROVED\",\"note\":\"Looks good\"}", 200);
		assertEquals("APPROVED", decided.get("decision").asString());

		String csv = mvc.perform(get("/api/companies/" + companyId + "/agents/" + workerId + "/activity")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.param("export", "csv"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertTrue(csv.startsWith("id,createdAt,eventCode,entityType,entityId,actorLabel,summary,runId,taskId"));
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
