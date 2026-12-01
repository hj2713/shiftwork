package com.shiftwork.adapter.api.openai;

import com.shiftwork.adapter.api.ApiKeyModelAdapter;
import com.shiftwork.adapter.core.AbstractHttpModelAdapter;
import com.shiftwork.common.util.HttpUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Converts Shiftwork run requests and events to/from the OpenAI Responses API using server-stored API keys.
 */
public final class OpenAiApiAdapter extends AbstractHttpModelAdapter implements ApiKeyModelAdapter {

	private static final String DEFAULT_BASE_URL = "https://api.openai.com";
	private static final String DEFAULT_MODEL = "gpt-4.1-mini";

	private final String baseUrl;

	public OpenAiApiAdapter(String baseUrl, JsonMapper json) {
		this(null, baseUrl, json);
	}

	public OpenAiApiAdapter(HttpClient http, String baseUrl, JsonMapper json) {
		super(http, json);
		this.baseUrl = HttpUtils.trimTrailingSlashes(baseUrl, DEFAULT_BASE_URL);
	}

	@Override
	public String adapterKey() {
		return "openai-api-key";
	}

	@Override
	public ProviderKind provider() {
		return ProviderKind.OPENAI;
	}

	@Override
	public ConnectionVerificationResult verifyConnection(ProviderConnectionResolver.ResolvedCredential credential, String testModel) {
		String key = credential == null ? null : credential.decryptedSecret();
		if (TextUtils.isBlank(key)) {
			return verificationError(ConnectionHealth.NEEDS_REAUTH, "API key is missing.", null, RunFailureKind.AUTH_EXPIRED);
		}
		long started = System.nanoTime();
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/models"))
				.timeout(Duration.ofSeconds(20))
				.header("Authorization", "Bearer " + key)
				.header("Accept", "application/json")
				.GET().build();
			var response = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
			long latencyMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
			if (response.statusCode() == 401 || response.statusCode() == 403) {
				return verificationError(ConnectionHealth.NEEDS_REAUTH, "API key rejected by OpenAI.", latencyMs, RunFailureKind.AUTH_EXPIRED);
			}
			if (response.statusCode() == 429) {
				return verificationError(ConnectionHealth.RATE_LIMITED, "OpenAI rate limit reached.", latencyMs, RunFailureKind.RATE_LIMITED_WINDOW);
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				return verificationError(ConnectionHealth.UNVERIFIED,
					"Could not verify OpenAI API key (HTTP " + response.statusCode() + ").", latencyMs, RunFailureKind.RETRYABLE_TRANSIENT);
			}
			List<String> models = parseDataModels(readBoundedBody(response, MAX_OUTPUT_CHARS));
			return new ConnectionVerificationResult(ConnectionHealth.HEALTHY,
				models.isEmpty() ? "API key verified." : "API key verified (" + models.size() + " models available).",
				models, latencyMs, null);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return verificationError(ConnectionHealth.UNVERIFIED, "Verification interrupted.", null, RunFailureKind.CANCELLED);
		} catch (IOException ex) {
			return verificationError(ConnectionHealth.UNVERIFIED, "Could not reach OpenAI to verify API key.", null, RunFailureKind.RETRYABLE_TRANSIENT);
		}
	}

	@Override
	public RunExecutionResult execute(RunRequest request, ProviderConnectionResolver.ResolvedCredential credential, RunEventSink sink) {
		String key = credential == null ? null : credential.decryptedSecret();
		if (TextUtils.isBlank(key)) {
			return failedResult(RunFailureKind.AUTH_EXPIRED, "Server API key is missing.", null);
		}
		if (consumePreCancelled(request.runId())) {
			return cancelledResult();
		}
		try {
			String model = TextUtils.defaultIfBlank(request.model(), DEFAULT_MODEL);
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("model", model);
			body.put("store", false);
			body.put("stream", true);
			body.put("max_output_tokens", 4096);
			if (!TextUtils.isBlank(request.compiledInstructions())) {
				body.put("instructions", request.compiledInstructions());
			}
			body.put("input", List.of(Map.of("role", "user", "content", combinePrompt(request.title(), request.promptBody()))));
			if (request.thinkingEffort() != null && request.thinkingEffort() != ThinkingEffort.AUTO) {
				body.put("reasoning", Map.of("effort", request.thinkingEffort().name().toLowerCase()));
			}
			if (request.webSearchEnabled()) {
				body.put("tools", List.of(Map.of("type", "web_search")));
			}

			var req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/responses"))
				.timeout(Duration.ofSeconds(resolveTimeoutSeconds(request.timeoutSec())))
				.header("Authorization", "Bearer " + key)
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream, application/json")
				.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
				.build();

			var resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
			if (resp.statusCode() != 200) {
				return mapHttpError("OpenAI", resp.statusCode(),
					resp.headers().firstValue("retry-after").orElse(null), readBoundedBody(resp, 4096));
			}
			String ct = resp.headers().firstValue("content-type").orElse("");
			if (ct.contains("text/event-stream")) {
				return consumeSse(request, model, resp, sink);
			}
			JsonNode root = json.readTree(readBoundedBody(resp, MAX_OUTPUT_CHARS));
			String text = extractResponseText(root);
			emitLines(request.runId(), sink, text);
			JsonNode usageNode = root.path("usage");
			return succeededResult(request.runId(), BillingModel.API_METERED, ProviderKind.OPENAI, model,
				"Completed with OPENAI API key", text,
				positiveLongOrNull(usageNode, "input_tokens"),
				positiveLongOrNull(usageNode.path("input_tokens_details"), "cached_tokens"),
				positiveLongOrNull(usageNode, "output_tokens"));
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return cancelledResult();
		} catch (IOException ex) {
			return isCancelled(request.runId())
				? cancelledResult()
				: failedResult(RunFailureKind.RETRYABLE_TRANSIENT, "Connection to OpenAI was interrupted.", null);
		} finally {
			clearCancellation(request.runId());
		}
	}

	private RunExecutionResult consumeSse(RunRequest request, String model, HttpResponse<java.io.InputStream> resp,
		RunEventSink sink) throws IOException {
		StringBuilder output = new StringBuilder();
		StringBuilder lineBuf = new StringBuilder();
		AtomicInteger seq = new AtomicInteger(1);
		AtomicReference<Long> inputTokens = new AtomicReference<>();
		AtomicReference<Long> cachedTokens = new AtomicReference<>();
		AtomicReference<Long> outputTokens = new AtomicReference<>();

		RunExecutionResult early = consumeSseStream(request.runId(), resp, (eventType, data) -> {
			JsonNode node = parseJsonSafe(data);
			if (node == null) return null;
			String type = !TextUtils.isBlank(eventType) ? eventType : node.path("type").asString("");
			if ("response.output_text.delta".equals(type)) {
				String delta = node.path("delta").asString("");
				if (!delta.isEmpty() && output.length() < MAX_OUTPUT_CHARS) {
					output.append(delta);
					seq.set(flushCompleteLines(request.runId(), sink, lineBuf, delta, seq.get()));
				}
			} else if ("response.completed".equals(type)) {
				JsonNode r = node.path("response");
				if (output.isEmpty()) output.append(extractResponseText(r));
				JsonNode usage = r.path("usage");
				inputTokens.set(positiveLongOrNull(usage, "input_tokens"));
				cachedTokens.set(positiveLongOrNull(usage.path("input_tokens_details"), "cached_tokens"));
				outputTokens.set(positiveLongOrNull(usage, "output_tokens"));
			} else if ("error".equals(type) || "response.failed".equals(type)) {
				return failedResult(RunFailureKind.UNKNOWN, "OpenAI reported an execution error.", null);
			}
			return null;
		});
		if (early != null) return early;
		flushTrailingBuffer(request.runId(), sink, lineBuf, seq.get());
		return succeededResult(request.runId(), BillingModel.API_METERED, ProviderKind.OPENAI, model,
			"Completed with OPENAI API key", TextUtils.truncate(output.toString(), MAX_OUTPUT_CHARS),
			inputTokens.get(), cachedTokens.get(), outputTokens.get());
	}

	private List<String> parseDataModels(String body) {
		List<String> out = new ArrayList<>();
		JsonNode root = parseJsonSafe(body);
		if (root == null) return List.of();
		for (JsonNode m : root.path("data")) {
			String id = m.path("id").asString("");
			if (!id.isBlank()) out.add(id);
		}
		return List.copyOf(out);
	}

	private static String extractResponseText(JsonNode response) {
		StringBuilder sb = new StringBuilder();
		for (JsonNode item : response.path("output")) {
			for (JsonNode content : item.path("content")) {
				String text = content.path("text").asString("");
				if (!text.isEmpty()) sb.append(text);
			}
		}
		return sb.toString();
	}
}
