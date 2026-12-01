package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.domain.TaskActorType;
import com.shiftwork.run.RunService;
import com.shiftwork.tools.ToolGrantService;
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
class Phase3TasksIntegrationTest {

	private static TestTokenIssuer tokenIssuer;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private PostgreSQLContainer postgres;

	@Autowired
	private ToolGrantService toolGrants;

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
	void agentAllowancesApprovalsDepthFlatteningQuotasAndCapabilityIsolation() throws Exception {
		String ownerA = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "p3-alice@shiftwork.test").claim("user_metadata", Map.of("display_name", "Alice P3")));
		String ownerB = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "p3-bob@shiftwork.test").claim("user_metadata", Map.of("display_name", "Bob P3")));

		String companyId = postJson("/api/companies", ownerA, "{\"name\":\"Phase3 Co\",\"goal\":\"Ship cleanly\"}", 201)
			.get("id").asString();
		String foreignCompanyId = postJson("/api/companies", ownerB, "{\"name\":\"Foreign Co\"}", 201)
			.get("id").asString();

		// 1. Create agents: Disabled, Proposer, Direct, Worker, PausedWorker
		String disabledAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA, """
			{"name":"Locked Agent","jobTitle":"Observer","permissions":{"taskCreationMode":"DISABLED"}}
			""", 201).get("id").asString();

		String proposerAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA, """
			{"name":"Proposer Agent","jobTitle":"Planner","permissions":{"taskCreationMode":"PROPOSE_APPROVAL","canAssignToAgents":true,"canAssignToHumans":false}}
			""", 201).get("id").asString();

		String directAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA, """
			{"name":"Direct Agent","jobTitle":"Tech Lead","permissions":{"taskCreationMode":"DIRECT","maxTasksPerRun":3,"maxTasksPerHour":10,"maxAgentHierarchyDepth":2,"canAssignToAgents":true}}
			""", 201).get("id").asString();

		String workerAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA, """
			{"name":"Worker Agent","jobTitle":"Builder"}
			""", 201).get("id").asString();

		String pausedAgentId = postJson("/api/companies/" + companyId + "/agents", ownerA, """
			{"name":"Paused Agent","jobTitle":"Paused"}
			""", 201).get("id").asString();
		postJson("/api/companies/" + companyId + "/agents/" + pausedAgentId + "/pause", ownerA, "{}", 200);

		// Create root task for Direct Agent to hold a run, plus tasks for Disabled & Proposer agents
		String rootTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA, """
			{"title":"Root Platform Epic","priority":"HIGH","assignedAgentId":"%s"}
			""".formatted(directAgentId), 201).get("id").asString();
		String proposerAnchorTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA, """
			{"title":"Proposer Anchor","assignedAgentId":"%s"}
			""".formatted(proposerAgentId), 201).get("id").asString();
		String disabledAnchorTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerA, """
			{"title":"Disabled Anchor","assignedAgentId":"%s"}
			""".formatted(disabledAgentId), 201).get("id").asString();

		UUID directRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + rootTaskId + "/runs",
			ownerA, "{\"allowManualFallback\":true}", 201).get("id").asString());
		UUID proposerRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + proposerAnchorTaskId + "/runs",
			ownerA, "{\"allowManualFallback\":true}", 201).get("id").asString());
		UUID disabledRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + disabledAnchorTaskId + "/runs",
			ownerA, "{\"allowManualFallback\":true}", 201).get("id").asString());

		String directToken = "Bearer " + toolGrants.mintAgentRunToken(directRunId, UUID.fromString(directAgentId)).orElseThrow();
		String proposerToken = "Bearer " + toolGrants.mintAgentRunToken(proposerRunId, UUID.fromString(proposerAgentId)).orElseThrow();
		String disabledToken = "Bearer " + toolGrants.mintAgentRunToken(disabledRunId, UUID.fromString(disabledAgentId)).orElseThrow();

		// Unauthenticated agent-tool call -> 401
		mvc.perform(get("/api/agent-tools/companies/" + companyId + "/tasks/ready"))
			.andExpect(status().isUnauthorized());

		// Cross-company call using Agent A's capability token -> 403 TOOL_ACCESS_DENIED
		assertEquals("TOOL_ACCESS_DENIED", postJson("/api/agent-tools/companies/" + foreignCompanyId + "/tasks",
			directToken, "{\"title\":\"Cross tenant escape\"}", 403).get("code").asString());

		// DISABLED agent -> 403 AGENT_TASK_CREATION_DISABLED
		assertEquals("AGENT_TASK_CREATION_DISABLED", postJson("/api/agent-tools/companies/" + companyId + "/tasks",
			disabledToken, "{\"title\":\"Blocked creation\"}", 403).get("code").asString());

		// PROPOSE_APPROVAL agent -> 202 PROPOSED, appears in approvals, approve creates task with AGENT attribution
		JsonNode proposalOutcome = postJson("/api/agent-tools/companies/" + companyId + "/tasks", proposerToken, """
			{"title":"Build Billing Webhook","priority":"URGENT","parentTaskId":"%s","assignedAgentId":"%s","idempotencyKey":"prop-1"}
			""".formatted(rootTaskId, workerAgentId), 202);
		assertEquals("PROPOSED", proposalOutcome.get("outcomeStatus").asString());
		String approvalId = proposalOutcome.get("approval").get("id").asString();
		assertEquals("CREATE_SUBTASKS", proposalOutcome.get("approval").get("actionKind").asString());

		JsonNode agentApprovals = getJson(
			"/api/companies/" + companyId + "/approvals?status=PENDING&agentId=" + proposerAgentId, ownerA, 200);
		assertEquals(1, agentApprovals.size());

		JsonNode decided = postJson("/api/companies/" + companyId + "/approvals/" + approvalId + "/decide",
			ownerA, "{\"decision\":\"APPROVED\",\"note\":\"Looks good\"}", 200);
		String approvedTaskId = decided.get("approvedTaskId").asString();
		assertNotNull(approvedTaskId);

		JsonNode approvedDetail = getJson("/api/companies/" + companyId + "/tasks/" + approvedTaskId, ownerA, 200);
		assertEquals("AGENT", approvedDetail.get("createdByType").asString());
		assertEquals(proposerAgentId, approvedDetail.get("createdByAgentId").asString());
		assertEquals(proposerRunId.toString(), approvedDetail.get("createdByRunId").asString());
		assertEquals(rootTaskId, approvedDetail.get("parentTaskId").asString());

		// Retrying same idempotencyKey returns DEDUPLICATED (200) pointing to same created task
		JsonNode retryProposed = postJson("/api/agent-tools/companies/" + companyId + "/tasks", proposerToken, """
			{"title":"Build Billing Webhook","priority":"URGENT","parentTaskId":"%s","assignedAgentId":"%s","idempotencyKey":"prop-1"}
			""".formatted(rootTaskId, workerAgentId), 200);
		assertEquals("DEDUPLICATED", retryProposed.get("outcomeStatus").asString());
		assertEquals(approvedTaskId, retryProposed.get("task").get("id").asString());

		// Assigning to PAUSED agent fails cleanly -> 422 TARGET_AGENT_UNAVAILABLE
		assertEquals("TARGET_AGENT_UNAVAILABLE", postJson("/api/agent-tools/companies/" + companyId + "/tasks",
			directToken, "{\"title\":\"Assign paused\",\"assignedAgentId\":\"" + pausedAgentId + "\"}", 422)
			.get("code").asString());

		// DIRECT agent: Child under root -> hierarchyDepth = 1
		JsonNode childRes = postJson("/api/agent-tools/companies/" + companyId + "/tasks", directToken, """
			{"title":"Design Auth Schema","parentTaskId":"%s","assignedAgentId":"%s","idempotencyKey":"dir-1"}
			""".formatted(rootTaskId, workerAgentId), 201);
		assertEquals("CREATED", childRes.get("outcomeStatus").asString());
		String childTaskId = childRes.get("task").get("id").asString();
		assertEquals(1, childRes.get("effectiveHierarchyDepth").asInt());
		assertEquals(rootTaskId, childRes.get("effectiveParentTaskId").asString());

		// Grandchild under Child -> automatically flattened to sibling under Root!
		JsonNode grandchildRes = postJson("/api/agent-tools/companies/" + companyId + "/tasks", directToken, """
			{"title":"Write Auth Migrations","parentTaskId":"%s","idempotencyKey":"dir-2"}
			""".formatted(childTaskId), 201);
		assertEquals("CREATED", grandchildRes.get("outcomeStatus").asString());
		assertEquals(childTaskId, grandchildRes.get("flattenedFromParentId").asString());
		assertEquals(rootTaskId, grandchildRes.get("effectiveParentTaskId").asString());
		assertEquals(1, grandchildRes.get("effectiveHierarchyDepth").asInt());

		// Strict depth rejection flag rejects instead of flattening -> 422 AGENT_HIERARCHY_DEPTH_EXCEEDED
		assertEquals("AGENT_HIERARCHY_DEPTH_EXCEEDED", postJson("/api/agent-tools/companies/" + companyId + "/tasks",
			directToken, """
			{"title":"Strict Grandchild","parentTaskId":"%s","strictDepthRejection":true}
			""".formatted(childTaskId), 422).get("code").asString());

		// Duplicate open title guard under same parent -> 409 DUPLICATE_OPEN_TASK
		assertEquals("DUPLICATE_OPEN_TASK", postJson("/api/agent-tools/companies/" + companyId + "/tasks",
			directToken, """
			{"title":"  design auth schema  ","parentTaskId":"%s"}
			""".formatted(rootTaskId), 409).get("code").asString());

		// Delegation cycle: Child is owned by workerAgentId and Root is owned by directAgentId;
		// trying to assign a new subtask under Child/Root back to directAgentId -> 409 DELEGATION_CYCLE
		assertEquals("DELEGATION_CYCLE", postJson("/api/agent-tools/companies/" + companyId + "/tasks",
			directToken, """
			{"title":"Ping pong back to lead","parentTaskId":"%s","assignedAgentId":"%s"}
			""".formatted(rootTaskId, directAgentId), 409).get("code").asString());

		// 3rd direct task succeeds with allowDuplicate=true, 4th hits maxTasksPerRun = 3 -> 429
		postJson("/api/agent-tools/companies/" + companyId + "/tasks", directToken, """
			{"title":"Design Auth Schema","parentTaskId":"%s","allowDuplicate":true,"idempotencyKey":"dir-3"}
			""".formatted(rootTaskId), 201);
		assertEquals("AGENT_TASK_QUOTA_EXCEEDED", postJson("/api/agent-tools/companies/" + companyId + "/tasks",
			directToken, "{\"title\":\"Fourth Task Over Cap\"}", 429).get("code").asString());
	}

	@Test
	void dependencyDagCycleDetectionBlockerGuardReadyQueueAndAutoUnblockWakeups() throws Exception {
		String ownerToken = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "dag@shiftwork.test").claim("user_metadata", Map.of("display_name", "DAG Owner")));
		String companyId = postJson("/api/companies", ownerToken, "{\"name\":\"DAG Co\"}", 201).get("id").asString();

		String workerId = postJson("/api/companies/" + companyId + "/agents", ownerToken, """
			{"name":"DAG Worker","jobTitle":"Engineer"}
			""", 201).get("id").asString();
		String leadId = postJson("/api/companies/" + companyId + "/agents", ownerToken, """
			{"name":"DAG Lead","jobTitle":"Lead"}
			""", 201).get("id").asString();

		// Create Tasks A, B, C and Parent P with subtasks S1, S2
		String taskA = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Task A Prerequisite\",\"priority\":\"HIGH\"}", 201).get("id").asString();
		String taskB = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Task B Dependent\",\"priority\":\"URGENT\",\"assignedAgentId\":\"" + workerId + "\"}", 201).get("id").asString();
		String taskC = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Task C Downstream\",\"priority\":\"LOW\"}", 201).get("id").asString();

		String parentId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Parent Initiative\",\"priority\":\"MEDIUM\",\"assignedAgentId\":\"" + leadId + "\"}", 201).get("id").asString();
		String sub1Id = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Subtask 1\",\"parentTaskId\":\"" + parentId + "\"}", 201).get("id").asString();
		String sub2Id = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Subtask 2\",\"parentTaskId\":\"" + parentId + "\"}", 201).get("id").asString();

		// Link A BLOCKS B and B BLOCKS C, plus A DISCOVERED_FROM C
		postJson("/api/companies/" + companyId + "/tasks/" + taskA + "/relations", ownerToken,
			"{\"targetTaskId\":\"" + taskB + "\",\"relationType\":\"BLOCKS\"}", 201);
		postJson("/api/companies/" + companyId + "/tasks/" + taskB + "/relations", ownerToken,
			"{\"targetTaskId\":\"" + taskC + "\",\"relationType\":\"BLOCKS\"}", 201);
		postJson("/api/companies/" + companyId + "/tasks/" + taskC + "/relations", ownerToken,
			"{\"targetTaskId\":\"" + taskA + "\",\"relationType\":\"DISCOVERED_FROM\"}", 201);

		// Transitive cycle check: C BLOCKS A -> 409 DEPENDENCY_CYCLE_DETECTED
		assertEquals("DEPENDENCY_CYCLE_DETECTED", postJson("/api/companies/" + companyId + "/tasks/" + taskC + "/relations",
			ownerToken, "{\"targetTaskId\":\"" + taskA + "\",\"relationType\":\"BLOCKS\"}", 409).get("code").asString());

		// Both tasks record task.relation_added activity and appear in /relations
		JsonNode bRelations = getJson("/api/companies/" + companyId + "/tasks/" + taskB + "/relations", ownerToken, 200);
		assertEquals(2, bRelations.size());
		JsonNode bActivity = getJson("/api/companies/" + companyId + "/tasks/" + taskB + "/activity", ownerToken, 200);
		assertTrue(bActivity.get("items").toString().contains("task.relation_added"));

		// Moving B to IN_PROGRESS fails -> 422 BLOCKED_BY_DEPENDENCIES
		JsonNode moveFail = patchJson("/api/companies/" + companyId + "/tasks/" + taskB, ownerToken,
			"{\"status\":\"IN_PROGRESS\"}", 422);
		assertEquals("BLOCKED_BY_DEPENDENCIES", moveFail.get("code").asString());
		assertTrue(moveFail.get("details").get("blockingTaskKeys").size() >= 1);

		// Starting a run on B fails -> 422 BLOCKED_BY_DEPENDENCIES
		JsonNode runFail = postJson("/api/companies/" + companyId + "/tasks/" + taskB + "/runs", ownerToken,
			"{\"allowManualFallback\":true}", 422);
		assertEquals("BLOCKED_BY_DEPENDENCIES", runFail.get("code").asString());

		// Ready Queue excludes B and C (blocked by prerequisites) and includes A (HIGH), Parent (MEDIUM), S1, S2
		JsonNode ready = getJson("/api/companies/" + companyId + "/tasks?readyOnly=true", ownerToken, 200);
		List<String> readyIds = new java.util.ArrayList<>();
		ready.forEach(item -> readyIds.add(item.get("id").asString()));
		assertTrue(readyIds.contains(taskA));
		assertFalse(readyIds.contains(taskB));
		assertFalse(readyIds.contains(taskC));
		assertEquals(taskA, readyIds.getFirst(), "Highest priority unblocked task A should appear first");

		// Complete A -> automatically logs task.dependencies_resolved on B and wakes DAG Worker on B!
		patchJson("/api/companies/" + companyId + "/tasks/" + taskA, ownerToken, "{\"status\":\"DONE\"}", 200);

		JsonNode bDetail = getJson("/api/companies/" + companyId + "/tasks/" + taskB, ownerToken, 200);
		assertEquals(0, bDetail.get("unresolvedBlockerCount").asInt());
		assertTrue(bDetail.get("readyToWork").asBoolean());
		assertNotNull(bDetail.get("activeRunId").asString(), "Completing last blocker A should wake assigned agent on B");

		JsonNode bRuns = getJson("/api/companies/" + companyId + "/agents/" + workerId + "/runs?limit=10", ownerToken, 200);
		assertEquals("BLOCKERS_RESOLVED", bRuns.get(0).get("trigger").asString());

		// Check agent tool task_get_context & task_comment attribution on parent + Subtasks / Parent completion
		patchJson("/api/companies/" + companyId + "/tasks/" + sub1Id, ownerToken,
			"{\"assignedAgentId\":\"" + workerId + "\"}", 200);
		String leadCtxTask = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Lead Tool Runner\",\"assignedAgentId\":\"" + leadId + "\"}", 201).get("id").asString();
		UUID leadRunId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + leadCtxTask + "/runs",
			ownerToken, "{\"allowManualFallback\":true}", 201).get("id").asString());
		String leadToken = "Bearer " + toolGrants.mintAgentRunToken(leadRunId, UUID.fromString(leadId)).orElseThrow();

		JsonNode ctx = getJson("/api/agent-tools/companies/" + companyId + "/tasks/" + parentId + "/context", leadToken, 200);
		assertEquals(2, ctx.get("dependencies").get("subtaskProgress").get("totalCount").asInt());
		assertEquals(0, ctx.get("dependencies").get("subtaskProgress").get("doneCount").asInt());

		postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + parentId + "/comments", leadToken,
			"{\"body\":\"Checking subtask progress from agent tool\"}", 201);

		// Complete S1 (DONE) and S2 (CANCELLED) -> parent gets task.subtasks_completed & ALL_SUBTASKS_COMPLETED wakeup
		patchJson("/api/companies/" + companyId + "/tasks/" + sub1Id, ownerToken, "{\"status\":\"DONE\"}", 200);
		patchJson("/api/companies/" + companyId + "/tasks/" + sub2Id, ownerToken, "{\"status\":\"CANCELLED\"}", 200);

		JsonNode parentActivity = getJson("/api/companies/" + companyId + "/tasks/" + parentId + "/activity", ownerToken, 200);
		assertTrue(parentActivity.get("items").toString().contains("task.subtasks_completed"));

		JsonNode leadRuns = getJson("/api/companies/" + companyId + "/agents/" + leadId + "/runs?limit=10", ownerToken, 200);
		boolean foundAllSubtasksWake = false;
		for (JsonNode r : leadRuns) {
			if ("ALL_SUBTASKS_COMPLETED".equals(r.get("trigger").asString())
				&& parentId.equals(r.get("taskId").asString())) {
				foundAllSubtasksWake = true;
			}
		}
		assertTrue(foundAllSubtasksWake, "Completing last open subtask should wake parent's assigned agent with ALL_SUBTASKS_COMPLETED");

		// Confirm Flyway applied V18 and V21 cleanly
		try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
			 var st = conn.createStatement();
			 var rs = st.executeQuery("select count(*) from flyway_schema_history where success = true and version in ('18', '21')")) {
			assertTrue(rs.next());
			assertEquals(2, rs.getInt(1));
		}
	}

	@Test
	void masterReviewAgentToolsTerminalTokenNullAssigneeAnswerClarificationAndUnblockedTasks() throws Exception {
		String ownerToken = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString())
			.claim("email", "mr3@shiftwork.test").claim("user_metadata", Map.of("display_name", "MR Three")));
		String companyId = postJson("/api/companies", ownerToken, "{\"name\":\"MR3 Co\"}", 201).get("id").asString();

		String agentAId = postJson("/api/companies/" + companyId + "/agents", ownerToken, """
			{"name":"Agent A","jobTitle":"Worker","permissions":{"taskCreationMode":"PROPOSE_APPROVAL","canAssignToAgents":true,"maxTasksPerHour":2}}
			""", 201).get("id").asString();
		String agentBId = postJson("/api/companies/" + companyId + "/agents", ownerToken, """
			{"name":"Agent B","jobTitle":"Reviewer"}
			""", 201).get("id").asString();

		// Scope Agent A's allowedAssigneeAgentIds to Agent B (for B-07 List.copyOf .contains(null) check)
		patchJson("/api/companies/" + companyId + "/agents/" + agentAId, ownerToken, """
			{"permissions":{"taskCreationMode":"PROPOSE_APPROVAL","canAssignToAgents":true,"allowedAssigneeAgentIds":["%s"],"maxTasksPerHour":2}}
			""".formatted(agentBId), 200);

		String aTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Agent A Task\",\"assignedAgentId\":\"" + agentAId + "\"}", 201).get("id").asString();
		UUID runAId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + aTaskId + "/runs",
			ownerToken, "{\"allowManualFallback\":true}", 201).get("id").asString());
		String tokenA = "Bearer " + toolGrants.mintAgentRunToken(runAId, UUID.fromString(agentAId)).orElseThrow();

		// B-09: Invalid BUG custom field rejected upfront in PROPOSE_APPROVAL (not delayed until approval)
		postJson("/api/agent-tools/companies/" + companyId + "/tasks", tokenA, """
			{"title":"Bad BUG Proposal","taskType":"BUG","customFields":{"severity":"EXTREME"}}
			""", 422);

		// B-09: Valid proposal + approve creates task without double-counting against maxTasksPerHour = 2
		JsonNode prop1 = postJson("/api/agent-tools/companies/" + companyId + "/tasks", tokenA, """
			{"title":"Valid Proposal 1","assignedAgentId":"%s","idempotencyKey":"mr3-p1"}
			""".formatted(agentBId), 202);
		// Reusing same idempotencyKey with altered status/taskType -> 409 IDEMPOTENCY_KEY_REUSED
		assertEquals("IDEMPOTENCY_KEY_REUSED", postJson("/api/agent-tools/companies/" + companyId + "/tasks", tokenA, """
			{"title":"Valid Proposal 1","assignedAgentId":"%s","taskType":"RESEARCH","idempotencyKey":"mr3-p1"}
			""".formatted(agentBId), 409).get("code").asString());
		postJson("/api/companies/" + companyId + "/approvals/" + prop1.get("approval").get("id").asString() + "/decide",
			ownerToken, "{\"decision\":\"APPROVED\"}", 200);
		// Second proposal still allowed within maxTasksPerHour = 2 (no double-counting of prop1!)
		postJson("/api/agent-tools/companies/" + companyId + "/tasks", tokenA, """
			{"title":"Valid Proposal 2","assignedAgentId":"%s","idempotencyKey":"mr3-p2"}
			""".formatted(agentBId), 202);

		// B-07: Updating unassigned task with assigneeType=AGENT and null assignedAgentId must NOT throw 500 NPE
		String unassignedId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Unassigned Target\"}", 201).get("id").asString();
		assertEquals("ASSIGNEE_MUTUAL_EXCLUSION", patchJson("/api/agent-tools/companies/" + companyId + "/tasks/" + unassignedId,
			tokenA, "{\"assigneeType\":\"AGENT\"}", 422).get("code").asString());

		// B-08 + MR-D03: Agent A asks Agent B NOT_CREATOR clarification; Agent B answers via agent-tools endpoint
		JsonNode clar = postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + aTaskId + "/clarifications", tokenA, """
			{"question":"Which cache TTL?","addresseeType":"AGENT","addresseeAgentId":"%s","resolverPolicy":"NOT_CREATOR","pauseActiveRun":false}
			""".formatted(agentBId), 201);
		String clarId = clar.get("id").asString();
		String bTaskId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Agent B Session\",\"assignedAgentId\":\"" + agentBId + "\"}", 201).get("id").asString();
		UUID runBId = UUID.fromString(postJson("/api/companies/" + companyId + "/tasks/" + bTaskId + "/runs",
			ownerToken, "{\"allowManualFallback\":true}", 201).get("id").asString());
		String tokenB = "Bearer " + toolGrants.mintAgentRunToken(runBId, UUID.fromString(agentBId)).orElseThrow();

		// Complete Agent A's manual run first (and finish any queued MENTION wakeup on aTaskId) so Agent A's WAKE_FALLBACK can dispatch cleanly
		postJson("/api/companies/" + companyId + "/tasks/" + aTaskId + "/manual-handoff", ownerToken,
			"{\"action\":\"SUBMIT_RESULT\",\"resultText\":\"Paused pending reply\",\"markTaskDone\":false}", 200);
		JsonNode aTaskState = getJson("/api/companies/" + companyId + "/tasks/" + aTaskId, ownerToken, 200);
		if (!aTaskState.path("activeRunId").isNull() && !aTaskState.path("activeRunId").asString().isBlank()) {
			postJson("/api/companies/" + companyId + "/tasks/" + aTaskId + "/manual-handoff", ownerToken,
				"{\"action\":\"SUBMIT_RESULT\",\"resultText\":\"Ack mention\",\"markTaskDone\":false}", 200);
		}
		JsonNode ansRes = postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + aTaskId + "/clarifications/" + clarId + "/answer",
			tokenB, "{\"answerText\":\"Use 300s TTL\"}", 200);
		assertEquals("ANSWERED", ansRes.get("clarification").get("status").asString());
		assertEquals("WAKE_FALLBACK", ansRes.get("delivery").get("deliveryMode").asString());
		assertFalse(ansRes.get("triggeredRunId").isNull());

		// MR-D01: Completing a prerequisite returns unblockedTasks on PATCH /tasks/{id} -> DONE
		String blockerId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Prerequisite Task\"}", 201).get("id").asString();
		String downstreamId = postJson("/api/companies/" + companyId + "/tasks", ownerToken,
			"{\"title\":\"Downstream Unlocked Task\"}", 201).get("id").asString();
		postJson("/api/companies/" + companyId + "/tasks/" + blockerId + "/relations", ownerToken,
			"{\"targetTaskId\":\"" + downstreamId + "\",\"relationType\":\"BLOCKS\"}", 201);
		JsonNode blockerDone = patchJson("/api/companies/" + companyId + "/tasks/" + blockerId, ownerToken,
			"{\"status\":\"DONE\"}", 200);
		assertEquals(1, blockerDone.get("unblockedTasks").size());
		assertEquals(downstreamId, blockerDone.get("unblockedTasks").get(0).get("id").asString());
		assertFalse(blockerDone.get("unblockedTasks").get(0).get("issueKey").asString().isBlank());

		// B-06: Token bound to SUCCEEDED run can no longer mutate tasks (403 RUN_NOT_ACTIVE)
		postJson("/api/companies/" + companyId + "/tasks/" + bTaskId + "/manual-handoff", ownerToken,
			"{\"action\":\"SUBMIT_RESULT\",\"resultText\":\"Finished B\",\"markTaskDone\":false}", 200);
		assertEquals("RUN_NOT_ACTIVE", postJson("/api/agent-tools/companies/" + companyId + "/tasks/" + aTaskId + "/comments",
			tokenB, "{\"body\":\"Late token call after SUCCEEDED\"}", 403).get("code").asString());
	}

	private JsonNode getJson(String path, String auth, int expectedStatus) throws Exception {
		var result = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth))
			.andExpect(status().is(expectedStatus))
			.andReturn();
		return json.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode postJson(String path, String auth, String body, int expectedStatus) throws Exception {
		var result = mvc.perform(post(path)
			.header(HttpHeaders.AUTHORIZATION, auth)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body))
			.andExpect(status().is(expectedStatus))
			.andReturn();
		String text = result.getResponse().getContentAsString();
		return text.isBlank() ? json.createObjectNode() : json.readTree(text);
	}

	private JsonNode patchJson(String path, String auth, String body, int expectedStatus) throws Exception {
		var result = mvc.perform(patch(path)
			.header(HttpHeaders.AUTHORIZATION, auth)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body))
			.andExpect(status().is(expectedStatus))
			.andReturn();
		return json.readTree(result.getResponse().getContentAsString());
	}
}
