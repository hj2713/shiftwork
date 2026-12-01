package com.shiftwork.chat;

import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ChatModels.*;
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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ChatController.class)
@Import({AuthSecurityConfiguration.class, ChatStreamService.class})
class ChatStreamServiceTest {
	@Autowired
	private MockMvc mvc;

	@Autowired
	private ChatStreamService streams;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private ChatService chat;

	@MockitoBean
	private ChatRunOrchestrator orchestrator;

	@Test
	void replaysMissedMessagesAndStoppingActiveRunsOnReconnect() throws Exception {
		Instant now = Instant.now();
		when(jwtDecoder.decode("user")).thenReturn(Jwt.withTokenValue("user")
			.header("alg", "ES256")
			.issuer("https://issuer.example.test/auth/v1")
			.subject(UUID.randomUUID().toString())
			.issuedAt(now)
			.expiresAt(now.plusSeconds(300))
			.claim("role", "authenticated")
			.claim("is_anonymous", false)
			.claim("email", "owner@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build());

		UUID companyId = UUID.randomUUID();
		UUID threadId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID msgId = UUID.randomUUID();

		var msg = new ChatMessage(msgId, threadId, 7L, ChatSenderKind.HUMAN, UUID.randomUUID(), null,
			"Owner", null, null, 0, "Stop please", null, null, now);
		var stopping = new AgentTraceSpan(runId, null, runId, msgId, agentId, "Researcher",
			ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY, BillingModel.API_METERED,
			RunStatus.RUNNING, true, 0, null, null, null, List.of(), false, "Stopped by owner.", now, null);

		when(chat.listMessages(any(), eq(companyId), eq(threadId), eq(6L), eq(200))).thenReturn(List.of(msg));
		when(chat.listActiveThreadTraces(any(), eq(companyId), eq(threadId))).thenReturn(List.of(stopping));

		var result = mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/stream")
				.header("Authorization", "Bearer user")
				.header("Last-Event-ID", "6")
				.accept(MediaType.TEXT_EVENT_STREAM))
			.andExpect(request().asyncStarted())
			.andReturn();

		streams.stop();
		result.getAsyncResult(2000);
		String body = mvc.perform(asyncDispatch(result))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();

		assertTrue(body.contains("id:7"), body);
		assertTrue(body.contains("event:chat.message"), body);
		assertTrue(body.contains("event:chat.run.started"), body);
		assertTrue(body.contains("event:chat.run.status"), body);
		assertTrue(body.contains("\"cancelRequested\":true"), body);
	}
}
