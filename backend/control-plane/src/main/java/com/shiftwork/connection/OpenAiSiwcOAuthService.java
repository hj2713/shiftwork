package com.shiftwork.connection;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.HttpUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.ConnectionRepository;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ConnectionHealth;
import com.shiftwork.domain.ConnectionScope;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.security.OAuthPkceClient;
import com.shiftwork.security.SecretVaultService;
import java.net.http.HttpClient;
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
public class OpenAiSiwcOAuthService {
	private static final String SCOPES = "openid profile email offline_access resource.invoke";
	private static final String RESOURCE = "https://api.openai.com/v1";

	private final ChatGptAuthProperties properties;
	private final ConnectionService connections;
	private final SecretVaultService vault;
	private final JsonMapper json;
	private final OAuthPkceClient pkce;

	public record OAuthTokens(String accessToken, String refreshToken) {
		@Override public String toString() { return "OAuthTokens[redacted]"; }
	}

	@Autowired
	OpenAiSiwcOAuthService(ChatGptAuthProperties properties, ConnectionService connections,
		SecretVaultService vault, JsonMapper json) {
		this(properties, connections, vault, json,
			HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build());
	}

	OpenAiSiwcOAuthService(ChatGptAuthProperties properties, ConnectionService connections,
		SecretVaultService vault, JsonMapper json, HttpClient http) {
		this.properties = properties;
		this.connections = connections;
		this.vault = vault;
		this.json = json;
		this.pkce = new OAuthPkceClient(http, json);
	}

	public boolean isAvailable() {
		return properties.isCloudSiwcConfigured();
	}

	@Transactional
	public String startAuthorization(AuthenticatedUser user, UUID companyId, String label, boolean isDefault,
		String requestOrigin, String callbackOrigin) {
		return startAuthorization(user, companyId, label, isDefault, requestOrigin, callbackOrigin, null);
	}

