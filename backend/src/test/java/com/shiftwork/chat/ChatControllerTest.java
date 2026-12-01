package com.shiftwork.chat;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthSecurityConfiguration;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.TaskRepository;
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ChatController.class)
@Import(AuthSecurityConfiguration.class)
class ChatControllerTest {
	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private ChatService chat;

	@MockitoBean
	private ChatRunOrchestrator orchestrator;

	@MockitoBean
	private ChatStreamService streams;

	@Test
	void requiresAuthOnAllChatEndpoints() throws Exception {
		UUID companyId = UUID.randomUUID();
		UUID threadId = UUID.randomUUID();
		UUID messageId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();

		mvc.perform(get("/api/companies/" + companyId + "/chat/threads")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/companies/" + companyId + "/chat/threads")
			.contentType(MediaType.APPLICATION_JSON).content("{\"threadKind\":\"COMPANY_CHANNEL\"}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages"))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages/" + messageId + "/replies"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages")
			.contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Hi\"}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/companies/" + companyId + "/chat/messages/" + messageId + "/turn-into-task"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + threadId + "/cancel"))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/traces"))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId + "/log"))
			.andExpect(status().isUnauthorized());
		verifyNoInteractions(chat, orchestrator, streams);
	}

	@Test
	void supportsThreadMessageTurnIntoTaskTraceAndLogEndpoints() throws Exception {
		Jwt jwt = jwt("user");
		when(jwtDecoder.decode("user")).thenReturn(jwt);

		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID threadId = UUID.randomUUID();
		UUID messageId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		Instant now = Instant.now();

		var participant = new ChatParticipantAgent(agentId, "Writer", "writer", "Technical Writer",
			AgentStatus.ACTIVE, "cap-v1", "tangerine-cobalt");
		var thread = new ChatThreadSummary(threadId, companyId, ChatThreadKind.AGENT_DM, "Writer",
			agentId, null, List.of(participant), 0L, null, now);

		when(chat.createThread(any(), eq(companyId), eq(ChatThreadKind.AGENT_DM), any(), eq(agentId), any(), any(), eq(true)))
			.thenReturn(new ChatService.ThreadCreationResult(thread, true));
		when(chat.listThreads(any(), eq(companyId), any(), any())).thenReturn(List.of(thread));

		var userMsg = new ChatMessage(messageId, threadId, 1L, ChatSenderKind.HUMAN, UUID.randomUUID(), null,
			"Owner", null, null, 0, "Hello @writer", null, null, now);
		var triggered = new ChatTriggeredRun(runId, agentId, "Writer", RunStatus.QUEUED, 0, runId);
		when(orchestrator.postHumanMessage(any(), eq(companyId), eq(threadId), eq("Hello @writer"), any(), any()))
			.thenReturn(new ChatRunOrchestrator.PostChatMessageResponse(userMsg, List.of(triggered)));

		when(chat.turnIntoTask(any(), eq(companyId), eq(messageId), eq("Follow up"), eq(agentId), eq(TaskPriority.HIGH)))
			.thenReturn(new TaskRepository.Summary(taskId, companyId, "SW-1", "Follow up", TaskStatus.TODO,
				TaskPriority.HIGH, agentId, "Writer", null, null, now));
		when(chat.turnIntoTask(any(), eq(companyId), eq(messageId), isNull(), isNull(), isNull()))
			.thenThrow(ApiException.conflict("MESSAGE_ALREADY_LINKED_TO_TASK", "Already linked"));

		var traceSpan = new AgentTraceSpan(runId, null, runId, messageId, agentId, "Writer", ProviderKind.OPENAI,
			ConnectionAuthKind.SERVER_API_KEY, BillingModel.API_METERED, RunStatus.SUCCEEDED, false, 0, 120L,
			45L, 25L, List.of(), true, null, now, now);
		when(chat.listTraces(any(), eq(companyId), eq(threadId))).thenReturn(List.of(traceSpan));
		when(chat.listActiveThreadTraces(any(), eq(companyId), eq(threadId))).thenReturn(List.of());
		when(chat.getRunExecutionLog(any(), eq(companyId), eq(runId))).thenReturn(
			new ChatService.RunLogResult(runId, true, List.of(new RunLogEntry(now, "output", "Done"))));
		when(chat.listMessages(any(), eq(companyId), eq(threadId), eq(0L), eq(200))).thenReturn(List.of(userMsg));
		when(chat.listMessages(any(), eq(companyId), eq(threadId), isNull(), eq(10L), isNull(), eq(50)))
			.thenReturn(List.of(userMsg));
		when(chat.listMessages(any(), eq(companyId), eq(threadId), isNull(), isNull(), eq(messageId), eq(20)))
			.thenReturn(List.of(userMsg));
		var replyMsg = new ChatMessage(UUID.randomUUID(), threadId, 2L, ChatSenderKind.AGENT, null, agentId,
			"Writer", messageId, 0, runId, 0, "Direct reply", List.of(), null, null, now);
		when(chat.listDirectReplies(any(), eq(companyId), eq(threadId), eq(messageId), isNull(), isNull()))
			.thenReturn(new ChatMessageRepliesResponse(userMsg, List.of(replyMsg), 1, false, null));
		when(orchestrator.activeStreamedParts(threadId)).thenReturn(java.util.Map.of());
		when(streams.open(eq(threadId), any(), any(), any())).thenReturn(new SseEmitter());

		var stoppingSpan = new AgentTraceSpan(runId, null, runId, messageId, agentId, "Writer", ProviderKind.OPENAI,
			ConnectionAuthKind.SERVER_API_KEY, BillingModel.API_METERED, RunStatus.RUNNING, true, 0, null,
			null, null, List.of(), false, "Stopped by owner.", now, null);
		var sysMsg = new ChatMessage(UUID.randomUUID(), threadId, 2L, ChatSenderKind.SYSTEM, null, null,
			"System", null, null, 0, "Stopping Writer.", null, null, now);
		when(orchestrator.cancelThreadRuns(any(), eq(companyId), eq(threadId), isNull(), eq(true)))
			.thenReturn(new CancelChatRunsResponse(threadId, true, List.of(stoppingSpan), List.of(), List.of(), sysMsg));
		when(orchestrator.cancelThreadRuns(any(), eq(companyId), eq(threadId), eq(List.of(runId)), eq(false)))
			.thenReturn(new CancelChatRunsResponse(threadId, false, List.of(stoppingSpan), List.of(), List.of(), sysMsg));

		mvc.perform(post("/api/companies/" + companyId + "/chat/threads")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"threadKind\":\"AGENT_DM\",\"primaryAgentId\":\"" + agentId + "\",\"reuseExisting\":true}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(threadId.toString()))
			.andExpect(jsonPath("$.participantAgents[0].slug").value("writer"));

		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"body\":\"Hello @writer\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.userMessage.seq").value(1))
			.andExpect(jsonPath("$.triggeredRuns[0].runId").value(runId.toString()));

		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"body\":\"   \"}"))
			.andExpect(status().isBadRequest());

		mvc.perform(post("/api/companies/" + companyId + "/chat/messages/" + messageId + "/turn-into-task")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"Follow up\",\"assignedAgentId\":\"" + agentId + "\",\"priority\":\"HIGH\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.issueKey").value("SW-1"));

		mvc.perform(post("/api/companies/" + companyId + "/chat/messages/" + messageId + "/turn-into-task")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isConflict());

		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/traces")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].billingModel").value("API_METERED"))
			.andExpect(jsonPath("$[0].logAvailable").value(true));

		mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId + "/log")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.storageAvailable").value(true))
			.andExpect(jsonPath("$.entries[0].eventType").value("output"));

		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages?beforeSeq=10&limit=50")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(messageId.toString()));

		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages?aroundMessageId=" + messageId + "&limit=20")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(messageId.toString()));

		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/messages/" + messageId + "/replies")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.parent.id").value(messageId.toString()))
			.andExpect(jsonPath("$.replies[0].replyToMessageId").value(messageId.toString()))
			.andExpect(jsonPath("$.totalReplies").value(1))
			.andExpect(jsonPath("$.hasMore").value(false));

		mvc.perform(get("/api/companies/" + companyId + "/chat/threads/" + threadId + "/stream")
				.header("Authorization", "Bearer user")
				.accept(MediaType.TEXT_EVENT_STREAM))
			.andExpect(status().isOk());

		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + threadId + "/cancel")
				.header("Authorization", "Bearer user"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.cancelQueued").value(true))
			.andExpect(jsonPath("$.stoppingRuns[0].runId").value(runId.toString()))
			.andExpect(jsonPath("$.stoppingRuns[0].cancelRequested").value(true))
			.andExpect(jsonPath("$.systemMessage.senderKind").value("SYSTEM"));

		mvc.perform(post("/api/companies/" + companyId + "/chat/threads/" + threadId + "/cancel")
				.header("Authorization", "Bearer user")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"runIds\":[\"" + runId + "\"],\"cancelQueued\":false}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.cancelQueued").value(false))
			.andExpect(jsonPath("$.stoppingRuns[0].runId").value(runId.toString()));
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
			.claim("email", "owner@example.test")
			.claim("session_id", UUID.randomUUID().toString())
			.build();
	}
}
