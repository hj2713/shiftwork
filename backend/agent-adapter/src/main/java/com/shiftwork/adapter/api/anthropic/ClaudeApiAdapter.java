package com.shiftwork.adapter.api.anthropic;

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
 * Converts Shiftwork requests, system instructions, and SSE streams to/from the Anthropic Claude Messages API.
 */
public final class ClaudeApiAdapter extends AbstractHttpModelAdapter implements ApiKeyModelAdapter {

	private static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
	private static final String DEFAULT_MODEL = "claude-sonnet-4-5";
	private static final String ANTHROPIC_VERSION = "2023-06-01";

	private final String baseUrl;

	public ClaudeApiAdapter(String baseUrl, JsonMapper json) {
		this(null, baseUrl, json);
	}

	public ClaudeApiAdapter(HttpClient http, String baseUrl, JsonMapper json) {
		super(http, json);
		this.baseUrl = HttpUtils.trimTrailingSlashes(baseUrl, DEFAULT_BASE_URL);
	}

	@Override
	public String adapterKey() {
		return "claude-api-key";
	}

	@Override
	public ProviderKind provider() {
		return ProviderKind.ANTHROPIC;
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
				.header("x-api-key", key)
				.header("anthropic-version", ANTHROPIC_VERSION)
				.header("Accept", "application/json")
				.GET().build();
			var response = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
			long latencyMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
			if (response.statusCode() == 401 || response.statusCode() == 403) {
				return verificationError(ConnectionHealth.NEEDS_REAUTH, "API key rejected by Anthropic.", latencyMs, RunFailureKind.AUTH_EXPIRED);
			}
			if (response.statusCode() == 429) {
				return verificationError(ConnectionHealth.RATE_LIMITED, "Anthropic rate limit reached.", latencyMs, RunFailureKind.RATE_LIMITED_WINDOW);
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				return verificationError(ConnectionHealth.UNVERIFIED,
					"Could not verify Anthropic API key (HTTP " + response.statusCode() + ").", latencyMs, RunFailureKind.RETRYABLE_TRANSIENT);
			}
			List<String> models = parseModels(readBoundedBody(response, MAX_OUTPUT_CHARS));
			return new ConnectionVerificationResult(ConnectionHealth.HEALTHY,
				models.isEmpty() ? "API key verified." : "API key verified (" + models.size() + " models available).",
				models, latencyMs, null);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return verificationError(ConnectionHealth.UNVERIFIED, "Verification interrupted.", null, RunFailureKind.CANCELLED);
		} catch (IOException ex) {
			return verificationError(ConnectionHealth.UNVERIFIED, "Could not reach Anthropic to verify API key.", null, RunFailureKind.RETRYABLE_TRANSIENT);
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
			Map<String, Object> body = buildClaudeMessagesPayload(request, model);
			var req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/messages"))
				.timeout(Duration.ofSeconds(resolveTimeoutSeconds(request.timeoutSec())))
				.header("x-api-key", key)
				.header("anthropic-version", ANTHROPIC_VERSION)
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream, application/json")
				.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
				.build();

			var resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
			if (resp.statusCode() != 200) {
				return mapHttpError("Anthropic", resp.statusCode(),
					resp.headers().firstValue("retry-after").orElse(null), readBoundedBody(resp, 4096));
			}
			String ct = resp.headers().firstValue("content-type").orElse("");
			if (ct.contains("text/event-stream")) {
				return consumeSse(request, model, resp, sink);
			}
			JsonNode root = json.readTree(readBoundedBody(resp, MAX_OUTPUT_CHARS));
			String text = extractMessageText(root);
			emitLines(request.runId(), sink, text);
			JsonNode usageNode = root.path("usage");
			return succeededResult(request.runId(), BillingModel.API_METERED, ProviderKind.ANTHROPIC, model,
				"Completed with ANTHROPIC API key", text,
				positiveLongOrNull(usageNode, "input_tokens"), null, positiveLongOrNull(usageNode, "output_tokens"));
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return cancelledResult();
		} catch (IOException ex) {
			return isCancelled(request.runId())
				? cancelledResult()
				: failedResult(RunFailureKind.RETRYABLE_TRANSIENT, "Connection to Anthropic was interrupted.", null);
		} finally {
			clearCancellation(request.runId());
		}
	}

	public Map<String, Object> buildClaudeMessagesPayload(RunRequest request, String model) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("model", model);
		body.put("max_tokens", 4096);
		body.put("stream", true);
		if (!TextUtils.isBlank(request.compiledInstructions())) {
			body.put("system", request.compiledInstructions());
		}
		body.put("messages", List.of(Map.of("role", "user", "content", combinePrompt(request.title(), request.promptBody()))));
		return body;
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
			if ("content_block_delta".equals(type)) {
				String delta = node.path("delta").path("text").asString("");
				if (!delta.isEmpty() && output.length() < MAX_OUTPUT_CHARS) {
					output.append(delta);
					seq.set(flushCompleteLines(request.runId(), sink, lineBuf, delta, seq.get()));
				}
			} else if ("message_start".equals(type)) {
				JsonNode usage = node.path("message").path("usage");
				inputTokens.set(positiveLongOrNull(usage, "input_tokens"));
				cachedTokens.set(positiveLongOrNull(usage, "cache_read_input_tokens"));
			} else if ("message_delta".equals(type)) {
				outputTokens.set(positiveLongOrNull(node.path("usage"), "output_tokens"));
			} else if ("error".equals(type)) {
				return failedResult(RunFailureKind.UNKNOWN, "Anthropic reported an execution error.", null);
			}
			return null;
		});
		if (early != null) return early;
		flushTrailingBuffer(request.runId(), sink, lineBuf, seq.get());
		return succeededResult(request.runId(), BillingModel.API_METERED, ProviderKind.ANTHROPIC, model,
			"Completed with ANTHROPIC API key", TextUtils.truncate(output.toString(), MAX_OUTPUT_CHARS),
			inputTokens.get(), cachedTokens.get(), outputTokens.get());
	}

	private List<String> parseModels(String body) {
		List<String> out = new ArrayList<>();
		JsonNode root = parseJsonSafe(body);
		if (root == null) return List.of();
		for (JsonNode m : root.path("data")) {
			String id = m.path("id").asString("");
			if (!id.isBlank()) out.add(id);
		}
		return List.copyOf(out);
	}

	private static String extractMessageText(JsonNode root) {
		StringBuilder text = new StringBuilder();
		for (JsonNode block : root.path("content")) {
			if ("text".equals(block.path("type").asString(""))) {
				text.append(block.path("text").asString(""));
			}
		}
		return text.toString();
	}
}
