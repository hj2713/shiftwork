package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.VerificationModels.PreviewSessionInfo;
import com.shiftwork.run.RunPreviewService.PreviewAsset;
import com.shiftwork.run.RunPreviewService.RunDiffView;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RunPreviewController {

	private final RunPreviewService previewService;
	private final String webOrigin;

	RunPreviewController(
		RunPreviewService previewService,
		@Value("${shiftwork.web-origin:}") String webOrigin
	) {
		this.previewService = previewService;
		this.webOrigin = webOrigin == null ? "" : webOrigin.strip();
	}

	record CreatePreviewSessionRequest(String entryPath) {}

	@PostMapping("/api/companies/{companyId}/runs/{runId}/preview-session")
	PreviewSessionInfo createPreviewSession(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@RequestBody(required = false) CreatePreviewSessionRequest body
	) {
		return previewService.createPreviewSession(user, companyId, runId, body == null ? null : body.entryPath());
	}

	@GetMapping("/api/companies/{companyId}/runs/{runId}/diff")
	RunDiffView diff(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@RequestParam(defaultValue = "true") boolean includePatch
	) {
		return previewService.inspectRunDiff(user, companyId, runId, includePatch);
	}

	@GetMapping({"/api/preview/runs/{runId}/t/{token}", "/api/preview/runs/{runId}/t/{token}/**"})
	ResponseEntity<byte[]> servePreviewAsset(
		@PathVariable UUID runId,
		@PathVariable String token,
		HttpServletRequest request
	) {
		String uri = request.getRequestURI();
		String marker = "/t/" + token;
		int idx = uri.indexOf(marker);
		String assetPath = idx >= 0 ? uri.substring(idx + marker.length()) : "";
		PreviewAsset asset = previewService.loadPreviewAsset(runId, token, assetPath);
		String frameAncestors = webOrigin.isEmpty() ? "'self'" : "'self' " + webOrigin;
		String csp = "default-src 'self' data: blob:; "
			+ "script-src 'self' 'unsafe-inline'; "
			+ "style-src 'self' 'unsafe-inline'; "
			+ "img-src 'self' data: blob:; "
			+ "font-src 'self' data:; "
			+ "connect-src 'none'; "
			+ "frame-ancestors " + frameAncestors + "; "
			+ "sandbox allow-scripts;";
		return ResponseEntity.ok()
			.contentType(asset.mediaType())
			.cacheControl(CacheControl.noStore())
			.header("Content-Security-Policy", csp)
			.header("X-Content-Type-Options", "nosniff")
			.header("Referrer-Policy", "no-referrer")
			.body(asset.bytes());
	}
}
