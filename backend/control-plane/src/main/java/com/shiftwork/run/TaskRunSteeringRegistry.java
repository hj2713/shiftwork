package com.shiftwork.run;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/**
 * Tracks active in-flight steering sinks for live {@code RUNNING} task runs so clarification
 * responses can be delivered mid-turn ({@code STEERED}) when supported by the runtime.
 */
@Component
public class TaskRunSteeringRegistry {

	private final ConcurrentHashMap<UUID, Consumer<String>> sinks = new ConcurrentHashMap<>();

	public void register(UUID runId, Consumer<String> sink) {
		if (runId != null && sink != null) {
			sinks.put(runId, sink);
		}
	}

	public void unregister(UUID runId) {
		if (runId != null) {
			sinks.remove(runId);
		}
	}

	public boolean isSupported(UUID runId) {
		return runId != null && sinks.containsKey(runId);
	}

	public boolean steer(UUID runId, String payload) {
		if (runId == null || payload == null) return false;
		Consumer<String> sink = sinks.get(runId);
		if (sink == null) return false;
		sink.accept(payload);
		return true;
	}
}
