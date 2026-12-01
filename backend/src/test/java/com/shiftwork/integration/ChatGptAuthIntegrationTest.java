package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.adapter.cli.CliAdapterRegistry;
import com.shiftwork.adapter.cli.CliAgentAdapter;
import com.shiftwork.adapter.cli.CliExecOutcome;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.cli.CliLoginHandle;
import com.shiftwork.adapter.cli.CliLoginListener;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunnerProtocol;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIf("isDockerAvailable")
@Import({TestcontainersConfiguration.class, ChatGptAuthIntegrationTest.FakeCodexConfig.class})
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.interval-ms=150",
	"shiftwork.runner.reap-interval-ms=200",
	"shiftwork.local-chatgpt.enabled=true",
	"shiftwork.local-cli.enabled=true"
})
@AutoConfigureMockMvc
class ChatGptAuthIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static HttpServer mockOpenAi;

	@Configuration(proxyBeanMethods = false)
	static class FakeCodexConfig {
		@Bean
		@Primary
		CliAdapterRegistry fakeCliAdapterRegistry() {
			CliAgentAdapter fakeCodex = new CliAgentAdapter() {
				@Override public CliKind cliKind() { return CliKind.CODEX; }
				@Override public boolean isCliAvailable() { return true; }
				@Override public boolean isPythonAvailable() { return true; }

				@Override
				public CliLoginHandle startLogin(Path codexHome, CliLoginListener listener) {
					Thread.ofVirtual().start(() -> {
						listener.onDeviceVerificationPrompt("https://auth.openai.com/codex/device", "TEST-56789");
						try {
							Thread.sleep(50);
							Files.writeString(codexHome.resolve("auth.json"), "{\"access_token\":\"fake-local-codex\"}");
							listener.onCompleted(true, null);
						} catch (Exception ex) {
							listener.onCompleted(false, ex.getMessage());
						}
					});
					return () -> {};
				}

				@Override
				public boolean isSignedIn(Path codexHome) {
					return Files.isRegularFile(codexHome.resolve("auth.json"));
				}

				@Override
				public CliExecOutcome execute(Path codexHome, RunnerProtocol.RunPayload payload,
					BooleanSupplier cancelRequested, Consumer<String> lineSink) {
					if (lineSink != null) lineSink.accept("Local ChatGPT worked.\n");
					return CliExecOutcome.ok("Local ChatGPT worked.");
				}
			};

			return new CliAdapterRegistry(java.util.List.of(
				fakeCodex,
				fakeCodeCli(CliKind.CLAUDE, "https://claude.com/cai/oauth/authorize?code=true"),
				fakeCodeCli(CliKind.ANTIGRAVITY, "https://accounts.google.com/o/oauth2/auth?state=agy-test")
			));
		}

		private static CliAgentAdapter fakeCodeCli(CliKind kind, String authUrl) {
			return new CliAgentAdapter() {
				@Override public CliKind cliKind() { return kind; }
				@Override public boolean isCliAvailable() { return true; }
				@Override public boolean isPythonAvailable() { return true; }

				@Override
				public CliLoginHandle startLogin(Path homeDir, CliLoginListener listener) {
					Thread.ofVirtual().start(() -> listener.onAuthorizeUrl(authUrl));
					return new CliLoginHandle() {
						@Override
						public void submitCode(String codeOrUrl) {
							try {
								Files.writeString(homeDir.resolve("ready.flag"), kind.name());
								listener.onCompleted(true, null);
							} catch (Exception ex) {
								listener.onCompleted(false, ex.getMessage());
							}
						}
						@Override public void cancel() {}
					};
				}

				@Override
				public boolean isSignedIn(Path homeDir) {
					return Files.isRegularFile(homeDir.resolve("ready.flag"));
				}

				@Override
				public CliExecOutcome execute(Path homeDir, RunnerProtocol.RunPayload payload,
					BooleanSupplier cancelRequested, Consumer<String> lineSink) {
					String text = "Local " + kind.displayName() + " worked.";
					if (lineSink != null) lineSink.accept(text + "\n");
					return CliExecOutcome.ok(text);
				}
			};
		}
	}

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		AtomicInteger refreshCount = new AtomicInteger();
		mockOpenAi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		mockOpenAi.createContext("/oauth/token", exchange -> {
			try (exchange) {
				String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				int n = refreshCount.incrementAndGet();
				String tokenJson = body.contains("refresh_token")
					? "{\"access_token\":\"siwc_access_refreshed_" + n + "\",\"refresh_token\":\"siwc_refresh_" + n + "\",\"expires_in\":3600}"
					: "{\"access_token\":\"siwc_access_initial\",\"refresh_token\":\"siwc_refresh_0\",\"expires_in\":1}";
				byte[] bytes = tokenJson.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockOpenAi.createContext("/v1/models", exchange -> {
			try (exchange) {
				byte[] bytes = "{\"data\":[{\"id\":\"gpt-5-codex\",\"visibility\":\"list\"}]}".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockOpenAi.createContext("/v1/responses", exchange -> {
			try (exchange) {
				String sse = ""
					+ "event: response.output_text.delta\n"
					+ "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Cloud SIWC completed.\\n\"}\n\n"
					+ "event: response.completed\n"
					+ "data: {\"type\":\"response.completed\",\"response\":{\"model\":\"gpt-5-codex\",\"usage\":{\"input_tokens\":5,\"output_tokens\":4}}}\n\n";
				byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		mockOpenAi.start();
		String base = "http://127.0.0.1:" + mockOpenAi.getAddress().getPort();
		Path tempStorage = Files.createTempDirectory("shiftwork-it-storage-");
		registry.add("shiftwork.storage-dir", () -> tempStorage.toString());
		registry.add("shiftwork.vault-master-key-base64", () -> java.util.Base64.getEncoder().encodeToString(new byte[32]));
		registry.add("SHIFTWORK_AUTH_ISSUER_URI", tokenIssuer::issuer);
		registry.add("shiftwork.openai-siwc.client-id", () -> "oaiapp_test_client");
		registry.add("shiftwork.openai-siwc.authorize-url", () -> base + "/oauth/authorize");
		registry.add("shiftwork.openai-siwc.token-url", () -> base + "/oauth/token");
		registry.add("shiftwork.openai-siwc.responses-url", () -> base + "/v1/responses");
		registry.add("shiftwork.openai-siwc.models-url", () -> base + "/v1/models");
	}

	@AfterAll
	static void stopAll() {
		if (tokenIssuer != null) tokenIssuer.close();
		if (mockOpenAi != null) mockOpenAi.stop(0);
	}

	static boolean isDockerAvailable() {
		return DockerClientFactory.instance().isDockerAvailable();
	}

	private String bearer() throws Exception {
		return "Bearer " + tokenIssuer.sign(claims -> claims.subject(UUID.randomUUID().toString()));
	}

	@Test
	void supportsBothLocalDeviceLoginAndCloudSiwcOAuthThroughExecution() throws Exception {
		String owner = bearer(), stranger = bearer();
		mvc.perform(get("/api/me/connections/capabilities").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.localChatGptLoginAvailable").value(true))
			.andExpect(jsonPath("$.localCodexCliAvailable").value(true))
			.andExpect(jsonPath("$.cloudChatGptOAuthAvailable").value(true));

		// 1. Local browser device-code login -> save -> execute run without any runner app
		var started = json.readTree(mvc.perform(post("/api/me/connections/local-chatgpt/start")
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		String attemptId = started.get("attemptId").asString();
		assertEquals("TEST-56789", started.get("userCode").asString());
		mvc.perform(get("/api/me/connections/local-chatgpt/attempts/" + attemptId)
			.header(HttpHeaders.AUTHORIZATION, stranger)).andExpect(status().isNotFound());

		long deadline = System.currentTimeMillis() + 5000;
		String status = started.get("status").asString();
		while (!"READY".equals(status) && System.currentTimeMillis() < deadline) {
			Thread.sleep(50);
			status = json.readTree(mvc.perform(get("/api/me/connections/local-chatgpt/attempts/" + attemptId)
				.header(HttpHeaders.AUTHORIZATION, owner)).andReturn().getResponse().getContentAsString()).get("status").asString();
		}
		assertEquals("READY", status);

		var localConn = json.readTree(mvc.perform(post("/api/me/connections/local-chatgpt/attempts/" + attemptId + "/complete")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"label\":\"Local ChatGPT\",\"isDefault\":true}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		assertEquals("LOCAL_CHATGPT_SUBSCRIPTION", localConn.get("authKind").asString());
		assertEquals("HEALTHY", localConn.get("health").asString());

		var company = json.readTree(mvc.perform(post("/api/companies").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"ChatGPT Co\"}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		String companyPath = "/api/companies/" + company.get("id").asString();
		var agent = json.readTree(mvc.perform(post(companyPath + "/agents").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Scout\",\"jobTitle\":\"Researcher\"}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		String agentId = agent.get("id").asString();

		var localTestRun = json.readTree(mvc.perform(post(companyPath + "/agents/" + agentId + "/test")
				.header(HttpHeaders.AUTHORIZATION, owner).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		String localRunId = localTestRun.get("id").asString();
		JsonNode finishedLocal = awaitRunCompletion(owner, localRunId);
		assertEquals("SUCCEEDED", finishedLocal.get("status").asString());
		assertEquals("Local ChatGPT worked.", finishedLocal.get("outputText").asString());
		assertEquals("LOCAL_BYO", finishedLocal.get("usage").get("billingModel").asString());

		// 2. Cloud SIWC OAuth PKCE -> callback -> verify (with refresh) -> execute run
		var siwcStart = json.readTree(mvc.perform(post("/api/me/connections/siwc/start")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"companyId\":\"" + company.get("id").asString() + "\",\"label\":\"Cloud ChatGPT\",\"isDefault\":true,\"returnOrigin\":\"http://localhost:5173\"}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		String authUrl = siwcStart.get("authorizeUrl").asString();
		String state = extractQueryParam(authUrl, "state");
		assertNotNull(state);

		var callbackRes = mvc.perform(get("/api/oauth/openai-siwc/callback")
				.param("state", state).param("code", "auth-code-1"))
			.andExpect(status().isFound()).andReturn().getResponse();
		assertEquals("http://localhost:5173/companies/" + company.get("id").asString() + "/settings/connections?siwc=connected",
			callbackRes.getHeader("Location"));

		// Reusing single-use state fails cleanly
		var replayRes = mvc.perform(get("/api/oauth/openai-siwc/callback")
				.param("state", state).param("code", "auth-code-1"))
			.andExpect(status().isFound()).andReturn().getResponse();
		assertTrue(replayRes.getHeader("Location").contains("siwc=error"));

		var myConnections = json.readTree(mvc.perform(get("/api/me/connections").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		String cloudConnId = null;
		for (JsonNode c : myConnections) {
			if ("CLOUD_SIWC_OAUTH".equals(c.get("authKind").asString())) {
				cloudConnId = c.get("id").asString();
			}
		}
		assertNotNull(cloudConnId);

		mvc.perform(post("/api/me/connections/" + cloudConnId + "/verify").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.health").value("HEALTHY"))
			.andExpect(jsonPath("$.availableModels[0]").value("gpt-5-codex"));

		var task = json.readTree(mvc.perform(post(companyPath + "/tasks").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("title", "Cloud SIWC task", "assignedAgentId", agentId))))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		var cloudRun = json.readTree(mvc.perform(post(companyPath + "/tasks/" + task.get("id").asString() + "/start")
				.header(HttpHeaders.AUTHORIZATION, owner).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		JsonNode finishedCloud = awaitRunCompletion(owner, cloudRun.get("id").asString());
		assertEquals("SUCCEEDED", finishedCloud.get("status").asString());
		assertEquals("Cloud SIWC completed.\n", finishedCloud.get("outputText").asString());
		assertEquals("SUBSCRIPTION_ALLOWANCE", finishedCloud.get("usage").get("billingModel").asString());
		assertTrue(finishedCloud.get("usage").get("estimatedCostUsd").isNull());

		// 3. Local Claude & Antigravity CLI subscription flows -> save -> verify -> execute
		verifyLocalCliFlow(owner, companyPath, "claude", "ANTHROPIC", "LOCAL_CLAUDE_SUBSCRIPTION", "Local Claude worked.");
		verifyLocalCliFlow(owner, companyPath, "antigravity", "GEMINI", "LOCAL_ANTIGRAVITY_SUBSCRIPTION", "Local Antigravity worked.");
	}

	private void verifyLocalCliFlow(String owner, String companyPath, String providerKey, String provider,
		String authKind, String expectedOutput) throws Exception {
		var started = json.readTree(mvc.perform(post("/api/me/connections/local-subscriptions/" + providerKey + "/start")
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		String attemptId = started.get("attemptId").asString();
		assertEquals("SIGN_IN_REQUIRED", started.get("status").asString());
		assertTrue(started.get("awaitingCode").asBoolean());

		var submitted = json.readTree(mvc.perform(post("/api/me/connections/local-subscriptions/" + providerKey + "/attempts/" + attemptId + "/code")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"code\":\"test-oauth-code\"}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertEquals("READY", submitted.get("status").asString());

		var saved = json.readTree(mvc.perform(post("/api/me/connections/local-subscriptions/" + providerKey + "/attempts/" + attemptId + "/complete")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"label\":\"My " + providerKey + "\",\"isDefault\":false}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		assertEquals(provider, saved.get("provider").asString());
		assertEquals(authKind, saved.get("authKind").asString());
		String connId = saved.get("id").asString();

		mvc.perform(post("/api/me/connections/" + connId + "/verify").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.health").value("HEALTHY"));

		var agent = json.readTree(mvc.perform(post(companyPath + "/agents").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"name", "Agent " + providerKey,
					"jobTitle", "Specialist",
					"provider", provider,
					"preferredAuthKind", authKind,
					"connectionOverrideId", connId,
					"useResponsibleUserDefault", false))))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		var testRun = json.readTree(mvc.perform(post(companyPath + "/agents/" + agent.get("id").asString() + "/test")
				.header(HttpHeaders.AUTHORIZATION, owner).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		JsonNode finished = awaitRunCompletion(owner, testRun.get("id").asString());
		assertEquals("SUCCEEDED", finished.get("status").asString());
		assertEquals(expectedOutput, finished.get("outputText").asString());
		assertEquals("LOCAL_BYO", finished.get("usage").get("billingModel").asString());
	}

	private JsonNode awaitRunCompletion(String owner, String runId) throws Exception {
		long deadline = System.currentTimeMillis() + 8000;
		JsonNode latest = null;
		while (System.currentTimeMillis() < deadline) {
			latest = json.readTree(mvc.perform(get("/api/runs/" + runId).header(HttpHeaders.AUTHORIZATION, owner))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			String status = latest.get("status").asString();
			if ("SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status)) {
				return latest;
			}
			Thread.sleep(100);
		}
		fail("Timed out waiting for run " + runId + ", last status: " + (latest == null ? "null" : latest.get("status").asString()));
		return latest;
	}

	private static String extractQueryParam(String url, String key) {
		String query = url.substring(url.indexOf('?') + 1);
		for (String pair : query.split("&")) {
			int eq = pair.indexOf('=');
			if (eq > 0 && key.equals(pair.substring(0, eq))) {
				return java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
			}
		}
		return null;
	}
}
