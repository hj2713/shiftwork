package com.shiftwork.adapter.oauth.openai;

import com.shiftwork.adapter.core.AbstractHttpModelAdapter;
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
 * Cloud ChatGPT Sign-In-With-ChatGPT (SIWC) OAuth adapter targeting the OpenAI Responses API.
 */
public final class OpenAiSiwcOAuthAdapter extends AbstractHttpModelAdapter {

	private static final String DEFAULT_MODEL = "gpt-5-codex";

	private final String responsesUrl;
	private final String modelsUrl;

	public OpenAiSiwcOAuthAdapter(String responsesUrl, String modelsUrl, JsonMapper json) {
		this(null, responsesUrl, modelsUrl, json);
	}

	public OpenAiSiwcOAuthAdapter(HttpClient http, String responsesUrl, String modelsUrl, JsonMapper json) {
		super(http, json);
		this.responsesUrl = responsesUrl;
		this.modelsUrl = modelsUrl;
	}

	@Override
	public String adapterKey() {
		return "openai-siwc";
	}

	@Override
	public boolean supports(ProviderKind provider, ConnectionAuthKind authKind) {
		return provider == ProviderKind.OPENAI && authKind == ConnectionAuthKind.CLOUD_SIWC_OAUTH;
	}

	@Override
	public ConnectionVerificationResult verifyConnection(ProviderConnectionResolver.ResolvedCredential credential, String testModel) {
		String token = credential == null ? null : credential.decryptedSecret();
		if (TextUtils.isBlank(token)) {
			return verificationError(ConnectionHealth.NEEDS_REAUTH, "Reconnect ChatGPT to verify this connection.", null, RunFailureKind.AUTH_EXPIRED);
		}
		long started = System.nanoTime();
		try {
			var request = HttpRequest.newBuilder(URI.create(modelsUrl))
				.timeout(Duration.ofSeconds(20))
				.header("Authorization", "Bearer " + token)
				.header("Accept", "application/json")
				.GET().build();
			var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			long latencyMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
			if (response.statusCode() == 401) {
				return verificationError(ConnectionHealth.NEEDS_REAUTH,
					"ChatGPT authorization expired. Reconnect ChatGPT.", latencyMs, RunFailureKind.AUTH_EXPIRED);
			}
			if (response.statusCode() == 403) {
				return verificationError(ConnectionHealth.DISABLED,
					"ChatGPT access is disabled or blocked for this workspace.", latencyMs, RunFailureKind.POLICY_OR_TIER_BLOCKED);
			}
			if (response.statusCode() == 429) {
				return verificationError(ConnectionHealth.RATE_LIMITED,
					"ChatGPT allowance limit reached. Try again later.", latencyMs, RunFailureKind.RATE_LIMITED_WINDOW);
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				return verificationError(ConnectionHealth.UNVERIFIED,
					"Could not verify ChatGPT connection (HTTP " + response.statusCode() + ").", latencyMs, RunFailureKind.RETRYABLE_TRANSIENT);
			}
			List<String> models = parseListModels(response.body());
			return new ConnectionVerificationResult(ConnectionHealth.HEALTHY,
				models.isEmpty() ? "ChatGPT subscription connected." : "ChatGPT subscription connected (" + models.size() + " models available).",
				models, latencyMs, null);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return verificationError(ConnectionHealth.UNVERIFIED, "Verification interrupted.", null, RunFailureKind.CANCELLED);
		} catch (IOException ex) {
			return verificationError(ConnectionHealth.UNVERIFIED, "Could not reach OpenAI to verify this connection.", null, RunFailureKind.RETRYABLE_TRANSIENT);
		}
	}

