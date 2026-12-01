package com.shiftwork.adapter.cli;

import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.domain.ConnectionAuthKind;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Registry mapping {@link CliKind} and {@link ConnectionAuthKind} to their dedicated CLI adapter.
 */
public class CliAdapterRegistry {

	private final Map<CliKind, CliAgentAdapter> byKind = new EnumMap<>(CliKind.class);

	public CliAdapterRegistry(List<CliAgentAdapter> adapters) {
		for (CliAgentAdapter adapter : CollectionUtils.safeCopy(adapters)) {
			byKind.put(adapter.cliKind(), adapter);
		}
	}

	public Optional<CliAgentAdapter> get(CliKind kind) {
		return kind == null ? Optional.empty() : Optional.ofNullable(byKind.get(kind));
	}

	public Optional<CliAgentAdapter> forAuthKind(ConnectionAuthKind authKind) {
		return get(CliKind.fromAuthKind(authKind));
	}

	public Optional<CliAgentAdapter> forPathKey(String pathKey) {
		return get(CliKind.fromPathKey(pathKey));
	}
}
