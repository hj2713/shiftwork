package com.shiftwork.security;

import com.shiftwork.common.security.CryptoUtils;
import com.shiftwork.common.util.HttpUtils;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared OAuth 2.0 Authorization Code + PKCE ({@code S256}) client helper used by
 * cloud AI provider OAuth and external tool OAuth flows.
 */
public final class OAuthPkceClient {

	public record TokenReply(String accessToken, String refreshToken, long expiresInSec) {}

	private final HttpClient http;
	private final JsonMapper json;

	public OAuthPkceClient(HttpClient http, JsonMapper json) {
		this.http = NullSafe.orGet(http, () -> HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build());
		this.json = NullSafe.requireNonNull(json, "json");
	}

	public static String buildAuthorizeUrl(String authorizeBaseUrl, Map<String, String> params) {
		StringBuilder url = new StringBuilder(authorizeBaseUrl);
		url.append(authorizeBaseUrl.contains("?") ? "&" : "?");
		boolean first = true;
		for (var entry : NullSafe.orEmpty(params).entrySet()) {
			if (!first) url.append('&');
			first = false;
			url.append(HttpUtils.urlEncodeUtf8(entry.getKey())).append('=').append(HttpUtils.urlEncodeUtf8(entry.getValue()));
		}
		return url.toString();
	}

	public static String resolveRedirectUri(String configuredRedirectUri, String configuredWebOrigin,
		String fallbackOrigin, String callbackPath) {
		if (!TextUtils.isBlank(configuredRedirectUri)) return configuredRedirectUri.strip();
		String base = !TextUtils.isBlank(configuredWebOrigin) ? configuredWebOrigin : fallbackOrigin;
		return HttpUtils.trimTrailingSlashes(base, "") + callbackPath;
	}

	public static String redirectTarget(String returnOrigin, UUID companyId, String queryParamPrefix,
		boolean connected, String reason) {
		String base = HttpUtils.trimTrailingSlashes(returnOrigin, "");
		String path = companyId != null ? "/companies/" + companyId + "/settings/connections" : "/";
		String query = connected
			? "?" + queryParamPrefix + "=connected"
			: "?" + queryParamPrefix + "=error&reason=" + HttpUtils.urlEncodeUtf8(TextUtils.defaultIfBlank(reason, "failed"));
		return base + path + query;
	}

	public static String generateStateToken() {
		return CryptoUtils.randomUrlToken(32);
	}

	public static String generateCodeVerifier() {
		return CryptoUtils.randomUrlToken(48);
	}

	public static String codeChallenge(String verifier) {
		return CryptoUtils.pkceS256Challenge(verifier);
	}

	public static String hashState(String state) {
		return CryptoUtils.sha256Hex(state);
	}

	public TokenReply exchangeAuthorizationCode(String tokenUrl, String clientId, String clientSecret,
		String code, String verifier, String redirectUri) throws IOException, InterruptedException {
		Map<String, String> form = new LinkedHashMap<>();
		form.put("grant_type", "authorization_code");
		form.put("client_id", clientId);
		if (!TextUtils.isBlank(clientSecret)) form.put("client_secret", clientSecret);
		form.put("code", code);
		form.put("redirect_uri", redirectUri);
		form.put("code_verifier", verifier);
		return postTokenForm(tokenUrl, form);
	}

	public TokenReply refreshAccessToken(String tokenUrl, String clientId, String clientSecret,
		String refreshToken) throws IOException, InterruptedException {
		Map<String, String> form = new LinkedHashMap<>();
		form.put("grant_type", "refresh_token");
		form.put("client_id", clientId);
		if (!TextUtils.isBlank(clientSecret)) form.put("client_secret", clientSecret);
		form.put("refresh_token", refreshToken);
		return postTokenForm(tokenUrl, form);
	}

	public TokenReply postTokenForm(String tokenUrl, Map<String, String> form) throws IOException, InterruptedException {
		StringBuilder body = new StringBuilder();
		boolean first = true;
		for (var entry : form.entrySet()) {
			if (!first) body.append('&');
			first = false;
			body.append(HttpUtils.urlEncodeUtf8(entry.getKey())).append('=').append(HttpUtils.urlEncodeUtf8(entry.getValue()));
		}
		var req = HttpRequest.newBuilder(URI.create(tokenUrl))
			.timeout(Duration.ofSeconds(20))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.header("Accept", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
			.build();
		var resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
			throw new IllegalStateException("OAuth token endpoint returned HTTP " + resp.statusCode());
		}
		JsonNode root = json.readTree(resp.body());
		String access = root.path("access_token").asString("");
		if (access.isBlank()) {
			throw new IllegalStateException("OAuth token response did not include access_token");
		}
		String refresh = root.path("refresh_token").asString("");
		long expiresIn = root.path("expires_in").asLong(3600L);
		return new TokenReply(access, refresh, expiresIn);
	}
}
