package com.shiftwork.tools;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.HttpUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.ConnectionScope;
import com.shiftwork.domain.ToolConnectionStatus;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.security.OAuthPkceClient;
import com.shiftwork.security.SecretVaultService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class GoogleGmailOAuthService {
	private static final String GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";

	private final GoogleGmailProperties properties;
	private final ToolGrantService grants;
	private final SecretVaultService vault;
	private final JsonMapper json;
	private final HttpClient http;
	private final OAuthPkceClient pkce;

	@Autowired
	GoogleGmailOAuthService(GoogleGmailProperties properties, ToolGrantService grants,
		SecretVaultService vault, JsonMapper json) {
		this(properties, grants, vault, json,
			HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build());
	}

	GoogleGmailOAuthService(GoogleGmailProperties properties, ToolGrantService grants,
		SecretVaultService vault, JsonMapper json, HttpClient http) {
		this.properties = properties;
		this.grants = grants;
		this.vault = vault;
		this.json = json;
		this.http = http;
		this.pkce = new OAuthPkceClient(http, json);
	}

	public boolean isAvailable() {
		return properties.isConfigured();
	}

	@Transactional
	public String startAuthorization(AuthenticatedUser user, UUID companyId, String requestOrigin, String callbackOrigin) {
		if (!isAvailable()) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "GMAIL_OAUTH_NOT_CONFIGURED",
				"Gmail OAuth requires SHIFTWORK_GOOGLE_GMAIL_CLIENT_ID and SHIFTWORK_VAULT_KEY.");
		}
		UUID ownerId = grants.resolveCompanyOwner(user, companyId);
		UUID stateId = UUID.randomUUID();
		String state = OAuthPkceClient.generateStateToken();
		String verifier = OAuthPkceClient.generateCodeVerifier();
		String safeReturnOrigin = HttpUtils.sanitizeReturnOrigin(requestOrigin, properties.webOrigin());
		var sealedVerifier = vault.encrypt(stateId, ConnectionScope.USER_PERSONAL, ownerId, verifier);
		grants.saveOAuthState(stateId, ownerId, companyId, ToolKind.GMAIL_READONLY, safeReturnOrigin,
			OAuthPkceClient.hashState(state), sealedVerifier.ciphertext(), sealedVerifier.iv(), Instant.now().plusSeconds(600));

		String redirectUri = OAuthPkceClient.resolveRedirectUri(properties.redirectUri(), properties.webOrigin(),
			callbackOrigin, "/api/oauth/google-gmail/callback");
		Map<String, String> params = new LinkedHashMap<>();
		params.put("response_type", "code");
		params.put("client_id", properties.clientId());
		params.put("redirect_uri", redirectUri);
		params.put("scope", GMAIL_READONLY_SCOPE);
		params.put("access_type", "offline");
		params.put("prompt", "consent");
		params.put("code_challenge", OAuthPkceClient.codeChallenge(verifier));
		params.put("code_challenge_method", "S256");
		params.put("state", state);
		return OAuthPkceClient.buildAuthorizeUrl(properties.authUrl(), params);
	}

	@Transactional
	public String handleCallback(String state, String code, String error, String callbackOrigin) {
		if (TextUtils.isBlank(state)) {
			return OAuthPkceClient.redirectTarget(null, null, "gmail", false, "missing_state");
		}
		var stateOpt = grants.consumeOAuthState(OAuthPkceClient.hashState(state));
		if (stateOpt.isEmpty()) {
			return OAuthPkceClient.redirectTarget(null, null, "gmail", false, "invalid_or_expired_state");
		}
		var saved = stateOpt.get();
		if (!TextUtils.isBlank(error)) {
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "gmail", false, "oauth_denied");
		}
		if (TextUtils.isBlank(code) || !isAvailable()) {
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "gmail", false, "missing_code");
		}
		String verifier = vault.decrypt(saved.id(), ConnectionScope.USER_PERSONAL, saved.userId(),
			new SecretVaultService.SealedSecret(saved.codeVerifierEncrypted(), saved.codeVerifierIv()));
		try {
			String redirectUri = OAuthPkceClient.resolveRedirectUri(properties.redirectUri(), properties.webOrigin(),
				callbackOrigin, "/api/oauth/google-gmail/callback");
			var reply = pkce.exchangeAuthorizationCode(properties.tokenUrl(), properties.clientId(),
				properties.clientSecret(), code, verifier, redirectUri);
			String accountLabel = fetchAccountLabel(reply.accessToken());
			UUID connectionId = UUID.randomUUID();
			var sealedAccess = vault.encrypt(connectionId, ConnectionScope.USER_PERSONAL, saved.userId(), reply.accessToken());
			byte[] encRefresh = null;
			byte[] refreshIv = null;
			if (!TextUtils.isBlank(reply.refreshToken())) {
				var sealedRefresh = vault.encrypt(connectionId, ConnectionScope.USER_PERSONAL, saved.userId(), reply.refreshToken());
				encRefresh = sealedRefresh.ciphertext();
				refreshIv = sealedRefresh.iv();
			}
			Instant expiresAt = Instant.now().plusSeconds(Math.max(60L, reply.expiresInSec()));
			grants.upsertGmailConnection(connectionId, saved.companyId(), saved.userId(), accountLabel,
				encRefresh, refreshIv, sealedAccess.ciphertext(), sealedAccess.iv(), expiresAt);
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "gmail", true, null);
		} catch (Exception ex) {
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "gmail", false, "token_exchange_failed");
		}
	}

	@Transactional
	public String resolveValidAccessToken(UUID toolConnectionId, UUID expectedOwnerUserId) {
		var record = grants.lockConnectionForRefresh(toolConnectionId)
			.filter(r -> r.ownerUserId().equals(expectedOwnerUserId))
			.orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED", "Tool connection unavailable."));
		if (record.status() == ToolConnectionStatus.REVOKED) {
			throw new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED", "Gmail connection was revoked.");
		}
		if (record.status() == ToolConnectionStatus.NEEDS_REAUTH) {
			throw ApiException.conflict("TOOL_REAUTH_REQUIRED", "Reconnect Gmail to continue.");
		}
		if (record.encryptedAccessToken() != null && record.accessIv() != null
			&& record.accessExpiresAt() != null && record.accessExpiresAt().isAfter(Instant.now().plusSeconds(60))) {
			return vault.decrypt(record.id(), ConnectionScope.USER_PERSONAL, record.ownerUserId(),
				new SecretVaultService.SealedSecret(record.encryptedAccessToken(), record.accessIv()));
		}
		if (record.encryptedRefreshToken() == null || record.refreshIv() == null) {
			grants.markConnectionStatus(record.id(), ToolConnectionStatus.NEEDS_REAUTH);
			throw ApiException.conflict("TOOL_REAUTH_REQUIRED", "Reconnect Gmail to refresh authorization.");
		}
		String refreshToken = vault.decrypt(record.id(), ConnectionScope.USER_PERSONAL, record.ownerUserId(),
			new SecretVaultService.SealedSecret(record.encryptedRefreshToken(), record.refreshIv()));
		try {
			var refreshed = pkce.refreshAccessToken(properties.tokenUrl(), properties.clientId(),
				properties.clientSecret(), refreshToken);
			var sealedAccess = vault.encrypt(record.id(), ConnectionScope.USER_PERSONAL, record.ownerUserId(),
				refreshed.accessToken());
			byte[] encRefresh = null;
			byte[] refreshIv = null;
			if (!TextUtils.isBlank(refreshed.refreshToken())) {
				var sealedRefresh = vault.encrypt(record.id(), ConnectionScope.USER_PERSONAL, record.ownerUserId(),
					refreshed.refreshToken());
				encRefresh = sealedRefresh.ciphertext();
				refreshIv = sealedRefresh.iv();
			}
			Instant nextExpiry = Instant.now().plusSeconds(Math.max(60L, refreshed.expiresInSec()));
			boolean updated = grants.updateConnectionAccessTokenIfGeneration(record.id(), record.tokenGeneration(),
				sealedAccess.ciphertext(), sealedAccess.iv(), nextExpiry, encRefresh, refreshIv);
			if (!updated) {
				var latest = grants.lockConnectionForRefresh(toolConnectionId)
					.filter(r -> r.ownerUserId().equals(expectedOwnerUserId))
					.orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED", "Tool connection unavailable."));
				return vault.decrypt(latest.id(), ConnectionScope.USER_PERSONAL, latest.ownerUserId(),
					new SecretVaultService.SealedSecret(latest.encryptedAccessToken(), latest.accessIv()));
			}
			return refreshed.accessToken();
		} catch (Exception ex) {
			grants.markConnectionStatus(record.id(), ToolConnectionStatus.NEEDS_REAUTH);
			throw ApiException.conflict("TOOL_REAUTH_REQUIRED", "Gmail session expired. Reconnect Gmail.");
		}
	}

	private String fetchAccountLabel(String accessToken) {
		try {
			var req = HttpRequest.newBuilder(URI.create(properties.apiBaseUrl() + "/gmail/v1/users/me/profile"))
				.timeout(Duration.ofSeconds(15))
				.header("Authorization", "Bearer " + accessToken)
				.header("Accept", "application/json")
				.GET().build();
			var resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
				String email = json.readTree(resp.body()).path("emailAddress").asString("");
				if (!email.isBlank()) return email.strip();
			}
		} catch (Exception ignored) {
			if (Thread.currentThread().isInterrupted()) Thread.currentThread().interrupt();
		}
		return "Gmail account";
	}
}
