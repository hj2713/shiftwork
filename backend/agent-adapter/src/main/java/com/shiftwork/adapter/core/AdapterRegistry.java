package com.shiftwork.adapter.core;

import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ProviderKind;
import java.util.List;
import java.util.Optional;

/**
 * Resolves the appropriate {@link AgentRuntimeAdapter} for a given provider + auth mode pair.
 */
public class AdapterRegistry {

	private final List<AgentRuntimeAdapter> adapters;

	public AdapterRegistry(List<AgentRuntimeAdapter> adapters) {
		this.adapters = CollectionUtils.safeCopy(adapters);
	}

	public Optional<AgentRuntimeAdapter> resolve(ProviderKind provider, ConnectionAuthKind authKind) {
		if (provider == null || authKind == null) return Optional.empty();
		for (AgentRuntimeAdapter adapter : adapters) {
			if (adapter.supports(provider, authKind)) {
				return Optional.of(adapter);
			}
		}
		return Optional.empty();
	}

	public List<AgentRuntimeAdapter> all() {
		return adapters;
	}
}
