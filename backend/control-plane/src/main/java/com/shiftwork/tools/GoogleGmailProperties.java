package com.shiftwork.tools;

import com.shiftwork.security.SecretVaultService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class GoogleGmailProperties {
	private final String webOrigin;
	private final String clientId;
	private final String clientSecret;
	private final String redirectUri;
	private final String authUrl;
	private final String tokenUrl;
	private final String apiBaseUrl;
	private final SecretVaultService vault;

	public GoogleGmailProperties(
		SecretVaultService vault,
		@Value("${shiftwork.web-origin:}") String webOrigin,
		@Value("${shiftwork.google-gmail.client-id:}") String clientId,
		@Value("${shiftwork.google-gmail.client-secret:}") String clientSecret,
		@Value("${shiftwork.google-gmail.redirect-uri:}") String redirectUri,
		@Value("${shiftwork.google-gmail.auth-url:https://accounts.google.com/o/oauth2/v2/auth}") String authUrl,
		@Value("${shiftwork.google-gmail.token-url:https://oauth2.googleapis.com/token}") String tokenUrl,
		@Value("${shiftwork.google-gmail.api-base-url:https://gmail.googleapis.com}") String apiBaseUrl
	) {
		this.vault = vault;
		this.webOrigin = webOrigin == null ? "" : webOrigin.strip();
		this.clientId = clientId == null ? "" : clientId.strip();
		this.clientSecret = clientSecret == null ? "" : clientSecret.strip();
		this.redirectUri = redirectUri == null ? "" : redirectUri.strip();
		this.authUrl = authUrl == null ? "" : authUrl.strip();
		this.tokenUrl = tokenUrl == null ? "" : tokenUrl.strip();
		this.apiBaseUrl = apiBaseUrl == null ? "" : apiBaseUrl.strip().replaceAll("/+$", "");
	}

	public boolean isConfigured() {
		return !clientId.isBlank() && vault.configured();
	}

	public String webOrigin() { return webOrigin; }
	public String clientId() { return clientId; }
	public String clientSecret() { return clientSecret; }
	public String redirectUri() { return redirectUri; }
	public String authUrl() { return authUrl; }
	public String tokenUrl() { return tokenUrl; }
	public String apiBaseUrl() { return apiBaseUrl; }
}
