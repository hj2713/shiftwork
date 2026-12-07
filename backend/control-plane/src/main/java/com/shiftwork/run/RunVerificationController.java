package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.VerificationModels.RunVerificationSummary;
import com.shiftwork.run.RunVerificationService.ArtifactPayload;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/companies/{companyId}/runs/{runId}/verification")
class RunVerificationController {

	private final RunVerificationService verificationService;

	RunVerificationController(RunVerificationService verificationService) {
		this.verificationService = verificationService;
	}

	@GetMapping
	RunVerificationSummary summary(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId
	) {
		return verificationService.getSummary(user, companyId, runId);
	}

	@GetMapping("/artifacts/{artifactId}")
	ResponseEntity<byte[]> artifact(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@PathVariable UUID artifactId
	) {
		ArtifactPayload payload = verificationService.loadArtifact(user, companyId, runId, artifactId);
		MediaType mediaType = MediaType.parseMediaType(payload.contentType());
		return ResponseEntity.ok()
			.contentType(mediaType)
			.cacheControl(CacheControl.noStore())
			.header("X-Content-Type-Options", "nosniff")
			.header(HttpHeaders.CONTENT_DISPOSITION, "inline")
			.body(payload.bytes());
	}
}
