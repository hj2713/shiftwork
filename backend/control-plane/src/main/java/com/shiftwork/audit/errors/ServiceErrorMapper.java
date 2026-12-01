package com.shiftwork.audit.errors;

import com.shiftwork.domain.NormalizedServiceError;

/**
 * Per-service error mapper translating verbose upstream/provider/tool exceptions
 * into concise one-line Shiftwork {@link NormalizedServiceError} summaries.
 */
public interface ServiceErrorMapper {

	String serviceKey();

	boolean supports(Throwable error);

	NormalizedServiceError map(Throwable error);
}
