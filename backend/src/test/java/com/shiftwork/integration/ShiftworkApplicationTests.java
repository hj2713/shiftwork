package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserProfile;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.database.repository.CompanyRepository;
import com.shiftwork.database.repository.UserRepository;
import java.sql.DriverManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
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
@SpringBootTest(classes = ShiftworkApplication.class, properties = { "shiftwork.web-origin=http://localhost:5173", "shiftwork.dispatch.interval-ms=200", "shiftwork.runner.reap-interval-ms=200" })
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

	@Autowired
	private JsonMapper json;

	@DynamicPropertySource
	static void configureIssuer(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		registry.add("shiftwork.vault-master-key-base64", () -> java.util.Base64.getEncoder().encodeToString(new byte[32]));
		registry.add("SHIFTWORK_AUTH_ISSUER_URI", tokenIssuer::issuer);
	}

	@AfterAll
	static void stopIssuer() {
		if (tokenIssuer != null) tokenIssuer.close();
	}

	static boolean isDockerAvailable() {
		return DockerClientFactory.instance().isDockerAvailable();
	}

	private String bearer() throws com.nimbusds.jose.JOSEException { return "Bearer " + tokenIssuer.sign(claims -> claims.subject(UUID.randomUUID().toString())); }

	private JsonNode postJson(String path, String token, String body, int expected) throws Exception {
		var request=post(path).contentType(MediaType.APPLICATION_JSON).content(body);
		if (token!=null) request.header(HttpHeaders.AUTHORIZATION,token);
		var response=mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
		return json.readTree(response.getContentAsString());
	}

	private String company(String token) throws Exception {
		return COMPANIES + "/" + postJson(COMPANIES,token,"{\"name\":\"Agent tests\"}",201).get("id").asString();
	}

	@Test
	void exactPairingAttemptIsPrivateSingleUseAndSupportsRevocation() throws Exception {
		String owner=bearer(), stranger=bearer();
		String codes="/api/runners/pairing-codes";
		var first=postJson(codes,owner,"{\"runnerLabel\":\"Laptop\"}",201);
		var second=postJson(codes,owner,"{\"runnerLabel\":\"Laptop\"}",201);
		String pending=codes+"/"+first.get("pairingCodeId").asString(), paired=codes+"/"+second.get("pairingCodeId").asString();
		mvc.perform(get(paired).header("Authorization",stranger)).andExpect(status().isNotFound());
		mvc.perform(get(paired)).andExpect(status().isUnauthorized());
		String pair=json.writeValueAsString(java.util.Map.of("pairingCode",second.get("pairingCode").asString(),"name","Laptop",
			"hostname","test-host","osLabel","Linux","cliVersion","1","detectedProviders",List.of("OPENAI"),
			"supportedAuthKinds",List.of("LOCAL_API_KEY")));
		var device=postJson("/api/runner/pair",null,pair,201);
		String id=device.get("runnerId").asString(), secret="Bearer "+device.get("runnerToken").asString();
		postJson("/api/runner/pair",null,pair,401);
		mvc.perform(get(pending).header("Authorization",owner)).andExpect(jsonPath("$.status").value("PENDING"))
			.andExpect(jsonPath("$.runnerId").value(nullValue()));
		mvc.perform(get(paired).header("Authorization",owner)).andExpect(jsonPath("$.status").value("PAIRED"))
			.andExpect(jsonPath("$.runner.id").value(id)).andExpect(jsonPath("$.runner.hostname").value("test-host"))
			.andExpect(jsonPath("$.runner.detectedProviders[0]").value("OPENAI")).andExpect(jsonPath("$.pairingCode").doesNotExist())
			.andExpect(jsonPath("$.runner.runnerToken").doesNotExist());
		postJson("/api/runner/heartbeat",secret,"{}",200);
		mvc.perform(post("/api/runner/heartbeat").header("Authorization",owner)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/runners").header("Authorization",secret)).andExpect(status().isUnauthorized());
		mvc.perform(delete("/api/runners/"+id).header("Authorization",stranger)).andExpect(status().isNotFound());
		mvc.perform(delete("/api/runners/"+id).header("Authorization",owner)).andExpect(status().isNoContent());
		mvc.perform(post("/api/runner/heartbeat").header("Authorization",secret)).andExpect(status().isUnauthorized());
		try (var conn=DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
		     var expire=conn.prepareStatement("update shiftwork_runtime.runner_pairing_codes set expires_at=now() where id=?")) {
			expire.setObject(1,UUID.fromString(first.get("pairingCodeId").asString()));
			expire.executeUpdate();
		}
		mvc.perform(get(pending).header("Authorization",owner)).andExpect(jsonPath("$.status").value("EXPIRED"));
	}

	@Test
	void agentEditsAndInstructionRootStayScopedAndSurviveReload() throws Exception {
		String owner=bearer(), stranger=bearer();
		String path=company(owner)+"/agents";
		var created=postJson(path,owner,"{\"name\":\"Researcher\",\"jobTitle\":\"Research lead\",\"rootInstructions\":\"Read the plan\"}",201);
		String agent=path+"/"+created.get("id").asString();
		mvc.perform(get(agent).header("Authorization",owner)).andExpect(jsonPath("$.name").value("Researcher"))
			.andExpect(jsonPath("$.permissions.canEditDocs").value(true)).andExpect(jsonPath("$.heartbeat.enabled").value(false));
		mvc.perform(get(agent).header("Authorization",stranger)).andExpect(status().isNotFound());
		mvc.perform(patch(agent).header("Authorization",owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"permissions\":{\"canEditDocs\":false},\"description\":\"Read sources\"}"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.permissions.canEditDocs").value(false))
			.andExpect(jsonPath("$.permissions.canCreateTasks").value(true));
		postJson(agent+"/pause",owner,"{}",200);
		mvc.perform(get(agent).header("Authorization",owner)).andExpect(jsonPath("$.status").value("PAUSED"));
		String files=agent+"/instructions";
		var initial=mvc.perform(get(files).header("Authorization",owner)).andExpect(jsonPath("$[0].content").value("Read the plan"))
			.andReturn().getResponse();
		String old=files+"/"+json.readTree(initial.getContentAsString()).get(0).get("id").asString();
		mvc.perform(delete(old).header("Authorization",owner)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CANNOT_DELETE_ROOT_INSTRUCTION"));
		postJson(files,owner,"{\"filename\":\"RESEARCH.md\",\"content\":\"Use primary sources\",\"isRoot\":true}",201);
		mvc.perform(delete(old).header("Authorization",owner)).andExpect(status().isNoContent());
		mvc.perform(get(files).header("Authorization",owner)).andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].isRoot").value(true));
	}

	@Test
	void storedServerKeysStayWriteOnlyAndCannotDispatchToRunner() throws Exception {
		String owner=bearer(), stranger=bearer(), company=company(owner);
		var saved=postJson("/api/me/connections",owner,"""
			{"provider":"OPENAI","authKind":"SERVER_API_KEY","label":"Personal","secretValue":"test-secret-1234","isDefault":true}
			""",201);
		assertEquals("1234",saved.get("maskedKeyLast4").asString());
		org.junit.jupiter.api.Assertions.assertFalse(saved.toString().contains("test-secret"));
		String id=saved.get("id").asString();
		mvc.perform(delete("/api/connections/"+id).header("Authorization",stranger)).andExpect(status().isNotFound());
		postJson(company+"/connections",owner,"""
			{"provider":"OPENAI","authKind":"LOCAL_CHATGPT_SUBSCRIPTION","label":"Shared"}
			""",422);
		var agent=postJson(company+"/agents",owner,"{\"name\":\"Writer\",\"jobTitle\":\"Draft reports\"}",201);
		mvc.perform(get(company+"/agents/"+agent.get("id").asString()+"/effective-connection").header("Authorization",owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.winningTier").value("RESPONSIBLE_USER_DEFAULT"))
			.andExpect(jsonPath("$.billingModel").value("API_METERED"))
			.andExpect(jsonPath("$.resolvedConnection.capabilities.requiresLocalRunner").value(false));
	}

	@Test
	void documentsPersistVersionsAndStayInsideTheirCompany() throws Exception {
		String owner = bearer(), other = bearer();
		String docs = company(owner) + "/docs";
		var created = postJson(docs, owner, """
			{"title":"Release notes","content":"Draft"}
			""", 201);
		String id = created.get("id").asString();
		String path = docs + "/" + id;
		mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"content":"Updated"}
					"""))
			.andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
		mvc.perform(get(path).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("Release notes")).andExpect(jsonPath("$.content").value("Updated"));
		mvc.perform(get(docs).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$[0].version").value(2)).andExpect(jsonPath("$[0].content").doesNotExist());
		mvc.perform(get(docs.substring(0, docs.length() - "/docs".length())).header("Authorization", owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.summary.documentCount").value(1));
		mvc.perform(get(path).header("Authorization", other)).andExpect(status().isNotFound());
		mvc.perform(get(company(owner) + "/docs/" + id).header("Authorization", owner)).andExpect(status().isNotFound());
	}

	@Test
	void tasksHaveCompanyLocalKeysAndPreserveOmittedFieldsOnPatch() throws Exception {
		String owner = bearer(), other = bearer();
		String company = company(owner), tasks = company + "/tasks";
		String foreignCompany = company(other);
		var agent = postJson(company + "/agents", owner, """
			{"name":"Writer","jobTitle":"Writer"}
			""", 201);
		String agentId = agent.get("id").asString();
		var first = postJson(tasks, owner, json.writeValueAsString(java.util.Map.of(
			"title", "Draft notes", "description", "Use release plan", "assignedAgentId", agentId,
			"dueAt", "2027-01-01T00:00:00Z")), 201);
		assertEquals("SW-1", first.get("issueKey").asString());
		assertEquals("SW-2", postJson(tasks, owner, "{\"title\":\"Second\"}", 201).get("issueKey").asString());
		assertEquals("SW-1", postJson(foreignCompany + "/tasks", other, "{\"title\":\"First\"}", 201).get("issueKey").asString());
		String path = tasks + "/" + first.get("id").asString();
		mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"IN_REVIEW\",\"assignedAgentId\":null}"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_REVIEW"))
			.andExpect(jsonPath("$.description").value("Use release plan"))
			.andExpect(jsonPath("$.assignedAgentId").value(nullValue()));
		mvc.perform(get(tasks).param("status", "IN_REVIEW").header("Authorization", owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
		mvc.perform(get(path).header("Authorization", other)).andExpect(status().isNotFound());
		mvc.perform(get(company).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.summary.taskCount").value(2)).andExpect(jsonPath("$.summary.agentCount").value(1));
	}

	@Test
	void manualRunIsClaimedOnceAndItsRedactedReportSurvivesCompletion() throws Exception {
		String owner = bearer();
		String company = company(owner);
		var agent = postJson(company + "/agents", owner, """
			{"name":"Writer","jobTitle":"Writer","rootInstructions":"Follow the release plan"}
			""", 201);
		var task = postJson(company + "/tasks", owner, json.writeValueAsString(java.util.Map.of(
			"title", "Write notes", "assignedAgentId", agent.get("id").asString())), 201);
		String taskPath = company + "/tasks/" + task.get("id").asString();
		try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
			var ready = new java.util.concurrent.CyclicBarrier(2);
			java.util.concurrent.Callable<Integer> start = () -> {
				ready.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return mvc.perform(post(taskPath + "/start").header("Authorization", owner)
					.contentType(MediaType.APPLICATION_JSON).content("{\"allowManualFallback\":true}"))
					.andReturn().getResponse().getStatus();
			};
			var first = executor.submit(start);
			var second = executor.submit(start);
			assertEquals(List.of(201,409), java.util.stream.Stream.of(first.get(10,java.util.concurrent.TimeUnit.SECONDS),
				second.get(10,java.util.concurrent.TimeUnit.SECONDS)).sorted().toList());
		}
		var handoff = postJson(taskPath + "/manual-handoff", owner, "{}", 200);
		assertEquals("AWAITING_MANUAL", handoff.get("status").asString());
		org.junit.jupiter.api.Assertions.assertTrue(handoff.get("manualHandoffPacket").get("packetMarkdown").asString()
			.contains("Follow the release plan"));
		String id = handoff.get("id").asString();
		mvc.perform(get("/api/runs/" + id).header("Authorization", bearer())).andExpect(status().isNotFound());
		var result = postJson(company + "/runs/" + id + "/manual-handoff", owner, """
			{"action":"SUBMIT_RESULT","resultText":"Published draft sk-abcdefghijklmnop"}
			""", 200);
		assertEquals("SUCCEEDED", result.get("status").asString());
		assertEquals("Published draft [REDACTED_SECRET]", result.get("outputText").asString());
		assertEquals("MANUAL_UNKNOWN", result.get("usage").get("billingModel").asString());
		mvc.perform(get(taskPath).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.activeRunId").value(nullValue())).andExpect(jsonPath("$.status").value("IN_REVIEW"))
			.andExpect(jsonPath("$.latestReportRunId").value(id));
		var queued = postJson(taskPath + "/runs", owner, "{}", 201);
		assertEquals("QUEUED_NO_CONNECTION", queued.get("status").asString());
		var cancelled = postJson("/api/runs/" + queued.get("id").asString() + "/cancel", owner, "{}", 200);
		assertEquals("CANCELLED", cancelled.get("status").asString());
		String agentPath = company + "/agents/" + agent.get("id").asString();
		postJson(agentPath + "/pause", owner, "{}", 200);
		assertEquals("AGENT_NOT_ACTIVE", postJson(taskPath + "/start", owner, "{}", 409).get("code").asString());
	}

	@Test
	void personalVerificationFindsBoundCompanyRunnerWithoutMakingItEligibleElsewhere() throws Exception {
		String owner = bearer(), company = company(owner), otherCompany = company(owner);
		String companyId = company.substring(company.lastIndexOf('/') + 1);
		var code = postJson("/api/runners/pairing-codes", owner, json.writeValueAsString(java.util.Map.of(
			"companyId", companyId, "runnerLabel", "Laptop")), 201);
		var paired = postJson("/api/runner/pair", null, json.writeValueAsString(java.util.Map.of(
			"pairingCode", code.get("pairingCode").asString(), "name", "Laptop", "hostname", "host",
			"osLabel", "Linux", "cliVersion", "1", "detectedProviders", List.of("OPENAI"),
			"supportedAuthKinds", List.of("LOCAL_API_KEY"))), 201);
		var connection = postJson("/api/me/connections", owner, json.writeValueAsString(java.util.Map.of(
			"provider", "OPENAI", "authKind", "LOCAL_API_KEY", "runnerId", paired.get("runnerId").asString(),
			"label", "Laptop key", "isDefault", true)), 201);
		String id = connection.get("id").asString();
		String verify = "/api/me/connections/" + id + "/verify";
		assertEquals("HEALTHY", postJson(verify, owner, "{}", 200).get("health").asString());
		for (String workspace : List.of(company, otherCompany)) {
			var agent = postJson(workspace + "/agents", owner, """
				{"name":"Analyst","jobTitle":"Analyst"}
				""", 201);
			mvc.perform(get(workspace + "/agents/" + agent.get("id").asString() + "/effective-connection")
					.header("Authorization", owner)).andExpect(status().isOk())
				.andExpect(jsonPath("$.winningTier").value(workspace.equals(company) ? "RESPONSIBLE_USER_DEFAULT" : "MANUAL_FALLBACK"));
		}
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var rateLimit = jdbc.prepareStatement("""
			    update shiftwork_runtime.ai_connections
			       set health = 'RATE_LIMITED', rate_limit_reset_at = now() + interval '10 minutes'
			     where id = ?
			    """)) {
			rateLimit.setObject(1, UUID.fromString(id));
			assertEquals(1, rateLimit.executeUpdate());
		}
		assertEquals("RATE_LIMITED", postJson(verify, owner, "{}", 200).get("health").asString());
	}

	private String pairRunner(String owner, String company) throws Exception {
		var input = json.createObjectNode().put("runnerLabel", "Laptop");
		if (company != null) input.put("companyId", company.substring(company.lastIndexOf('/') + 1));
		var code = postJson("/api/runners/pairing-codes", owner, input.toString(), 201);
		var device = postJson("/api/runner/pair", null, json.writeValueAsString(java.util.Map.of(
			"pairingCode", code.get("pairingCode").asString(), "name", "Laptop", "hostname", "host",
			"osLabel", "Linux", "cliVersion", "1", "detectedProviders", List.of("OPENAI"),
			"supportedAuthKinds", List.of("LOCAL_API_KEY"))), 201);
		return "Bearer " + device.get("runnerToken").asString();
	}

	@Test
	void onlyEligibleRunnersCanClaimAndTheyReceiveTheOriginalSnapshot() throws Exception {
		String owner = bearer(), workspace = company(owner);
		String first = pairRunner(owner, workspace), second = pairRunner(owner, workspace);
		String wrongWorkspace = pairRunner(owner, company(owner)), stranger = pairRunner(bearer(), null);
		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"LOCAL_API_KEY","label":"Laptop","isDefault":true}
			""", 201);
		var agent = postJson(workspace + "/agents", owner, """
			{"name":"Analyst","jobTitle":"Analyst","rootInstructions":"Use the original plan"}
			""", 201);
		var task = postJson(workspace + "/tasks", owner, json.writeValueAsString(java.util.Map.of(
			"title", "Analyze", "description", "Original brief", "assignedAgentId", agent.get("id").asString())), 201);
		String taskPath = workspace + "/tasks/" + task.get("id").asString();
		var run = postJson(taskPath + "/start", owner, "{}", 201);
		assertEquals("AWAITING_LOCAL_RUNNER", run.get("status").asString());
		mvc.perform(patch(taskPath).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"description\":\"Edited brief\"}")).andExpect(status().isOk());
		String claimPath = "/api/runner/runs/claim";
		assertEquals(0, postJson(claimPath, wrongWorkspace, "{}", 200).size());
		assertEquals(0, postJson(claimPath, stranger, "{}", 200).size());
		String winner;
		try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
			var barrier = new java.util.concurrent.CyclicBarrier(2);
			var left = executor.submit(() -> {
				barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return postJson(claimPath, first, "{}", 200);
			});
			var right = executor.submit(() -> {
				barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return postJson(claimPath, second, "{}", 200);
			});
			var batch1 = left.get(10, java.util.concurrent.TimeUnit.SECONDS);
			var batch2 = right.get(10, java.util.concurrent.TimeUnit.SECONDS);
			assertEquals(1, batch1.size() + batch2.size());
			winner = batch1.isEmpty() ? second : first;
			var payload = batch1.isEmpty() ? batch2.get(0) : batch1.get(0);
			assertEquals(run.get("id").asString(), payload.get("runId").asString());
			assertEquals("\n\n## Task\n\nOriginal brief", payload.get("promptBody").asString());
		}
		mvc.perform(get("/api/runs/" + run.get("id").asString()).header("Authorization", owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"))
			.andExpect(jsonPath("$.manualHandoffPacket").value(nullValue()));
		mvc.perform(post(taskPath + "/start").header("Authorization", owner).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.details.activeRunId").value(run.get("id").asString()));
		String activity = "/api/agents/" + agent.get("id").asString() + "/activity";
		mvc.perform(get(activity).param("action", "run.created").param("from", "2020-01-01T00:00:00Z").header("Authorization", owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$[0].runId").value(run.get("id").asString()));
		mvc.perform(get(activity).header("Authorization", bearer())).andExpect(status().isNotFound());

		String overview = workspace + "/agents/" + agent.get("id").asString() + "/overview";
		mvc.perform(get(overview).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.recentRunsTotal").value(1)).andExpect(jsonPath("$.recentRunsFailed").value(0))
			.andExpect(jsonPath("$.recentTasks[0].id").value(task.get("id").asString()));

		String runId = run.get("id").asString();
		String protocol = "/api/runner/runs/" + runId;
		String events = json.writeValueAsString(java.util.Map.of("events", List.of(java.util.Map.of(
			"sequence", 1, "eventType", "token", "occurredAt", java.time.Instant.now().toString(),
			"payloadJson", "{\"text\":\"sk-abcdefghijklmnop\\n\"}"))));
		postJson(protocol + "/events", stranger, events, 404);
		assertEquals(false, postJson(protocol + "/events", winner, events, 202).get("cancelRequested").asBoolean());
		postJson(protocol + "/events", winner, events, 202);
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var query = jdbc.prepareStatement("select payload->>'text' from shiftwork_work.run_events where run_id = ?")) {
			query.setObject(1, UUID.fromString(runId));
			try (var rows = query.executeQuery()) {
				org.junit.jupiter.api.Assertions.assertTrue(rows.next());
				assertEquals("[REDACTED_SECRET]\n", rows.getString(1));
				org.junit.jupiter.api.Assertions.assertFalse(rows.next());
			}
		}
		String stream = workspace + "/runs/" + runId + "/stream";
		mvc.perform(get(stream).accept(MediaType.TEXT_EVENT_STREAM).header("Authorization", bearer()))
			.andExpect(status().isNotFound());
		mvc.perform(get(stream).accept(MediaType.TEXT_EVENT_STREAM).header("Authorization", owner)
				.header("Last-Event-ID", "-1")).andExpect(status().isBadRequest());
		var live = mvc.perform(get(stream).accept(MediaType.TEXT_EVENT_STREAM).header("Authorization", owner))
			.andExpect(request().asyncStarted()).andReturn();
		String partial = json.writeValueAsString(java.util.Map.of("events", List.of(java.util.Map.of(
			"sequence", 2, "eventType", "token", "occurredAt", java.time.Instant.now().toString(),
			"payloadJson", "{\"text\":\"Incomplete line\"}"))));
		postJson(protocol + "/events", winner, partial, 400);
		String tool = json.writeValueAsString(java.util.Map.of("events", List.of(java.util.Map.of(
			"sequence", 2, "eventType", "tool_call", "occurredAt", java.time.Instant.now().toString(),
			"payloadJson", "{\"toolName\":\"Read\",\"summary\":\"Read the context\"}"))));
		postJson(protocol + "/events", winner, tool, 202);

		String completion = """
			{"terminalStatus":"SUCCEEDED","outputText":"Done sk-abcdefghijklmnop","usage":{"outputTokens":15}}
			""";
		postJson(protocol + "/complete", stranger, completion, 404);
		var completed = postJson(protocol + "/complete", winner, completion, 200);
		assertEquals("SUCCEEDED", completed.get("status").asString());
		assertEquals("Done [REDACTED_SECRET]", completed.get("outputText").asString());
		assertEquals("LOCAL_BYO", completed.get("usage").get("billingModel").asString());
		assertEquals(15, completed.get("usage").get("outputTokens").asInt());
		live.getAsyncResult(5000);
		String liveBody = mvc.perform(asyncDispatch(live)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		org.junit.jupiter.api.Assertions.assertTrue(liveBody.contains("event:run.delta") && liveBody.contains("event:run.tool_call")
			&& liveBody.contains("event:run.completed") && !liveBody.contains("abcdefghijklmnop"), liveBody);
		String cursor = liveBody.lines().filter(line -> line.startsWith("id:")).findFirst().orElseThrow().substring(3);
		var replay = mvc.perform(get("/api/runs/" + runId + "/stream").header("Authorization", owner)
				.header("Last-Event-ID", cursor)).andExpect(request().asyncStarted()).andReturn();
		replay.getAsyncResult(5000);
		String replayBody = mvc.perform(asyncDispatch(replay)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		org.junit.jupiter.api.Assertions.assertFalse(replayBody.contains("event:run.delta"), replayBody);
		org.junit.jupiter.api.Assertions.assertTrue(replayBody.contains("event:run.tool_call") && replayBody.contains("event:run.completed"),
			replayBody);

		postJson(protocol + "/complete", winner, completion, 200);
		mvc.perform(get(taskPath).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.activeRunId").value(nullValue())).andExpect(jsonPath("$.status").value("TODO"))
			.andExpect(jsonPath("$.latestReportRunId").value(runId));

	}

	@Test
	void taskLinksAreScopedOrderedAndCapturedInImmutableHandoffContext() throws Exception {
		String owner = bearer(), company = company(owner), otherCompany = company(owner);
		var first = postJson(company + "/docs", owner, """
			{"title":"First","content":"Technical context"}
			""", 201).get("id").asString();
		var second = postJson(company + "/docs", owner, """
			{"title":"Second","content":"Original document"}
			""", 201).get("id").asString();
		var foreign = postJson(otherCompany + "/docs", owner, """
			{"title":"Foreign","content":"Private"}
			""", 201).get("id").asString();
		mvc.perform(patch(company).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"Workspace\",\"goal\":\"Original goal\"}")).andExpect(status().isOk());
		var agent = postJson(company + "/agents", owner, """
			{"name":"Writer","jobTitle":"Writer"}
			""", 201).get("id").asString();
		var task = postJson(company + "/tasks", owner, json.writeValueAsString(java.util.Map.of(
			"title", "Draft", "assignedAgentId", agent, "linkedDocIds", List.of(second, first))), 201);
		String path = company + "/tasks/" + task.get("id").asString();
		mvc.perform(get(path).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.linkedDocIds[0]").value(second)).andExpect(jsonPath("$.linkedDocIds[1]").value(first));
		mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(java.util.Map.of("linkedDocIds", List.of(foreign)))))
			.andExpect(status().isNotFound());
		mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(java.util.Map.of("linkedDocIds", List.of(first, first)))))
			.andExpect(status().isBadRequest());
		mvc.perform(patch(company).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"Workspace\",\"goal\":\"Changed goal\"}")).andExpect(status().isOk());
		mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"description\":\"Keep the links\"}")).andExpect(status().isOk())
			.andExpect(jsonPath("$.linkedDocIds[0]").value(second)).andExpect(jsonPath("$.goalSnapshot").value("Original goal"));
		var handoff = postJson(path + "/manual-handoff", owner, "{}", 200);
		var packet = handoff.get("manualHandoffPacket");
		assertEquals("Second", packet.get("contextDocTitles").get(0).asString());
		var markdown = packet.get("packetMarkdown").asString();
		org.junit.jupiter.api.Assertions.assertTrue(markdown.contains("Original document") && markdown.contains("Original goal"));
		org.junit.jupiter.api.Assertions.assertFalse(markdown.contains("Changed goal") || markdown.contains("Private"));
		mvc.perform(patch(company + "/docs/" + second).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"content\":\"Changed document\"}")).andExpect(status().isOk());
		mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"linkedDocIds\":[]}")).andExpect(status().isOk()).andExpect(jsonPath("$.linkedDocIds").isEmpty());
		var saved = postJson(path + "/manual-handoff", owner, "{}", 200);
		assertEquals(markdown, saved.get("manualHandoffPacket").get("packetMarkdown").asString());
	}

	@Test
	void agentSmokeRunClaimsWithoutATaskAndKeepsThePromptMinimal() throws Exception {
		String owner = bearer(), company = company(owner);
		String runner = pairRunner(owner, company);
		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"LOCAL_API_KEY","label":"Laptop","isDefault":true}
			""", 201);
		var agent = postJson(company + "/agents", owner, """
			{"name":"Analyst","jobTitle":"Analyst","rootInstructions":"Private agent instructions"}
			""", 201).get("id").asString();
		String smoke = company + "/agents/" + agent + "/test";
		var started = postJson(smoke, owner, "{}", 200);
		String id = started.get("id").asString();
		assertEquals("TEST", started.get("trigger").asString());
		org.junit.jupiter.api.Assertions.assertTrue(started.get("taskId").isNull());
		assertEquals(id, postJson(smoke, owner, "{}", 200).get("id").asString());
		var payload = postJson("/api/runner/runs/claim", runner, "{}", 200);
		assertEquals(1, payload.size());
		assertEquals(id, payload.get(0).get("runId").asString());
		assertEquals("", payload.get(0).get("compiledInstructions").asString());
		org.junit.jupiter.api.Assertions.assertTrue(payload.get(0).get("taskId").isNull());
		postJson("/api/runner/runs/" + id + "/complete", runner, """
			{"terminalStatus":"SUCCEEDED","outputText":"Ready"}
			""", 200);
		mvc.perform(get(company + "/agents/" + agent + "/runs").header("Authorization", owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("SUCCEEDED"));
		org.junit.jupiter.api.Assertions.assertNotEquals(id, postJson(smoke, owner, "{}", 200).get("id").asString());
	}

	@Test
	void dueTaskWaitsForAnExecutableConnectionAndDispatchesItsOriginalInputOnce() throws Exception {
		String owner = bearer(), company = company(owner);
		String scheduledAgent = postJson(company + "/agents", owner, """
			{"name":"Scheduler","jobTitle":"Writer","heartbeat":{"enabled":true,"intervalSec":30}}
			""", 201).get("id").asString();
		String tasks = company + "/tasks";
		String task = postJson(tasks, owner, json.writeValueAsString(java.util.Map.of(
			"title", "Due work", "description", "Original scheduled brief", "dueAt", "2020-01-01T00:00:00Z",
			"assignedAgentId", scheduledAgent)), 201).get("id").asString();
		String runs = company + "/agents/" + scheduledAgent + "/runs";
		var queued = awaitRun(owner, runs, "QUEUED_NO_CONNECTION");
		String run = queued.get("id").asString();
		assertEquals("SCHEDULED", queued.get("trigger").asString());
		mvc.perform(patch(tasks + "/" + task).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content("{\"description\":\"Changed after queueing\"}")).andExpect(status().isOk());

		String runner = pairRunner(owner, company);
		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"LOCAL_API_KEY","label":"Laptop","isDefault":true}
			""", 201);
		assertEquals(run, awaitRun(owner, runs, "AWAITING_LOCAL_RUNNER").get("id").asString());
		var payload = postJson("/api/runner/runs/claim", runner, "{}", 200);
		assertEquals(1, payload.size());
		assertEquals(run, payload.get(0).get("runId").asString());
		assertEquals("\n\n## Task\n\nOriginal scheduled brief", payload.get(0).get("promptBody").asString());
		postJson("/api/runner/runs/" + run + "/complete", runner, """
			{"terminalStatus":"SUCCEEDED","outputText":"Finished"}
			""", 200);
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var forceTick = jdbc.prepareStatement("update shiftwork_agent.agent_schedules set next_run_at = now() where agent_id = ?")) {
			forceTick.setObject(1, UUID.fromString(scheduledAgent));
			assertEquals(1, forceTick.executeUpdate());
		}
		String later = postJson(tasks, owner, json.writeValueAsString(java.util.Map.of(
			"title", "Next due work", "dueAt", "2020-01-02T00:00:00Z", "assignedAgentId", scheduledAgent)),
			201).get("id").asString();
		var next = awaitRun(owner, runs, "AWAITING_LOCAL_RUNNER");
		assertEquals(later, next.get("taskId").asString());
		String nextId = next.get("id").asString();
		assertEquals(1, postJson("/api/runner/runs/claim", runner, "{}", 200).size());
		postJson("/api/runner/runs/" + nextId + "/complete", runner, """
			{"terminalStatus":"FAILED","failureKind":"RATE_LIMITED_WINDOW","retryAfterSec":120}
			""", 200);
		String archived = postJson(company + "/agents", owner, """
			{"name":"Archived","jobTitle":"Writer","heartbeat":{"enabled":false}}
			""", 201).get("id").asString();
		String archivedTask = postJson(tasks, owner, json.writeValueAsString(java.util.Map.of(
			"title", "Archived work", "dueAt", "2020-01-01T00:00:00Z", "assignedAgentId", archived)),
			201).get("id").asString();
		mvc.perform(patch(company + "/agents/" + archived).header("Authorization", owner)
				.contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ARCHIVED\",\"heartbeat\":{\"enabled\":true}}")).andExpect(status().isOk());
		assertEquals("AGENT_NOT_ACTIVE", postJson(tasks + "/" + archivedTask + "/start", owner, "{}", 409)
			.get("code").asString());
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var forceTick = jdbc.prepareStatement("update shiftwork_agent.agent_schedules set next_run_at = now() where agent_id = ?")) {
			forceTick.setObject(1, UUID.fromString(scheduledAgent));
			forceTick.executeUpdate();
		}
		String cooled = postJson(tasks, owner, json.writeValueAsString(java.util.Map.of(
			"title", "Wait out cooldown", "dueAt", "2020-01-03T00:00:00Z", "assignedAgentId", scheduledAgent)),
			201).get("id").asString();
		assertEquals(cooled, awaitRun(owner, runs, "QUEUED_NO_CONNECTION").get("taskId").asString());
		assertEquals(0, postJson("/api/runner/runs/claim", runner, "{}", 200).size());
		mvc.perform(get(runs).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3));
		mvc.perform(get(company + "/agents/" + archived + "/runs").header("Authorization", owner))
			.andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
	}

	private JsonNode awaitRun(String token, String path, String expected) throws Exception {
		long deadline = System.nanoTime() + java.time.Duration.ofSeconds(12).toNanos();
		do {
			var response = mvc.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
				.andReturn().getResponse();
			for (var run : json.readTree(response.getContentAsString())) {
				if (expected.equals(run.get("status").asString())) return run;
			}
			Thread.sleep(100);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Run did not reach " + expected);
	}

	@Test
	void reaperReleasesExpiredRunEvenWhenTheRunnerIsStillOnline() throws Exception {
		String owner = bearer(), workspace = company(owner), runner = pairRunner(owner, workspace);
		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"LOCAL_API_KEY","label":"Local","isDefault":true}
			""", 201);
		String agent = postJson(workspace + "/agents", owner, """
			{"name":"Expiry","jobTitle":"Writer"}
			""", 201).get("id").asString();
		String task = postJson(workspace + "/tasks", owner, json.writeValueAsString(java.util.Map.of(
			"title", "Incomplete claim", "assignedAgentId", agent)), 201).get("id").asString();
		String taskPath = workspace + "/tasks/" + task;
		String run = postJson(taskPath + "/start", owner, "{}", 201).get("id").asString();
		assertEquals(run, postJson("/api/runner/runs/claim", runner, "{}", 200).get(0).get("runId").asString());
		try (var jdbc = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var expire = jdbc.prepareStatement("""
			    update shiftwork_work.task_runs set lease_expires_at = now() - interval '1 second'
			     where id = ? and lease_expires_at is not null
			    """)) {
			expire.setObject(1, UUID.fromString(run));
			assertEquals(1, expire.executeUpdate());
		}
		var timedOut = awaitRun(owner, workspace + "/agents/" + agent + "/runs", "TIMED_OUT");
		assertEquals(run, timedOut.get("id").asString());
		assertEquals("ONLINE", postJson("/api/runner/heartbeat", runner, "{}", 200).get("status").asString());
		mvc.perform(get(taskPath).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.activeRunId").value(nullValue()));
		postJson("/api/runner/runs/" + run + "/complete", runner, """
			{"terminalStatus":"SUCCEEDED","outputText":"Late report"}
			""", 409);
	}

	@Test
	void rotatingAServerKeyKeepsItWriteOnlyAndDoesNotExposeTheConnectionToOtherUsers() throws Exception {
		String owner = bearer(), stranger = bearer();
		String firstKey = "sk-test-first-00001111", updatedKey = "sk-test-next-00002222";
		var created = postJson("/api/me/connections", owner, json.writeValueAsString(java.util.Map.of(
			"provider", "OPENAI", "authKind", "SERVER_API_KEY", "label", "Test key", "secretValue", firstKey)), 201);
		String id = created.get("id").asString();
		String path = "/api/connections/" + id;
		var denied = mvc.perform(patch(path).header("Authorization", stranger).contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(java.util.Map.of("secretValue", updatedKey)))).andExpect(status().isNotFound())
			.andReturn().getResponse().getContentAsString();
		org.junit.jupiter.api.Assertions.assertFalse(denied.contains(updatedKey));
		byte[] before = connectionCiphertext(id);
		var rotated = mvc.perform(patch(path).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(java.util.Map.of("secretValue", updatedKey)))).andExpect(status().isOk())
			.andExpect(jsonPath("$.maskedKeyLast4").value("2222")).andReturn().getResponse().getContentAsString();
		org.junit.jupiter.api.Assertions.assertFalse(rotated.contains(firstKey) || rotated.contains(updatedKey));
		org.junit.jupiter.api.Assertions.assertFalse(java.util.Arrays.equals(before, connectionCiphertext(id)));
	}

	private byte[] connectionCiphertext(String id) throws Exception {
		try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		     var query = connection.prepareStatement("select encrypted_secret from shiftwork_runtime.ai_connections where id = ?")) {
			query.setObject(1, UUID.fromString(id));
			try (var rows = query.executeQuery()) {
				org.junit.jupiter.api.Assertions.assertTrue(rows.next());
				return rows.getBytes(1);
			}
		}
	}

	@Test
	void concurrentRevocationAndCompletionLeaveExactlyOneTerminalState() throws Exception {
		String owner = bearer(), company = company(owner), token = pairRunner(owner, company);
		String device = json.readTree(mvc.perform(get("/api/runners").header("Authorization", owner))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0).get("id").asString();
		postJson("/api/me/connections", owner, """
			{"provider":"OPENAI","authKind":"LOCAL_API_KEY","label":"Local","isDefault":true}
			""", 201);
		String agent = postJson(company + "/agents", owner, """
			{"name":"Race","jobTitle":"Writer"}
			""", 201).get("id").asString();
		String task = postJson(company + "/tasks", owner, json.writeValueAsString(java.util.Map.of(
			"title", "Race work", "assignedAgentId", agent)), 201).get("id").asString();
		String taskPath = company + "/tasks/" + task;
		String run = postJson(taskPath + "/start", owner, "{}", 201).get("id").asString();
		assertEquals(1, postJson("/api/runner/runs/claim", token, "{}", 200).size());

		int completion;
		try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
			var barrier = new java.util.concurrent.CyclicBarrier(2);
			var revoked = executor.submit(() -> {
				barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return mvc.perform(delete("/api/runners/" + device).header("Authorization", owner))
					.andReturn().getResponse().getStatus();
			});
			var completed = executor.submit(() -> {
				barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return mvc.perform(post("/api/runner/runs/" + run + "/complete").header("Authorization", token)
					.contentType(MediaType.APPLICATION_JSON).content("""
						{"terminalStatus":"SUCCEEDED","outputText":"Final answer"}
						""")).andReturn().getResponse().getStatus();
			});
			assertEquals(204, revoked.get(10, java.util.concurrent.TimeUnit.SECONDS));
			completion = completed.get(10, java.util.concurrent.TimeUnit.SECONDS);
			org.junit.jupiter.api.Assertions.assertTrue(completion == 200 || completion == 401);
		}
		mvc.perform(get("/api/runs/" + run).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value(completion == 200 ? "SUCCEEDED" : "FAILED"))
			.andExpect(jsonPath("$.failureKind").value(completion == 200 ? nullValue() : org.hamcrest.Matchers.is("RUNNER_OFFLINE")));
		mvc.perform(get(taskPath).header("Authorization", owner)).andExpect(status().isOk())
			.andExpect(jsonPath("$.activeRunId").value(nullValue()));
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
