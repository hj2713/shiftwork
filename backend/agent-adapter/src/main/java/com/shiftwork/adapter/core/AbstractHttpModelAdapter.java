package com.shiftwork.adapter.core;

import com.shiftwork.adapter.core.AgentRuntimeAdapter.ConnectionVerificationResult;
import com.shiftwork.adapter.core.AgentRuntimeAdapter.RunEvent;
import com.shiftwork.adapter.core.AgentRuntimeAdapter.RunEventSink;
import com.shiftwork.adapter.core.AgentRuntimeAdapter.RunExecutionResult;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.common.util.TimeUtils;
import com.shiftwork.domain.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared HTTP + SSE streaming base class for cloud model adapters (OpenAI, Claude, Gemini, SIWC).
 * Centralizes cancellation tracking, SSE frame buffering, token emission, and error normalization.
 */
public abstract class AbstractHttpModelAdapter implements AgentRuntimeAdapter {

	protected static final int MAX_OUTPUT_CHARS = 240_000;
	protected static final int MAX_SSE_LINE_CHARS = 262_144;

	protected final HttpClient http;
	protected final JsonMapper json;
	protected final ConcurrentHashMap<UUID, Boolean> cancelled = new ConcurrentHashMap<>();
	protected final ConcurrentHashMap<UUID, AutoCloseable> activeStreams = new ConcurrentHashMap<>();

	protected AbstractHttpModelAdapter(HttpClient http, JsonMapper json) {
		this.http = NullSafe.orGet(http, () -> HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build());
		this.json = NullSafe.requireNonNull(json, "json");
	}

	@Override
	public RuntimeCapabilities capabilities(ProviderKind provider, ConnectionAuthKind authKind) {
		return RuntimeCapabilities.forMode(provider, authKind);
	}

	@Override
	public void cancel(UUID runId) {
		if (runId != null) {
			cancelled.put(runId, Boolean.TRUE);
			AutoCloseable stream = activeStreams.remove(runId);
			if (stream != null) {
				try {
					stream.close();
				} catch (Exception ignored) {}
			}
		}
	}

	protected boolean isCancelled(UUID runId) {
		return runId != null && Boolean.TRUE.equals(cancelled.get(runId));
	}

	protected boolean consumePreCancelled(UUID runId) {
		return runId != null && Boolean.TRUE.equals(cancelled.remove(runId));
	}

	protected void clearCancellation(UUID runId) {
		if (runId != null) {
			cancelled.remove(runId);
			activeStreams.remove(runId);
		}
	}

	protected int resolveTimeoutSeconds(int requested) {
		return TimeUtils.clampTimeoutSeconds(requested, 300, 3600);
	}

	protected String combinePrompt(String title, String body) {
		return TextUtils.joinNonBlank("\n\n", title, body);
	}

	protected int flushCompleteLines(UUID runId, RunEventSink sink, StringBuilder buffer, String delta, int sequence) {
		if (TextUtils.isBlank(delta) && NullSafe.orEmpty(delta).isEmpty()) return sequence;
		buffer.append(delta);
		int nl;
		while ((nl = buffer.indexOf("\n")) >= 0) {
			String line = buffer.substring(0, nl + 1);
			buffer.delete(0, nl + 1);
			emitToken(runId, sink, sequence++, line);
		}
		return sequence;
	}

	protected void flushTrailingBuffer(UUID runId, RunEventSink sink, StringBuilder buffer, int sequence) {
		if (sink != null && !buffer.isEmpty()) {
			emitToken(runId, sink, sequence, buffer + "\n");
		}
	}

	protected void emitLines(UUID runId, RunEventSink sink, String text) {
		if (sink == null || TextUtils.isBlank(text)) return;
		int seq = 1;
		for (String part : text.split("\n", -1)) {
			if (!part.isEmpty()) {
				emitToken(runId, sink, seq++, part + "\n");
			}
		}
	}

	protected void emitToken(UUID runId, RunEventSink sink, int seq, String line) {
		if (sink == null) return;
		sink.emit(new RunEvent(runId, seq, "token", json.writeValueAsString(Map.of("text", line)), Instant.now()));
	}

