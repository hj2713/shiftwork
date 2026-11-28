package com.shiftwork.auth;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CurrentUserController.class)
@Import(AuthSecurityConfiguration.class)
class CurrentUserControllerTest {

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private CurrentUserService users;

	@Test
	void requiresABearerToken() throws Exception {
		mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
		verifyNoInteractions(users);
	}

	@Test
	void rejectsInvalidTokens() throws Exception {
		when(jwtDecoder.decode("invalid")).thenThrow(new BadJwtException("Invalid token"));
		mvc.perform(get("/api/me").header("Authorization", "Bearer invalid"))
			.andExpect(status().isUnauthorized());
		verifyNoInteractions(users);
	}

	@Test
	void rejectsAnAnonymousSupabaseSession() throws Exception {
		when(jwtDecoder.decode("anonymous")).thenReturn(token("anonymous", "authenticated", true));
		mvc.perform(get("/api/me").header("Authorization", "Bearer anonymous"))
			.andExpect(status().isUnauthorized());
		verifyNoInteractions(users);
	}

	@Test
	void rejectsAServiceRoleToken() throws Exception {
		when(jwtDecoder.decode("service")).thenReturn(token("service", "service_role", false));
		mvc.perform(get("/api/me").header("Authorization", "Bearer service"))
			.andExpect(status().isUnauthorized());
		verifyNoInteractions(users);
	}

	@Test
	void returnsTheProfileOfTheAuthenticatedUser() throws Exception {
		Jwt jwt = token("user", "authenticated", false);
		UUID id = UUID.randomUUID();
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		var user = new AuthenticatedUser(jwt.getIssuer().toString(), UUID.fromString(jwt.getSubject()),
			"hello@example.test", null, jwt.getIssuedAt());
		when(users.loadCurrentUser(user)).thenReturn(new CurrentUserProfile(id, "hello@example.test", "Himanshu",
			Instant.parse("2026-11-28T12:00:00Z"), null, null, false,
			new CurrentUserProfile.Activity(1, 1, 1, LocalDate.of(2026, 11, 28))));

		mvc.perform(get("/api/me").param("userId", UUID.randomUUID().toString())
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id.toString()))
			.andExpect(jsonPath("$.displayName").value("Himanshu"))
			.andExpect(jsonPath("$.activity.activeDaysLast7").value(1));
	}

	private static Jwt token(String value, String role, boolean anonymous) {
		Instant now = Instant.now();
		return Jwt.withTokenValue(value)
			.header("alg", "ES256")
			.issuer("https://issuer.example.test/auth/v1")
			.subject(UUID.randomUUID().toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim("role", role)
			.claim("is_anonymous", anonymous)
			.claim("email", "hello@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();
	}

}
