package com.shiftwork.adapter.core;

import com.shiftwork.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Unified runtime execution contract implemented by all Shiftwork model adapters
 * (server API key adapters, cloud OAuth adapters, and future runtime extensions).
 */
public interface AgentRuntimeAdapter {

	String adapterKey();

	boolean supports(ProviderKind provider, ConnectionAuthKind authKind);

	RuntimeCapabilities capabilities(ProviderKind provider, ConnectionAuthKind authKind);

	ConnectionVerificationResult verifyConnection(ProviderConnectionResolver.ResolvedCredential credential, String testModel);

	RunExecutionResult execute(RunRequest request, ProviderConnectionResolver.ResolvedCredential credential, RunEventSink sink);

	void cancel(UUID runId);

	record RunRequest(
		UUID runId,
		UUID companyId,
		UUID agentId,
		UUID taskId,
		String taskKey,
		String title,
		String compiledInstructions,
		String promptBody,
		String model,
		ThinkingEffort thinkingEffort,
		boolean webSearchEnabled,
		int timeoutSec,
		int graceSec,
		boolean shadowMode,
		List<ToolPermission> allowedTools,
		Map<String, String> nonSecretContext
	) {}

	enum ToolPermission {
		READ_DOCS, PUBLISH_DOCS, EDIT_DOCS, CREATE_SUBTASKS, REQUEST_APPROVAL, WEB_SEARCH, LOCAL_WORKSPACE_WRITE
	}

	@FunctionalInterface
	interface RunEventSink {
		void emit(RunEvent event);
	}

	record RunEvent(
		UUID runId,
		int sequence,
		String eventType,
		String payloadJson,
		Instant occurredAt
	) {}

	record ConnectionVerificationResult(
		ConnectionHealth health,
		String message,
		List<String> availableModels,
		Long latencyMs,
		RunFailureKind failureKind
	) {}

	record RunExecutionResult(
		RunStatus terminalStatus,
		RunFailureKind failureKind,
		String summary,
		String outputText,
		String failureMessage,
		Long retryAfterSec,
		UsageRecord usage
	) {}
}
