package com.shiftwork.run;

import com.shiftwork.api.ApiException;
import com.shiftwork.database.repository.TaskRunRepository.StreamEvent;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.security.OutputRedactor;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

@Service
class RunStreamService {
	private static final int PAGE_SIZE = 64;
	private static final Duration TIMEOUT = Duration.ofMinutes(2);
	private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(10);

	private final RunService runs;
	private final JsonMapper json;
	private final OutputRedactor redactor;
	private final Semaphore slots = new Semaphore(64);
	private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

	RunStreamService(RunService runs, JsonMapper json, OutputRedactor redactor) {
		this.runs = runs;
		this.json = json;
		this.redactor = redactor;
	}

	SseEmitter open(TaskRun run, long cursor) {
		if (!slots.tryAcquire()) throw unavailable();
		var emitter = new SseEmitter(TIMEOUT.toMillis());
		var closed = new AtomicBoolean();
		emitter.onCompletion(() -> closed.set(true));
		emitter.onError(error -> closed.set(true));
		emitter.onTimeout(() -> closed.set(true));
		try {
			workers.execute(() -> consume(run, cursor, emitter, closed));
		} catch (RejectedExecutionException ex) {
			slots.release();
			throw unavailable();
		}
		return emitter;
	}

	private void consume(TaskRun run, long cursor, SseEmitter emitter, AtomicBoolean closed) {
		try {
			var company = run.companyId();
			var id = run.id();
			Instant heartbeat = Instant.now().plus(HEARTBEAT_INTERVAL);
			Instant deadline = Instant.now().plus(TIMEOUT);
			var started = new LinkedHashMap<String, Object>();
			started.put("runId", id);
			started.put("status", run.status());
			if (run.runtimePhase() != null) started.put("runtimePhase", run.runtimePhase().name());
			if (run.acpEngineId() != null) started.put("engineId", run.acpEngineId());
			started.put("timestamp", run.startedAt() == null ? run.createdAt() : run.startedAt());
			send(emitter, "run.started", started, null);
			var lastStatus = run.status();
			var streamRedactor = redactor.newStreamRedactor();
			int lastTokenSeq = 0;
			Long lastTokenCursor = null;
			while (!closed.get() && Instant.now().isBefore(deadline)) {
				// Read terminal state first. Ingestion rejects any event after the terminal commit.
				var status = runs.streamStatus(company, id);
				var page = runs.streamEvents(company, id, cursor, PAGE_SIZE);
				for (var event : page) {
					if (closed.get()) break;
					if ("token".equals(event.eventType())) {
						lastTokenSeq = event.sequence();
						lastTokenCursor = event.cursor();
					}
					sendEvent(run, emitter, event, streamRedactor);
					cursor = event.cursor();
				}
				if (closed.get()) break;
				if (page.size() == PAGE_SIZE) continue;
				if (terminal(status)) {
					String tail = streamRedactor.flush();
					if (!tail.isEmpty()) {
						send(emitter, "run.delta", Map.of("runId", id, "sequence", lastTokenSeq, "text", tail), lastTokenCursor);
					}
					var result = runs.streamResult(company, id);
					var body = json.createObjectNode();
					body.put("runId", id.toString());
					body.put("status", result.status().name());
					body.set("usage", json.valueToTree(result.usage()));
					body.put("outputText", redactor.redact(result.outputText()));
					send(emitter, "run.completed", body, null);
					break;
				}
				if (status != lastStatus) {
					send(emitter, "run.status", Map.of("runId", id, "status", status), null);
					lastStatus = status;
				}
				if (!Instant.now().isBefore(heartbeat)) {
					send(emitter, "run.heartbeat", Map.of("timestamp", Instant.now()), null);
					heartbeat = Instant.now().plus(HEARTBEAT_INTERVAL);
				}
				Thread.sleep(500);
			}
			emitter.complete();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			emitter.complete();
		} catch (IOException | RuntimeException ex) {
			// Close cleanly so the client reconnects from the last durable cursor it received.
			emitter.complete();
		} finally {
			slots.release();
		}
	}

