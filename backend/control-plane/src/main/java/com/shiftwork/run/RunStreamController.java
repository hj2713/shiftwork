package com.shiftwork.run;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class RunStreamController {
	private final RunService runs;
	private final RunStreamService streams;

	RunStreamController(RunService runs, RunStreamService streams) {
		this.runs = runs;
		this.streams = streams;
	}

	@GetMapping(value = {"/api/runs/{runId}/stream", "/api/companies/{companyId}/runs/{runId}/stream"},
		produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> open(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId, @PathVariable UUID runId,
		@RequestHeader(value = "Last-Event-ID", required = false) String eventId) {
		var run = runs.get(user, companyId, runId);
		long cursor = readCursor(eventId);
		return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
			.header("Cache-Control", "no-store").header("X-Accel-Buffering", "no")
			.body(streams.open(run, cursor));
	}

	private static long readCursor(String eventId) {
		if (eventId == null || eventId.isEmpty()) return 0;
		try {
			if (!eventId.matches("[0-9]{1,19}")) throw new NumberFormatException();
			return Long.parseLong(eventId);
		} catch (NumberFormatException ex) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Invalid run event cursor");
		}
	}
}
