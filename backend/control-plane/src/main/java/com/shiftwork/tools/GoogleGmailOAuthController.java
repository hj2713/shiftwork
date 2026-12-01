package com.shiftwork.tools;

import com.shiftwork.auth.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class GoogleGmailOAuthController {
	private final GoogleGmailOAuthService oauth;

	GoogleGmailOAuthController(GoogleGmailOAuthService oauth) {
		this.oauth = oauth;
	}

	@GetMapping("/api/oauth/google-gmail/authorize")
	ResponseEntity<Void> authorize(@AuthenticationPrincipal AuthenticatedUser user,
		@RequestParam UUID companyId, HttpServletRequest request) {
		String origin = requestOrigin(request);
		String authorizeUrl = oauth.startAuthorization(user, companyId, origin, origin);
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(authorizeUrl)).build();
	}

	@GetMapping("/api/oauth/google-gmail/callback")
	ResponseEntity<Void> callback(@RequestParam(required = false) String state,
		@RequestParam(required = false) String code, @RequestParam(required = false) String error,
		HttpServletRequest request) {
		String target = oauth.handleCallback(state, code, error, requestOrigin(request));
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
	}

	static String requestOrigin(HttpServletRequest request) {
		String scheme = request.getScheme();
		String host = request.getServerName();
		int port = request.getServerPort();
		boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
		return scheme + "://" + host + (defaultPort ? "" : ":" + port);
	}
}
