package com.shiftwork.adapter.cli;

import com.shiftwork.domain.RunFailureKind;

/**
 * Normalized outcome returned by any local CLI agent execution.
 */
public record CliExecOutcome(
	boolean succeeded,
	boolean cancelled,
	boolean timedOut,
	RunFailureKind failureKind,
	String failureMessage,
	String outputText
) {
	public static CliExecOutcome ok(String outputText) {
		return new CliExecOutcome(true, false, false, null, null, outputText);
	}

	public static CliExecOutcome cancelled(String message) {
		return new CliExecOutcome(false, true, false, RunFailureKind.CANCELLED, message, null);
	}

	public static CliExecOutcome timedOut(String message) {
		return new CliExecOutcome(false, false, true, RunFailureKind.RETRYABLE_TRANSIENT, message, null);
	}

	public static CliExecOutcome failed(RunFailureKind kind, String message) {
		return new CliExecOutcome(false, false, false, kind == null ? RunFailureKind.UNKNOWN : kind, message, null);
	}
}
