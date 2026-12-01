package com.shiftwork.chat;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.ChatModels.AgentTraceSpan;
import com.shiftwork.domain.ChatModels.ChatContentPart;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.domain.RunStatus;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class ChatStreamService {
	private static final Duration STREAM_TIMEOUT = Duration.ofMinutes(2);
	private static final long HEARTBEAT_SECONDS = 10L;

	private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<Subscription>> subscribers = new ConcurrentHashMap<>();
	private final Semaphore slots = new Semaphore(128);
	private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(
		Thread.ofVirtual().name("chat-sse-heartbeat-", 0).factory());

	public ChatStreamService() {
		heartbeats.scheduleAtFixedRate(this::sendHeartbeats, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
	}

	private static final class Subscription {
		final SseEmitter emitter;
		volatile boolean closed;

		Subscription(SseEmitter emitter) {
			this.emitter = emitter;
		}
	}

	public record StreamedRunPart(
		UUID runId,
		UUID agentId,
		String agentName,
		String partId,
		int order,
		String state,
		ChatContentPart part
	) {}

	public SseEmitter open(UUID threadId, List<ChatMessage> replayMessages) {
		return open(threadId, replayMessages, List.of(), Map.of());
	}

	public SseEmitter open(UUID threadId, List<ChatMessage> replayMessages, List<AgentTraceSpan> activeRuns) {
		return open(threadId, replayMessages, activeRuns, Map.of());
	}

	public SseEmitter open(UUID threadId, List<ChatMessage> replayMessages, List<AgentTraceSpan> activeRuns,
		Map<UUID, List<StreamedRunPart>> activeRunParts) {
		if (!slots.tryAcquire()) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CHAT_STREAM_BUSY",
				"Chat stream capacity is temporarily unavailable");
		}
		var emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
		var sub = new Subscription(emitter);
		var list = subscribers.computeIfAbsent(threadId, ignored -> new CopyOnWriteArrayList<>());
		list.add(sub);

		Runnable cleanup = () -> {
			if (!sub.closed) {
				sub.closed = true;
				list.remove(sub);
				if (list.isEmpty()) subscribers.remove(threadId, list);
				slots.release();
			}
		};
		emitter.onCompletion(cleanup);
		emitter.onError(ignored -> cleanup.run());
		emitter.onTimeout(() -> {
			cleanup.run();
			emitter.complete();
		});

		try {
			for (ChatMessage msg : replayMessages) {
				sendRaw(sub, "chat.message", Map.of("message", msg), Long.toString(msg.seq()));
			}
			for (AgentTraceSpan active : activeRuns) {
				Instant ts = active.startedAt() != null ? active.startedAt() : Instant.now();
				sendRaw(sub, "chat.run.started", runStatusPayload(
					active.runId(), active.parentRunId(), active.traceId(),
					active.agentId(), active.agentName(), active.hopDepth(),
					active.status(), active.cancelRequested(), ts), null);
				if (active.cancelRequested()) {
					sendRaw(sub, "chat.run.status", runStatusPayload(
						active.runId(), active.parentRunId(), active.traceId(),
						active.agentId(), active.agentName(), active.hopDepth(),
						active.status(), true, Instant.now()), null);
				}
				List<StreamedRunPart> parts = activeRunParts == null ? List.of() : activeRunParts.getOrDefault(active.runId(), List.of());
				for (StreamedRunPart part : parts) {
					sendRaw(sub, "chat.run.part", runPartPayload(part), null);
				}
			}
		} catch (IOException | RuntimeException ex) {
			cleanup.run();
			emitter.complete();
		}
		return emitter;
	}

	public void emitMessage(UUID threadId, ChatMessage message) {
		broadcast(threadId, "chat.message", Map.of("message", message), Long.toString(message.seq()));
	}

	public void emitTaskActivity(UUID threadId, com.shiftwork.domain.TaskModels.TaskActivityEntry activity) {
		if (threadId == null || activity == null) return;
		broadcast(threadId, "task.activity", Map.of("activity", activity), null);
	}

	public void emitTaskClarification(UUID threadId, com.shiftwork.domain.TaskPhase2Models.TaskClarification clarification) {
		if (threadId == null || clarification == null) return;
		broadcast(threadId, "task.clarification", Map.of("clarification", clarification), null);
	}

	public void emitRunStarted(UUID threadId, UUID runId, UUID parentRunId, UUID traceId,
		UUID agentId, String agentName, int hopDepth, RunStatus status) {
		broadcast(threadId, "chat.run.started",
			runStatusPayload(runId, parentRunId, traceId, agentId, agentName, hopDepth, status, false, Instant.now()),
			null);
	}

	public void emitRunStatus(UUID threadId, UUID runId, UUID parentRunId, UUID traceId,
		UUID agentId, String agentName, int hopDepth, RunStatus status, boolean cancelRequested) {
		broadcast(threadId, "chat.run.status",
			runStatusPayload(runId, parentRunId, traceId, agentId, agentName, hopDepth, status, cancelRequested, Instant.now()),
			null);
	}

	private static Map<String, Object> runStatusPayload(UUID runId, UUID parentRunId, UUID traceId,
		UUID agentId, String agentName, int hopDepth, RunStatus status, boolean cancelRequested, Instant timestamp) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("runId", runId);
		body.put("parentRunId", parentRunId);
		body.put("traceId", traceId);
		body.put("agentId", agentId);
		body.put("agentName", agentName);
		body.put("hopDepth", hopDepth);
		body.put("status", status);
		body.put("cancelRequested", cancelRequested);
		body.put("timestamp", timestamp);
		return body;
	}

	public void emitRunToken(UUID threadId, UUID runId, UUID agentId, String agentName, int sequence, String text) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("runId", runId);
		body.put("agentId", agentId);
		body.put("agentName", agentName);
		body.put("sequence", sequence);
		body.put("text", text);
		broadcast(threadId, "chat.run.token", body, null);
	}

	public void emitRunPart(UUID threadId, StreamedRunPart part) {
		broadcast(threadId, "chat.run.part", runPartPayload(part), null);
	}

	private static Map<String, Object> runPartPayload(StreamedRunPart part) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("runId", part.runId());
		body.put("agentId", part.agentId());
		body.put("agentName", part.agentName());
		body.put("messageId", null);
		body.put("partId", part.partId());
		body.put("order", part.order());
		body.put("state", part.state());
		body.put("part", part.part());
		return body;
	}

	public void emitRunTool(UUID threadId, UUID runId, UUID agentId, String agentName, ToolCallTraceSummary tool) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("runId", runId);
		body.put("agentId", agentId);
		body.put("agentName", agentName);
		body.put("toolKind", tool.toolKind());
		body.put("action", tool.action());
		body.put("accountLabel", tool.accountLabel());
		body.put("allowed", tool.allowed());
		body.put("summary", tool.summary());
		broadcast(threadId, "chat.run.tool", body, null);
	}

	public void emitRunCompleted(UUID threadId, UUID runId, UUID agentId, String agentName, RunStatus status,
		ChatMessage message, String failureMessage) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("runId", runId);
		body.put("agentId", agentId);
		body.put("agentName", agentName);
		body.put("status", status);
		body.put("message", message);
		body.put("failureMessage", failureMessage);
		broadcast(threadId, "chat.run.completed", body, null);
	}

	private void sendHeartbeats() {
		Map<String, Object> payload = Map.of("timestamp", Instant.now());
		for (UUID threadId : subscribers.keySet()) {
			broadcast(threadId, "chat.heartbeat", payload, null);
		}
	}

	private void broadcast(UUID threadId, String eventName, Object data, String id) {
		var list = subscribers.get(threadId);
		if (list == null || list.isEmpty()) return;
		for (Subscription sub : list) {
			if (sub.closed) continue;
			try {
				sendRaw(sub, eventName, data, id);
			} catch (IOException | RuntimeException ex) {
				sub.closed = true;
				list.remove(sub);
				slots.release();
				try { sub.emitter.complete(); } catch (RuntimeException ignored) {}
			}
		}
		if (list.isEmpty()) subscribers.remove(threadId, list);
	}

	private static void sendRaw(Subscription sub, String eventName, Object data, String id) throws IOException {
		synchronized (sub.emitter) {
			if (sub.closed) return;
			var event = SseEmitter.event().name(eventName).data(data, MediaType.APPLICATION_JSON);
			if (id != null) event.id(id);
			sub.emitter.send(event);
		}
	}

	@PreDestroy
	void stop() {
		heartbeats.shutdownNow();
		for (var list : subscribers.values()) {
			for (Subscription sub : list) {
				if (!sub.closed) {
					sub.closed = true;
					slots.release();
					try { sub.emitter.complete(); } catch (RuntimeException ignored) {}
				}
			}
		}
		subscribers.clear();
	}
}
