package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserProfile;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.database.CompanyRepository;
import com.shiftwork.database.UserRepository;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = "shiftwork.web-origin=http://localhost:5173")
@AutoConfigureMockMvc
class ShiftworkApplicationTests {

	private static final String COMPANIES = "/api/companies";
	private static final String WEB_ORIGIN = "http://localhost:5173";
	private static TestTokenIssuer tokenIssuer;

	@Autowired
	private CurrentUserService users;

	@Autowired
	private UserRepository profiles;

	@Autowired
	private CompanyRepository companies;

	@Autowired
	private PostgreSQLContainer postgres;

	@Autowired
	private MockMvc mvc;

	@DynamicPropertySource
	static void configureIssuer(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		registry.add("SHIFTWORK_AUTH_ISSUER_URI", tokenIssuer::issuer);
	}

	@AfterAll
	static void stopIssuer() {
		if (tokenIssuer != null) tokenIssuer.close();
	}

	static boolean isDockerAvailable() {
		return DockerClientFactory.instance().isDockerAvailable();
	}

	@Test
	void contextLoads() {
	}

	@Test
	void provisionsOneUserPerIdentityAndCountsDistinctUtcDays() {
		UUID subject = UUID.randomUUID();
		Instant now = Instant.now();
		String issuer = tokenIssuer.issuer();
		var original = new AuthenticatedUser(issuer, subject, "hello@example.test", "Original Name", now);
		CurrentUserProfile first = users.loadCurrentUser(original);
		var today = first.activity().lastActiveOn();
		var identity = new UserRepository.Identity(issuer, subject, original.email(), original.displayName(), now);
		for (int daysAgo : new int[] {6, 7, 13, 14, 89, 90}) {
			profiles.loadAndRecordActivity(identity, today.minusDays(daysAgo));
		}

		CurrentUserProfile updated = users.loadCurrentUser(
			new AuthenticatedUser(issuer, subject, "new@example.test", "New Name", now.plusSeconds(1)));
		CurrentUserProfile repeated = users.loadCurrentUser(original);
		CurrentUserProfile otherUser = users.loadCurrentUser(
			new AuthenticatedUser(issuer, UUID.randomUUID(), "new@example.test", "Another User", now));

		assertEquals(first.id(), updated.id());
		assertEquals(first.joinedAt(), updated.joinedAt());
		assertEquals("new@example.test", updated.email());
		assertEquals("New Name", updated.displayName());
		assertEquals(new CurrentUserProfile.Activity(2, 4, 6, today), updated.activity());
		assertEquals(updated, repeated);
		assertNotEquals(first.id(), otherUser.id());
		assertEquals(new CurrentUserProfile.Activity(1, 1, 1, today), otherUser.activity());
	}

