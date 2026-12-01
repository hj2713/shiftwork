package com.shiftwork.run;

import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.domain.AuditEvent;
import com.shiftwork.governance.CostBudgetService;
import com.shiftwork.task.TaskService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(RunController.class)
@Import(AuthSecurityConfiguration.class)
class RunActivityCsvTest {

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private RunService runs;

	@MockitoBean
	private TaskService tasks;

	@MockitoBean
	private CostBudgetService costBudgets;

	@Test
	void exportsEscapedCsvForAgentActivity() throws Exception {
		Instant now = Instant.parse("2026-11-29T12:00:00Z");
		UUID sub = UUID.randomUUID();
		when(jwtDecoder.decode("user")).thenReturn(Jwt.withTokenValue("user")
			.header("alg", "ES256").issuer("https://issuer.example.test/auth/v1")
			.subject(sub.toString()).issuedAt(now).expiresAt(now.plusSeconds(300))
			.claim("role", "authenticated").claim("is_anonymous", false)
			.claim("email", "owner@shiftwork.test").claim("session_id", UUID.randomUUID().toString())
			.build());

		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID eventId = UUID.randomUUID();
		when(runs.activity(any(), eq(companyId), eq(agentId), isNull(), isNull(), isNull(), isNull(), isNull()))
			.thenReturn(List.of(new AuditEvent(eventId, companyId, agentId, null, null,
				"run.completed", "=CMD() \"quoted\"", sub, "Owner", "RUN", eventId, now)));

		mvc.perform(get("/api/companies/" + companyId + "/agents/" + agentId + "/activity")
				.param("export", "csv")
				.header(HttpHeaders.AUTHORIZATION, "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/csv; charset=utf-8"))
			.andExpect(content().string(containsString("\"'=CMD() \"\"quoted\"\"\"")));
	}
}
