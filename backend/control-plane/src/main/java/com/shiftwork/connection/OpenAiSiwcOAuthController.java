package com.shiftwork.connection;

import com.shiftwork.auth.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OpenAiSiwcOAuthController {
	private final OpenAiSiwcOAuthService oauth;

	OpenAiSiwcOAuthController(OpenAiSiwcOAuthService oauth) {
		this.oauth = oauth;
	}

	record StartRequest(UUID companyId, @Size(max = 120) @Pattern(regexp = "[^\\x00]*") String label,
		Boolean isDefault, @Size(max = 255) String returnOrigin, UUID reconnectConnectionId) {}
	record ReconnectRequest(UUID companyId, @Size(max = 255) String returnOrigin) {}
	record StartResponse(String authorizeUrl) {}

	@PostMapping("/api/me/connections/siwc/start")
	StartResponse start(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody(required = false) StartRequest input,
		HttpServletRequest request) {
		var req = input == null ? new StartRequest(null, null, null, null, null) : input;
		String authorizeUrl = req.reconnectConnectionId() == null
			? oauth.startAuthorization(user, req.companyId(), req.label(), Boolean.TRUE.equals(req.isDefault()),
				req.returnOrigin(), requestOrigin(request))
			: oauth.startAuthorization(user, req.companyId(), req.label(), Boolean.TRUE.equals(req.isDefault()),
				req.returnOrigin(), requestOrigin(request), req.reconnectConnectionId());
		return new StartResponse(authorizeUrl);
	}

	@PostMapping("/api/me/connections/{connectionId}/siwc/reconnect")
	StartResponse reconnect(@AuthenticationPrincipal AuthenticatedUser user,
		@org.springframework.web.bind.annotation.PathVariable UUID connectionId,
		@Valid @RequestBody(required = false) ReconnectRequest input,
		HttpServletRequest request) {
		var req = input == null ? new ReconnectRequest(null, null) : input;
		String authorizeUrl = oauth.startAuthorization(user, req.companyId(), null, false,
			req.returnOrigin(), requestOrigin(request), connectionId);
		return new StartResponse(authorizeUrl);
	}

	@GetMapping("/api/oauth/openai-siwc/authorize")
	ResponseEntity<Void> authorize(@AuthenticationPrincipal AuthenticatedUser user,
		@RequestParam(required = false) UUID companyId, @RequestParam(required = false) String label,
		@RequestParam(required = false) Boolean isDefault,
		@RequestParam(required = false) UUID reconnectConnectionId,
		HttpServletRequest request) {
		String authorizeUrl = reconnectConnectionId == null
			? oauth.startAuthorization(user, companyId, label, Boolean.TRUE.equals(isDefault),
				requestOrigin(request), requestOrigin(request))
			: oauth.startAuthorization(user, companyId, label, Boolean.TRUE.equals(isDefault),
				requestOrigin(request), requestOrigin(request), reconnectConnectionId);
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(authorizeUrl)).build();
	}

	@GetMapping("/api/oauth/openai-siwc/callback")
	ResponseEntity<Void> callback(@RequestParam(required = false) String state, @RequestParam(required = false) String code,
		@RequestParam(required = false) String error, HttpServletRequest request) {
		String target = oauth.handleCallback(state, code, error, requestOrigin(request));
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
	}

	private static String requestOrigin(HttpServletRequest request) {
		String scheme = request.getScheme();
		String host = request.getServerName();
		int port = request.getServerPort();
		boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
		return scheme + "://" + host + (defaultPort ? "" : ":" + port);
	}
}