	private void sendEvent(TaskRun run, SseEmitter emitter, StreamEvent event,
		OutputRedactor.StreamRedactor streamRedactor) throws IOException {
		if ("token".equals(event.eventType())) {
			String text = json.readTree(event.payloadJson()).path("text").asString("");
			// Earlier writes could contain arbitrary fragments. Only complete lines are eligible for live output.
			if (text.endsWith("\n")) {
				String safe = streamRedactor.process(text);
				if (!safe.isEmpty()) {
					send(emitter, "run.delta", Map.of("runId", run.id(), "sequence", event.sequence(),
						"text", safe), event.cursor());
				}
			}
		} else if ("status".equals(event.eventType())) {
			var payload = json.readTree(event.payloadJson());
			var body = new LinkedHashMap<String, Object>();
			body.put("runId", run.id());
			body.put("sequence", event.sequence());
			String statusText = payload.path("status").asString("");
			body.put("status", statusText.isBlank() ? run.status().name() : statusText);
			putIfPresent(body, "runtimePhase", payload.path("runtimePhase").asString(""));
			putIfPresent(body, "stepId", payload.path("stepId").asString(""));
			putIfPresent(body, "engineId", payload.path("engineId").asString(""));
			putIfPresent(body, "approvalId", payload.path("approvalId").asString(""));
			String summary = payload.path("summary").asString("");
			if (!summary.isBlank()) body.put("summary", redactor.redact(summary));
			send(emitter, "run.status", body, event.cursor());
		} else if ("tool_call".equals(event.eventType()) || "tool_result".equals(event.eventType())) {
			var payload = json.readTree(event.payloadJson());
			var body = new LinkedHashMap<String, Object>();
			body.put("runId", run.id());
			body.put("sequence", event.sequence());
			body.put("toolName", redactor.redact(payload.path("toolName").asString("Tool")));
			body.put("summary", redactor.redact(payload.path("summary").asString("")));
			putIfPresent(body, "stepId", payload.path("stepId").asString(""));
			putIfPresent(body, "category", payload.path("category").asString(""));
			String stepStatus = payload.path("stepStatus").asString("");
			if (stepStatus.isBlank() && "tool_result".equals(event.eventType())) {
				stepStatus = "COMPLETED";
			}
			putIfPresent(body, "stepStatus", stepStatus);
			putIfPresent(body, "spillId", payload.path("spillId").asString(""));
			if (payload.hasNonNull("spillByteSize") && payload.path("spillByteSize").isNumber()) {
				body.put("spillByteSize", payload.path("spillByteSize").asLong());
			}
			if (payload.hasNonNull("spillLineCount") && payload.path("spillLineCount").isNumber()) {
				body.put("spillLineCount", payload.path("spillLineCount").asInt());
			}
			putIfPresent(body, "streamKind", payload.path("streamKind").asString(""));
			String preview = payload.path("preview").asString("");
			if (!preview.isBlank()) body.put("preview", redactor.redact(preview));
			send(emitter, "run.tool_call", body, event.cursor());
		}
	}

	private static void putIfPresent(Map<String, Object> target, String key, String value) {
		if (value != null && !value.isBlank()) {
			target.put(key, value);
		}
	}

	private static void send(SseEmitter emitter, String name, Object body, Long cursor) throws IOException {
		var event = SseEmitter.event().name(name).data(body, MediaType.APPLICATION_JSON);
		if (cursor != null) event.id(Long.toString(cursor));
		emitter.send(event);
	}

	private static boolean terminal(RunStatus status) {
		return switch (status) {
			case SUCCEEDED, FAILED, CANCELLED, TIMED_OUT -> true;
			default -> false;
		};
	}

	private static ApiException unavailable() {
		return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "RUN_STREAM_BUSY", "Run stream capacity is temporarily unavailable");
	}

	@PreDestroy
	void stop() {
		workers.shutdownNow();
	}
}
