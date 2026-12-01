package com.shiftwork.tools;

import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.domain.ChatModels.AgentToolGrantView;
import com.shiftwork.domain.ChatModels.ToolConnectionSummary;
import com.shiftwork.domain.ToolConnectionStatus;
import com.shiftwork.domain.ToolKind;
import java.time.Instant;
import java.util.List;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({ToolConnectionController.class, GoogleGmailOAuthController.class})
@Import(AuthSecurityConfiguration.class)
class ToolConnectionControllerTest {
	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private ToolGrantService grants;

	@MockitoBean
	private GoogleGmailOAuthService gmailOAuth;

	@Test
	void requiresAuthForToolsAndAllowsPublicCallback() throws Exception {
		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();

		mvc.perform(get("/api/companies/" + companyId + "/tools/gmail/available")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/companies/" + companyId + "/tools/gmail/start")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/companies/" + companyId + "/tools/connections")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/companies/" + companyId + "/agents/" + agentId + "/tool-grants")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/oauth/google-gmail/authorize").param("companyId", companyId.toString()))
			.andExpect(status().isUnauthorized());
		verifyNoInteractions(grants, gmailOAuth);

		when(gmailOAuth.handleCallback(eq("state-1"), eq("code-1"), any(), any()))
			.thenReturn("http://localhost:5173/companies/" + companyId + "/settings/connections?gmail=connected");
		mvc.perform(get("/api/oauth/google-gmail/callback").param("state", "state-1").param("code", "code-1"))
			.andExpect(status().isFound())
			.andExpect(header().string("Location",
				"http://localhost:5173/companies/" + companyId + "/settings/connections?gmail=connected"));
	}

	@Test
	void managesGmailConnectionsAndPerAgentToolGrants() throws Exception {
		Jwt jwt = jwt("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);

		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID connId = UUID.randomUUID();
		UUID grantId = UUID.randomUUID();
		Instant now = Instant.now();

		when(gmailOAuth.isAvailable()).thenReturn(true);
		when(gmailOAuth.startAuthorization(any(), eq(companyId), eq("http://localhost:5173"), any()))
			.thenReturn("https://accounts.google.com/o/oauth2/v2/auth?state=abc");
		when(grants.listMyConnections(any(), eq(companyId))).thenReturn(List.of(
			new ToolConnectionSummary(connId, companyId, ToolKind.GMAIL_READONLY, "alice@gmail.com",
				ToolConnectionStatus.CONNECTED, now)));
		var grant = new AgentToolGrantView(grantId, agentId, connId, ToolKind.GMAIL_READONLY,
			"alice@gmail.com", 3L, now);
		when(grants.upsertAgentGrant(any(), eq(companyId), eq(agentId), eq(connId), eq(3L))).thenReturn(grant);
		when(grants.listAgentGrants(any(), eq(companyId), eq(agentId))).thenReturn(List.of(grant));

		mvc.perform(get("/api/companies/" + companyId + "/tools/gmail/available")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.configured").value(true));

		mvc.perform(post("/api/companies/" + companyId + "/tools/gmail/start")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"returnOrigin\":\"http://localhost:5173\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.authorizeUrl").value("https://accounts.google.com/o/oauth2/v2/auth?state=abc"));

		mvc.perform(get("/api/companies/" + companyId + "/tools/connections")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].accountLabel").value("alice@gmail.com"));

		mvc.perform(put("/api/companies/" + companyId + "/agents/" + agentId + "/tool-grants")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"toolConnectionId\":\"" + connId + "\",\"capabilityMask\":3}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.capabilityMask").value(3));

		mvc.perform(get("/api/companies/" + companyId + "/agents/" + agentId + "/tool-grants")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(grantId.toString()));

		mvc.perform(delete("/api/companies/" + companyId + "/agents/" + agentId + "/tool-grants/" + grantId)
				.header("Authorization", "Bearer user"))
			.andExpect(status().isNoContent());
		verify(grants).deleteAgentGrant(any(), eq(companyId), eq(agentId), eq(grantId));

		mvc.perform(delete("/api/companies/" + companyId + "/tools/connections/" + connId)
				.header("Authorization", "Bearer user"))
			.andExpect(status().isNoContent());
		verify(grants).deleteMyConnection(any(), eq(companyId), eq(connId));
	}

	private static Jwt jwt(String value) {
		Instant now = Instant.now();
		return Jwt.withTokenValue(value)
			.header("alg", "ES256")
			.issuer("https://issuer.example.test/auth/v1")
			.subject(UUID.randomUUID().toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim("role", "authenticated")
			.claim("is_anonymous", false)
			.claim("email", "alice@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();
	}
}
