package com.shiftwork.company;

import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.auth.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CompanyController.class)
@Import(AuthSecurityConfiguration.class)
class CompanyControllerTest {

	private static final String COMPANIES = "/api/companies";

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private CompanyService companies;

	@Test
	void requiresAuthenticationForAllCompanyEndpoints() throws Exception {
		UUID companyId = UUID.randomUUID();
		mvc.perform(get(COMPANIES)).andExpect(status().isUnauthorized());
		mvc.perform(get(COMPANIES + "/" + companyId)).andExpect(status().isUnauthorized());
		mvc.perform(post(COMPANIES).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Example\"}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(patch(COMPANIES + "/" + companyId).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Updated\"}"))
			.andExpect(status().isUnauthorized());
		verifyNoInteractions(companies);
	}

	@Test
	void createsListsOpensAndUpdatesOwnedCompanies() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		var user = authenticatedUser(jwt);
		UUID companyId = UUID.randomUUID();
		Instant createdAt = Instant.parse("2026-11-28T12:00:00Z");
		var created = new CompanyProfile(companyId, "Acme", "Ship v1", createdAt);
		var updated = new CompanyProfile(companyId, "Acme Labs", "Ship v2", createdAt);

		when(companies.create(user, "Acme", "Ship v1")).thenReturn(created);
		when(companies.list(user)).thenReturn(List.of(created));
		when(companies.open(user, companyId)).thenReturn(Optional.of(CompanyWorkspace.from(created)));
		when(companies.update(user, companyId, "Acme Labs", "Ship v2")).thenReturn(Optional.of(updated));

		mvc.perform(post(COMPANIES).header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Acme\",\"goal\":\"Ship v1\"}"))
			.andExpect(status().isCreated())
			.andExpect(header().string("Location", COMPANIES + "/" + companyId))
			.andExpect(jsonPath("$.id").value(companyId.toString()))
			.andExpect(jsonPath("$.name").value("Acme"))
			.andExpect(jsonPath("$.goal").value("Ship v1"));

		mvc.perform(get(COMPANIES).header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].name").value("Acme"));

		mvc.perform(get(COMPANIES + "/" + companyId).header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(companyId.toString()))
			.andExpect(jsonPath("$.name").value("Acme"))
			.andExpect(jsonPath("$.goal").value("Ship v1"))
			.andExpect(jsonPath("$.summary.agentCount").value(0))
			.andExpect(jsonPath("$.summary.taskCount").value(0))
			.andExpect(jsonPath("$.summary.documentCount").value(0));

		mvc.perform(patch(COMPANIES + "/" + companyId).header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Acme Labs\",\"goal\":\"Ship v2\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(companyId.toString()))
			.andExpect(jsonPath("$.name").value("Acme Labs"))
			.andExpect(jsonPath("$.goal").value("Ship v2"));
	}

	@Test
	void returnsNotFoundWhenCompanyIsMissingOrNotOwned() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		var user = authenticatedUser(jwt);
		UUID companyId = UUID.randomUUID();
		when(companies.open(user, companyId)).thenReturn(Optional.empty());
		when(companies.update(user, companyId, "Updated", null)).thenReturn(Optional.empty());

		mvc.perform(get(COMPANIES + "/" + companyId).header("Authorization", "Bearer user"))
			.andExpect(status().isNotFound());
		mvc.perform(patch(COMPANIES + "/" + companyId).header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Updated\"}"))
			.andExpect(status().isNotFound());
	}

	@Test
	void rejectsInvalidCompanyPayloadsAndPathIds() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		UUID companyId = UUID.randomUUID();

		String tooLongName = "a".repeat(121);
		String tooLongGoal = "g".repeat(4001);
		for (String payload : List.of(
			"{}",
			"{\"name\":\"   \"}",
			"{\"name\":\"" + tooLongName + "\"}",
			"{\"name\":\"Valid\",\"goal\":\"" + tooLongGoal + "\"}",
			"{\"name\":\"Bad\\u0000name\"}",
			"{\"name\":\"Valid\",\"goal\":\"Bad\\u0000goal\"}")) {
			mvc.perform(post(COMPANIES).header("Authorization", "Bearer user")
					.contentType(MediaType.APPLICATION_JSON).content(payload))
				.andExpect(status().isBadRequest());
			mvc.perform(patch(COMPANIES + "/" + companyId).header("Authorization", "Bearer user")
					.contentType(MediaType.APPLICATION_JSON).content(payload))
				.andExpect(status().isBadRequest());
		}

		mvc.perform(get(COMPANIES + "/not-a-uuid").header("Authorization", "Bearer user"))
			.andExpect(status().isBadRequest());
		mvc.perform(patch(COMPANIES + "/not-a-uuid").header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Valid\"}"))
			.andExpect(status().isBadRequest());
		verifyNoInteractions(companies);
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
