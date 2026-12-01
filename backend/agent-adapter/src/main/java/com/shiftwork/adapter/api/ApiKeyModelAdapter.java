package com.shiftwork.adapter.api;

import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ProviderKind;

/**
 * Contract for provider-specific API-key model adapters (OpenAI, Claude/Anthropic, Gemini, etc.).
 * Each implementation translates Shiftwork's {@link RunRequest} and {@link RunEventSink}
 * into the target provider's native API format and back.
 */
public interface ApiKeyModelAdapter extends AgentRuntimeAdapter {

	ProviderKind provider();

	@Override
	default boolean supports(ProviderKind provider, ConnectionAuthKind authKind) {
		return authKind == ConnectionAuthKind.SERVER_API_KEY && provider == provider();
	}
}
