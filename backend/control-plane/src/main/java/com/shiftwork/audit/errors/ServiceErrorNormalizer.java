package com.shiftwork.audit.errors;

import com.shiftwork.adapter.core.ProviderErrorNormalizer;
import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.NormalizedServiceError;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.security.OutputRedactor;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Central error normalization and per-service logger router.
 * Converts verbose upstream JSON errors or exceptions into redacted one-line summaries.
 */
@Service
public class ServiceErrorNormalizer {

	private final List<ServiceErrorMapper> mappers;
	private final OutputRedactor redactor;
	private final JsonMapper json;

	public ServiceErrorNormalizer(List<ServiceErrorMapper> mappers, OutputRedactor redactor, JsonMapper json) {
		this.mappers = CollectionUtils.safeCopy(mappers);
		this.redactor = redactor;
		this.json = json;
	}

	public NormalizedServiceError normalize(String serviceName, Throwable error) {
		if (error != null) {
			for (ServiceErrorMapper mapper : mappers) {
				if (mapper.supports(error)) {
					return redact(mapper.map(error));
				}
			}
		}
		NormalizedServiceError mapped = mapGenericThrowable(serviceName, error);
		Logger serviceLog = LoggerFactory.getLogger("com.shiftwork.service." + TextUtils.slugify(mapped.serviceName()));
		serviceLog.warn("service={} code={} summary={}", mapped.serviceName(), mapped.errorCode(), mapped.shortSummary());
		return mapped;
	}

	public NormalizedServiceError normalizeUpstreamHttp(String serviceName, int status, String retryAfter, String body) {
		NormalizedServiceError raw = ProviderErrorNormalizer.normalizeHttpError(serviceName, status, retryAfter, body, json);
		NormalizedServiceError clean = redact(raw);
		Logger serviceLog = LoggerFactory.getLogger("com.shiftwork.service." + TextUtils.slugify(clean.serviceName()));
		serviceLog.warn("service={} httpStatus={} kind={} summary={}",
			clean.serviceName(), status, clean.failureKind(), clean.shortSummary());
		return clean;
	}

	private NormalizedServiceError mapGenericThrowable(String serviceName, Throwable error) {
		String svc = TextUtils.defaultIfBlank(serviceName, "shiftwork");
		if (error == null) {
			return new NormalizedServiceError(svc, RunFailureKind.UNKNOWN, "Unknown error.", "UNKNOWN", false, null);
		}
		if (error instanceof TimeoutException) {
			return new NormalizedServiceError(svc, RunFailureKind.RETRYABLE_TRANSIENT,
				svc + " timed out.", "TIMEOUT", true, null);
		}
		if (error instanceof IOException) {
			return new NormalizedServiceError(svc, RunFailureKind.RETRYABLE_TRANSIENT,
				svc + " connection was interrupted.", "IO_ERROR", true, null);
		}
		String msg = ProviderErrorNormalizer.extractMessage(error.getMessage(), json);
		return redact(new NormalizedServiceError(svc, RunFailureKind.UNKNOWN,
			TextUtils.defaultIfBlank(msg, svc + " failed (" + error.getClass().getSimpleName() + ")."),
			error.getClass().getSimpleName(), false, null));
	}

	private NormalizedServiceError redact(NormalizedServiceError error) {
		return new NormalizedServiceError(
			error.serviceName(),
			error.failureKind(),
			redactor.redact(error.shortSummary()),
			error.errorCode(),
			error.retryable(),
			error.retryAfterSec()
		);
	}
}
