package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskActorType;
import com.shiftwork.domain.TaskWakeupReason;
import com.shiftwork.run.TaskRunSteeringRegistry;
import com.shiftwork.task.TaskWakeupService;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.enabled=false",
	"shiftwork.local-chatgpt.enabled=false",
	"shiftwork.local-cli.enabled=false"
})
@AutoConfigureMockMvc
class Phase2TasksIntegrationTest {

	private static TestTokenIssuer tokenIssuer;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private PostgreSQLContainer postgres;

	@Autowired
	private TaskRunSteeringRegistry steeringRegistry;

	@Autowired
	private TaskWakeupService wakeupService;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
	}

	static boolean isDockerAvailable() {
		try {
			DockerClientFactory.instance().client();
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	@Test
	void endToEndBlackboardClarifications3ModeResumeWakeupGuardsAndRadarEscalation() throws Exception {
		String ownerA = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "alice@shiftwork.test").claim("user_metadata", Map.of("display_name", "Alice Owner")));
		String ownerB = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "bob@shiftwork.test").claim("user_metadata", Map.of("display_name", "Bob Foreign")));

		String companyId = postJson("/api/companies", ownerA, "{\"name\":\"Phase2 Corp\",\"goal\":\"Zero loop\"}", 201)
			.get("id").asString();
		postJson("/api/companies", ownerB, "{\"name\":\"Foreign Corp\"}", 201);
		String ownerUserId = getJson("/api/companies/" + companyId + "/members", ownerA, 200)
			.get(0).get("userId").asString();

		// Hierarchy: CTO -> Dev & Writer; plus Reviewer
		String ctoId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"CTO\",\"jobTitle\":\"Engineering Lead\"}", 201).get("id").asString();
		String writerId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Writer\",\"jobTitle\":\"Engineer\",\"reportsToAgentId\":\"" + ctoId + "\"}", 201)
			.get("id").asString();
		String reviewerId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Reviewer\",\"jobTitle\":\"QA Reviewer\"}", 201).get("id").asString();

		// 1. Unified Task Blackboard: lazy TASK_THREAD singleton, idempotency, @mention auto-participant, timeline & SSE
		String task1Id = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Implement webhook verifier\",\"assignedAgentId\":\"" + writerId + "\"}", 201)
			.get("id").asString();

		JsonNode thread1 = getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/thread", ownerA, 200);
		assertEquals("TASK_THREAD", thread1.get("threadKind").asString());
		JsonNode thread1Again = getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/thread", ownerA, 200);
		assertEquals(thread1.get("id").asString(), thread1Again.get("id").asString());

		// SSE endpoint check + foreign isolation
		mvc.perform(get("/api/companies/" + companyId + "/tasks/" + task1Id + "/stream")
				.header(HttpHeaders.AUTHORIZATION, ownerA))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));
		getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/thread", ownerB, 404);
		getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/timeline", ownerB, 404);
		getJson("/api/companies/" + companyId + "/tasks/radar", ownerB, 404);

		// Post comment with clientRequestId & @Reviewer mention -> 201 first, 200 deduplicated on retry
		JsonNode c1 = postJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/comments", ownerA,
			"{\"body\":\"Please check @Reviewer before shipping\",\"clientRequestId\":\"cid-100\"}", 201);
		assertFalse(c1.get("deduplicated").asBoolean());
		String msg1Id = c1.get("message").get("id").asString();
		JsonNode c1Retry = postJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/comments", ownerA,
			"{\"body\":\"Please check @Reviewer before shipping\",\"clientRequestId\":\"cid-100\"}", 200);
		assertTrue(c1Retry.get("deduplicated").asBoolean());
		assertEquals(msg1Id, c1Retry.get("message").get("id").asString());

		JsonNode participants = getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/participants", ownerA, 200);
		boolean reviewerAutoAdded = false;
		for (JsonNode p : participants) {
			if ("AGENT".equals(p.get("participantType").asString())
				&& reviewerId.equals(p.get("agentId").asString())
				&& "COLLABORATOR".equals(p.get("role").asString())) {
				reviewerAutoAdded = true;
			}
		}
		assertTrue(reviewerAutoAdded, "@Reviewer mention must auto-add COLLABORATOR participant");

		JsonNode timelineAll = getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/timeline?filter=ALL", ownerA, 200);
		assertTrue(timelineAll.get("items").size() >= 2);
		JsonNode timelineDisc = getJson("/api/companies/" + companyId + "/tasks/" + task1Id + "/timeline?filter=DISCUSSION", ownerA, 200);
		assertTrue(timelineDisc.get("items").size() >= 1);
		for (JsonNode item : timelineDisc.get("items")) {
			assertEquals("MESSAGE", item.get("kind").asString());
		}

		// 2. Clarifications: pause active run on ask, resolver policies (403), 3-mode resume (WAKE_FALLBACK, STEERED, COALESCED)
		String clarTask1Id = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Clarification resume task\",\"assignedAgentId\":\"" + writerId + "\"}", 201)
			.get("id").asString();
		insertTaskRun(companyId, clarTask1Id, writerId, "RUNNING", true);
		JsonNode clarHumanOnly = postJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id + "/clarifications", ownerA,
			"{\"question\":\"Which secret rotation period?\",\"options\":[\"30d\",\"90d\"],\"addresseeType\":\"USER\",\"resolverPolicy\":\"HUMAN_ONLY\",\"requestedByAgentId\":\"" + writerId + "\",\"nextAction\":\"Pick secret TTL\"}",
			201);
		String clar1Id = clarHumanOnly.get("id").asString();
		JsonNode t1AfterClar = getJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id, ownerA, 200);
		assertEquals("BLOCKED", t1AfterClar.get("status").asString());
		assertNull(t1AfterClar.get("activeRunId").asString(null));
		assertEquals("NEEDS_CLARIFICATION", t1AfterClar.get("blockedDescriptor").get("reasonCode").asString());
		assertEquals("Pick secret TTL", t1AfterClar.get("blockedDescriptor").get("nextAction").asString());
		assertEquals(1, t1AfterClar.get("pendingClarificationCount").asInt());

		// Agent trying HUMAN_ONLY clarification -> 403
		postJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id + "/clarifications/" + clar1Id + "/answer",
			ownerA, "{\"selectedOption\":\"30d\",\"actingAgentId\":\"" + writerId + "\"}", 403);

		// Human NOT_CREATOR clarification -> owner cannot answer -> 403 -> dismiss
		JsonNode clarNotCreator = postJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id + "/clarifications", ownerA,
			"{\"question\":\"Peer review required\",\"resolverPolicy\":\"NOT_CREATOR\"}", 201);
		String clar2Id = clarNotCreator.get("id").asString();
		postJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id + "/clarifications/" + clar2Id + "/answer",
			ownerA, "{\"answerText\":\"Self check\"}", 403);
		postJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id + "/clarifications/" + clar2Id + "/dismiss",
			ownerA, "{}", 200);

		// Human answers clar1 -> unblocks task to TODO and resumes via WAKE_FALLBACK
		JsonNode ans1 = postJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id + "/clarifications/" + clar1Id + "/answer",
			ownerA, "{\"selectedOption\":\"90d\",\"answerText\":\"Standard quarterly\"}", 200);
		assertTrue(ans1.get("taskUnblocked").asBoolean());
		assertEquals("WAKE_FALLBACK", ans1.get("delivery").get("deliveryMode").asString());
		assertEquals(64, ans1.get("delivery").get("payloadSha256").asString().length());
		assertFalse(ans1.get("triggeredRunId").isNull());

		JsonNode t1Unblocked = getJson("/api/companies/" + companyId + "/tasks/" + clarTask1Id, ownerA, 200);
		assertEquals("TODO", t1Unblocked.get("status").asString());
		assertTrue(t1Unblocked.get("blockedDescriptor").isNull());

		// STEERED delivery mode on Task 2
		String task2Id = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Live steer task\",\"assignedAgentId\":\"" + writerId + "\"}", 201).get("id").asString();
		String steerClarId = postJson("/api/companies/" + companyId + "/tasks/" + task2Id + "/clarifications", ownerA,
			"{\"question\":\"Use Redis?\",\"requestedByAgentId\":\"" + writerId + "\",\"pauseActiveRun\":false}", 201)
			.get("id").asString();
		UUID runningSteerId = insertTaskRun(companyId, task2Id, writerId, "RUNNING", true);
		AtomicReference<String> steeredPayload = new AtomicReference<>();
		steeringRegistry.register(runningSteerId, steeredPayload::set);
		JsonNode ansSteer = postJson("/api/companies/" + companyId + "/tasks/" + task2Id + "/clarifications/" + steerClarId + "/answer",
			ownerA, "{\"answerText\":\"Yes use Redis\"}", 200);
		assertEquals("STEERED", ansSteer.get("delivery").get("deliveryMode").asString());
		assertEquals(runningSteerId.toString(), ansSteer.get("triggeredRunId").asString());
		assertNotNull(steeredPayload.get());
		assertTrue(steeredPayload.get().contains("Yes use Redis"));
		steeringRegistry.unregister(runningSteerId);

		// COALESCED delivery mode on Task 3 with QUEUED run
		String task3Id = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Coalesce queued task\",\"assignedAgentId\":\"" + writerId + "\"}", 201).get("id").asString();
		String coalClarId = postJson("/api/companies/" + companyId + "/tasks/" + task3Id + "/clarifications", ownerA,
			"{\"question\":\"Target region?\",\"requestedByAgentId\":\"" + writerId + "\",\"pauseActiveRun\":false}", 201)
			.get("id").asString();
		UUID queuedRunId = insertTaskRun(companyId, task3Id, writerId, "QUEUED", true);
		JsonNode ansCoal = postJson("/api/companies/" + companyId + "/tasks/" + task3Id + "/clarifications/" + coalClarId + "/answer",
			ownerA, "{\"answerText\":\"us-east-1\"}", 200);
		assertEquals("COALESCED", ansCoal.get("delivery").get("deliveryMode").asString());
		assertEquals(queuedRunId.toString(), ansCoal.get("triggeredRunId").asString());
		assertTrue(readLocalPayloadPrompt(queuedRunId).contains("us-east-1"));

		// Manual /block + leaving BLOCKED clears unblock descriptor
		JsonNode blockedManual = postJson("/api/companies/" + companyId + "/tasks/" + task2Id + "/block", ownerA,
			"{\"waitingOnType\":\"USER\",\"waitingOnUserId\":\"" + ownerUserId + "\",\"blockedReason\":\"WAITING_ON_APPROVAL\",\"nextAction\":\"Sign off\"}",
			200);
		assertEquals("BLOCKED", blockedManual.get("status").asString());
		assertEquals("Sign off", blockedManual.get("blockedDescriptor").get("nextAction").asString());
		JsonNode patchedTodo = patchJson("/api/companies/" + companyId + "/tasks/" + task2Id, ownerA,
			"{\"status\":\"IN_PROGRESS\"}", 200);
		assertEquals("IN_PROGRESS", patchedTodo.get("status").asString());
		assertTrue(patchedTodo.get("blockedDescriptor").isNull());

		// 3. 4-Layer Wakeup Guards
		// 3a. Terminal task does not wake agents
		String doneTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Done task\",\"status\":\"DONE\",\"assignedAgentId\":\"" + writerId + "\"}", 201)
			.get("id").asString();
		JsonNode doneComment = postJson("/api/companies/" + companyId + "/tasks/" + doneTaskId + "/comments", ownerA,
			"{\"body\":\"Nice work\"}", 201);
		assertEquals("CANCELLED", doneComment.get("wakeups").get(0).get("status").asString());
		assertEquals("TERMINAL_TASK", doneComment.get("wakeups").get(0).get("suppressionReason").asString());

		// 3b. Layer 1: self-comment suppression
		String selfTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Self loop guard\",\"assignedAgentId\":\"" + writerId + "\"}", 201).get("id").asString();
		JsonNode selfComment = postJson("/api/companies/" + companyId + "/tasks/" + selfTaskId + "/comments", ownerA,
			"{\"body\":\"Self reflection\",\"actingAgentId\":\"" + writerId + "\"}", 201);
		assertEquals("CANCELLED", selfComment.get("wakeups").get(0).get("status").asString());
		assertEquals("SELF_COMMENT_SUPPRESSED", selfComment.get("wakeups").get(0).get("suppressionReason").asString());

		// 3c. Layer 2: Burst of 5 comments while task active lock held -> 1 PENDING wakeup row with coalescedCount == 5
		insertTaskRun(companyId, selfTaskId, writerId, "RUNNING", true);
		for (int i = 1; i <= 5; i++) {
			postJson("/api/companies/" + companyId + "/tasks/" + selfTaskId + "/comments", ownerA,
				"{\"body\":\"@Reviewer check item #" + i + "\",\"actingAgentId\":\"" + writerId + "\"}", 201);
		}
		assertEquals(1, countPendingWakeups(companyId, selfTaskId, reviewerId));
		assertEquals(5, maxCoalescedCount(companyId, selfTaskId, reviewerId));

		// 3d. Layer 3: 2 consecutive no-progress runs -> agent trigger throttled -> human wake resets & bypasses
		String streakTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Streak task\",\"assignedAgentId\":\"" + writerId + "\"}", 201).get("id").asString();
		UUID noOp1 = insertTaskRun(companyId, streakTaskId, writerId, "SUCCEEDED", false);
		wakeupService.onTaskRunTerminal(UUID.fromString(companyId), UUID.fromString(streakTaskId),
			UUID.fromString(writerId), noOp1, RunStatus.SUCCEEDED);
		UUID noOp2 = insertTaskRun(companyId, streakTaskId, writerId, "SUCCEEDED", false);
		wakeupService.onTaskRunTerminal(UUID.fromString(companyId), UUID.fromString(streakTaskId),
			UUID.fromString(writerId), noOp2, RunStatus.SUCCEEDED);

		JsonNode wakeStatusBefore = getJson("/api/companies/" + companyId + "/tasks/" + streakTaskId + "/wakeup-status", ownerA, 200);
		assertEquals(2, wakeStatusBefore.get("noProgressStreak").asInt());

		JsonNode throttledResp = postJson("/api/companies/" + companyId + "/tasks/" + streakTaskId + "/comments", ownerA,
			"{\"body\":\"@Writer ping from Reviewer\",\"actingAgentId\":\"" + reviewerId + "\"}", 201);
		assertEquals("THROTTLED", throttledResp.get("wakeups").get(0).get("status").asString());
		assertEquals("NO_PROGRESS_THROTTLE", throttledResp.get("wakeups").get(0).get("suppressionReason").asString());

		// Human /wake resets streak to 0 and immediately starts a run
		JsonNode manualWake = postJson("/api/companies/" + companyId + "/tasks/" + streakTaskId + "/wake", ownerA, "{}", 202);
		assertNotNull(manualWake.get("id").asString());
		JsonNode wakeStatusReset = getJson("/api/companies/" + companyId + "/tasks/" + streakTaskId + "/wakeup-status", ownerA, 200);
		assertEquals(0, wakeStatusReset.get("noProgressStreak").asInt());
		assertFalse(wakeStatusReset.get("throttled").asBoolean());

		// 3e. Layer 4: Delegation cycle guard (Writer already ancestor on trace -> suppressed)
		UUID traceId = UUID.randomUUID();
		UUID traceRunWriter = insertChatTraceRun(companyId, streakTaskId, writerId, null, traceId, 0);
		UUID traceRunReviewer = insertChatTraceRun(companyId, streakTaskId, reviewerId, traceRunWriter, traceId, 1);
		var cycleOutcome = wakeupService.evaluateAndScheduleWakeup(
			UUID.fromString(companyId), UUID.fromString(streakTaskId), UUID.fromString(writerId),
			TaskWakeupReason.MENTION, TaskActorType.AGENT, UUID.fromString(ownerUserId), UUID.fromString(reviewerId),
			null, traceRunReviewer, null, traceId, traceRunReviewer, 2, null, "bounce back", false);
		assertEquals("DELEGATION_CYCLE_GUARD", cycleOutcome.decision().reasonCode());

		// 4. Waiting-On Radar & Auto-Escalation
		// Add pending clarification addressed to Writer on a fresh Task 4 -> pause Writer -> escalates to CTO -> pause CTO -> escalates to Owner HUMAN_ONLY
		String escTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Escalation radar task\",\"assignedAgentId\":\"" + reviewerId + "\"}", 201).get("id").asString();
		String escClarId = postJson("/api/companies/" + companyId + "/tasks/" + escTaskId + "/clarifications", ownerA,
			"{\"question\":\"Which schema version?\",\"addresseeType\":\"AGENT\",\"addresseeAgentId\":\"" + writerId + "\"}",
			201).get("id").asString();

		// Pause Writer -> auto-escalate to CTO
		patchJson("/api/companies/" + companyId + "/agents/" + writerId, ownerA, "{\"status\":\"PAUSED\"}", 200);
		JsonNode clarsAfterEsc1 = getJson("/api/companies/" + companyId + "/tasks/" + escTaskId + "/clarifications?status=PENDING", ownerA, 200);
		assertEquals(1, clarsAfterEsc1.size());
		assertEquals("AGENT", clarsAfterEsc1.get(0).get("addresseeType").asString());
		assertEquals(ctoId, clarsAfterEsc1.get(0).get("addresseeAgentId").asString());
		assertEquals(writerId, clarsAfterEsc1.get(0).get("escalatedFromAgentId").asString());

		// Pause CTO -> no active manager left -> escalates to human owner with HUMAN_ONLY
		patchJson("/api/companies/" + companyId + "/agents/" + ctoId, ownerA, "{\"status\":\"PAUSED\"}", 200);
		JsonNode clarsAfterEsc2 = getJson("/api/companies/" + companyId + "/tasks/" + escTaskId + "/clarifications?status=PENDING", ownerA, 200);
		assertEquals("USER", clarsAfterEsc2.get(0).get("addresseeType").asString());
		assertEquals(ownerUserId, clarsAfterEsc2.get(0).get("addresseeUserId").asString());
		assertEquals("HUMAN_ONLY", clarsAfterEsc2.get(0).get("resolverPolicy").asString());

		// Radar & GET /tasks filters
		JsonNode waitingOnMe = getJson("/api/companies/" + companyId + "/tasks?waitingOnMe=true", ownerA, 200);
		assertEquals(1, waitingOnMe.size());
		assertEquals(escTaskId, waitingOnMe.get(0).get("id").asString());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?blocked=true", ownerA, 200).size());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?needsClarification=true", ownerA, 200).size());

		JsonNode radar = getJson("/api/companies/" + companyId + "/tasks/radar", ownerA, 200);
		assertTrue(radar.get("needsInputCount").asInt() >= 1);
		assertTrue(radar.get("waitingOnUserCount").asInt() >= 1);
		assertEquals(1, radar.get("pendingClarificationsCount").asInt());
		assertEquals(1, radar.get("blockedCount").asInt());
	}

	@Test
	void timelinePaginationDeliveryMetadataAndTaskEditSse() throws Exception {
		String ownerA = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "alice-p2@shiftwork.test").claim("user_metadata", Map.of("display_name", "Alice P2")));
		String companyId = postJson("/api/companies", ownerA, "{\"name\":\"Phase2 Followup Corp\"}", 201)
			.get("id").asString();
		String writerId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Writer\",\"jobTitle\":\"Engineer\"}", 201).get("id").asString();
		String taskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Pagination and SSE task\",\"assignedAgentId\":\"" + writerId + "\"}", 201)
			.get("id").asString();

		// P2-D08: Persisted clarification deliveryMode & resumedRunId on reload (/clarifications and /timeline)
		String clarId = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/clarifications", ownerA,
			"{\"question\":\"Which region?\",\"options\":[\"us-east-1\",\"eu-west-1\"],\"addresseeType\":\"USER\",\"resolverPolicy\":\"HUMAN_ONLY\",\"requestedByAgentId\":\"" + writerId + "\"}",
			201).get("id").asString();
		JsonNode answered = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/clarifications/" + clarId + "/answer", ownerA,
			"{\"selectedOption\":\"us-east-1\",\"answerText\":\"Use us-east-1\"}", 200);
		String expectedRunId = answered.get("triggeredRunId").asString();
		assertEquals("WAKE_FALLBACK", answered.get("delivery").get("deliveryMode").asString());
		assertEquals("WAKE_FALLBACK", answered.get("clarification").get("deliveryMode").asString());
		assertEquals(expectedRunId, answered.get("clarification").get("resumedRunId").asString());
		assertNotNull(expectedRunId);

		JsonNode clars = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/clarifications", ownerA, 200);
		assertEquals(1, clars.size());
		assertEquals("WAKE_FALLBACK", clars.get(0).get("deliveryMode").asString());
		assertEquals(expectedRunId, clars.get(0).get("resumedRunId").asString());

		JsonNode clarTimeline = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/timeline?filter=CLARIFICATIONS", ownerA, 200);
		boolean matchedClarInTimeline = false;
		for (JsonNode item : clarTimeline.get("items")) {
			if ("CLARIFICATION".equals(item.get("kind").asString())
				&& clarId.equals(item.get("clarification").get("id").asString())) {
				assertEquals("WAKE_FALLBACK", item.get("clarification").get("deliveryMode").asString());
				assertEquals(expectedRunId, item.get("clarification").get("resumedRunId").asString());
				matchedClarInTimeline = true;
			}
		}
		assertTrue(matchedClarInTimeline);

		// P2-D06: Live task.activity SSE on ordinary task edits and label attach after commit
		MvcResult sseResult = mvc.perform(get("/api/companies/" + companyId + "/tasks/" + taskId + "/stream")
				.header(HttpHeaders.AUTHORIZATION, ownerA))
			.andExpect(status().isOk())
			.andReturn();

		patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA, "{\"priority\":\"HIGH\"}", 200);
		String sseAfterPriority = sseResult.getResponse().getContentAsString();
		assertTrue(sseAfterPriority.contains("event:task.activity"),
			"Expected live task.activity SSE after priority edit, got: " + sseAfterPriority);

		String labelId = postJson("/api/companies/" + companyId + "/task-labels", ownerA,
			"{\"name\":\"urgent\",\"color\":\"#ef4444\"}", 201).get("id").asString();
		postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/labels/" + labelId, ownerA, "{}", 200);
		String sseAfterLabel = sseResult.getResponse().getContentAsString();
		assertTrue(sseAfterLabel.contains("task.label_added"),
			"Expected live task.label_added activity SSE after label attach, got: " + sseAfterLabel);

		// P2-D07: Unified timeline pagination & >200 message threads
		for (int i = 1; i <= 205; i++) {
			postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/comments", ownerA,
				"{\"body\":\"Long thread message #" + i + "\"}", 201);
		}

		JsonNode firstPage = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/timeline?filter=ALL&limit=10", ownerA, 200);
		assertEquals(10, firstPage.get("items").size());
		assertTrue(firstPage.get("hasMore").asBoolean());
		assertFalse(firstPage.get("nextBeforeCursor").asString("").isBlank());
		assertTrue(firstPage.get("nextBeforeSeq").asLong() > 0);
		boolean sawNewestMessageOnPage1 = false;
		for (JsonNode item : firstPage.get("items")) {
			if ("MESSAGE".equals(item.get("kind").asString())
				&& "Long thread message #205".equals(item.get("message").get("bodyText").asString())) {
				sawNewestMessageOnPage1 = true;
			}
		}
		assertTrue(sawNewestMessageOnPage1, "Newest message #205 must appear on first timeline page");

		Set<String> seenKeys = new HashSet<>();
		int seenLongThreadMessages = 0;
		int seenActivities = 0;
		int seenClarifications = 0;
		boolean sawOldestMessage = false;
		String cursor = null;
		int guardPages = 0;
		while (true) {
			guardPages++;
			assertTrue(guardPages <= 25, "Pagination loop exceeded expected page count");
			String path = "/api/companies/" + companyId + "/tasks/" + taskId + "/timeline?filter=ALL&limit=25"
				+ (cursor == null ? "" : "&beforeCursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8));
			JsonNode page = getJson(path, ownerA, 200);
			for (JsonNode item : page.get("items")) {
				String kind = item.get("kind").asString();
				String itemId = switch (kind) {
					case "MESSAGE" -> item.get("message").get("id").asString();
					case "ACTIVITY" -> item.get("activity").get("id").asString();
					case "CLARIFICATION" -> item.get("clarification").get("id").asString();
					default -> fail("Unexpected timeline kind: " + kind);
				};
				assertTrue(seenKeys.add(kind + ":" + itemId), "Duplicate timeline item across pages: " + kind + ":" + itemId);
				if ("MESSAGE".equals(kind)) {
					String bodyText = item.get("message").get("bodyText").asString();
					if (bodyText != null && bodyText.startsWith("Long thread message #")) {
						seenLongThreadMessages++;
					}
					if ("Long thread message #1".equals(bodyText)) {
						sawOldestMessage = true;
					}
				} else if ("ACTIVITY".equals(kind)) {
					seenActivities++;
				} else if ("CLARIFICATION".equals(kind)) {
					seenClarifications++;
				}
			}
			if (!page.get("hasMore").asBoolean()) {
				break;
			}
			cursor = page.get("nextBeforeCursor").asString();
			assertFalse(cursor.isBlank());
		}

		assertTrue(sawOldestMessage, "Oldest message #1 (>200 messages back) must be reachable via cursor pagination");
		assertEquals(205, seenLongThreadMessages);
		assertTrue(seenActivities >= 3);
		assertEquals(1, seenClarifications);
	}

	@Test
	void masterReviewWakeupThrottledCoalesceTraceLineageAndDeferredClarificationDelivery() throws Exception {
		String ownerA = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "mr2@shiftwork.test").claim("user_metadata", Map.of("display_name", "MR Two")));
		String companyId = postJson("/api/companies", ownerA, "{\"name\":\"MR2 Co\"}", 201).get("id").asString();
		String ownerUserId = getJson("/api/companies/" + companyId + "/members", ownerA, 200).get(0).get("userId").asString();

		String workerId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Worker\",\"jobTitle\":\"Engineer\"}", 201).get("id").asString();
		String peerId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Peer\",\"jobTitle\":\"Reviewer\"}", 201).get("id").asString();

		// B-10: Repeated THROTTLED triggers coalesce onto a single THROTTLED row per (task, agent)
		String throttledTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Throttle Coalesce Task\",\"assignedAgentId\":\"" + workerId + "\"}", 201).get("id").asString();
		UUID run1 = insertTaskRun(companyId, throttledTaskId, workerId, "SUCCEEDED", false);
		wakeupService.onTaskRunTerminal(UUID.fromString(companyId), UUID.fromString(throttledTaskId),
			UUID.fromString(workerId), run1, RunStatus.SUCCEEDED);
		UUID run2 = insertTaskRun(companyId, throttledTaskId, workerId, "SUCCEEDED", false);
		wakeupService.onTaskRunTerminal(UUID.fromString(companyId), UUID.fromString(throttledTaskId),
			UUID.fromString(workerId), run2, RunStatus.SUCCEEDED);

		for (int i = 1; i <= 3; i++) {
			postJson("/api/companies/" + companyId + "/tasks/" + throttledTaskId + "/comments", ownerA,
				"{\"body\":\"@Worker ping #" + i + "\",\"actingAgentId\":\"" + peerId + "\"}", 201);
		}
		assertEquals(1, countThrottledWakeups(companyId, throttledTaskId, workerId),
			"Multiple throttled triggers must coalesce into a single THROTTLED row");

		// B-10: Human /wake with idempotencyKey=null returns DISPATCHED status and active runId
		UUID freeTaskRun = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + throttledTaskId + "/wake",
			ownerA, "{}", 202).get("id").asString());
		JsonNode wakeStatusAfter = getJson("/api/companies/" + companyId + "/tasks/" + throttledTaskId + "/wakeup-status", ownerA, 200);
		assertEquals("DISPATCHED", wakeStatusAfter.get("activeWakeup").get("status").asString());
		assertEquals(freeTaskRun.toString(), wakeStatusAfter.get("activeWakeup").get("runId").asString());

		// B-10: dispatchDueWakeups preserves trace_id / parent_run_id / hop_depth & blocks deferred ancestor cycles
		UUID traceId = UUID.randomUUID();
		UUID traceRunWorker = insertChatTraceRun(companyId, throttledTaskId, workerId, null, traceId, 0);
		UUID traceRunPeer = insertChatTraceRun(companyId, throttledTaskId, peerId, traceRunWorker, traceId, 1);
		String cycleTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Deferred Cycle Task\",\"assignedAgentId\":\"" + workerId + "\"}", 201).get("id").asString();
		UUID blockingRunId = insertTaskRun(companyId, cycleTaskId, peerId, "RUNNING", true);
		wakeupService.evaluateAndScheduleWakeup(
			UUID.fromString(companyId), UUID.fromString(cycleTaskId), UUID.fromString(workerId),
			TaskWakeupReason.MENTION, TaskActorType.AGENT, UUID.fromString(ownerUserId), UUID.fromString(peerId),
			null, null, null, traceId, traceRunPeer, 1, "deferred-cycle-key", "bounce", false);
		// Wait until active lock clears cleanly, then run dispatcher: trace ancestor check catches deferred cycle!
		clearActiveRun(companyId, cycleTaskId, blockingRunId);
		assertEquals(0, wakeupService.dispatchDueWakeups(20));

		// B-11 + B-08: Answering a clarification while Peer holds the active run defers WAKE_FALLBACK delivery until dispatched
		String deferredClarTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Deferred Clarification Task\",\"assignedAgentId\":\"" + workerId + "\"}", 201).get("id").asString();
		JsonNode defClar = postJson("/api/companies/" + companyId + "/tasks/" + deferredClarTaskId + "/clarifications", ownerA,
			"{\"question\":\"Choose mode?\",\"addresseeType\":\"AGENT\",\"addresseeAgentId\":\"" + peerId
				+ "\",\"resolverPolicy\":\"NOT_CREATOR\",\"requestedByAgentId\":\"" + workerId + "\",\"pauseActiveRun\":false}", 201);
		String defClarId = defClar.get("id").asString();
		JsonNode defTaskAfterClar = getJson("/api/companies/" + companyId + "/tasks/" + deferredClarTaskId, ownerA, 200);
		UUID peerActiveRun = !defTaskAfterClar.path("activeRunId").isNull() && !defTaskAfterClar.path("activeRunId").asString().isBlank()
			? UUID.fromString(defTaskAfterClar.get("activeRunId").asString())
			: insertTaskRun(companyId, deferredClarTaskId, peerId, "RUNNING", true);
		JsonNode deferredAns = postJson("/api/companies/" + companyId + "/tasks/" + deferredClarTaskId + "/clarifications/" + defClarId + "/answer",
			ownerA, "{\"answerText\":\"Use async\",\"actingAgentId\":\"" + peerId + "\"}", 200);
		assertTrue(deferredAns.get("delivery").isNull(), "No premature delivery row with runId=null before dispatch");
		assertTrue(deferredAns.get("triggeredRunId").isNull());

		// Once Peer finishes run and dispatcher runs, WAKE_FALLBACK delivery + resumedRunId populate cleanly
		clearActiveRun(companyId, deferredClarTaskId, peerActiveRun);
		assertEquals(1, wakeupService.dispatchDueWakeups(20));
		JsonNode clarAfterDispatch = getJson("/api/companies/" + companyId + "/tasks/" + deferredClarTaskId + "/clarifications", ownerA, 200).get(0);
		assertEquals("WAKE_FALLBACK", clarAfterDispatch.get("deliveryMode").asString());
		assertFalse(clarAfterDispatch.get("resumedRunId").isNull());
	}

	private UUID insertTaskRun(String companyId, String taskId, String agentId, String status, boolean setActiveOnTask)
		throws Exception {
		UUID runId = UUID.randomUUID();
		String payloadJson = json.writeValueAsString(Map.of(
			"runId", runId.toString(),
			"taskId", taskId,
			"issueKey", "SW-T",
			"agentName", "Writer",
			"packetMarkdown", "Initial prompt",
			"contextDocTitles", List.of(),
			"acceptanceChecklist", List.of(),
			"createdAt", java.time.Instant.now().toString()));
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
			conn.setAutoCommit(false);
			try (var ps = conn.prepareStatement("""
				insert into shiftwork_work.task_runs(
				  id, company_id, task_id, agent_id, provider, auth_kind, billing_model, status,
				  trigger_kind, packet_payload, created_at)
				values (?, ?, ?, ?, 'MANUAL', 'MANUAL_HANDOFF', 'MANUAL_UNKNOWN', ?, 'ON_DEMAND', cast(? as jsonb), clock_timestamp())
				""")) {
				ps.setObject(1, runId);
				ps.setObject(2, UUID.fromString(companyId));
				ps.setObject(3, UUID.fromString(taskId));
				ps.setObject(4, UUID.fromString(agentId));
				ps.setString(5, status);
				ps.setString(6, payloadJson);
				ps.executeUpdate();
			}
			if (setActiveOnTask) {
				try (var ps = conn.prepareStatement(
					"update shiftwork_work.tasks set active_run_id = ? where company_id = ? and id = ?")) {
					ps.setObject(1, runId);
					ps.setObject(2, UUID.fromString(companyId));
					ps.setObject(3, UUID.fromString(taskId));
					ps.executeUpdate();
				}
			}
			conn.commit();
		}
		return runId;
	}

	private UUID insertChatTraceRun(String companyId, String taskId, String agentId, UUID parentRunId,
		UUID traceId, int hopDepth) throws Exception {
		UUID runId = UUID.randomUUID();
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
			try (var ps = conn.prepareStatement("""
				insert into shiftwork_work.task_runs(
				  id, company_id, task_id, agent_id, provider, auth_kind, billing_model, status,
				  trigger_kind, parent_run_id, trace_id, hop_depth, created_at)
				values (?, ?, ?, ?, 'MANUAL', 'MANUAL_HANDOFF', 'MANUAL_UNKNOWN', 'SUCCEEDED', 'COMMENT_WAKE', ?, ?, ?, clock_timestamp())
				""")) {
				ps.setObject(1, runId);
				ps.setObject(2, UUID.fromString(companyId));
				ps.setObject(3, UUID.fromString(taskId));
				ps.setObject(4, UUID.fromString(agentId));
				ps.setObject(5, parentRunId);
				ps.setObject(6, traceId);
				ps.setInt(7, hopDepth);
				ps.executeUpdate();
			}
		}
		return runId;
	}

	private String readLocalPayloadPrompt(UUID runId) throws Exception {
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			var ps = conn.prepareStatement("select packet_payload->>'packetMarkdown' from shiftwork_work.task_runs where id = ?")) {
			ps.setObject(1, runId);
			try (var rs = ps.executeQuery()) {
				assertTrue(rs.next());
				return rs.getString(1);
			}
		}
	}

	private int countPendingWakeups(String companyId, String taskId, String agentId) throws Exception {
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			var ps = conn.prepareStatement("""
				select count(*) from shiftwork_work.task_wakeup_requests
				 where company_id = ? and task_id = ? and agent_id = ? and status = 'PENDING'
				""")) {
			ps.setObject(1, UUID.fromString(companyId));
			ps.setObject(2, UUID.fromString(taskId));
			ps.setObject(3, UUID.fromString(agentId));
			try (var rs = ps.executeQuery()) {
				assertTrue(rs.next());
				return rs.getInt(1);
			}
		}
	}

	private int countThrottledWakeups(String companyId, String taskId, String agentId) throws Exception {
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			var ps = conn.prepareStatement("""
				select count(*) from shiftwork_work.task_wakeup_requests
				 where company_id = ? and task_id = ? and agent_id = ? and status = 'THROTTLED'
				""")) {
			ps.setObject(1, UUID.fromString(companyId));
			ps.setObject(2, UUID.fromString(taskId));
			ps.setObject(3, UUID.fromString(agentId));
			try (var rs = ps.executeQuery()) {
				assertTrue(rs.next());
				return rs.getInt(1);
			}
		}
	}

	private void clearActiveRun(String companyId, String taskId, UUID runId) throws Exception {
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
			conn.setAutoCommit(false);
			try (var ps1 = conn.prepareStatement(
				"update shiftwork_work.tasks set active_run_id = null where company_id = ? and id = ?")) {
				ps1.setObject(1, UUID.fromString(companyId));
				ps1.setObject(2, UUID.fromString(taskId));
				ps1.executeUpdate();
			}
			try (var ps2 = conn.prepareStatement(
				"update shiftwork_work.task_runs set status = 'SUCCEEDED', finished_at = clock_timestamp() where company_id = ? and id = ?")) {
				ps2.setObject(1, UUID.fromString(companyId));
				ps2.setObject(2, runId);
				ps2.executeUpdate();
			}
			conn.commit();
		}
	}

	private int maxCoalescedCount(String companyId, String taskId, String agentId) throws Exception {
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			var ps = conn.prepareStatement("""
				select coalesce(max(coalesced_count), 0) from shiftwork_work.task_wakeup_requests
				 where company_id = ? and task_id = ? and agent_id = ? and status = 'PENDING'
				""")) {
			ps.setObject(1, UUID.fromString(companyId));
			ps.setObject(2, UUID.fromString(taskId));
			ps.setObject(3, UUID.fromString(agentId));
			try (var rs = ps.executeQuery()) {
				assertTrue(rs.next());
				return rs.getInt(1);
			}
		}
	}

	private JsonNode getJson(String path, String auth, int expectedStatus) throws Exception {
		String body = mvc.perform(get(URI.create(path)).header(HttpHeaders.AUTHORIZATION, auth))
			.andExpect(status().is(expectedStatus))
			.andReturn().getResponse().getContentAsString();
		return body.isBlank() ? json.createObjectNode() : json.readTree(body);
	}

	private JsonNode postJson(String path, String auth, String payload, int expectedStatus) throws Exception {
		String body = mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, auth)
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().is(expectedStatus))
			.andReturn().getResponse().getContentAsString();
		return body.isBlank() ? json.createObjectNode() : json.readTree(body);
	}

	private JsonNode patchJson(String path, String auth, String payload, int expectedStatus) throws Exception {
		String body = mvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, auth)
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().is(expectedStatus))
			.andReturn().getResponse().getContentAsString();
		return body.isBlank() ? json.createObjectNode() : json.readTree(body);
	}
}
