package com.shiftwork.adapter.api.gemini;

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
 * Converts Shiftwork run requests and SSE streams to/from the Google Gemini REST API using server-stored API keys.
 */
public final class GeminiApiAdapter extends AbstractHttpModelAdapter implements ApiKeyModelAdapter {

	private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";
	private static final String DEFAULT_MODEL = "gemini-2.5-flash";

	private final String baseUrl;

	public GeminiApiAdapter(String baseUrl, JsonMapper json) {
		this(null, baseUrl, json);
	}

	public GeminiApiAdapter(HttpClient http, String baseUrl, JsonMapper json) {
		super(http, json);
		this.baseUrl = HttpUtils.trimTrailingSlashes(baseUrl, DEFAULT_BASE_URL);
	}

	@Override
	public String adapterKey() {
		return "gemini-api-key";
	}

	@Override
	public ProviderKind provider() {
		return ProviderKind.GEMINI;
	}

	@Override
	public ConnectionVerificationResult verifyConnection(ProviderConnectionResolver.ResolvedCredential credential, String testModel) {
		String key = credential == null ? null : credential.decryptedSecret();
		if (TextUtils.isBlank(key)) {
			return verificationError(ConnectionHealth.NEEDS_REAUTH, "API key is missing.", null, RunFailureKind.AUTH_EXPIRED);
		}
		long started = System.nanoTime();
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1beta/models"))
				.timeout(Duration.ofSeconds(20))
				.header("x-goog-api-key", key)
				.header("Accept", "application/json")
				.GET().build();
			var response = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
			long latencyMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
			if (response.statusCode() == 401 || response.statusCode() == 403) {
				return verificationError(ConnectionHealth.NEEDS_REAUTH, "API key rejected by Gemini.", latencyMs, RunFailureKind.AUTH_EXPIRED);
			}
			if (response.statusCode() == 429) {
				return verificationError(ConnectionHealth.RATE_LIMITED, "Gemini rate limit reached.", latencyMs, RunFailureKind.RATE_LIMITED_WINDOW);
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				return verificationError(ConnectionHealth.UNVERIFIED,
					"Could not verify Gemini API key (HTTP " + response.statusCode() + ").", latencyMs, RunFailureKind.RETRYABLE_TRANSIENT);
			}
			List<String> models = parseModels(readBoundedBody(response, MAX_OUTPUT_CHARS));
			return new ConnectionVerificationResult(ConnectionHealth.HEALTHY,
				models.isEmpty() ? "API key verified." : "API key verified (" + models.size() + " models available).",
				models, latencyMs, null);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return verificationError(ConnectionHealth.UNVERIFIED, "Verification interrupted.", null, RunFailureKind.CANCELLED);
		} catch (IOException ex) {
			return verificationError(ConnectionHealth.UNVERIFIED, "Could not reach Gemini to verify API key.", null, RunFailureKind.RETRYABLE_TRANSIENT);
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
			if (!TextUtils.isBlank(request.compiledInstructions())) {
				body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", request.compiledInstructions()))));
			}
			body.put("contents", List.of(Map.of("role", "user",
				"parts", List.of(Map.of("text", combinePrompt(request.title(), request.promptBody()))))));
			body.put("generationConfig", Map.of("maxOutputTokens", 4096));

			var req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1beta/models/" + model + ":streamGenerateContent?alt=sse"))
				.timeout(Duration.ofSeconds(resolveTimeoutSeconds(request.timeoutSec())))
				.header("x-goog-api-key", key)
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream, application/json")
				.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
				.build();

			var resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
			if (resp.statusCode() != 200) {
				return mapHttpError("Gemini", resp.statusCode(),
					resp.headers().firstValue("retry-after").orElse(null), readBoundedBody(resp, 4096));
			}
			String ct = resp.headers().firstValue("content-type").orElse("");
			if (ct.contains("text/event-stream")) {
				return consumeSse(request, model, resp, sink);
			}
			JsonNode root = json.readTree(readBoundedBody(resp, MAX_OUTPUT_CHARS));
			String text = extractGeminiText(root);
			emitLines(request.runId(), sink, text);
			JsonNode meta = root.path("usageMetadata");
			return succeededResult(request.runId(), BillingModel.API_METERED, ProviderKind.GEMINI, model,
				"Completed with GEMINI API key", text,
				positiveLongOrNull(meta, "promptTokenCount"), null, positiveLongOrNull(meta, "candidatesTokenCount"));
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return cancelledResult();
		} catch (IOException ex) {
			return isCancelled(request.runId())
				? cancelledResult()
				: failedResult(RunFailureKind.RETRYABLE_TRANSIENT, "Connection to Gemini was interrupted.", null);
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
			String blockReason = node.path("promptFeedback").path("blockReason").asString("");
			if (!blockReason.isBlank()) {
				return failedResult(RunFailureKind.CONTENT_FILTERED, "Gemini blocked the request (" + blockReason + ").", null);
			}
			String chunk = extractGeminiText(node);
			if (!chunk.isEmpty() && output.length() < MAX_OUTPUT_CHARS) {
				output.append(chunk);
				seq.set(flushCompleteLines(request.runId(), sink, lineBuf, chunk, seq.get()));
			}
			JsonNode meta = node.path("usageMetadata");
			if (!meta.isMissingNode()) {
				Long in = positiveLongOrNull(meta, "promptTokenCount");
				Long cached = positiveLongOrNull(meta, "cachedContentTokenCount");
				Long out = positiveLongOrNull(meta, "candidatesTokenCount");
				if (in != null) inputTokens.set(in);
				if (cached != null) cachedTokens.set(cached);
				if (out != null) outputTokens.set(out);
			}
			return null;
		});
		if (early != null) return early;
		flushTrailingBuffer(request.runId(), sink, lineBuf, seq.get());
		return succeededResult(request.runId(), BillingModel.API_METERED, ProviderKind.GEMINI, model,
			"Completed with GEMINI API key", TextUtils.truncate(output.toString(), MAX_OUTPUT_CHARS),
			inputTokens.get(), cachedTokens.get(), outputTokens.get());
	}

	private List<String> parseModels(String body) {
		List<String> out = new ArrayList<>();
		JsonNode root = parseJsonSafe(body);
		if (root == null) return List.of();
		for (JsonNode m : root.path("models")) {
			String name = m.path("name").asString("");
			if (!name.isBlank()) out.add(name.replaceFirst("^models/", ""));
		}
		return List.copyOf(out);
	}

	private static String extractGeminiText(JsonNode root) {
		StringBuilder sb = new StringBuilder();
		for (JsonNode cand : root.path("candidates")) {
			for (JsonNode part : cand.path("content").path("parts")) {
				String t = part.path("text").asString("");
				if (!t.isEmpty()) sb.append(t);
			}
		}
		return sb.toString();
	}
}
