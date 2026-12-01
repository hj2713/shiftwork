package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.api.ApiException;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.security.CapabilityTokenService;
import com.shiftwork.tools.GmailReadService;
import com.shiftwork.tools.ToolGrantService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
import org.springframework.http.HttpStatus;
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
	"shiftwork.dispatch.interval-ms=150",
	"shiftwork.runner.reap-interval-ms=200"
})
@AutoConfigureMockMvc
class ChatAndToolIsolationIntegrationTest {
	private static TestTokenIssuer tokenIssuer;
	private static HttpServer mockUpstream;
	private static Path tempStorage;
	private static final AtomicInteger gmailMessageFetchCount = new AtomicInteger();
	private static volatile java.util.concurrent.CountDownLatch slowRunStartedLatch = new java.util.concurrent.CountDownLatch(1);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private ToolGrantService toolGrants;

	@Autowired
	private GmailReadService gmailRead;

	@Autowired
	private CapabilityTokenService capabilityTokens;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		tempStorage = Files.createTempDirectory("shiftwork-chat-test-");

		mockUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		mockUpstream.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
		mockUpstream.createContext("/v1/responses", exchange -> {
			try (exchange) {
				String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (body.contains("SLOW_CANCEL_TEST") && !body.contains("RUN_NORMAL_NOW")) {
					exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
					exchange.sendResponseHeaders(200, 0);
					var out = exchange.getResponseBody();
					String firstChunk = "event: response.output_text.delta\n"
						+ "data: " + JsonMapper.builder().build().writeValueAsString(Map.of(
							"type", "response.output_text.delta", "delta", "Working on slow task...\n")) + "\n\n";
					out.write(firstChunk.getBytes(StandardCharsets.UTF_8));
					out.flush();
					slowRunStartedLatch.countDown();
					try {
						for (int i = 0; i < 150; i++) {
							Thread.sleep(100);
							out.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
							out.flush();
						}
					} catch (Exception ignored) {}
					return;
				}
				String reply;
				if (body.contains("RICH_PARTS_TEST")) {
					reply = "Revenue overview below:\n\n```shiftwork-part\n"
						+ "{\"version\":1,\"id\":\"rev-1\",\"type\":\"chart\",\"title\":\"Weekly Revenue\","
						+ "\"data\":{\"chartKind\":\"bar\",\"xKey\":\"week\",\"series\":[{\"key\":\"usd\",\"label\":\"USD\"}],"
						+ "\"points\":[{\"week\":\"W1\",\"usd\":1200},{\"week\":\"W2\",\"usd\":1950}]},"
						+ "\"provenance\":{\"sourceType\":\"RUN_OUTPUT\",\"runId\":\"00000000-0000-0000-0000-000000000001\"}}\n"
						+ "```\n\nSummary complete.";
				} else if (body.contains("NO_HANDOFF_REPLY")) {
					reply = "Targeted reply without handoff.";
				} else if (body.contains("## Replying To") && body.contains("Original schedule: Tuesday")) {
					reply = "Confirmed reply context: moving Tuesday to Thursday.";
				} else if (body.contains("Recent Gmail Messages")) {
					reply = "Found your invoice email from alice@gmail.com.";
				} else if (body.contains("Your slug: researcher") && body.contains("Hop 2") || body.contains("Handoff Brief") && body.contains("Finalize at hop 3")) {
					reply = "Hop 3 finished. Attempting one more handoff.\n```shiftwork-handoff\n{\"toAgentSlug\":\"writer\",\"brief\":\"Should be blocked at hop 3.\"}\n```";
				} else if (body.contains("Your slug: reviewer")) {
					reply = "Reviewer checked draft.\n```shiftwork-handoff\n{\"toAgentSlug\":\"researcher\",\"brief\":\"Finalize at hop 3.\"}\n```";
				} else if (body.contains("Your slug: writer")) {
					reply = "Writer drafted summary.\n```shiftwork-handoff\n{\"toAgentSlug\":\"reviewer\",\"brief\":\"Review the draft.\"}\n```";
				} else if (body.contains("Your slug: researcher")) {
					reply = "Researcher gathered notes.\n```shiftwork-handoff\n{\"toAgentSlug\":\"writer\",\"brief\":\"Write the journal article using these findings.\"}\n```";
				} else {
					reply = "Direct DM reply complete.";
				}
				String sse = "event: response.output_text.delta\n"
					+ "data: " + JsonMapper.builder().build().writeValueAsString(Map.of(
						"type", "response.output_text.delta", "delta", reply + "\n")) + "\n\n"
					+ "event: response.completed\n"
					+ "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":120,\"output_tokens\":45}}}\n\n";
				byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockUpstream.createContext("/oauth/token", exchange -> {
			try (exchange) {
				byte[] bytes = "{\"access_token\":\"gmail_access_1\",\"refresh_token\":\"gmail_refresh_1\",\"expires_in\":3600}"
					.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockUpstream.createContext("/gmail/v1/users/me/profile", exchange -> {
			try (exchange) {
				byte[] bytes = "{\"emailAddress\":\"alice@gmail.com\"}".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockUpstream.createContext("/gmail/v1/users/me/messages", exchange -> {
			try (exchange) {
				String path = exchange.getRequestURI().getPath();
				byte[] bytes;
				if (path.endsWith("/messages")) {
					bytes = "{\"messages\":[{\"id\":\"msg-1\"}]}".getBytes(StandardCharsets.UTF_8);
				} else {
					gmailMessageFetchCount.incrementAndGet();
					String encodedBody = Base64.getUrlEncoder().withoutPadding()
						.encodeToString("Invoice #42 total is $199.".getBytes(StandardCharsets.UTF_8));
					bytes = ("{\"id\":\"msg-1\",\"snippet\":\"Invoice #42\",\"payload\":{\"headers\":["
						+ "{\"name\":\"Subject\",\"value\":\"Invoice #42\"},"
						+ "{\"name\":\"From\",\"value\":\"billing@example.test\"},"
						+ "{\"name\":\"Date\",\"value\":\"2026-11-29\"}"
						+ "],\"body\":{\"data\":\"" + encodedBody + "\"}}}").getBytes(StandardCharsets.UTF_8);
				}
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockUpstream.start();
		String base = "http://127.0.0.1:" + mockUpstream.getAddress().getPort();

		registry.add("SHIFTWORK_AUTH_ISSUER_URI", tokenIssuer::issuer);
		registry.add("shiftwork.storage-dir", () -> tempStorage.toString());
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(new byte[32]));
		registry.add("shiftwork.capability-signing-key", () -> Base64.getEncoder().encodeToString(
			"abcdefghijklmnopqrstuvwxyz012345".getBytes(StandardCharsets.UTF_8)));
		registry.add("shiftwork.server-api-key.openai-base-url", () -> base);
		registry.add("shiftwork.google-gmail.client-id", () -> "gmail-client-id");
		registry.add("shiftwork.google-gmail.client-secret", () -> "gmail-client-secret");
		registry.add("shiftwork.google-gmail.token-url", () -> base + "/oauth/token");
		registry.add("shiftwork.google-gmail.api-base-url", () -> base);
	}

	@AfterAll
	static void cleanup() throws Exception {
		if (mockUpstream != null) mockUpstream.stop(0);
		if (tokenIssuer != null) tokenIssuer.close();
		if (tempStorage != null && Files.exists(tempStorage)) {
			try (var walk = Files.walk(tempStorage)) {
				walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
					try { Files.deleteIfExists(p); } catch (Exception ignored) {}
				});
			}
		}
	}

	static boolean isDockerAvailable() {
		return DockerClientFactory.instance().isDockerAvailable();
	}

	@Test
	void supportsDmChannelHandoffCapHeavyLogsAndTurnIntoTaskWithServerApiKey() throws Exception {
		String owner = bearer();
		String stranger = bearer();
		String companyId = createCompany(owner, "Test1");

		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"SERVER_API_KEY","label":"OpenAI Key","secretValue":"sk-test-openai-9999","isDefault":true}
			""", 201);

		String researcherId = createAgent(owner, companyId, "Researcher", "Lead Researcher");
		String writerId = createAgent(owner, companyId, "Writer", "Technical Writer");
		String reviewerId = createAgent(owner, companyId, "Reviewer", "Editor");

		// Concurrent 1:1 DM reuseExisting opens return the exact same thread without duplicates
		String dmPayload = json.writeValueAsString(Map.of(
			"threadKind", "AGENT_DM", "primaryAgentId", researcherId, "reuseExisting", true));
		List<String> concurrentIds;
		try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
			var barrier = new java.util.concurrent.CyclicBarrier(2);
			var first = executor.submit(() -> {
				barrier.await();
				return mvc.perform(post("/api/companies/" + companyId + "/chat/threads")
					.header(HttpHeaders.AUTHORIZATION, owner)
					.contentType(MediaType.APPLICATION_JSON)
					.content(dmPayload)).andReturn().getResponse();
			});
			var second = executor.submit(() -> {
				barrier.await();
				return mvc.perform(post("/api/companies/" + companyId + "/chat/threads")
					.header(HttpHeaders.AUTHORIZATION, owner)
					.contentType(MediaType.APPLICATION_JSON)
					.content(dmPayload)).andReturn().getResponse();
			});
			var r1 = first.get();
			var r2 = second.get();
			assertTrue(r1.getStatus() == 200 || r1.getStatus() == 201);
			assertTrue(r2.getStatus() == 200 || r2.getStatus() == 201);
			concurrentIds = List.of(
				json.readTree(r1.getContentAsString()).get("id").asString(),
				json.readTree(r2.getContentAsString()).get("id").asString());
		}
		assertEquals(concurrentIds.get(0), concurrentIds.get(1));
		var dm1 = json.readTree(mvc.perform(post("/api/companies/" + companyId + "/chat/threads")
				.header(HttpHeaders.AUTHORIZATION, owner).contentType(MediaType.APPLICATION_JSON).content(dmPayload))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertEquals(concurrentIds.get(0), dm1.get("id").asString());
		JsonNode allDms = getJson("/api/companies/" + companyId + "/chat/threads?kind=AGENT_DM", owner, 200);
		assertEquals(1, allDms.size());

		// Direct DM reply
		postJson("/api/companies/" + companyId + "/chat/threads/" + dm1.get("id").asString() + "/messages",
			owner, "{\"body\":\"Quick check\"}", 201);
		JsonNode dmMessages = waitForMessages(owner, companyId, dm1.get("id").asString(), 2);
		assertEquals("AGENT", dmMessages.get(1).get("senderKind").asString());
		assertTrue(dmMessages.get(1).get("bodyText").asString().contains("Direct DM reply complete."));

		// Multi-agent channel with @mention -> 3-hop handoff chain stopping cleanly at hop 3
		var channel = postJson("/api/companies/" + companyId + "/chat/threads", owner, json.writeValueAsString(Map.of(
			"threadKind", "COMPANY_CHANNEL",
			"title", "Newsroom",
			"participantAgentIds", List.of(researcherId, writerId, reviewerId))), 201);
		String channelId = channel.get("id").asString();

		postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@researcher investigate the latest topic\"}", 201);

		// Expect: 1 HUMAN + 4 AGENT (hops 0,1,2,3) + 1 SYSTEM ("Agent handoff limit reached (3 hops). Reply to continue.") = 6
		JsonNode messages = waitForMessages(owner, companyId, channelId, 6);
		assertEquals("HUMAN", messages.get(0).get("senderKind").asString());
		assertEquals("SYSTEM", messages.get(5).get("senderKind").asString());
		assertEquals("Agent handoff limit reached (3 hops). Reply to continue.", messages.get(5).get("bodyText").asString());
		assertFalse(messages.get(1).get("bodyText").asString().contains("shiftwork-handoff"));

		// Verify traces tree (hops 0..3 with parentRunId + traceId + billingModel=API_METERED + logAvailable=true)
		JsonNode traces = getJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/traces", owner, 200);
		assertEquals(4, traces.size());
		String traceId = traces.get(0).get("traceId").asString();
		assertTrue(traces.get(0).get("parentRunId").isNull());
		assertEquals(0, traces.get(0).get("hopDepth").asInt());
		assertEquals("API_METERED", traces.get(0).get("billingModel").asString());
		assertTrue(traces.get(0).get("logAvailable").asBoolean());
		assertEquals(120L, traces.get(0).get("inputTokens").asLong());
		assertEquals(45L, traces.get(0).get("outputTokens").asLong());
		for (int i = 1; i < 4; i++) {
			assertEquals(i, traces.get(i).get("hopDepth").asInt());
			assertEquals(traceId, traces.get(i).get("traceId").asString());
			assertEquals(traces.get(i - 1).get("runId").asString(), traces.get(i).get("parentRunId").asString());
		}

		// Heavy NDJSON log readable via StorageService & blocked cross-company
		String runId = traces.get(0).get("runId").asString();
		JsonNode runLog = getJson("/api/companies/" + companyId + "/runs/" + runId + "/log", owner, 200);
		assertTrue(runLog.get("storageAvailable").asBoolean());
		assertFalse(runLog.get("entries").isEmpty());
		mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId + "/log").header("Authorization", stranger))
			.andExpect(status().isNotFound());

		// Turn into task + duplicate 409 check
		String msgId = messages.get(2).get("id").asString();
		JsonNode task = postJson("/api/companies/" + companyId + "/chat/messages/" + msgId + "/turn-into-task",
			owner, "{\"priority\":\"HIGH\"}", 201);
		assertFalse(task.get("issueKey").asString().isBlank());
		postJson("/api/companies/" + companyId + "/chat/messages/" + msgId + "/turn-into-task",
			owner, "{}", 409);

		JsonNode refreshed = getJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages", owner, 200);
		assertEquals(task.get("id").asString(), refreshed.get(2).get("linkedTaskId").asString());

		// Task detail links back to sourceChat { threadId, messageId } (and null for regular tasks)
		JsonNode taskDetail = getJson("/api/companies/" + companyId + "/tasks/" + task.get("id").asString(), owner, 200);
		assertEquals(channelId, taskDetail.get("sourceChat").get("threadId").asString());
		assertEquals(msgId, taskDetail.get("sourceChat").get("messageId").asString());

		JsonNode plainTask = postJson("/api/companies/" + companyId + "/tasks", owner, "{\"title\":\"Plain task\"}", 201);
		assertTrue(plainTask.get("sourceChat").isNull());
	}

	@Test
	void enforcesStrictPerAgentGmailIsolationAndInMemoryCapabilityRevocation() throws Exception {
		String owner = bearer();
		String stranger = bearer();
		String companyId = createCompany(owner, "Test1");

		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"SERVER_API_KEY","label":"OpenAI Key","secretValue":"sk-test-openai-8888","isDefault":true}
			""", 201);

		String agentA = createAgent(owner, companyId, "AgentA", "Inbox Assistant");
		String agentB = createAgent(owner, companyId, "AgentB", "General Helper");

		// Start Gmail OAuth PKCE
		JsonNode start = postJson("/api/companies/" + companyId + "/tools/gmail/start", owner,
			"{\"returnOrigin\":\"http://localhost:5173\"}", 200);
		String authorizeUrl = start.get("authorizeUrl").asString();
		String state = extractQueryParam(authorizeUrl, "state");
		assertNotNull(state);

		// Public permitAll callback exchanges code, fetches profile, stores encrypted tokens
		mvc.perform(get("/api/oauth/google-gmail/callback").param("state", state).param("code", "auth-code-1"))
			.andExpect(status().isFound())
			.andExpect(header().string("Location",
				"http://localhost:5173/companies/" + companyId + "/settings/connections?gmail=connected"));

		JsonNode toolConns = getJson("/api/companies/" + companyId + "/tools/connections", owner, 200);
		assertEquals(1, toolConns.size());
		assertEquals("alice@gmail.com", toolConns.get(0).get("accountLabel").asString());
		assertFalse(toolConns.toString().contains("gmail_access_1"));
		assertFalse(toolConns.toString().contains("gmail_refresh_1"));
		String connId = toolConns.get(0).get("id").asString();

		// Grant GMAIL_READ_ALL (3) ONLY to AgentA
		JsonNode grant = putJson("/api/companies/" + companyId + "/agents/" + agentA + "/tool-grants", owner,
			"{\"toolConnectionId\":\"" + connId + "\",\"capabilityMask\":3}", 200);
		String grantId = grant.get("id").asString();

		// Cross-user isolation: stranger gets 404
		mvc.perform(get("/api/companies/" + companyId + "/tools/connections").header("Authorization", stranger))
			.andExpect(status().isNotFound());
		mvc.perform(get("/api/companies/" + companyId + "/agents/" + agentA + "/tool-grants").header("Authorization", stranger))
			.andExpect(status().isNotFound());

		// AgentA reads mocked Gmail during chat run
		var dmA = postJson("/api/companies/" + companyId + "/chat/threads", owner, json.writeValueAsString(Map.of(
			"threadKind", "AGENT_DM", "primaryAgentId", agentA, "reuseExisting", true)), 201);
		postJson("/api/companies/" + companyId + "/chat/threads/" + dmA.get("id").asString() + "/messages",
			owner, "{\"body\":\"Check my recent Gmail messages\"}", 201);
		JsonNode msgsA = waitForMessages(owner, companyId, dmA.get("id").asString(), 2);
		assertTrue(msgsA.get(1).get("bodyText").asString().contains("alice@gmail.com"));

		JsonNode tracesA = getJson("/api/companies/" + companyId + "/chat/threads/" + dmA.get("id").asString() + "/traces", owner, 200);
		assertEquals(1, tracesA.size());
		assertEquals("GMAIL_READONLY", tracesA.get(0).get("toolCallsSummary").get(0).get("toolKind").asString());
		assertTrue(tracesA.get(0).get("toolCallsSummary").get(0).get("allowed").asBoolean());

		// AgentB in the SAME company Test1 has NO grant and MUST be blocked in memory with zero Gmail API calls
		int callsBefore = gmailMessageFetchCount.get();
		var dmB = postJson("/api/companies/" + companyId + "/chat/threads", owner, json.writeValueAsString(Map.of(
			"threadKind", "AGENT_DM", "primaryAgentId", agentB, "reuseExisting", true)), 201);
		postJson("/api/companies/" + companyId + "/chat/threads/" + dmB.get("id").asString() + "/messages",
			owner, "{\"body\":\"Check my recent Gmail messages\"}", 201);
		JsonNode msgsB = waitForMessages(owner, companyId, dmB.get("id").asString(), 2);
		assertFalse(msgsB.get(1).get("bodyText").asString().contains("alice@gmail.com"));
		assertEquals(callsBefore, gmailMessageFetchCount.get());

		var mintedA = toolGrants.mintRunCapabilities(UUID.randomUUID(), UUID.fromString(agentA)).orElseThrow();
		var mintedB = toolGrants.mintRunCapabilities(UUID.randomUUID(), UUID.fromString(agentB)).orElseThrow();
		UUID companyUuid = UUID.fromString(companyId);
		UUID connUuid = UUID.fromString(connId);
		UUID agentAUuid = UUID.fromString(agentA);
		UUID agentBUuid = UUID.fromString(agentB);
		UUID ownerUuid = capabilityTokens.verify(mintedA.capabilityToken(), ToolCapabilityFlag.GMAIL_READ_METADATA,
			connUuid, getOwnerUuid(owner), companyUuid, agentAUuid).ownerUserId();

		// Direct proof: AgentB token attempting to read AgentA's connection is rejected in memory (403 TOOL_ACCESS_DENIED)
		ApiException deniedB = assertThrows(ApiException.class, () -> gmailRead.searchRecent(
			mintedB.capabilityToken(), connUuid, ownerUuid, companyUuid, agentBUuid, "invoice", 5));
		assertEquals(HttpStatus.FORBIDDEN, deniedB.status());
		assertEquals("TOOL_ACCESS_DENIED", deniedB.code());
		assertEquals(callsBefore, gmailMessageFetchCount.get());

		// Revoking AgentA's grant immediately invalidates AgentA's previously minted token in memory
		mvc.perform(delete("/api/companies/" + companyId + "/agents/" + agentA + "/tool-grants/" + grantId)
				.header("Authorization", owner))
			.andExpect(status().isNoContent());
		ApiException revokedA = assertThrows(ApiException.class, () -> gmailRead.searchRecent(
			mintedA.capabilityToken(), connUuid, ownerUuid, companyUuid, agentAUuid, "invoice", 5));
		assertEquals(HttpStatus.FORBIDDEN, revokedA.status());
		assertEquals("TOOL_ACCESS_DENIED", revokedA.code());
	}

	@Test
	void stopsRunningAndQueuedChatRunsDurablyAndPassesReplyContext() throws Exception {
		String owner = bearer();
		String stranger = bearer();
		String companyId = createCompany(owner, "TestCancel");

		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"SERVER_API_KEY","label":"OpenAI Key","secretValue":"sk-test-openai-cancel","isDefault":true}
			""", 201);

		String researcherId = createAgent(owner, companyId, "Researcher", "Lead Researcher");

		var channel = postJson("/api/companies/" + companyId + "/chat/threads", owner, json.writeValueAsString(Map.of(
			"threadKind", "COMPANY_CHANNEL",
			"title", "Cancel Room",
			"participantAgentIds", List.of(researcherId))), 201);
		String channelId = channel.get("id").asString();

		// 1. Verify replyToMessageId context is passed to the replying agent
		var firstTurn = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@researcher Original schedule: Tuesday\"}", 201);
		String originalMsgId = firstTurn.get("userMessage").get("id").asString();
		waitForMessages(owner, companyId, channelId, 2);

		postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, json.writeValueAsString(Map.of(
				"body", "@researcher Move it to Thursday",
				"replyToMessageId", originalMsgId)), 201);
		JsonNode replyMsgs = waitForMessages(owner, companyId, channelId, 4);
		assertTrue(replyMsgs.get(3).get("bodyText").asString().contains("Confirmed reply context: moving Tuesday to Thursday."));

		// 2. Start a slow running run + enqueue a queued run behind it, then stop both (cancelQueued = true)
		slowRunStartedLatch = new java.util.concurrent.CountDownLatch(1);
		var slowPost = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@researcher SLOW_CANCEL_TEST\"}", 201);
		String slowRunId = slowPost.get("triggeredRuns").get(0).get("runId").asString();
		assertTrue(slowRunStartedLatch.await(10, java.util.concurrent.TimeUnit.SECONDS));

		var queuedPost = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@researcher Queued follow-up to cancel\"}", 201);
		String queuedRunId = queuedPost.get("triggeredRuns").get(0).get("runId").asString();

		// Cross-company isolation on cancel endpoint
		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + channelId + "/cancel")
				.header(HttpHeaders.AUTHORIZATION, stranger))
			.andExpect(status().isNotFound());

		// Cancel both active and queued runs in thread
		JsonNode cancelResp = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/cancel",
			owner, "{}", 200);
		assertTrue(cancelResp.get("cancelQueued").asBoolean());
		assertEquals(1, cancelResp.get("stoppingRuns").size());
		assertEquals(slowRunId, cancelResp.get("stoppingRuns").get(0).get("runId").asString());
		assertTrue(cancelResp.get("stoppingRuns").get(0).get("cancelRequested").asBoolean());
		assertEquals(1, cancelResp.get("cancelledRuns").size());
		assertEquals(queuedRunId, cancelResp.get("cancelledRuns").get(0).get("runId").asString());
		assertEquals("CANCELLED", cancelResp.get("cancelledRuns").get(0).get("status").asString());
		assertEquals(0, cancelResp.get("remainingQueuedRuns").size());
		assertEquals("SYSTEM", cancelResp.get("systemMessage").get("senderKind").asString());

		// Wait for running run to reach durable CANCELLED status quickly
		waitForRunStatus(owner, companyId, channelId, slowRunId, "CANCELLED");
		JsonNode queuedLog = getJson("/api/companies/" + companyId + "/runs/" + queuedRunId + "/log", owner, 200);
		assertTrue(queuedLog.get("storageAvailable").asBoolean());
		JsonNode slowLog = getJson("/api/companies/" + companyId + "/runs/" + slowRunId + "/log", owner, 200);
		assertTrue(slowLog.get("storageAvailable").asBoolean());

		// 3. Stop only the active running run (cancelQueued = false) and verify queued work still runs next
		slowRunStartedLatch = new java.util.concurrent.CountDownLatch(1);
		var slowPost2 = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@researcher SLOW_CANCEL_TEST\"}", 201);
		String slowRun2 = slowPost2.get("triggeredRuns").get(0).get("runId").asString();
		assertTrue(slowRunStartedLatch.await(10, java.util.concurrent.TimeUnit.SECONDS));

		var keptQueuedPost = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@researcher RUN_NORMAL_NOW Queued work should survive\"}", 201);
		String keptQueuedRunId = keptQueuedPost.get("triggeredRuns").get(0).get("runId").asString();

		JsonNode partialCancel = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/cancel",
			owner, "{\"cancelQueued\":false}", 200);
		assertFalse(partialCancel.get("cancelQueued").asBoolean());
		assertEquals(1, partialCancel.get("stoppingRuns").size());
		assertEquals(slowRun2, partialCancel.get("stoppingRuns").get(0).get("runId").asString());
		assertEquals(0, partialCancel.get("cancelledRuns").size());
		assertEquals(1, partialCancel.get("remainingQueuedRuns").size());
		assertEquals(keptQueuedRunId, partialCancel.get("remainingQueuedRuns").get(0).get("runId").asString());
		assertTrue(partialCancel.get("systemMessage").get("bodyText").asString().contains("queued run remains"));

		waitForRunStatus(owner, companyId, channelId, slowRun2, "CANCELLED");
		waitForRunStatus(owner, companyId, channelId, keptQueuedRunId, "SUCCEEDED");

		// 4. Per-run cancel endpoint (POST /api/companies/{companyId}/runs/{runId}/cancel) works for both queued & running chat runs
		var dmCancel = postJson("/api/companies/" + companyId + "/chat/threads", owner, json.writeValueAsString(Map.of(
			"threadKind", "AGENT_DM", "primaryAgentId", researcherId, "reuseExisting", true)), 201);
		String dmCancelId = dmCancel.get("id").asString();

		slowRunStartedLatch = new java.util.concurrent.CountDownLatch(1);
		var slowPost3 = postJson("/api/companies/" + companyId + "/chat/threads/" + dmCancelId + "/messages",
			owner, "{\"body\":\"SLOW_CANCEL_TEST\"}", 201);
		String slowRun3 = slowPost3.get("triggeredRuns").get(0).get("runId").asString();
		assertTrue(slowRunStartedLatch.await(10, java.util.concurrent.TimeUnit.SECONDS));

		var queuedPost3 = postJson("/api/companies/" + companyId + "/chat/threads/" + dmCancelId + "/messages",
			owner, "{\"body\":\"Per-run queued cancel\"}", 201);
		String queuedRun3 = queuedPost3.get("triggeredRuns").get(0).get("runId").asString();

		JsonNode cancelledQueuedSingle = postJson("/api/companies/" + companyId + "/runs/" + queuedRun3 + "/cancel",
			owner, "{}", 200);
		assertEquals("CANCELLED", cancelledQueuedSingle.get("status").asString());
		assertTrue(cancelledQueuedSingle.get("cancelRequested").asBoolean());
		assertTrue(getJson("/api/companies/" + companyId + "/runs/" + queuedRun3 + "/log", owner, 200)
			.get("storageAvailable").asBoolean());

		JsonNode stoppingSingle = postJson("/api/companies/" + companyId + "/runs/" + slowRun3 + "/cancel",
			owner, "{}", 200);
		assertEquals("RUNNING", stoppingSingle.get("status").asString());
		assertTrue(stoppingSingle.get("cancelRequested").asBoolean());
		waitForRunStatus(owner, companyId, dmCancelId, slowRun3, "CANCELLED");
	}

	@Test
	void supportsReplyThreadsPaginationAndPersistedRichContentParts() throws Exception {
		String owner = bearer();
		String companyId = createCompany(owner, "TestThreadsAndParts");
		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"SERVER_API_KEY","label":"OpenAI Key","secretValue":"sk-test-openai-rich","isDefault":true}
			""", 201);

		String alphaId = createAgent(owner, companyId, "Alpha", "Analyst");
		String betaId = createAgent(owner, companyId, "Beta", "Designer");

		var channel = postJson("/api/companies/" + companyId + "/chat/threads", owner, json.writeValueAsString(Map.of(
			"threadKind", "COMPANY_CHANNEL",
			"title", "Analytics Room",
			"participantAgentIds", List.of(alphaId, betaId))), 201);
		String channelId = channel.get("id").asString();

		// 1. Multi-agent prompt creates 2 direct replies sharing replyToMessageId = rootMsgId
		var rootPost = postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, "{\"body\":\"@alpha @beta NO_HANDOFF_REPLY compare options\"}", 201);
		String rootMsgId = rootPost.get("userMessage").get("id").asString();

		JsonNode afterMulti = waitForMessages(owner, companyId, channelId, 3);
		assertEquals(2, afterMulti.get(0).get("replyCount").asInt());
		assertEquals(rootMsgId, afterMulti.get(1).get("replyToMessageId").asString());
		assertEquals(rootMsgId, afterMulti.get(2).get("replyToMessageId").asString());

		// 2. Reply targeting another reply (Beta's reply)
		String betaReplyId = afterMulti.get(2).get("id").asString();
		postJson("/api/companies/" + companyId + "/chat/threads/" + channelId + "/messages",
			owner, json.writeValueAsString(Map.of(
				"body", "@alpha RICH_PARTS_TEST",
				"replyToMessageId", betaReplyId)), 201);

		JsonNode allMsgs = waitForMessages(owner, companyId, channelId, 5);
		JsonNode followUpHuman = allMsgs.get(3);
		JsonNode richAgentReply = allMsgs.get(4);
		assertEquals(betaReplyId, followUpHuman.get("replyToMessageId").asString());
		assertEquals(followUpHuman.get("id").asString(), richAgentReply.get("replyToMessageId").asString());

		// Verify rich contentParts persisted with server-bound provenance and clean bodyText fallback
		assertEquals(3, richAgentReply.get("contentParts").size());
		assertEquals("text", richAgentReply.get("contentParts").get(0).get("type").asString());
		assertEquals("chart", richAgentReply.get("contentParts").get(1).get("type").asString());
		assertEquals("rev-1", richAgentReply.get("contentParts").get(1).get("id").asString());
		assertEquals("text", richAgentReply.get("contentParts").get(2).get("type").asString());
		assertEquals(richAgentReply.get("runId").asString(),
			richAgentReply.get("contentParts").get(1).get("provenance").get("runId").asString());
		assertTrue(richAgentReply.get("bodyText").asString().contains("Revenue overview below:"));
		assertFalse(richAgentReply.get("bodyText").asString().contains("shiftwork-part"));

		// 3. Direct-replies endpoint & pagination (beforeSeq + aroundMessageId)
		JsonNode repliesResp = getJson("/api/companies/" + companyId + "/chat/threads/" + channelId
			+ "/messages/" + rootMsgId + "/replies", owner, 200);
		assertEquals(rootMsgId, repliesResp.get("parent").get("id").asString());
		assertEquals(2, repliesResp.get("totalReplies").asInt());
		assertEquals(2, repliesResp.get("replies").size());
		assertFalse(repliesResp.get("hasMore").asBoolean());

		JsonNode beforePage = getJson("/api/companies/" + companyId + "/chat/threads/" + channelId
			+ "/messages?beforeSeq=4&limit=2", owner, 200);
		assertEquals(2, beforePage.size());
		assertEquals(2L, beforePage.get(0).get("seq").asLong());
		assertEquals(3L, beforePage.get(1).get("seq").asLong());

		JsonNode anchored = getJson("/api/companies/" + companyId + "/chat/threads/" + channelId
			+ "/messages?aroundMessageId=" + betaReplyId + "&limit=3", owner, 200);
		assertEquals(3, anchored.size());
		boolean containsAnchor = false;
		for (JsonNode m : anchored) {
			if (betaReplyId.equals(m.get("id").asString())) containsAnchor = true;
		}
		assertTrue(containsAnchor);
	}

	private void waitForRunStatus(String bearer, String companyId, String threadId, String runId, String expectedStatus)
		throws Exception {
		Instant deadline = Instant.now().plusSeconds(15);
		while (Instant.now().isBefore(deadline)) {
			JsonNode traces = getJson("/api/companies/" + companyId + "/chat/threads/" + threadId + "/traces", bearer, 200);
			for (JsonNode span : traces) {
				if (runId.equals(span.get("runId").asString()) && expectedStatus.equals(span.get("status").asString())) {
					return;
				}
			}
			Thread.sleep(100);
		}
		JsonNode finalTraces = getJson("/api/companies/" + companyId + "/chat/threads/" + threadId + "/traces", bearer, 200);
		fail("Expected run " + runId + " to reach status " + expectedStatus + ", traces=" + finalTraces);
	}

	private UUID getOwnerUuid(String bearer) throws Exception {
		JsonNode me = getJson("/api/me", bearer, 200);
		return UUID.fromString(me.get("id").asString());
	}

	private JsonNode waitForMessages(String bearer, String companyId, String threadId, int expectedCount) throws Exception {
		Instant deadline = Instant.now().plusSeconds(15);
		while (Instant.now().isBefore(deadline)) {
			JsonNode msgs = getJson("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages", bearer, 200);
			if (msgs.size() >= expectedCount) {
				return msgs;
			}
			Thread.sleep(100);
		}
		JsonNode finalMsgs = getJson("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages", bearer, 200);
		fail("Expected at least " + expectedCount + " messages, got " + finalMsgs.size() + ": " + finalMsgs);
		return finalMsgs;
	}

	private String bearer() throws Exception {
		return "Bearer " + tokenIssuer.sign(claims -> claims.subject(UUID.randomUUID().toString()));
	}

	private String createCompany(String bearer, String name) throws Exception {
		return postJson("/api/companies", bearer, json.writeValueAsString(Map.of("name", name)), 201)
			.get("id").asString();
	}

	private String createAgent(String bearer, String companyId, String name, String jobTitle) throws Exception {
		return postJson("/api/companies/" + companyId + "/agents", bearer,
			json.writeValueAsString(Map.of("name", name, "jobTitle", jobTitle)), 201).get("id").asString();
	}

	private JsonNode postJson(String path, String bearer, String body, int expected) throws Exception {
		var resp = mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, bearer)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().is(expected)).andReturn().getResponse();
		return resp.getContentAsString().isBlank() ? json.nullNode() : json.readTree(resp.getContentAsString());
	}

	private JsonNode putJson(String path, String bearer, String body, int expected) throws Exception {
		var resp = mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, bearer)
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().is(expected)).andReturn().getResponse();
		return resp.getContentAsString().isBlank() ? json.nullNode() : json.readTree(resp.getContentAsString());
	}

	private JsonNode getJson(String path, String bearer, int expected) throws Exception {
		var resp = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
			.andExpect(status().is(expected)).andReturn().getResponse();
		return json.readTree(resp.getContentAsString());
	}

	private static String extractQueryParam(String url, String name) {
		int q = url.indexOf('?');
		if (q < 0) return null;
		for (String part : url.substring(q + 1).split("&")) {
			int eq = part.indexOf('=');
			if (eq > 0 && part.substring(0, eq).equals(name)) {
				return java.net.URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
			}
		}
		return null;
	}
}
