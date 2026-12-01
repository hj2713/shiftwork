package com.shiftwork.adapter.cli;

/**
 * Active interactive login session handle for a local CLI tool.
 */
public interface CliLoginHandle {

	CliLoginHandle NOOP = new CliLoginHandle() {
		@Override public void submitCode(String codeOrUrl) {}
		@Override public void cancel() {}
	};

	default void submitCode(String codeOrUrl) {}

	void cancel();
}
