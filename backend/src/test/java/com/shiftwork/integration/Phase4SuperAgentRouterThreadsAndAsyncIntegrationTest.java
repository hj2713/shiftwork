package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.domain.Phase4HarnessModels.*;
import com.shiftwork.run.Phase4HarnessService;
import com.shiftwork.run.RunDispatchWakeupBus;
import com.shiftwork.run.TaskRunSteeringRegistry;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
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
	"shiftwork.acp.server-enabled=true"
})
@AutoConfigureMockMvc
class Phase4SuperAgentRouterThreadsAndAsyncIntegrationTest {

	private static TestTokenIssuer tokenIssuer;

	@DynamicPropertySource
	static void configureProperties(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 41);
		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(vaultBytes));
	}

	@AfterAll
	static void cleanup() throws Exception {
		if (tokenIssuer != null) tokenIssuer.close();
	}

	static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable ignored) {
			return false;
		}
	}

	@Autowired MockMvc mvc;
	@Autowired JsonMapper json;
	@Autowired Phase4HarnessService harness;
	@Autowired TaskRunSteeringRegistry steeringRegistry;
	@Autowired RunDispatchWakeupBus wakeupBus;

	private String testAuthHeader(String sub, String email) throws Exception {
		return "Bearer " + tokenIssuer.sign(b -> b.subject(sub).claim("email", email));
	}

	@Test
	void phase4RouterFilterReferenceGraphMilestonesSteerStopAndSpeculativeExecution() throws Exception {
		String auth = testAuthHeader(UUID.randomUUID().toString(), "phase4@example.com");

		// 1. Create company + agent + general thread + task
		String companyJson = mvc.perform(post("/api/companies")
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Phase4 Co\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID companyId = UUID.fromString(json.readTree(companyJson).get("id").asString());

		String agentJson = mvc.perform(post("/api/companies/{c}/agents", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Builder\",\"jobTitle\":\"Engineer\",\"provider\":\"OPENAI\",\"modelId\":\"gpt-4.1-mini\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID agentId = UUID.fromString(json.readTree(agentJson).get("id").asString());

		String threadJson = mvc.perform(post("/api/companies/{c}/chat/threads", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"threadKind\":\"COMPANY_CHANNEL\",\"title\":\"Engineering\",\"participantAgentIds\":[\"" + agentId + "\"]}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID threadId = UUID.fromString(json.readTree(threadJson).get("id").asString());

		// 2. Stage 1 deterministic skip on casual chatter (zero LLM calls, 0 triggered runs)
		String noiseResp = mvc.perform(post("/api/companies/{c}/chat/threads/{t}/messages", companyId, threadId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"body\":\"sounds good!\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		assertEquals(0, json.readTree(noiseResp).get("triggeredRuns").size());

		String decisionsJson = mvc.perform(get("/api/companies/{c}/router/decisions", companyId)
				.header("Authorization", auth))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode decisions = json.readTree(decisionsJson);
		assertFalse(decisions.isEmpty());
		assertEquals("STAGE_1_DETERMINISTIC", decisions.get(0).get("filterStage").asString());
		assertEquals("IGNORE", decisions.get(0).get("action").asString());
		assertFalse(decisions.get(0).get("llmInvoked").asBoolean());

		// 3. Stage 1 @mention routes deterministically and creates Thread Subscription
		String mentionResp = mvc.perform(post("/api/companies/{c}/chat/threads/{t}/messages", companyId, threadId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"body\":\"@Builder please check status\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		assertEquals(1, json.readTree(mentionResp).get("triggeredRuns").size());

		String subsJson = mvc.perform(get("/api/companies/{c}/threads/{t}/subscriptions", companyId, threadId)
				.header("Authorization", auth))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals(1, json.readTree(subsJson).size());
		assertEquals("ACTIVE", json.readTree(subsJson).get(0).get("mode").asString());

		// 4. Create Task + Start Run + Initializer feature_list.json milestones + Reference Graph
		String taskJson = mvc.perform(post("/api/companies/{c}/tasks", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"Multi-step feature\",\"assignedAgentId\":\"" + agentId + "\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID taskId = UUID.fromString(json.readTree(taskJson).get("id").asString());

		String runJson = mvc.perform(post("/api/companies/{c}/tasks/{task}/start", companyId, taskId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowManualFallback\":true}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID runId = UUID.fromString(json.readTree(runJson).get("id").asString());

		// Sync 3 milestones (1 passed, 2 pending) + init.sh
		String syncPayload = """
			{
			  "taskId": "%s",
			  "initScriptPath": "./init.sh",
			  "items": [
			    {"featureKey": "feat-1", "category": "functional", "description": "Setup schema", "steps": ["run migrate"], "passes": false, "sortOrder": 1},
			    {"featureKey": "feat-2", "category": "functional", "description": "Build API", "steps": ["curl endpoint"], "passes": false, "sortOrder": 2},
			    {"featureKey": "feat-3", "category": "functional", "description": "Verify UI", "steps": ["run browser"], "passes": false, "sortOrder": 3}
			  ]
			}
			""".formatted(taskId);
		String milestonesJson = mvc.perform(post("/api/companies/{c}/runs/{r}/milestones", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(syncPayload))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals(3, json.readTree(milestonesJson).get("total").asInt());
		assertEquals(0, json.readTree(milestonesJson).get("passed").asInt());

		mvc.perform(patch("/api/companies/{c}/runs/{r}/milestones/feat-1", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"passes\":true,\"verifiedCommitSha\":\"abc1234\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.passes").value(true));

		// Reference graph multi-hop lookup: TASK -> RUN -> COMMIT
		String graphJson = mvc.perform(get("/api/companies/{c}/reference-graph", companyId)
				.header("Authorization", auth)
				.param("rootType", "TASK")
				.param("rootId", taskId.toString())
				.param("maxDepth", "2"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode links = json.readTree(graphJson).get("links");
		assertTrue(links.size() >= 2);
		boolean foundCommitHop = false;
		for (JsonNode link : links) {
			if ("COMMIT".equals(link.get("targetType").asString()) && "abc1234".equals(link.get("targetId").asString())) {
				foundCommitHop = true;
			}
		}
		assertTrue(foundCommitHop);

		// 5. Full-Duplex live steer + graceful stop
		List<String> receivedSteer = new ArrayList<>();
		steeringRegistry.register(runId, receivedSteer::add);
		try {
			mvc.perform(post("/api/companies/{c}/runs/{r}/steer", companyId, runId)
					.header("Authorization", auth)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"guidance\":\"Focus on feat-2 next and skip feat-1\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DELIVERED"));
			assertEquals(List.of("Focus on feat-2 next and skip feat-1"), receivedSteer);
		} finally {
			steeringRegistry.unregister(runId);
		}

		// 6. Read-only Speculative Execution blocks mutations and records blocked attempt
		String specJson = mvc.perform(post("/api/companies/{c}/runs/{r}/speculative", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"taskId\":\"" + taskId + "\",\"agentId\":\"" + agentId + "\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.readOnlyEnforced").value(true))
			.andReturn().getResponse().getContentAsString();
		UUID specId = UUID.fromString(json.readTree(specJson).get("id").asString());

		// Read action allowed
		mvc.perform(post("/api/companies/{c}/speculative/{s}/guard-check", companyId, specId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"actionName\":\"read_file\",\"isMutation\":false}"))
			.andExpect(status().isOk());

		// Mutation blocked with 403 SPECULATIVE_READ_ONLY_VIOLATION
		mvc.perform(post("/api/companies/{c}/speculative/{s}/guard-check", companyId, specId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"actionName\":\"write_file\",\"isMutation\":true}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("SPECULATIVE_READ_ONLY_VIOLATION"));

		String specListJson = mvc.perform(get("/api/companies/{c}/runs/{r}/speculative", companyId, runId)
				.header("Authorization", auth))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertEquals("BLOCKED_MUTATION", json.readTree(specListJson).get(0).get("status").asString());
		assertEquals("write_file", json.readTree(specListJson).get(0).get("blockedAttempts").get(0).asString());

		// Late guard-check or complete on terminal BLOCKED_MUTATION session returns 409 Conflict
		mvc.perform(post("/api/companies/{c}/speculative/{s}/guard-check", companyId, specId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"actionName\":\"read_file\",\"isMutation\":false}"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SPECULATIVE_SESSION_NOT_RUNNING"));

		// 7. Live ANSWER_DIRECTLY chat path on a fresh channel without active subscriptions
		String statusThreadJson = mvc.perform(post("/api/companies/{c}/chat/threads", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"threadKind\":\"COMPANY_CHANNEL\",\"title\":\"Status Check\",\"participantAgentIds\":[\"" + agentId + "\"]}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID statusThreadId = UUID.fromString(json.readTree(statusThreadJson).get("id").asString());

		mvc.perform(post("/api/companies/{c}/chat/threads/{t}/messages", companyId, statusThreadId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"body\":\"What is the current status?\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.triggeredRuns.length()").value(0));

		mvc.perform(get("/api/companies/{c}/router/decisions", companyId)
				.header("Authorization", auth)
				.param("limit", "10"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].action").value("ANSWER_DIRECTLY"))
			.andExpect(jsonPath("$[0].llmInvoked").value(false));

		// Graceful stop preserves worktree flag
		mvc.perform(post("/api/companies/{c}/runs/{r}/stop", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"preserveWorktree\":true,\"reason\":\"Pause for human review\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("CANCELLED"));
	}
}
