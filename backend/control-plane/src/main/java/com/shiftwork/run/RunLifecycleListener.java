package com.shiftwork.run;

import com.shiftwork.domain.RunStatus;
import java.util.UUID;

public interface RunLifecycleListener {
	default void onRunStarted(UUID companyId, UUID runId) {}

	default void onRunCancelling(UUID companyId, UUID runId) {}

	default void onRunEvent(UUID runId, String eventType, String payloadJson) {}

	default void onRunCompleted(UUID companyId, UUID runId, RunStatus status,
		String outputText, String failureMessage, Long inputTokens, Long outputTokens) {}
}
