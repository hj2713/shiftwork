package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.company.GitHubAppService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.Phase5HarnessModels.*;
import com.shiftwork.governance.ProactiveMemoryInjector;
import com.shiftwork.run.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
	"shiftwork.acp.server-enabled=true",
	"shiftwork.github.webhook-secret=test-webhook-secret"
})
@AutoConfigureMockMvc
class Phase5MemoryWatchdogCloudIntegrationTest {

	private static TestTokenIssuer tokenIssuer;

	@DynamicPropertySource
	static void configureProperties(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 51);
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
	@Autowired ProactiveMemoryInjector proactiveMemory;
	@Autowired RunWatchdogService watchdog;
	@Autowired RunCheckpointService checkpoints;
	@Autowired CrossEngineRecoveryService recovery;
	@Autowired Phase4HarnessService phase4Harness;
	@Autowired TaskRunRepository runsRepo;
	@Autowired GitHubAppService githubAppService;

	private String testAuthHeader(String sub, String email) throws Exception {
		return "Bearer " + tokenIssuer.sign(b -> b.subject(sub).claim("email", email));
	}

	@Test
	void phase5MemoryDreamingWatchdogCheckpointsCloudAndGitHubApp() throws Exception {
		String auth = testAuthHeader(UUID.randomUUID().toString(), "phase5@example.com");

		// 1. Setup company + agent + task
		String companyJson = mvc.perform(post("/api/companies")
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Phase5 Co\"}"))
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

		String taskJson = mvc.perform(post("/api/companies/{c}/tasks", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\":\"Verify Phase 5 Harness\",\"assignedAgentId\":\"" + agentId + "\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		UUID taskId = UUID.fromString(json.readTree(taskJson).get("id").asString());

		// 2. Feature 5.1: 3-Tier Memory Core budget cap + Skill synthesis + Dreaming consolidation
		mvc.perform(put("/api/companies/{c}/memory/records", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"agentId", agentId,
					"tier", "CORE",
					"scope", "AGENT",
					"memoryKey", "stack",
					"title", "Tech Stack",
					"content", "Java 25 + Spring Boot + Postgres",
					"pinned", true
				))))
			.andExpect(status().isOk());

		String oversized = "x".repeat(4200);
		mvc.perform(put("/api/companies/{c}/memory/records", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"agentId", agentId,
					"tier", "CORE",
					"scope", "AGENT",
					"memoryKey", "too-big",
					"content", oversized
				))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CORE_MEMORY_BUDGET_EXCEEDED"));

		// Duplicate episodic memories for Dreaming consolidation
		for (int i = 1; i <= 2; i++) {
			mvc.perform(put("/api/companies/{c}/memory/records", companyId)
					.header("Authorization", auth)
					.contentType(MediaType.APPLICATION_JSON)
					.content(json.writeValueAsString(Map.of(
						"agentId", agentId,
						"tier", "EPISODIC",
						"scope", "COMPANY",
						"memoryKey", "viewport-fix-" + i,
						"title", "Mobile Viewport Grid Fix",
						"content", "Always use minmax(0, 1fr) in grid-template-columns for mobile viewports.",
						"tags", List.of("mobile-grid")
					))))
				.andExpect(status().isOk());
		}

