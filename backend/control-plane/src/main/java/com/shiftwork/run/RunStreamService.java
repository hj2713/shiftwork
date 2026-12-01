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
			send(emitter, "run.started", Map.of("runId", id, "status", run.status(),
				"timestamp", run.startedAt() == null ? run.createdAt() : run.startedAt()), null);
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
		} else if ("tool_call".equals(event.eventType())) {
			var payload = json.readTree(event.payloadJson());
			send(emitter, "run.tool_call", Map.of("runId", run.id(), "sequence", event.sequence(),
				"toolName", redactor.redact(payload.path("toolName").asString("Tool")),
				"summary", redactor.redact(payload.path("summary").asString(""))), event.cursor());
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
