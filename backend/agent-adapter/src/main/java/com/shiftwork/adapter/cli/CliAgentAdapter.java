package com.shiftwork.adapter.cli;

import com.shiftwork.domain.RunnerProtocol;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Contract for integrating a local CLI tool (Codex, Claude Code, Antigravity, or future CLIs).
 */
public interface CliAgentAdapter {

	CliKind cliKind();

	boolean isCliAvailable();

	boolean isPythonAvailable();

	CliLoginHandle startLogin(Path homeDir, CliLoginListener listener);

	boolean isSignedIn(Path homeDir);

	CliExecOutcome execute(Path homeDir, RunnerProtocol.RunPayload payload,
		BooleanSupplier cancelRequested, Consumer<String> lineSink);

	default CliExecOutcome execute(Path homeDir, Path workingDirectory, RunnerProtocol.RunPayload payload,
		BooleanSupplier cancelRequested, Consumer<String> lineSink) {
		return execute(homeDir, payload, cancelRequested, lineSink);
	}
}