	protected JsonNode parseJsonSafe(String raw) {
		if (TextUtils.isBlank(raw) || "[DONE]".equals(raw.strip())) return null;
		try {
			return json.readTree(raw);
		} catch (RuntimeException ex) {
			return null;
		}
	}

	protected Long positiveLongOrNull(JsonNode node, String field) {
		if (node == null || node.isMissingNode()) return null;
		JsonNode v = node.get(field);
		if (v == null || !v.isNumber()) return null;
		long value = v.asLong(-1L);
		return value >= 0L ? value : null;
	}

	protected static RunExecutionResult cancelledResult() {
		return new RunExecutionResult(RunStatus.CANCELLED, RunFailureKind.CANCELLED, "Run cancelled", null, "Stopped by owner.", null, null);
	}

	protected static RunExecutionResult failedResult(RunFailureKind kind, String message, Long retryAfterSec) {
		return new RunExecutionResult(RunStatus.FAILED, kind, null, null, message, retryAfterSec, null);
	}

	protected static RunExecutionResult succeededResult(
		UUID runId,
		BillingModel billingModel,
		ProviderKind provider,
		String model,
		String summary,
		String outputText,
		Long inputTokens,
		Long cachedTokens,
		Long outputTokens
	) {
		UsageRecord usage = new UsageRecord(runId, 1, runId + ":1", billingModel, provider, model,
			inputTokens, cachedTokens, outputTokens, null);
		return new RunExecutionResult(RunStatus.SUCCEEDED, null, summary, outputText, null, null, usage);
	}

	protected RunExecutionResult mapHttpError(String serviceName, int status, String retryAfterHeader, String body) {
		var normalized = ProviderErrorNormalizer.normalizeHttpError(serviceName, status, retryAfterHeader, body, json);
		return failedResult(normalized.failureKind(), normalized.shortSummary(), normalized.retryAfterSec());
	}

	protected String readBoundedBody(HttpResponse<InputStream> response, int maxBytes) throws IOException {
		return new String(response.body().readNBytes(maxBytes), StandardCharsets.UTF_8);
	}

	@FunctionalInterface
	protected interface SseEventConsumer {
		/**
		 * @return non-null terminal {@link RunExecutionResult} to abort streaming early, or {@code null} to continue.
		 */
		RunExecutionResult onEvent(String eventType, String data);
	}

	protected RunExecutionResult consumeSseStream(
		UUID runId,
		HttpResponse<InputStream> response,
		SseEventConsumer consumer
	) throws IOException {
		if (runId != null && response != null && response.body() != null) {
			activeStreams.put(runId, response.body());
		}
		try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
			String eventType = "";
			StringBuilder dataBuf = new StringBuilder();
			String line;
			while ((line = reader.readLine()) != null) {
				if (isCancelled(runId)) return cancelledResult();
				if (line.length() > MAX_SSE_LINE_CHARS) {
					return failedResult(RunFailureKind.RETRYABLE_TRANSIENT, "Provider stream exceeded frame limit.", null);
				}
				if (line.isEmpty()) {
					String data = dataBuf.toString().trim();
					dataBuf.setLength(0);
					String type = eventType;
					eventType = "";
					if (!data.isEmpty() && !"[DONE]".equals(data)) {
						RunExecutionResult early = consumer.onEvent(type, data);
						if (early != null) return early;
					}
					continue;
				}
				if (line.startsWith("event:")) {
					eventType = line.substring(6).trim();
				} else if (line.startsWith("data:") && dataBuf.length() < MAX_SSE_LINE_CHARS) {
					if (!dataBuf.isEmpty()) dataBuf.append('\n');
					dataBuf.append(line.substring(5).trim());
				}
			}
		} finally {
			if (runId != null) {
				activeStreams.remove(runId);
			}
		}
		return null;
	}

	protected static ConnectionVerificationResult verificationError(ConnectionHealth health, String msg, Long latencyMs, RunFailureKind kind) {
		return new ConnectionVerificationResult(health, msg, java.util.List.of(), latencyMs, kind);
	}
}
