package com.shiftwork.tool.core;

import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.domain.ToolKind;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Registry of all available Shiftwork {@link ToolAdapter} implementations.
 */
public class ToolAdapterRegistry {

	private final Map<ToolKind, ToolAdapter> adapters = new EnumMap<>(ToolKind.class);

	public ToolAdapterRegistry(List<ToolAdapter> registered) {
		for (ToolAdapter adapter : CollectionUtils.safeCopy(registered)) {
			adapters.put(adapter.toolKind(), adapter);
		}
	}

	public Optional<ToolAdapter> find(ToolKind kind) {
		return kind == null ? Optional.empty() : Optional.ofNullable(adapters.get(kind));
	}

	public List<ToolAdapter> all() {
		return List.copyOf(adapters.values());
	}
}
