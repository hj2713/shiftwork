package com.shiftwork.runtime;

/**
 * Boundary interface for agent execution adapters (e.g., Codex CLI, local mock).
 */
public interface AgentRuntimeAdapter {

	/**
	 * Stable identifier for this runtime adapter.
	 */
	String adapterKey();

}
