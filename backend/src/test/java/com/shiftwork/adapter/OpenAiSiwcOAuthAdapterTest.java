package com.shiftwork.adapter;

import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.adapter.oauth.openai.OpenAiSiwcOAuthAdapter;
import com.shiftwork.domain.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class OpenAiSiwcOAuthAdapterTest {

	@Test
	void enforcesStoreFalseStreamTrueNoSystemItemAndSubscriptionUsage() throws Exception {
		AtomicReference<String> capturedBody = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/responses", exchange -> {
			try (exchange) {
				capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
				String sse = ""
					+ "event: response.output_text.delta\n"
					+ "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Hello\\n\"}\n\n"
					+ "event: response.output_text.delta\n"
					+ "data: {\"type\":\"response.output_text.delta\",\"delta\":\"world!\"}\n\n"
					+ "event: response.completed\n"
					+ "data: {\"type\":\"response.completed\",\"response\":{\"model\":\"gpt-5-codex\",\"usage\":{\"input_tokens\":12,\"input_tokens_details\":{\"cached_tokens\":4},\"output_tokens\":8}}}\n\n";
				byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.createContext("/v1/models", exchange -> {
			try (exchange) {
				byte[] body = "{\"data\":[{\"id\":\"gpt-5-codex\",\"visibility\":\"list\"},{\"id\":\"internal-only\",\"visibility\":\"hidden\"}]}"
					.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			JsonMapper mapper = JsonMapper.builder().build();
			OpenAiSiwcOAuthAdapter adapter = new OpenAiSiwcOAuthAdapter(base + "/v1/responses", base + "/v1/models", mapper);
			var cred = new ProviderConnectionResolver.ResolvedCredential(
				UUID.randomUUID(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionScope.USER_PERSONAL,
				BillingModel.SUBSCRIPTION_ALLOWANCE, UUID.randomUUID(), null, null, "test-siwc-token", null,
				RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH));

			var verified = adapter.verifyConnection(cred, null);
			assertEquals(ConnectionHealth.HEALTHY, verified.health());
			assertEquals(List.of("gpt-5-codex"), verified.availableModels());

			List<AgentRuntimeAdapter.RunEvent> emitted = new ArrayList<>();
			var result = adapter.execute(new AgentRuntimeAdapter.RunRequest(
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SW-1",
				"Summarize", "You are concise.", "Write two lines.", "gpt-5-codex", ThinkingEffort.MEDIUM,
				false, 60, 10, false, List.of(), Map.of()), cred, emitted::add);

			assertEquals(RunStatus.SUCCEEDED, result.terminalStatus());
			assertEquals("Hello\nworld!", result.outputText());
			assertNotNull(result.usage());
			assertEquals(BillingModel.SUBSCRIPTION_ALLOWANCE, result.usage().billingModel());
			assertNull(result.usage().estimatedCostUsd());
			assertEquals(12L, result.usage().inputTokens());
			assertEquals(4L, result.usage().cachedInputTokens());
			assertEquals(8L, result.usage().outputTokens());
			assertEquals(2, emitted.size());

			var sent = mapper.readTree(capturedBody.get());
			assertFalse(sent.get("store").asBoolean());
			assertTrue(sent.get("stream").asBoolean());
			assertEquals("You are concise.", sent.get("instructions").asString());
			assertEquals("user", sent.get("input").get(0).get("role").asString());
			assertFalse(capturedBody.get().contains("\"role\":\"system\""));
		} finally {
			server.stop(0);
		}
	}

	@Test
	void maps401And403And429ToNormalizedFailureKinds() throws Exception {
		AtomicReference<Integer> status = new AtomicReference<>(401);
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/responses", exchange -> {
			try (exchange) {
				int code = status.get();
				byte[] body = (code == 403 ? "{\"error\":{\"code\":\"disabled_by_admin\"}}" : "{}")
					.getBytes(StandardCharsets.UTF_8);
				if (code == 429) exchange.getResponseHeaders().set("Retry-After", "45");
				exchange.sendResponseHeaders(code, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			OpenAiSiwcOAuthAdapter adapter = new OpenAiSiwcOAuthAdapter(base + "/v1/responses", base + "/v1/models",
				JsonMapper.builder().build());
			var cred = new ProviderConnectionResolver.ResolvedCredential(
				UUID.randomUUID(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionScope.USER_PERSONAL,
				BillingModel.SUBSCRIPTION_ALLOWANCE, UUID.randomUUID(), null, null, "test-siwc-token", null,
				RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH));
			var req = new AgentRuntimeAdapter.RunRequest(
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null,
				"Test", "", "Hi", "gpt-5-codex", ThinkingEffort.AUTO, false, 60, 10, false, List.of(), Map.of());

			assertEquals(RunFailureKind.AUTH_EXPIRED, adapter.execute(req, cred, null).failureKind());
			status.set(403);
			assertEquals(RunFailureKind.POLICY_OR_TIER_BLOCKED, adapter.execute(req, cred, null).failureKind());
			status.set(429);
			var rateLimited = adapter.execute(req, cred, null);
			assertEquals(RunFailureKind.RATE_LIMITED_WINDOW, rateLimited.failureKind());
			assertEquals(45L, rateLimited.retryAfterSec());
		} finally {
			server.stop(0);
		}
	}
}
