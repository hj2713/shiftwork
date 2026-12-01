package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.enabled=false",
	"shiftwork.local-chatgpt.enabled=false",
	"shiftwork.local-cli.enabled=false"
})
@AutoConfigureMockMvc
class Phase1TasksIntegrationTest {

	private static TestTokenIssuer tokenIssuer;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private PostgreSQLContainer postgres;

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
	void endToEndMultiActorTasksParticipantsUnreadActivityContractsLabelsAndFilters() throws Exception {
		String ownerA = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "alice@shiftwork.test").claim("user_metadata", Map.of("display_name", "Alice Owner")));
		String ownerB = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "bob@shiftwork.test").claim("user_metadata", Map.of("display_name", "Bob Foreign")));

		JsonNode companyA = postJson("/api/companies", ownerA, "{\"name\":\"Alpha Co\",\"goal\":\"Ship Phase 1\"}", 201);
		String companyId = companyA.get("id").asString();
		JsonNode companyB = postJson("/api/companies", ownerB, "{\"name\":\"Beta Co\"}", 201);
		String foreignCompanyId = companyB.get("id").asString();

		// 1. Company members endpoint + foreign isolation
		JsonNode members = getJson("/api/companies/" + companyId + "/members", ownerA, 200);
		assertEquals(1, members.size());
		String aliceId = members.get(0).get("userId").asString();
		assertEquals(aliceId, members.get(0).get("id").asString());
		assertEquals("Alice Owner", members.get(0).get("displayName").asString());
		assertEquals("OWNER", members.get(0).get("role").asString());
		getJson("/api/companies/" + companyId + "/members", ownerB, 404);

		JsonNode foreignMembers = getJson("/api/companies/" + foreignCompanyId + "/members", ownerB, 200);
		String bobId = foreignMembers.get(0).get("id").asString();

		// Agents: active writer, active reviewer, and archived bot
		String writerId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Writer\",\"jobTitle\":\"Technical Writer\"}", 201).get("id").asString();
		String reviewerAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Reviewer\",\"jobTitle\":\"Code Reviewer\"}", 201).get("id").asString();
		String archivedAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA,
			"{\"name\":\"Old Bot\",\"jobTitle\":\"Deprecated\"}", 201).get("id").asString();
		patchJson("/api/companies/" + companyId + "/agents/" + archivedAgentId, ownerA, "{\"status\":\"ARCHIVED\"}", 200);

		// Create company labels
		JsonNode bugLabel = postJson("/api/companies/" + companyId + "/task-labels", ownerA,
			"{\"name\":\"Bug Fix\",\"color\":\"#ef4444\"}", 201);
		String bugLabelId = bugLabel.get("id").asString();
		assertEquals("bug-fix", bugLabel.get("slug").asString());
		JsonNode docsLabel = postJson("/api/companies/" + companyId + "/task-labels", ownerA,
			"{\"name\":\"Docs\",\"color\":\"#3b82f6\"}", 201);
		String docsLabelId = docsLabel.get("id").asString();
		postJson("/api/companies/" + companyId + "/task-labels", ownerA, "{\"name\":\"bug fix\"}", 409);

		// Create linked document
		String docId = postJson("/api/companies/" + companyId + "/docs", ownerA,
			"{\"title\":\"Phase 1 Spec\",\"content\":\"Requirements v1\"}", 201).get("id").asString();

		// 2. Human-assigned task creation, mutual exclusion, and run rejection
		JsonNode humanTask = postJson("/api/companies/" + companyId + "/tasks", ownerA, json.writeValueAsString(Map.of(
			"title", "Review security checklist",
			"description", "Audit % literal and token checks",
			"status", "BACKLOG",
			"priority", "HIGH",
			"assigneeType", "USER",
			"assigneeUserId", aliceId,
			"acceptanceCriteria", "- [ ] Verify RBAC\n- [ ] Check audit logs",
			"linkedDocIds", List.of(docId),
			"labelIds", List.of(bugLabelId)
		)), 201);
		String taskId = humanTask.get("id").asString();
		assertEquals("SW-1", humanTask.get("issueKey").asString());
		assertEquals("USER", humanTask.get("createdByType").asString());
		assertEquals("Alice Owner", humanTask.get("createdBy").get("displayName").asString());
		assertEquals("USER", humanTask.get("assigneeType").asString());
		assertEquals(aliceId, humanTask.get("assigneeUserId").asString());
		assertTrue(humanTask.get("assignedAgentId").isNull());
		assertEquals("Alice Owner", humanTask.get("assignee").get("displayName").asString());
		assertEquals(1, humanTask.get("contractVersion").asInt());
		assertFalse(humanTask.get("isContractStale").asBoolean());
		assertEquals(1, humanTask.get("version").asInt());
		assertFalse(humanTask.get("hasUnreadUpdates").asBoolean());
		assertEquals(1, humanTask.get("labels").size());

		// Reject both user and agent simultaneously (422)
		JsonNode mutualErr = postJson("/api/companies/" + companyId + "/tasks", ownerA, json.writeValueAsString(Map.of(
			"title", "Invalid mutual",
			"assigneeUserId", aliceId,
			"assignedAgentId", writerId
		)), 422);
		assertEquals("ASSIGNEE_MUTUAL_EXCLUSION", mutualErr.get("code").asString());

		// Reject archived agent or non-member user
		assertEquals("AGENT_ARCHIVED", postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Bad agent\",\"assignedAgentId\":\"" + archivedAgentId + "\"}", 422).get("code").asString());
		assertEquals("USER_NOT_COMPANY_MEMBER", postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Foreign user\",\"assigneeUserId\":\"" + bobId + "\"}", 422).get("code").asString());

		// Verify DB-level CHECK constraint enforces mutual exclusion too
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var stmt = jdbc.prepareStatement("""
		         update shiftwork_work.tasks
		            set assignee_user_id = ?, assigned_agent_id = ?
		          where id = ?
		         """)) {
			stmt.setObject(1, UUID.fromString(aliceId));
			stmt.setObject(2, UUID.fromString(writerId));
			stmt.setObject(3, UUID.fromString(taskId));
			assertThrows(java.sql.SQLException.class, stmt::executeUpdate);
		}

		// Run start rejected while task is assigned to a human
		assertEquals("TASK_ASSIGNED_TO_HUMAN", postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/start",
			ownerA, "{}", 409).get("code").asString());

		// 3. Participants: add user reviewer + agent collaborator, enforce duplicate uniqueness, remove
		JsonNode partUser = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants", ownerA,
			json.writeValueAsString(Map.of("participantType", "USER", "userId", aliceId, "role", "REVIEWER")), 201);
		JsonNode partAgent = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants", ownerA,
			json.writeValueAsString(Map.of("participantType", "AGENT", "agentId", reviewerAgentId, "role", "COLLABORATOR")), 201);
		assertEquals("PARTICIPANT_ALREADY_EXISTS", postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants",
			ownerA, json.writeValueAsString(Map.of("participantType", "USER", "userId", aliceId, "role", "REVIEWER")), 409)
			.get("code").asString());

		JsonNode participants = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants", ownerA, 200);
		assertEquals(2, participants.size());

		// 4. Optimistic concurrency + lifecycle timestamps + Frozen Acceptance Contract
		// Reassign to Writer agent and move to IN_PROGRESS
		JsonNode detailBefore = getJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA, 200);
		int verBefore = detailBefore.get("version").asInt();

		JsonNode staleRes = patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA,
			"{\"status\":\"IN_PROGRESS\",\"expectedVersion\":1}", 409);
		assertEquals("VERSION_CONFLICT", staleRes.get("code").asString());
		assertEquals(verBefore, staleRes.get("details").get("currentVersion").asInt());

		JsonNode reassigned = patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA,
			json.writeValueAsString(Map.of(
				"status", "IN_PROGRESS",
				"assignedAgentId", writerId,
				"expectedVersion", verBefore
			)), 200);
		assertEquals("AGENT", reassigned.get("assigneeType").asString());
		assertTrue(reassigned.get("assigneeUserId").isNull());
		assertEquals(writerId, reassigned.get("assignedAgentId").asString());
		assertNotNull(reassigned.get("startedAt").asString());
		assertEquals(1, reassigned.get("contractVersion").asInt()); // non-spec change did NOT bump contractVersion

		// Start manual handoff run at contract v1
		JsonNode run1 = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/manual-handoff", ownerA, "{}", 200);
		assertEquals(1, run1.get("taskContractVersion").asInt());
		assertTrue(run1.get("manualHandoffPacket").get("packetMarkdown").asString().contains("Verify RBAC"));
		assertEquals(List.of("Verify RBAC", "Check audit logs"),
			List.of(run1.get("manualHandoffPacket").get("acceptanceChecklist").get(0).asString(),
				run1.get("manualHandoffPacket").get("acceptanceChecklist").get(1).asString()));

		// Submit manual result -> transitions task to IN_REVIEW
		postJson("/api/companies/" + companyId + "/runs/" + run1.get("id").asString() + "/manual-handoff", ownerA,
			"{\"action\":\"SUBMIT_RESULT\",\"resultText\":\"Checked RBAC\"}", 200);

		// Edit acceptance criteria AFTER run1 -> bumps contractVersion to 2 and marks isContractStale = true
		JsonNode contractUpdated = patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA,
			json.writeValueAsString(Map.of("acceptanceCriteria", "- [ ] Verify RBAC\n- [ ] Check audit logs\n- [ ] Verify CSRF")), 200);
		assertEquals(2, contractUpdated.get("contractVersion").asInt());
		assertTrue(contractUpdated.get("isContractStale").asBoolean());
		assertEquals(1, contractUpdated.get("latestRunContractVersion").asInt());

		JsonNode revisions = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/contract-revisions", ownerA, 200);
		assertEquals(2, revisions.size());
		assertEquals(2, revisions.get(0).get("version").asInt());
		assertEquals(1, revisions.get(1).get("version").asInt());

		// Start new run on v2 -> clears isContractStale
		JsonNode run2 = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/manual-handoff", ownerA, "{}", 200);
		assertEquals(2, run2.get("taskContractVersion").asInt());
		JsonNode refreshed = getJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA, 200);
		assertFalse(refreshed.get("isContractStale").asBoolean());

		// Complete run2 with markTaskDone=true -> sets completedAt, then reopen -> clears completedAt
		postJson("/api/companies/" + companyId + "/runs/" + run2.get("id").asString() + "/manual-handoff", ownerA,
			"{\"action\":\"SUBMIT_RESULT\",\"resultText\":\"All done\",\"markTaskDone\":true}", 200);
		JsonNode doneTask = getJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA, 200);
		assertEquals("DONE", doneTask.get("status").asString());
		assertFalse(doneTask.get("completedAt").isNull());

		JsonNode reopened = patchJson("/api/companies/" + companyId + "/tasks/" + taskId, ownerA,
			"{\"status\":\"TODO\"}", 200);
		assertTrue(reopened.get("completedAt").isNull());

		// Attach & detach label
		JsonNode withDocsLabel = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/labels/" + docsLabelId,
			ownerA, "{}", 200);
		assertEquals(2, withDocsLabel.get("labels").size());
		mvc.perform(delete("/api/companies/" + companyId + "/tasks/" + taskId + "/labels/" + docsLabelId)
				.header(HttpHeaders.AUTHORIZATION, ownerA))
			.andExpect(status().isNoContent());

		// Remove one participant by ID
		mvc.perform(delete("/api/companies/" + companyId + "/tasks/" + taskId + "/participants/" + partUser.get("id").asString())
				.header(HttpHeaders.AUTHORIZATION, ownerA))
			.andExpect(status().isNoContent());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/participants", ownerA, 200).size());

		// 5. Unread state & inbox archive
		JsonNode unreadState = postJson("/api/companies/" + companyId + "/tasks/" + taskId + "/unread", ownerA, "{}", 200);
		assertTrue(unreadState.get("hasUnreadUpdates").asBoolean());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?unreadOnly=true", ownerA, 200).size());

		JsonNode readOnOpen = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "?markRead=true", ownerA, 200);
		assertFalse(readOnOpen.get("hasUnreadUpdates").asBoolean());
		assertEquals(0, getJson("/api/companies/" + companyId + "/tasks?unreadOnly=true", ownerA, 200).size());

		// 6. Activity log pagination & category filters
		JsonNode allActivity = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/activity?limit=5", ownerA, 200);
		assertTrue(allActivity.get("hasMore").asBoolean());
		assertEquals(5, allActivity.get("items").size());
		long nextBeforeSeq = allActivity.get("nextBeforeSeq").asLong();
		JsonNode olderActivity = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/activity?limit=20&beforeSeq=" + nextBeforeSeq,
			ownerA, 200);
		assertTrue(olderActivity.get("items").size() >= 3);
		assertTrue(olderActivity.get("items").get(0).get("seq").asLong() < nextBeforeSeq);

		JsonNode runsActivity = getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/activity?category=RUNS", ownerA, 200);
		assertTrue(runsActivity.get("items").size() >= 4);
		for (JsonNode entry : runsActivity.get("items")) {
			assertEquals("RUNS", entry.get("category").asString());
		}

		// 7. Create a second unassigned task and test multi-filters & trigram/escaped ILIKE search
		JsonNode unassignedTask = postJson("/api/companies/" + companyId + "/tasks", ownerA,
			"{\"title\":\"Triage backlog\",\"priority\":\"LOW\",\"status\":\"BACKLOG\"}", 201);
		assertEquals("NONE", unassignedTask.get("assigneeType").asString());
		assertEquals("SW-2", unassignedTask.get("issueKey").asString());

		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?unassigned=true", ownerA, 200).size());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?labelId=" + bugLabelId, ownerA, 200).size());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?participantId=" + partAgent.get("agentId").asString(), ownerA, 200).size());
		String encodedSearch = mvc.perform(get("/api/companies/" + companyId + "/tasks")
				.param("q", "% literal")
				.header(HttpHeaders.AUTHORIZATION, ownerA))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals(1, json.readTree(encodedSearch).size());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?q=SW-2", ownerA, 200).size());
		assertEquals(2, getJson("/api/companies/" + companyId + "/tasks?involvingMe=true", ownerA, 200).size());
		assertEquals(0, getJson("/api/companies/" + companyId + "/tasks?involvingMe=true&participantRole=REVIEWER", ownerA, 200).size());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?participantRole=COLLABORATOR", ownerA, 200).size());
		mvc.perform(delete("/api/companies/" + companyId + "/tasks/" + taskId + "/read")
				.header(HttpHeaders.AUTHORIZATION, ownerA))
			.andExpect(status().isOk());
		assertEquals(1, getJson("/api/companies/" + companyId + "/tasks?unreadOnly=true", ownerA, 200).size());

		// Foreign company isolation check on new endpoints
		getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/activity", ownerB, 404);
		getJson("/api/companies/" + companyId + "/tasks/" + taskId + "/contract-revisions", ownerB, 404);
		getJson("/api/companies/" + companyId + "/task-labels", ownerB, 404);
	}

	private JsonNode getJson(String path, String auth, int expectedStatus) throws Exception {
		String body = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth))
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
