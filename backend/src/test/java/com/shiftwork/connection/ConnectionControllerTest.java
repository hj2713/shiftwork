package com.shiftwork.connection;

import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({ConnectionController.class, OpenAiSiwcOAuthController.class})
@Import(AuthSecurityConfiguration.class)
class ConnectionControllerTest {

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private ConnectionService connections;

	@MockitoBean
	private LocalCliSubscriptionService localCliSubscriptions;

	@MockitoBean
	private OpenAiSiwcOAuthService oauth;

	@MockitoBean
	private ChatGptAuthProperties authProperties;

	@Test
	void requiresAuthForConnectionCapabilitiesAndLocalLogin() throws Exception {
		mvc.perform(get("/api/me/connections/capabilities")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/me/connections/local-chatgpt/start")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/me/connections/local-subscriptions/claude/start")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/me/connections/local-subscriptions/antigravity/start")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/me/connections/siwc/start")).andExpect(status().isUnauthorized());
		verifyNoInteractions(connections, localCliSubscriptions, oauth);
	}

	@Test
	void exposesCapabilitiesAndLocalDeviceLoginLifecycle() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		var user = authenticatedUser(jwt);
		UUID attemptId = UUID.randomUUID();
		Instant expires = Instant.now().plusSeconds(300);

		when(connections.capabilities()).thenReturn(new ConnectionService.Capabilities(true, true, false));
		when(localCliSubscriptions.startCodexAttempt(user)).thenReturn(new LocalCliSubscriptionService.DeviceAttemptView(
			attemptId, LocalCliSubscriptionService.AttemptStatus.SIGN_IN_REQUIRED,
			"https://auth.openai.com/codex/device", "ABCD-12345", expires, null));
		when(localCliSubscriptions.getCodexAttempt(user, attemptId)).thenReturn(new LocalCliSubscriptionService.DeviceAttemptView(
			attemptId, LocalCliSubscriptionService.AttemptStatus.READY,
			"https://auth.openai.com/codex/device", "ABCD-12345", expires, null));
		var summary = new ConnectionSummary(UUID.randomUUID(), null, user.subject(), "Owner", "My ChatGPT",
			ProviderKind.OPENAI, ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION, ConnectionScope.USER_PERSONAL,
			ConnectionHealth.HEALTHY, null, null, null, null, null, Instant.now(), null, null,
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION),
			Instant.now(), Instant.now());
		when(localCliSubscriptions.completeCodexAttempt(user, attemptId, "My ChatGPT", true)).thenReturn(summary);

		mvc.perform(get("/api/me/connections/capabilities").header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.localChatGptLoginAvailable").value(true))
			.andExpect(jsonPath("$.localCodexCliAvailable").value(true))
			.andExpect(jsonPath("$.cloudChatGptOAuthAvailable").value(false));

		mvc.perform(post("/api/me/connections/local-chatgpt/start").header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.attemptId").value(attemptId.toString()))
			.andExpect(jsonPath("$.status").value("SIGN_IN_REQUIRED"))
			.andExpect(jsonPath("$.userCode").value("ABCD-12345"));

		mvc.perform(get("/api/me/connections/local-chatgpt/attempts/" + attemptId).header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("READY"));

		mvc.perform(post("/api/me/connections/local-chatgpt/attempts/" + attemptId + "/complete")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"label\":\"My ChatGPT\",\"isDefault\":true}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.authKind").value("LOCAL_CHATGPT_SUBSCRIPTION"))
			.andExpect(jsonPath("$.health").value("HEALTHY"));

		mvc.perform(delete("/api/me/connections/local-chatgpt/attempts/" + attemptId)
				.header("Authorization", "Bearer user"))
			.andExpect(status().isNoContent());
		verify(localCliSubscriptions).cancelCodexAttempt(user, attemptId);
	}

	@Test
	void supportsClaudeAndAntigravityLocalSubscriptionAuthFlow() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		var user = authenticatedUser(jwt);
		UUID attemptId = UUID.randomUUID();
		Instant expires = Instant.now().plusSeconds(300);

		when(localCliSubscriptions.startAttempt(user, CliKind.CLAUDE))
			.thenReturn(new LocalCliSubscriptionService.AttemptView(
				attemptId, LocalCliSubscriptionService.AttemptStatus.SIGN_IN_REQUIRED,
				"https://claude.com/cai/oauth/authorize?code=true", true, expires, null));
		when(localCliSubscriptions.submitCode(user, CliKind.CLAUDE, attemptId, "auth-code#state"))
			.thenReturn(new LocalCliSubscriptionService.AttemptView(
				attemptId, LocalCliSubscriptionService.AttemptStatus.READY,
				"https://claude.com/cai/oauth/authorize?code=true", false, expires, null));
		var claudeConn = new ConnectionSummary(UUID.randomUUID(), null, user.subject(), "Owner", "My Claude",
			ProviderKind.ANTHROPIC, ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION, ConnectionScope.USER_PERSONAL,
			ConnectionHealth.HEALTHY, null, null, null, null, null, Instant.now(), null, null,
			RuntimeCapabilities.forMode(ProviderKind.ANTHROPIC, ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION),
			Instant.now(), Instant.now());
		when(localCliSubscriptions.completeAttempt(user, CliKind.CLAUDE, attemptId, "My Claude", true))
			.thenReturn(claudeConn);

		mvc.perform(post("/api/me/connections/local-subscriptions/claude/start").header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("SIGN_IN_REQUIRED"))
			.andExpect(jsonPath("$.awaitingCode").value(true));

		mvc.perform(post("/api/me/connections/local-subscriptions/claude/attempts/" + attemptId + "/code")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"code\":\"auth-code#state\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("READY"));

		mvc.perform(post("/api/me/connections/local-subscriptions/claude/attempts/" + attemptId + "/complete")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"label\":\"My Claude\",\"isDefault\":true}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.authKind").value("LOCAL_CLAUDE_SUBSCRIPTION"))
			.andExpect(jsonPath("$.provider").value("ANTHROPIC"));
	}

	@Test
	void startsAndCompletesSiwcOAuthRedirect() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		when(oauth.startAuthorization(any(), eq(null), eq("Work ChatGPT"), eq(true), eq("http://localhost:5173"), any()))
			.thenReturn("https://auth.openai.com/api/accounts/authorize?client_id=oaiapp_123");
		when(oauth.handleCallback(eq("state-1"), eq("code-1"), eq(null), any()))
			.thenReturn("http://localhost:5173/companies/123/settings/connections?siwc=connected");

		mvc.perform(post("/api/me/connections/siwc/start")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"label\":\"Work ChatGPT\",\"isDefault\":true,\"returnOrigin\":\"http://localhost:5173\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.authorizeUrl").value("https://auth.openai.com/api/accounts/authorize?client_id=oaiapp_123"));

		mvc.perform(get("/api/oauth/openai-siwc/callback").param("state", "state-1").param("code", "code-1"))
			.andExpect(status().isFound())
			.andExpect(header().string("Location", "http://localhost:5173/companies/123/settings/connections?siwc=connected"));
	}

	private static AuthenticatedUser authenticatedUser(Jwt jwt) {
		return new AuthenticatedUser(jwt.getIssuer().toString(), UUID.fromString(jwt.getSubject()),
			"hello@example.test", null, jwt.getIssuedAt());
	}

	private static Jwt token(String value) {
		Instant now = Instant.now();
		return Jwt.withTokenValue(value)
			.header("alg", "ES256")
			.issuer("https://issuer.example.test/auth/v1")
			.subject(UUID.randomUUID().toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim("role", "authenticated")
			.claim("is_anonymous", false)
			.claim("email", "hello@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();
	}
}
