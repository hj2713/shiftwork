package com.shiftwork.adapter;

import com.shiftwork.adapter.api.ApiKeyAdapterDispatcher;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.domain.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ApiKeyAdapterDispatcherTest {
	@Test
	void verifiesAndExecutesOpenAiAnthropicAndGeminiWithApiMeteredUsage() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/models", exchange -> {
			try (exchange) {
				byte[] body = "{\"data\":[{\"id\":\"model-a\"}]}".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.createContext("/v1/responses", exchange -> {
			try (exchange) {
				String sse = "event: response.output_text.delta\n"
					+ "data: {\"type\":\"response.output_text.delta\",\"delta\":\"OpenAI ok\\n\"}\n\n"
					+ "event: response.completed\n"
					+ "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}}\n\n";
				byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.createContext("/v1/messages", exchange -> {
			try (exchange) {
				String sse = "event: message_start\n"
					+ "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":14}}}\n\n"
					+ "event: content_block_delta\n"
					+ "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Claude ok\\n\"}}\n\n"
					+ "event: message_delta\n"
					+ "data: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":6}}\n\n";
				byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.createContext("/v1beta/models", exchange -> {
			try (exchange) {
				String path = exchange.getRequestURI().getPath();
				if (path.endsWith(":streamGenerateContent")) {
					String sse = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Gemini ok\\n\"}]}}],"
						+ "\"usageMetadata\":{\"promptTokenCount\":9,\"candidatesTokenCount\":4}}\n\n";
					byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
					exchange.sendResponseHeaders(200, bytes.length);
					exchange.getResponseBody().write(bytes);
				} else {
					byte[] body = "{\"models\":[{\"name\":\"models/gemini-2.5-flash\"}]}".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(200, body.length);
					exchange.getResponseBody().write(body);
				}
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			ApiKeyAdapterDispatcher adapter = new ApiKeyAdapterDispatcher(base, base, base, JsonMapper.builder().build());

			for (ProviderKind provider : List.of(ProviderKind.OPENAI, ProviderKind.ANTHROPIC, ProviderKind.GEMINI)) {
				var cred = new ProviderConnectionResolver.ResolvedCredential(
					UUID.randomUUID(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
					provider, ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.USER_PERSONAL,
					BillingModel.API_METERED, UUID.randomUUID(), null, null, "sk-test-secret-key", null,
					RuntimeCapabilities.forMode(provider, ConnectionAuthKind.SERVER_API_KEY));

				var verified = adapter.verifyConnection(cred, null);
				assertEquals(ConnectionHealth.HEALTHY, verified.health());
				assertFalse(verified.availableModels().isEmpty());

				List<AgentRuntimeAdapter.RunEvent> events = new ArrayList<>();
				var res = adapter.execute(new AgentRuntimeAdapter.RunRequest(
					UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SW-10",
					"Scheduled Task", "Be concise", "Hello", null, ThinkingEffort.MEDIUM, true, 60, 10, false, List.of(), Map.of()),
					cred, events::add);
				assertEquals(RunStatus.SUCCEEDED, res.terminalStatus());
				assertEquals(BillingModel.API_METERED, res.usage().billingModel());
				assertNull(res.usage().estimatedCostUsd());
				assertNotNull(res.usage().inputTokens());
				assertNotNull(res.usage().outputTokens());
				assertFalse(events.isEmpty());
			}
		} finally {
			server.stop(0);
		}
	}

	@Test
	void cancelImmediatelyAbortsAnthropicAndGeminiAndBoundsOversizedOutput() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
		var anthropicStarted = new java.util.concurrent.CountDownLatch(1);
		var geminiStarted = new java.util.concurrent.CountDownLatch(1);
		var releaseStreams = new java.util.concurrent.CountDownLatch(1);
		server.createContext("/v1/messages", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, 0);
				var out = exchange.getResponseBody();
				out.write(("event: content_block_delta\n"
					+ "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Part 1\\n\"}}\n\n")
					.getBytes(StandardCharsets.UTF_8));
				out.flush();
				anthropicStarted.countDown();
				try { releaseStreams.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
			}
		});
		server.createContext("/v1beta/models", exchange -> {
			try (exchange) {
				String path = exchange.getRequestURI().getPath();
				if (path.contains("huge-model")) {
					String bigChunk = "X".repeat(260_000);
					String sse = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + bigChunk + "\"}]}}],"
						+ "\"usageMetadata\":{\"promptTokenCount\":20,\"cachedContentTokenCount\":5,\"candidatesTokenCount\":12}}\n\n";
					byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
					exchange.sendResponseHeaders(200, bytes.length);
					exchange.getResponseBody().write(bytes);
					return;
				}
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, 0);
				var out = exchange.getResponseBody();
				out.write("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Gemini part\\n\"}]}}]}\n\n"
					.getBytes(StandardCharsets.UTF_8));
				out.flush();
				geminiStarted.countDown();
				try { releaseStreams.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			ApiKeyAdapterDispatcher adapter = new ApiKeyAdapterDispatcher(base, base, base, JsonMapper.builder().build());

			// Anthropic cancellation
			UUID claudeRun = UUID.randomUUID();
			var claudeCred = new ProviderConnectionResolver.ResolvedCredential(
				UUID.randomUUID(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				ProviderKind.ANTHROPIC, ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.USER_PERSONAL,
				BillingModel.API_METERED, UUID.randomUUID(), null, null, "sk-ant-test-key-1234", null,
				RuntimeCapabilities.forMode(ProviderKind.ANTHROPIC, ConnectionAuthKind.SERVER_API_KEY));
			try (var exec = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
				var future = exec.submit(() -> adapter.execute(new AgentRuntimeAdapter.RunRequest(
					claudeRun, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SW-2",
					"Task", "Sys", "Go", null, ThinkingEffort.AUTO, false, 60, 10, false, List.of(), Map.of()),
					claudeCred, null));
				assertTrue(anthropicStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
				Thread.sleep(50);
				adapter.cancel(claudeRun);
				assertEquals(RunStatus.CANCELLED, future.get(2, java.util.concurrent.TimeUnit.SECONDS).terminalStatus());
			}

			// Gemini cancellation
			UUID geminiRun = UUID.randomUUID();
			var geminiCred = new ProviderConnectionResolver.ResolvedCredential(
				UUID.randomUUID(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				ProviderKind.GEMINI, ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.USER_PERSONAL,
				BillingModel.API_METERED, UUID.randomUUID(), null, null, "AIzaTestKey12345678901234567890", null,
				RuntimeCapabilities.forMode(ProviderKind.GEMINI, ConnectionAuthKind.SERVER_API_KEY));
			try (var exec = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
				var future = exec.submit(() -> adapter.execute(new AgentRuntimeAdapter.RunRequest(
					geminiRun, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SW-3",
					"Task", "Sys", "Go", null, ThinkingEffort.AUTO, false, 60, 10, false, List.of(), Map.of()),
					geminiCred, null));
				assertTrue(geminiStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
				Thread.sleep(50);
				adapter.cancel(geminiRun);
				assertEquals(RunStatus.CANCELLED, future.get(2, java.util.concurrent.TimeUnit.SECONDS).terminalStatus());
			}

			// Oversized frame/output fails cleanly without unbounded buffering
			var hugeRes = adapter.execute(new AgentRuntimeAdapter.RunRequest(
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null,
				"Huge", "Sys", "Go", "huge-model", ThinkingEffort.AUTO, false, 60, 10, false, List.of(), Map.of()),
				geminiCred, null);
			assertEquals(RunStatus.SUCCEEDED, hugeRes.terminalStatus());
			assertTrue(hugeRes.outputText().length() <= 240_000);
			assertEquals(5L, hugeRes.usage().cachedInputTokens());
		} finally {
			releaseStreams.countDown();
			server.stop(0);
		}
	}

	@Test
	void cancelImmediatelyAbortsActiveStreamingHttpResponse() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var firstChunkSent = new java.util.concurrent.CountDownLatch(1);
		server.createContext("/v1/responses", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.sendResponseHeaders(200, 0);
				var out = exchange.getResponseBody();
				out.write(("event: response.output_text.delta\n"
					+ "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Streaming line\\n\"}\n\n")
					.getBytes(StandardCharsets.UTF_8));
				out.flush();
				firstChunkSent.countDown();
				try {
					Thread.sleep(10_000);
				} catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			ApiKeyAdapterDispatcher adapter = new ApiKeyAdapterDispatcher(base, base, base, JsonMapper.builder().build());
			UUID runId = UUID.randomUUID();
			var cred = new ProviderConnectionResolver.ResolvedCredential(
				UUID.randomUUID(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.USER_PERSONAL,
				BillingModel.API_METERED, UUID.randomUUID(), null, null, "sk-test-secret-key", null,
				RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY));

			try (var exec = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
				var future = exec.submit(() -> adapter.execute(new AgentRuntimeAdapter.RunRequest(
					runId, UUID.randomUUID(), UUID.randomUUID(), null, null,
					"Chat", "Be concise", "Hello", null, ThinkingEffort.AUTO, false, 60, 10, false, List.of(), Map.of()),
					cred, null));
				assertTrue(firstChunkSent.await(5, java.util.concurrent.TimeUnit.SECONDS));
				Thread.sleep(50);
				adapter.cancel(runId);
				var result = future.get(2, java.util.concurrent.TimeUnit.SECONDS);
				assertEquals(RunStatus.CANCELLED, result.terminalStatus());
				assertEquals(RunFailureKind.CANCELLED, result.failureKind());
			}
		} finally {
			server.stop(0);
		}
	}
}