		// Save active learned skill (.agents/skills/mobile-grid-fix/SKILL.md)
		mvc.perform(put("/api/companies/{c}/memory/skills", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"agentId", agentId,
					"slug", "mobile-grid-fix",
					"title", "Mobile Viewport Grid Fix",
					"summary", "Prevent horizontal overflow on 390px viewports",
					"skillMarkdown", "# Mobile Viewport Grid Fix\nUse minmax(0, 1fr).",
					"triggerKeywords", List.of("overflow", "viewport", "grid"),
					"status", "ACTIVE"
				))))
			.andExpect(status().isOk());

		String dreamingJson = mvc.perform(post("/api/companies/{c}/memory/dreaming/run", companyId)
				.header("Authorization", auth))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode dreamNode = json.readTree(dreamingJson);
		assertEquals(1, dreamNode.get("duplicatesMerged").asInt());

		// 3. Feature 5.2: Create an active RUNNING run, test Proactive Recall + Watchdog Loop + Checkpoint Recovery
		UUID runId = UUID.randomUUID();
		runsRepo.insert(new TaskRunRepository.Start(
			runId, companyId, taskId, agentId, null, null, null, null,
			ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY, BillingModel.API_METERED,
			RunStatus.RUNNING, RunTrigger.ON_DEMAND, null, "gpt-4.1-mini", null,
			null, Instant.now(), null, null
		));

		int injectedFirst = proactiveMemory.inspectAndInject(companyId, runId, agentId,
			List.of("error: horizontal overflow detected in mobile viewport grid"));
		assertTrue(injectedFirst >= 1, "Proactive memory should inject matching skill/memory mid-stream");
		int injectedRepeat = proactiveMemory.inspectAndInject(companyId, runId, agentId,
			List.of("error: horizontal overflow detected in mobile viewport grid"));
		assertEquals(0, injectedRepeat, "Already-injected items must not duplicate in same run");

		// Simulate 3 identical failing tool errors -> Watchdog STEER_HINT -> ESCALATE_PAUSE
		List<TaskRunRepository.Event> loopErrors = List.of(
			new TaskRunRepository.Event(10, "tool_error", "{\"message\":\"Compilation failed: missing semicolon\"}", Instant.now()),
			new TaskRunRepository.Event(11, "tool_error", "{\"message\":\"Compilation failed: missing semicolon\"}", Instant.now()),
			new TaskRunRepository.Event(12, "tool_error", "{\"message\":\"Compilation failed: missing semicolon\"}", Instant.now())
		);
		runsRepo.saveEvents(runId, loopErrors);

		Optional<WatchdogIntervention> firstIntervention = watchdog.evaluateRunNow(runId);
		assertTrue(firstIntervention.isPresent());
		assertEquals(WatchdogTriggerKind.NO_PROGRESS_LOOP, firstIntervention.get().triggerKind());
		assertEquals(WatchdogAction.STEER_HINT, firstIntervention.get().actionTaken());

		Optional<WatchdogIntervention> secondIntervention = watchdog.evaluateRunNow(runId);
		assertTrue(secondIntervention.isPresent());
		assertEquals(WatchdogAction.ESCALATE_PAUSE, secondIntervention.get().actionTaken());
		assertNotNull(secondIntervention.get().checkpointId());

		// Cross-engine checkpoint recovery & ToS check
		assertEquals(Optional.of("claude-agent-acp"),
			recovery.selectFallbackEngine("codex-acp", ConnectionAuthKind.SERVER_API_KEY, null, true));
		assertEquals(Optional.empty(),
			recovery.selectFallbackEngine("claude-agent-acp", ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION, null, true));

		String recoverJson = mvc.perform(post("/api/companies/{c}/runs/{r}/checkpoints/recover", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"failedEngineId\":\"codex-acp\",\"targetEngineId\":\"claude-agent-acp\",\"reason\":\"Quota exhausted\"}"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		JsonNode recoverNode = json.readTree(recoverJson);
		assertEquals("claude-agent-acp", recoverNode.get("targetEngineId").asString());
		assertTrue(recoverNode.get("handoffPrompt").asString().contains("Cross-Engine Checkpoint Recovery"));

		// 4. Feature 5.3: Cloud Sandbox ToS guard + Bundle staging, and Opt-In GitHub App (EXT-01)
		mvc.perform(get("/api/companies/{c}/sandboxes/eligibility", companyId)
				.header("Authorization", auth)
				.param("authKind", "LOCAL_CLAUDE_SUBSCRIPTION"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.cloudSandboxAllowed").value(false));

		mvc.perform(post("/api/companies/{c}/sandboxes/runs/{r}/provision", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"authKind\":\"LOCAL_CLAUDE_SUBSCRIPTION\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("CONSUMER_OAUTH_CLOUD_FORBIDDEN"));

		mvc.perform(post("/api/companies/{c}/sandboxes/runs/{r}/provision", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"authKind\":\"SERVER_API_KEY\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("RUNNING"));

		mvc.perform(post("/api/companies/{c}/sandboxes/runs/{r}/sync", companyId, runId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"));

		// Opt-In GitHub App connect + EXT-01 policy + Webhook HMAC + clean disconnect
		mvc.perform(post("/api/companies/{c}/integrations/github/connect", companyId)
				.header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"installationId", 998877,
					"accountLogin", "octocat",
					"repoFullName", "octocat/shiftwork-demo",
					"defaultBaseBranch", "main",
					"openPrOnApprove", true
				))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.repoFullName").value("octocat/shiftwork-demo"));

		GitHubAppInstallation install = githubAppService.findActiveInstallationInternal(companyId).orElseThrow();
		assertThrows(Exception.class, () -> githubAppService.assertActionAllowed(install, "FORCE_PUSH"));

		String webhookBody = "{\"action\":\"opened\",\"installation\":{\"id\":998877},\"repository\":{\"full_name\":\"octocat/shiftwork-demo\"}}";
		mvc.perform(post("/api/webhooks/github")
				.header("X-GitHub-Event", "pull_request")
				.header("X-Hub-Signature-256", "sha256=deadbeef")
				.contentType(MediaType.APPLICATION_JSON)
				.content(webhookBody))
			.andExpect(status().isUnauthorized());

		mvc.perform(post("/api/webhooks/github")
				.header("X-GitHub-Event", "pull_request")
				.header("X-Hub-Signature-256", signGithubWebhook("test-webhook-secret", webhookBody))
				.contentType(MediaType.APPLICATION_JSON)
				.content(webhookBody))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.handled").value(true));

		mvc.perform(delete("/api/companies/{c}/integrations/github", companyId)
				.header("Authorization", auth))
			.andExpect(status().isNoContent());
	}

	private static String signGithubWebhook(String secret, String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
		return "sha256=" + HexFormat.of().formatHex(digest);
	}
}