	@Test
	void createsPrivateCompaniesBeforeProfileReadAndKeepsAccountsIsolated() throws Exception {
		String owner = "Bearer " + tokenIssuer.sign(claims -> {});
		String other = "Bearer " + tokenIssuer.sign(claims -> {});

		String ownerLocation = mvc.perform(post(COMPANIES).header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"name":"  First company  ","goal":"  Ship the demo  "}
					"""))
			.andExpect(status().isCreated())
			.andExpect(header().exists("Location"))
			.andExpect(jsonPath("$.name").value("First company"))
			.andExpect(jsonPath("$.goal").value("Ship the demo"))
			.andReturn().getResponse().getHeader("Location");

		mvc.perform(get(COMPANIES).header(HttpHeaders.AUTHORIZATION, other))
			.andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
		mvc.perform(post(COMPANIES).header(HttpHeaders.AUTHORIZATION, other)
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Other company\"}"))
			.andExpect(status().isCreated());

		mvc.perform(get(ownerLocation).header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("First company"))
			.andExpect(jsonPath("$.goal").value("Ship the demo"))
			.andExpect(jsonPath("$.summary.agentCount").value(0))
			.andExpect(jsonPath("$.summary.taskCount").value(0))
			.andExpect(jsonPath("$.summary.documentCount").value(0));
		mvc.perform(get(ownerLocation).header(HttpHeaders.AUTHORIZATION, other))
			.andExpect(status().isNotFound());
		mvc.perform(patch(ownerLocation).header(HttpHeaders.AUTHORIZATION, other)
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Hijacked\",\"goal\":\"Nope\"}"))
			.andExpect(status().isNotFound());
		mvc.perform(patch(ownerLocation).header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"  Renamed company  \",\"goal\":\"  Updated goal  \"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Renamed company"))
			.andExpect(jsonPath("$.goal").value("Updated goal"));
		mvc.perform(get(ownerLocation).header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Renamed company"))
			.andExpect(jsonPath("$.goal").value("Updated goal"));
		mvc.perform(patch(ownerLocation).header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Renamed company\",\"goal\":\"   \"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Renamed company"))
			.andExpect(jsonPath("$.goal").value(nullValue()));
		mvc.perform(get(ownerLocation).header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.goal").value(nullValue()));
		mvc.perform(get(COMPANIES).header(HttpHeaders.AUTHORIZATION, other))
			.andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].name").value("Other company"));
		mvc.perform(get(COMPANIES).header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].name").value("Renamed company"));
		mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.activity.activeDaysLast7").value(1))
			.andExpect(jsonPath("$.onboardingCompleted").value(false));
		mvc.perform(put("/api/me/profile").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"displayName\":\"Owner Name\",\"projectType\":\"SOFTWARE\",\"workStyle\":\"PLAN_AHEAD\"}"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.id").exists())
			.andExpect(jsonPath("$.email").value("same-email@example.test"))
			.andExpect(jsonPath("$.displayName").value("Owner Name"))
			.andExpect(jsonPath("$.projectType").value("SOFTWARE"))
			.andExpect(jsonPath("$.workStyle").value("PLAN_AHEAD"))
			.andExpect(jsonPath("$.onboardingCompleted").value(true));
		mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.onboardingCompleted").value(true));
	}

	@Test
	void companyRoutesRequireAuthenticationAndValidateInput() throws Exception {
		String owner = "Bearer " + tokenIssuer.sign(claims -> {});
		String companyLocation = mvc.perform(post(COMPANIES).header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Validation target\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getHeader("Location");

		mvc.perform(get(COMPANIES)).andExpect(status().isUnauthorized());
		mvc.perform(get(COMPANIES + "/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
		mvc.perform(post(COMPANIES).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Example\"}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(patch(companyLocation).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Example\"}"))
			.andExpect(status().isUnauthorized());

		String overLengthName = "a".repeat(121);
		String overLengthGoal = "g".repeat(4001);
		for (String invalidPayload : List.of(
			"{\"name\":\"   \"}",
			"{\"name\":\"" + overLengthName + "\"}",
			"{\"name\":\"Valid\",\"goal\":\"" + overLengthGoal + "\"}",
			"{\"name\":\"Bad\\u0000name\"}",
			"{\"name\":\"Valid\",\"goal\":\"Bad\\u0000goal\"}")) {
			mvc.perform(post(COMPANIES).header(HttpHeaders.AUTHORIZATION, owner)
					.contentType(MediaType.APPLICATION_JSON).content(invalidPayload))
				.andExpect(status().isBadRequest());
			mvc.perform(patch(companyLocation).header(HttpHeaders.AUTHORIZATION, owner)
					.contentType(MediaType.APPLICATION_JSON).content(invalidPayload))
				.andExpect(status().isBadRequest());
		}

		mvc.perform(get(COMPANIES + "/invalid-uuid").header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isBadRequest());
		mvc.perform(patch(COMPANIES + "/invalid-uuid").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Valid\"}"))
			.andExpect(status().isBadRequest());
		mvc.perform(put("/api/me/profile").contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(put("/api/me/profile").header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"displayName\":\"Owner\",\"projectType\":\"INVALID\",\"workStyle\":\"PLAN_AHEAD\"}"))
			.andExpect(status().isBadRequest());
	}

	@Test
	void companyInsertRollsBackWhenOwnerMembershipCannotBeSaved() throws Exception {
		String name = "Company without a valid owner " + UUID.randomUUID();
		assertThrows(RuntimeException.class, () -> companies.createOwnedCompany(UUID.randomUUID(), name, null));

		try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var query = connection.prepareStatement("SELECT count(*) FROM shiftwork_company.companies WHERE name = ?")) {
			query.setString(1, name);
			try (var rows = query.executeQuery()) {
				rows.next();
				assertEquals(0, rows.getInt(1));
			}
		}
	}

	@Test
	void rejectsTokensWithAnInvalidSignatureIssuerAudienceOrExpiration() throws Exception {
		String valid = tokenIssuer.sign(claims -> {});
		int signatureStart = valid.lastIndexOf('.') + 1;
		String tampered = valid.substring(0, signatureStart) + (valid.charAt(signatureStart) == 'A' ? 'B' : 'A')
			+ valid.substring(signatureStart + 1);
		for (String token : List.of(tampered,
			tokenIssuer.sign(claims -> claims.issuer("https://another-issuer.example/auth/v1")),
			tokenIssuer.sign(claims -> claims.audience("another-app")),
			tokenIssuer.sign(claims -> claims.expirationTime(Date.from(Instant.now().minusSeconds(120)))))) {
			mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
				.andExpect(status().isUnauthorized());
		}
	}

	@Test
	void allowsOnlyTheConfiguredBrowserOriginAndStillRequiresAuth() throws Exception {
		for (String method : List.of("POST", "PUT", "PATCH")) {
			String path = "POST".equals(method) ? COMPANIES : COMPANIES + "/" + UUID.randomUUID();
			mvc.perform(options(path).header(HttpHeaders.ORIGIN, WEB_ORIGIN)
					.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method)
					.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type"))
				.andExpect(status().isOk()).andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN));
			mvc.perform(options(path).header(HttpHeaders.ORIGIN, "https://unrelated.example")
					.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method))
				.andExpect(status().isForbidden()).andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
		}
		mvc.perform(get(COMPANIES).header(HttpHeaders.ORIGIN, WEB_ORIGIN))
			.andExpect(status().isUnauthorized())
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN));
	}

}
