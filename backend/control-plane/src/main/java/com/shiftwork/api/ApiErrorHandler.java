package com.shiftwork.api;

import com.shiftwork.audit.errors.ServiceErrorNormalizer;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
class ApiErrorHandler {

	private static final Logger LOG = LoggerFactory.getLogger(ApiErrorHandler.class);

	private final ServiceErrorNormalizer normalizer;

	ApiErrorHandler(ObjectProvider<ServiceErrorNormalizer> normalizerProvider) {
		this.normalizer = normalizerProvider.getIfAvailable();
	}

	record Error(String code, String message, Map<String, Object> details, Instant timestamp) {}

	@ExceptionHandler(ApiException.class)
	ResponseEntity<Error> applicationError(ApiException ex) {
		return ResponseEntity.status(ex.status())
			.contentType(MediaType.APPLICATION_JSON)
			.body(new Error(ex.code(), ex.getMessage(), ex.details(), Instant.now()));
	}

	@ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
		MethodArgumentTypeMismatchException.class})
	ResponseEntity<Error> invalidInput() {
		return ResponseEntity.badRequest()
			.contentType(MediaType.APPLICATION_JSON)
			.body(new Error("INVALID_INPUT", "Invalid request", Map.of(), Instant.now()));
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<Error> unexpected(Exception ex) {
		if (normalizer != null) {
			normalizer.normalize("shiftwork-api", ex);
		} else {
			LOG.error("Unhandled API exception ({})", ex.getClass().getSimpleName());
		}
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
			.contentType(MediaType.APPLICATION_JSON)
			.body(new Error("INTERNAL_ERROR", "An unexpected server error occurred", Map.of(), Instant.now()));
	}
}
