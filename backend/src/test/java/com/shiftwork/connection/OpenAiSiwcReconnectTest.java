package com.shiftwork.connection;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ConnectionRepository;
import com.shiftwork.database.repository.ConnectionRepository.OAuthStateRecord;
import com.shiftwork.database.repository.ConnectionRepository.OAuthTokenRecord;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import com.shiftwork.security.SecretVaultService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpenAiSiwcReconnectTest {

	@Test
	void reconnectsExistingCloudChatGptConnectionInPlacePreservingConnectionId() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/oauth/token", exchange -> {
			try (exchange) {
				byte[] body = "{\"access_token\":\"new-access-9999\",\"refresh_token\":\"new-refresh-8888\",\"expires_in\":3600}"
					.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();
		try {
			byte[] rawKey = new byte[32];
			for (int i = 0; i < rawKey.length; i++) rawKey[i] = (byte) (i + 1);
			SecretVaultService vault = new SecretVaultService(Base64.getEncoder().encodeToString(rawKey), new MockEnvironment());
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			ChatGptAuthProperties props = new ChatGptAuthProperties(new MockEnvironment(), vault, "local",
				false, false, "./data/test-storage", "http://localhost:5173",
				"oaiapp_client", "", base + "/authorize", base + "/oauth/token",
				"", base + "/responses", base + "/models");

			ConnectionRepository repo = mock(ConnectionRepository.class);
			CurrentUserService users = mock(CurrentUserService.class);
			UUID ownerId = UUID.randomUUID();
			UUID existingId = UUID.randomUUID();
			AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
				ownerId, "owner@shiftwork.test", "Owner", Instant.now());
			when(users.resolveOrCreateUserId(user)).thenReturn(ownerId);
			when(users.findUserId(user)).thenReturn(Optional.of(ownerId));

			var existingSummary = new ConnectionSummary(existingId, null, ownerId, "Owner", "Pinned ChatGPT",
				ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionScope.USER_PERSONAL,
				ConnectionHealth.NEEDS_REAUTH, "1111", null, null, null, null, Instant.now(),
				RunFailureKind.AUTH_EXPIRED, "Expired",
				RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH),
				Instant.now(), Instant.now());
			when(repo.findAccessible(ownerId, existingId)).thenReturn(Optional.of(existingSummary));

			AtomicReference<UUID> capturedStateId = new AtomicReference<>();
			AtomicReference<byte[]> capturedVerifier = new AtomicReference<>();
			AtomicReference<byte[]> capturedIv = new AtomicReference<>();
			AtomicReference<UUID> capturedReconnectId = new AtomicReference<>();
			doAnswer(inv -> {
				capturedStateId.set(inv.getArgument(0));
				capturedVerifier.set(inv.getArgument(7));
				capturedIv.set(inv.getArgument(8));
				capturedReconnectId.set(inv.getArgument(10));
				return null;
			}).when(repo).insertOAuthState(any(), eq(ownerId), any(), any(), anyBoolean(), any(), any(),
				any(), any(), any(), eq(existingId));

			ConnectionService service = new ConnectionService(repo, users, mock(CompanyService.class),
				vault, props, mock(LocalCliCredentialStore.class), true);
			OpenAiSiwcOAuthService oauth = new OpenAiSiwcOAuthService(props, service, vault, JsonMapper.builder().build());

			String authorizeUrl = oauth.startAuthorization(user, null, null, false,
				"http://localhost:5173", "http://127.0.0.1:8080", existingId);
			assertEquals(existingId, capturedReconnectId.get());

			String query = URI.create(authorizeUrl).getQuery();
			String state = null;
			for (String param : query.split("&")) {
				if (param.startsWith("state=")) state = param.substring("state=".length());
			}
			assertNotNull(state);

			when(repo.consumeOAuthState(anyString())).thenReturn(Optional.of(new OAuthStateRecord(
				capturedStateId.get(), ownerId, null, "ChatGPT subscription", false,
				"http://localhost:5173", capturedVerifier.get(), capturedIv.get(), existingId)));
			when(repo.lockOAuthConnection(existingId)).thenReturn(Optional.of(new OAuthTokenRecord(
				existingId, ownerId, null, ConnectionScope.USER_PERSONAL,
				ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionHealth.NEEDS_REAUTH, new byte[0], new byte[0], null)));
			when(repo.reconnectCloudOAuth(eq(existingId), eq(ownerId), any(), any(), any())).thenReturn(true);

			String redirect = oauth.handleCallback(state, "auth-code-123", null, "http://127.0.0.1:8080");
			assertTrue(redirect.contains("siwc=connected"), redirect);

			verify(repo).reconnectCloudOAuth(eq(existingId), eq(ownerId),
				argThat(key -> "9999".equals(key.last4())), any(), any());
			verify(repo, never()).insertCloudOAuth(any(), any(), any(), any());
		} finally {
			server.stop(0);
		}
	}

	@Test
	void rejectsReconnectForForeignOrNonSiwcConnection() {
		byte[] rawKey = new byte[32];
		SecretVaultService vault = new SecretVaultService(Base64.getEncoder().encodeToString(rawKey), new MockEnvironment());
		ChatGptAuthProperties props = new ChatGptAuthProperties(new MockEnvironment(), vault, "local",
			false, false, "./data/test-storage", "http://localhost:5173",
			"oaiapp_client", "", "https://auth.example.test/auth", "https://auth.example.test/token",
			"", "https://api.example.test/responses", "https://api.example.test/models");
		ConnectionRepository repo = mock(ConnectionRepository.class);
		CurrentUserService users = mock(CurrentUserService.class);
		UUID ownerId = UUID.randomUUID();
		UUID apiKeyId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(users.findUserId(user)).thenReturn(Optional.of(ownerId));

		var apiKeySummary = new ConnectionSummary(apiKeyId, null, ownerId, "Owner", "API Key",
			ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.USER_PERSONAL,
			ConnectionHealth.HEALTHY, "1234", null, null, null, null, Instant.now(), null, null,
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY),
			Instant.now(), Instant.now());
		when(repo.findAccessible(ownerId, apiKeyId)).thenReturn(Optional.of(apiKeySummary));

		ConnectionService service = new ConnectionService(repo, users, mock(CompanyService.class),
			vault, props, mock(LocalCliCredentialStore.class), true);
		OpenAiSiwcOAuthService oauth = new OpenAiSiwcOAuthService(props, service, vault, JsonMapper.builder().build());

		ApiException wrongMode = assertThrows(ApiException.class,
			() -> oauth.startAuthorization(user, null, null, false, "http://localhost:5173", "http://127.0.0.1:8080", apiKeyId));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, wrongMode.status());
		assertEquals("UNSUPPORTED_CONNECTION_MODE", wrongMode.code());

		UUID missingId = UUID.randomUUID();
		when(repo.findAccessible(ownerId, missingId)).thenReturn(Optional.empty());
		ApiException notFound = assertThrows(ApiException.class,
			() -> oauth.startAuthorization(user, null, null, false, "http://localhost:5173", "http://127.0.0.1:8080", missingId));
		assertEquals(HttpStatus.NOT_FOUND, notFound.status());
	}
}