	@Transactional
	public String startAuthorization(AuthenticatedUser user, UUID companyId, String label, boolean isDefault,
		String requestOrigin, String callbackOrigin, UUID reconnectConnectionId) {
		if (!isAvailable()) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SIWC_OAUTH_NOT_CONFIGURED",
				"Cloud ChatGPT OAuth requires SHIFTWORK_OPENAI_SIWC_CLIENT_ID and SHIFTWORK_VAULT_KEY.");
		}
		if (reconnectConnectionId != null) {
			var existing = connections.require(user, null, reconnectConnectionId, true);
			if (existing.authKind() != ConnectionAuthKind.CLOUD_SIWC_OAUTH) {
				throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE",
					"Only Cloud ChatGPT connections can be reconnected in place.");
			}
		}
		UUID userId = connections.resolveUserId(user);
		UUID stateId = UUID.randomUUID();
		String state = OAuthPkceClient.generateStateToken();
		String verifier = OAuthPkceClient.generateCodeVerifier();
		String cleanLabel = TextUtils.defaultIfBlank(label, "ChatGPT subscription");
		String safeReturnOrigin = HttpUtils.sanitizeReturnOrigin(requestOrigin, properties.webOrigin());
		var sealedVerifier = vault.encrypt(stateId, ConnectionScope.USER_PERSONAL, userId, verifier);
		connections.saveOAuthState(stateId, userId, companyId, cleanLabel, isDefault, safeReturnOrigin,
			OAuthPkceClient.hashState(state), sealedVerifier.ciphertext(), sealedVerifier.iv(),
			Instant.now().plusSeconds(600), reconnectConnectionId);

		String redirectUri = OAuthPkceClient.resolveRedirectUri(properties.redirectUri(), properties.webOrigin(),
			callbackOrigin, "/api/oauth/openai-siwc/callback");
		Map<String, String> params = new LinkedHashMap<>();
		params.put("response_type", "code");
		params.put("client_id", properties.clientId());
		params.put("redirect_uri", redirectUri);
		params.put("scope", SCOPES);
		params.put("resource", RESOURCE);
		params.put("code_challenge", OAuthPkceClient.codeChallenge(verifier));
		params.put("code_challenge_method", "S256");
		params.put("state", state);
		return OAuthPkceClient.buildAuthorizeUrl(properties.authorizeUrl(), params);
	}

	@Transactional
	public String handleCallback(String state, String code, String error, String callbackOrigin) {
		if (TextUtils.isBlank(state)) {
			return OAuthPkceClient.redirectTarget(null, null, "siwc", false, "missing_state");
		}
		var stateOpt = connections.consumeOAuthState(OAuthPkceClient.hashState(state));
		if (stateOpt.isEmpty()) {
			return OAuthPkceClient.redirectTarget(null, null, "siwc", false, "invalid_or_expired_state");
		}
		var saved = stateOpt.get();
		if (!TextUtils.isBlank(error)) {
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "siwc", false, "oauth_denied");
		}
		if (TextUtils.isBlank(code) || !isAvailable()) {
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "siwc", false, "missing_code");
		}
		String verifier = vault.decrypt(saved.id(), ConnectionScope.USER_PERSONAL, saved.userId(),
			new SecretVaultService.SealedSecret(saved.codeVerifierEncrypted(), saved.codeVerifierIv()));
		try {
			String redirectUri = OAuthPkceClient.resolveRedirectUri(properties.redirectUri(), properties.webOrigin(),
				callbackOrigin, "/api/oauth/openai-siwc/callback");
			var reply = pkce.exchangeAuthorizationCode(properties.tokenUrl(), properties.clientId(),
				properties.clientSecret(), code, verifier, redirectUri);
			UUID reconnectId = saved.reconnectConnectionId();
			UUID connectionId = reconnectId != null ? reconnectId : UUID.randomUUID();
			var sealedTokens = vault.encrypt(connectionId, ConnectionScope.USER_PERSONAL, saved.userId(),
				json.writeValueAsString(new OAuthTokens(reply.accessToken(), reply.refreshToken())));
			String last4 = reply.accessToken().length() >= 4
				? reply.accessToken().substring(reply.accessToken().length() - 4) : "siwc";
			Instant expiresAt = Instant.now().plusSeconds(Math.max(60L, reply.expiresInSec()));
			var key = new ConnectionRepository.ProtectedKey(sealedTokens.ciphertext(), sealedTokens.iv(), last4);
			if (reconnectId != null) {
				var existing = connections.lockOAuthConnection(reconnectId);
				if (existing.isEmpty() || !saved.userId().equals(existing.get().ownerUserId())
					|| existing.get().authKind() != ConnectionAuthKind.CLOUD_SIWC_OAUTH
					|| !connections.reconnectCloudOAuthConnection(reconnectId, saved.userId(), key, expiresAt, Instant.now())) {
					return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "siwc", false, "connection_not_found");
				}
			} else {
				connections.saveCloudOAuthConnection(connectionId, saved.userId(), saved.label(), saved.isDefault(),
					key, expiresAt, Instant.now());
			}
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "siwc", true, null);
		} catch (Exception ex) {
			return OAuthPkceClient.redirectTarget(saved.returnOrigin(), saved.companyId(), "siwc", false, "token_exchange_failed");
		}
	}

	@Transactional
	public String resolveValidAccessToken(UUID connectionId) {
		var record = connections.lockOAuthConnection(connectionId).orElseThrow(ApiException::notFound);
		if (record.authKind() != ConnectionAuthKind.CLOUD_SIWC_OAUTH) {
			throw ApiException.invalid("UNSUPPORTED_CONNECTION_MODE", "Connection is not a Cloud ChatGPT connection.");
		}
		if (record.health() == ConnectionHealth.DISABLED) {
			throw ApiException.conflict("CONNECTION_DISABLED", "This connection is disabled.");
		}
		if (record.health() == ConnectionHealth.NEEDS_REAUTH) {
			throw ApiException.conflict("AUTH_EXPIRED", "Reconnect ChatGPT to continue.");
		}
		UUID principal = record.companyId() == null ? record.ownerUserId() : record.companyId();
		String payload = vault.decrypt(connectionId, record.scope(), principal,
			new SecretVaultService.SealedSecret(record.encryptedSecret(), record.secretIv()));
		OAuthTokens tokens = json.readValue(payload, OAuthTokens.class);
		if (record.accessExpiresAt() != null && record.accessExpiresAt().isAfter(Instant.now().plusSeconds(60))) {
			return tokens.accessToken();
		}
		if (TextUtils.isBlank(tokens.refreshToken())) {
			connections.markOAuthFailure(connectionId, ConnectionHealth.NEEDS_REAUTH, RunFailureKind.AUTH_EXPIRED,
				"Reconnect ChatGPT to refresh authorization.");
			throw ApiException.conflict("AUTH_EXPIRED", "Reconnect ChatGPT to continue.");
		}
		try {
			var refreshed = pkce.refreshAccessToken(properties.tokenUrl(), properties.clientId(),
				properties.clientSecret(), tokens.refreshToken());
			String nextRefresh = !TextUtils.isBlank(refreshed.refreshToken())
				? refreshed.refreshToken() : tokens.refreshToken();
			var sealed = vault.encrypt(connectionId, record.scope(), principal,
				json.writeValueAsString(new OAuthTokens(refreshed.accessToken(), nextRefresh)));
			String last4 = refreshed.accessToken().length() >= 4
				? refreshed.accessToken().substring(refreshed.accessToken().length() - 4) : "siwc";
			Instant nextExpiry = Instant.now().plusSeconds(Math.max(60L, refreshed.expiresInSec()));
			boolean updated = connections.updateOAuthTokensIfGeneration(connectionId, record.tokenGeneration(),
				new ConnectionRepository.ProtectedKey(sealed.ciphertext(), sealed.iv(), last4),
				nextExpiry, Instant.now());
			if (!updated) {
				// Another serialized transaction advanced the generation; reload the committed token.
				var latest = connections.lockOAuthConnection(connectionId).orElseThrow(ApiException::notFound);
				String latestPayload = vault.decrypt(connectionId, latest.scope(), principal,
					new SecretVaultService.SealedSecret(latest.encryptedSecret(), latest.secretIv()));
				return json.readValue(latestPayload, OAuthTokens.class).accessToken();
			}
			return refreshed.accessToken();
		} catch (Exception ex) {
			connections.markOAuthFailure(connectionId, ConnectionHealth.NEEDS_REAUTH, RunFailureKind.AUTH_EXPIRED,
				"ChatGPT session expired. Reconnect ChatGPT.");
			throw ApiException.conflict("AUTH_EXPIRED", "ChatGPT session expired. Reconnect ChatGPT.");
		}
	}
}