	@Override
	public RunExecutionResult execute(RunRequest request, ProviderConnectionResolver.ResolvedCredential credential, RunEventSink sink) {
		String token = credential == null ? null : credential.decryptedSecret();
		if (TextUtils.isBlank(token)) {
			return failedResult(RunFailureKind.AUTH_EXPIRED, "ChatGPT sign-in expired. Reconnect ChatGPT.", null);
		}
		if (consumePreCancelled(request.runId())) {
			return cancelledResult();
		}
		String model = TextUtils.defaultIfBlank(request.model(), DEFAULT_MODEL);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("model", model);
		body.put("store", false);
		body.put("stream", true);
		if (!TextUtils.isBlank(request.compiledInstructions())) {
			body.put("instructions", request.compiledInstructions());
		}
		body.put("input", List.of(Map.of("role", "user", "content", combinePrompt(request.title(), request.promptBody()))));
		if (request.thinkingEffort() != null && request.thinkingEffort() != ThinkingEffort.AUTO) {
			body.put("reasoning", Map.of("effort", request.thinkingEffort().name().toLowerCase()));
		}
		HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(responsesUrl))
			.timeout(Duration.ofSeconds(resolveTimeoutSeconds(request.timeoutSec())))
			.header("Authorization", "Bearer " + token)
			.header("Content-Type", "application/json")
			.header("Accept", "text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
			.build();
		try {
			var response = http.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
			int status = response.statusCode();
			if (status != 200) {
				String errorBody = readBoundedBody(response, 4096);
				if (status == 400 && !errorBody.toLowerCase().contains("context")) {
					return failedResult(RunFailureKind.CAPABILITY_UNSUPPORTED, "OpenAI rejected the request (HTTP 400).", null);
				}
				return mapHttpError("ChatGPT", status, response.headers().firstValue("retry-after").orElse(null), errorBody);
			}
			return consumeSse(request, model, response, sink);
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

	private RunExecutionResult consumeSse(RunRequest request, String model, HttpResponse<java.io.InputStream> response,
		RunEventSink sink) throws IOException {
		StringBuilder fullOutput = new StringBuilder();
		StringBuilder lineBuffer = new StringBuilder();
		AtomicInteger sequence = new AtomicInteger(1);
		AtomicReference<Long> inputTokens = new AtomicReference<>();
		AtomicReference<Long> cachedTokens = new AtomicReference<>();
		AtomicReference<Long> outputTokens = new AtomicReference<>();
		AtomicReference<String> resolvedModel = new AtomicReference<>(model);

		RunExecutionResult early = consumeSseStream(request.runId(), response, (eventName, data) -> {
			JsonNode node = parseJsonSafe(data);
			if (node == null) return null;
			String type = !TextUtils.isBlank(eventName) ? eventName : node.path("type").asString("");
			if ("response.output_text.delta".equals(type)) {
				String delta = node.path("delta").asString("");
				if (!delta.isEmpty() && fullOutput.length() < MAX_OUTPUT_CHARS) {
					fullOutput.append(delta);
					sequence.set(flushCompleteLines(request.runId(), sink, lineBuffer, delta, sequence.get()));
				}
			} else if ("response.completed".equals(type)) {
				JsonNode resp = node.path("response");
				String respModel = resp.path("model").asString("");
				if (!respModel.isBlank()) resolvedModel.set(respModel);
				JsonNode usage = resp.path("usage");
				if (usage.isObject()) {
					inputTokens.set(positiveLongOrNull(usage, "input_tokens"));
					cachedTokens.set(positiveLongOrNull(usage.path("input_tokens_details"), "cached_tokens"));
					outputTokens.set(positiveLongOrNull(usage, "output_tokens"));
				}
				if (fullOutput.isEmpty()) extractCompletedText(resp, fullOutput);
			} else if ("response.failed".equals(type) || "error".equals(type)) {
				String msg = node.path("error").path("message").asString(
					node.path("response").path("error").path("message").asString("OpenAI request failed."));
				return failedResult(RunFailureKind.UNKNOWN, TextUtils.truncate(msg, 500), null);
			}
			return null;
		});
		if (early != null) return early;
		flushTrailingBuffer(request.runId(), sink, lineBuffer, sequence.get());
		String output = fullOutput.toString();
		if (output.isBlank()) {
			return failedResult(RunFailureKind.UNKNOWN, "ChatGPT returned an empty response.", null);
		}
		String bounded = TextUtils.truncate(output, MAX_OUTPUT_CHARS);
		return succeededResult(request.runId(), BillingModel.SUBSCRIPTION_ALLOWANCE, ProviderKind.OPENAI,
			resolvedModel.get(), "Completed with ChatGPT subscription", bounded,
			inputTokens.get(), cachedTokens.get(), outputTokens.get());
	}

	private List<String> parseListModels(String body) {
		JsonNode root = parseJsonSafe(body);
		if (root == null) return List.of();
		JsonNode data = root.path("data");
		if (!data.isArray()) return List.of();
		List<String> listOnly = new ArrayList<>();
		List<String> fallback = new ArrayList<>();
		for (JsonNode item : data) {
			String id = item.path("id").asString("");
			if (id.isBlank()) continue;
			if ("list".equals(item.path("visibility").asString(""))) listOnly.add(id);
			else if (!item.has("visibility")) fallback.add(id);
		}
		return !listOnly.isEmpty() ? List.copyOf(listOnly) : List.copyOf(fallback);
	}

	private static void extractCompletedText(JsonNode response, StringBuilder out) {
		for (JsonNode item : response.path("output")) {
			if (!"message".equals(item.path("type").asString(""))) continue;
			for (JsonNode part : item.path("content")) {
				if ("output_text".equals(part.path("type").asString(""))) {
					out.append(part.path("text").asString(""));
				}
			}
		}
	}
}
