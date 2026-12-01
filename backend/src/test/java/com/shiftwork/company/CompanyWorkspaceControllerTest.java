package com.shiftwork.company;

import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.CompanyWorkspaceInfo;
import com.shiftwork.domain.WorkspaceMode;
import com.shiftwork.domain.WorkspaceReadiness;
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

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CompanyWorkspaceController.class)
@Import(AuthSecurityConfiguration.class)
class CompanyWorkspaceControllerTest {

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private CompanyWorkspaceService workspaces;

	@Test
	void requiresAuthenticationAndValidatesWorkspaceInputs() throws Exception {
		UUID companyId = UUID.randomUUID();
		mvc.perform(get("/api/companies/" + companyId + "/workspace")).andExpect(status().isUnauthorized());
		mvc.perform(patch("/api/companies/" + companyId + "/workspace")
				.contentType(MediaType.APPLICATION_JSON).content("{\"maxConcurrentRuns\":4}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/companies/" + companyId + "/workspace/prune")).andExpect(status().isUnauthorized());
		verifyNoInteractions(workspaces);

		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		mvc.perform(patch("/api/companies/" + companyId + "/workspace")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxConcurrentRuns\":0}"))
			.andExpect(status().isBadRequest());
		mvc.perform(patch("/api/companies/" + companyId + "/workspace")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxConcurrentRuns\":99}"))
			.andExpect(status().isBadRequest());
		verifyNoInteractions(workspaces);
	}

	@Test
	void returnsWorkspaceMetadataUpdatesConcurrencyAndPrunesStaleWorktrees() throws Exception {
		Jwt jwt = token("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);
		var user = new AuthenticatedUser(jwt.getIssuer().toString(), UUID.fromString(jwt.getSubject()),
			"owner@example.test", null, jwt.getIssuedAt());
		UUID companyId = UUID.randomUUID();
		var info = new CompanyWorkspaceInfo(
			companyId,
			WorkspaceMode.SHIFTWORK_MANAGED,
			WorkspaceReadiness.READY,
			"main",
			"0123456789abcdef0123456789abcdef01234567",
			1,
			List.of(new CompanyWorkspaceInfo.CommitSummary(
				"0123456789abcdef0123456789abcdef01234567",
				"0123456",
				"Initialize Shiftwork managed workspace",
				"Shiftwork",
				Instant.parse("2026-12-01T00:00:00Z")
			)),
			3,
			1,
			0,
			null,
			Instant.parse("2026-12-01T00:00:00Z"),
			null
		);
		when(workspaces.getForOwner(user, companyId)).thenReturn(info);
		when(workspaces.updateForOwner(user, companyId, 4, null)).thenReturn(new CompanyWorkspaceInfo(
			companyId, info.mode(), info.readiness(), info.defaultBranch(), info.headCommitSha(),
			info.commitCount(), info.recentCommits(), 4, 1, 0, null, info.initializedAt(), null
		));
		when(workspaces.pruneForOwner(user, companyId)).thenReturn(2);

		mvc.perform(get("/api/companies/" + companyId + "/workspace").header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.mode").value("SHIFTWORK_MANAGED"))
			.andExpect(jsonPath("$.readiness").value("READY"))
			.andExpect(jsonPath("$.defaultBranch").value("main"))
			.andExpect(jsonPath("$.commitCount").value(1))
			.andExpect(jsonPath("$.maxConcurrentRuns").value(3))
			.andExpect(jsonPath("$.activeRunCount").value(1))
			.andExpect(jsonPath("$.recentCommits[0].shortSha").value("0123456"));

		mvc.perform(patch("/api/companies/" + companyId + "/workspace")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxConcurrentRuns\":4}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.maxConcurrentRuns").value(4));

		mvc.perform(post("/api/companies/" + companyId + "/workspace/prune")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.prunedCount").value(2));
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
			.claim("email", "owner@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();
	}
}
