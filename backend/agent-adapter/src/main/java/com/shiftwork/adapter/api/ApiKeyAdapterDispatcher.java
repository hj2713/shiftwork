package com.shiftwork.adapter.api;

import com.shiftwork.adapter.api.anthropic.ClaudeApiAdapter;
import com.shiftwork.adapter.api.gemini.GeminiApiAdapter;
import com.shiftwork.adapter.api.openai.OpenAiApiAdapter;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.domain.*;
import java.net.http.HttpClient;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.json.JsonMapper;

/**
 * Routes {@link ConnectionAuthKind#SERVER_API_KEY} verification, execution, and cancellation
 * to the matching {@link ApiKeyModelAdapter} for the target provider.
 */
public final class ApiKeyAdapterDispatcher implements AgentRuntimeAdapter {

	private final Map<ProviderKind, ApiKeyModelAdapter> byProvider = new EnumMap<>(ProviderKind.class);
	private final ConcurrentHashMap<UUID, ProviderKind> activeRuns = new ConcurrentHashMap<>();

	public ApiKeyAdapterDispatcher(List<ApiKeyModelAdapter> adapters) {
		for (ApiKeyModelAdapter adapter : NullSafe.orEmpty(adapters)) {
			if (adapter != null) {
				byProvider.put(adapter.provider(), adapter);
			}
		}
	}

	public ApiKeyAdapterDispatcher(String openaiBaseUrl, String anthropicBaseUrl, String geminiBaseUrl, JsonMapper json) {
		this(List.of(
			new OpenAiApiAdapter(openaiBaseUrl, json),
			new ClaudeApiAdapter(anthropicBaseUrl, json),
			new GeminiApiAdapter(geminiBaseUrl, json)
		));
	}

	public ApiKeyAdapterDispatcher(HttpClient http, String openaiBaseUrl, String anthropicBaseUrl, String geminiBaseUrl,
		JsonMapper json) {
		this(List.of(
			new OpenAiApiAdapter(http, openaiBaseUrl, json),
			new ClaudeApiAdapter(http, anthropicBaseUrl, json),
			new GeminiApiAdapter(http, geminiBaseUrl, json)
		));
	}

	@Override
	public String adapterKey() {
		return "server-api-key";
	}

	@Override
	public boolean supports(ProviderKind provider, ConnectionAuthKind authKind) {
		return authKind == ConnectionAuthKind.SERVER_API_KEY && provider != null && byProvider.containsKey(provider);
	}

	@Override
	public RuntimeCapabilities capabilities(ProviderKind provider, ConnectionAuthKind authKind) {
		return RuntimeCapabilities.forMode(provider, authKind);
	}

	@Override
	public ConnectionVerificationResult verifyConnection(ProviderConnectionResolver.ResolvedCredential credential, String testModel) {
		if (credential == null || credential.provider() == null) {
			return new ConnectionVerificationResult(ConnectionHealth.UNVERIFIED, "Provider is required.", List.of(), null, RunFailureKind.UNKNOWN);
		}
		ApiKeyModelAdapter adapter = byProvider.get(credential.provider());
		if (adapter == null) {
			return new ConnectionVerificationResult(ConnectionHealth.UNVERIFIED,
				"Unsupported provider for server API key: " + credential.provider(), List.of(), null, RunFailureKind.CAPABILITY_UNSUPPORTED);
		}
		return adapter.verifyConnection(credential, testModel);
	}

	@Override
	public RunExecutionResult execute(RunRequest request, ProviderConnectionResolver.ResolvedCredential credential, RunEventSink sink) {
		if (request == null || credential == null || credential.provider() == null) {
			return new RunExecutionResult(RunStatus.FAILED, RunFailureKind.UNKNOWN, null, null, "Invalid execution request.", null, null);
		}
		ApiKeyModelAdapter adapter = byProvider.get(credential.provider());
		if (adapter == null) {
			return new RunExecutionResult(RunStatus.FAILED, RunFailureKind.CAPABILITY_UNSUPPORTED,
				null, null, "Unsupported provider for server API key", null, null);
		}
		activeRuns.put(request.runId(), credential.provider());
		try {
			return adapter.execute(request, credential, sink);
		} finally {
			activeRuns.remove(request.runId());
		}
	}

	@Override
	public void cancel(UUID runId) {
		if (runId == null) return;
		ProviderKind provider = activeRuns.get(runId);
		if (provider != null && byProvider.containsKey(provider)) {
			byProvider.get(provider).cancel(runId);
		} else {
			for (ApiKeyModelAdapter adapter : byProvider.values()) {
				adapter.cancel(runId);
			}
		}
	}
}
