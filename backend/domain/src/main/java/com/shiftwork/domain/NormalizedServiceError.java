package com.shiftwork.domain;

import com.shiftwork.common.util.TextUtils;

/**
 * Concise, normalized error summary produced by per-service error mappers
 * (e.g., turning large upstream provider/CLI JSON payloads into a one-line Shiftwork summary).
 */
public record NormalizedServiceError(
	String serviceName,
	RunFailureKind failureKind,
	String shortSummary,
	String errorCode,
	boolean retryable,
	Long retryAfterSec
) {
	public NormalizedServiceError {
		serviceName = TextUtils.defaultIfBlank(serviceName, "shiftwork");
		failureKind = failureKind == null ? RunFailureKind.UNKNOWN : failureKind;
		shortSummary = TextUtils.truncate(TextUtils.singleLine(TextUtils.defaultIfBlank(shortSummary, "Operation failed")), 300);
		errorCode = TextUtils.stripToNull(errorCode);
	}
}
