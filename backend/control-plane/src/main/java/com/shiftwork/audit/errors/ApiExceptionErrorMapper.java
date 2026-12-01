package com.shiftwork.audit.errors;

import com.shiftwork.api.ApiException;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.NormalizedServiceError;
import com.shiftwork.domain.RunFailureKind;
import org.springframework.stereotype.Component;

/**
 * Maps internal {@link ApiException} errors cleanly without leaking internal stack details.
 */
@Component
public class ApiExceptionErrorMapper implements ServiceErrorMapper {

	@Override
	public String serviceKey() {
		return "shiftwork-api";
	}

	@Override
	public boolean supports(Throwable error) {
		return error instanceof ApiException;
	}

	@Override
	public NormalizedServiceError map(Throwable error) {
		ApiException ex = (ApiException) error;
		RunFailureKind kind = switch (ex.status().value()) {
			case 401, 403 -> RunFailureKind.AUTH_EXPIRED;
			case 429 -> RunFailureKind.RATE_LIMITED_WINDOW;
			case 502, 503, 504 -> RunFailureKind.RETRYABLE_TRANSIENT;
			default -> RunFailureKind.UNKNOWN;
		};
		return new NormalizedServiceError(serviceKey(), kind,
			TextUtils.defaultIfBlank(ex.getMessage(), "Request rejected."), ex.code(),
			kind == RunFailureKind.RETRYABLE_TRANSIENT || kind == RunFailureKind.RATE_LIMITED_WINDOW, null);
	}
}
