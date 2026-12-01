package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIf("isDockerAvailable")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(classes = ShiftworkApplication.class, properties = {
	"shiftwork.web-origin=http://localhost:5173",
	"shiftwork.dispatch.enabled=true",
	"shiftwork.dispatch.interval-ms=100",
	"shiftwork.local-chatgpt.enabled=false",
	"shiftwork.local-cli.enabled=false"
})
@AutoConfigureMockMvc
class Phase2ServerAcpEndToEndIntegrationTest {

	private static TestTokenIssuer tokenIssuer;
	private static Path storageRoot;
	private static Path mockAcpScript;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private CompanyWorkspaceService workspaces;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		tokenIssuer = new TestTokenIssuer();
		storageRoot = Files.createTempDirectory("shiftwork-server-acp-it-");
		mockAcpScript = storageRoot.resolve("server-mock-acp.mjs");
		Files.writeString(mockAcpScript, """
			import { createInterface } from 'node:readline';
			import { mkdirSync, writeFileSync } from 'node:fs';
			import { join } from 'node:path';
			const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });
			const send = obj => process.stdout.write(JSON.stringify(obj) + '\\n');
			let nextReq = 1;
			const pending = new Map();
			const ask = (method, params) => new Promise(resolve => {
			  const id = nextReq++;
			  pending.set(id, resolve);
			  send({ jsonrpc: '2.0', id, method, params });
			});
			let sessionCwd = process.cwd();
			let hasMcpConfig = false;
			rl.on('line', async line => {
			  if (!line.trim()) return;
			  const msg = JSON.parse(line);
			  if (msg.id !== undefined && !msg.method) {
			    pending.get(msg.id)?.(msg.result);
			    pending.delete(msg.id);
			    return;
			  }
			  if (msg.method === 'initialize') {
			    send({ jsonrpc: '2.0', id: msg.id, result: { protocolVersion: 1 } });
			  } else if (msg.method === 'session/new') {
			    sessionCwd = msg.params?.cwd || process.cwd();
			    const mcp = msg.params?.mcpServers?.find(s => s.name === 'shiftwork-mcp');
			    hasMcpConfig = Boolean(mcp && mcp.env?.some(e => e.name === 'SHIFTWORK_MCP_TOKEN' && e.value));
			    send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: 'srv-sess-1' } });
			  } else if (msg.method === 'session/prompt') {
			    send({ jsonrpc: '2.0', method: 'session/update', params: { update: {
			      sessionUpdate: 'tool_call', toolCallId: 'srv-step-1', title: 'Generate report', kind: 'tool', status: 'in_progress'
			    }}});
			    const perm = await ask('session/request_permission', {
			      toolCall: { toolCallId: 'srv-step-1', title: 'bash', kind: 'execute' },
			      command: 'echo hi',
			      options: [{ optionId: 'allow-srv', kind: 'allow_once' }, { optionId: 'reject-srv', kind: 'reject_once' }]
			    });
			    mkdirSync(join(sessionCwd, 'src'), { recursive: true });
			    writeFileSync(join(sessionCwd, 'src', 'acp_output.txt'), 'server-acp:' + hasMcpConfig + '\\n');
			    send({ jsonrpc: '2.0', method: 'session/update', params: { update: {
			      sessionUpdate: 'tool_call_update', toolCallId: 'srv-step-1', title: 'Generate report', kind: 'tool', status: 'completed',
			      content: 'OUTPUT_START\\n' + 'L'.repeat(5500)
			    }}});
			    send({ jsonrpc: '2.0', method: 'session/update', params: { update: {
			      sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Server ACP finished: ' + perm.outcome?.optionId }
			    }}});
			    send({ jsonrpc: '2.0', id: msg.id, result: {
			      stopReason: 'end_turn',
			      usage: { inputTokens: 80, cachedInputTokens: 20, outputTokens: 15 }
			    }});
			  }
			});
			""", StandardCharsets.UTF_8);

		byte[] vaultBytes = new byte[32];
		for (int i = 0; i < vaultBytes.length; i++) vaultBytes[i] = (byte) (i + 41);

		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", tokenIssuer::issuer);
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> tokenIssuer.issuer() + "/.well-known/jwks.json");
		registry.add("shiftwork.storage-dir", () -> storageRoot.toAbsolutePath().toString());
		registry.add("shiftwork.vault-master-key-base64", () -> Base64.getEncoder().encodeToString(vaultBytes));
		registry.add("shiftwork.acp.command-override", () -> "node " + mockAcpScript.toAbsolutePath());
	}

	@AfterAll
	static void cleanup() throws Exception {
		if (tokenIssuer != null) tokenIssuer.close();
		ProcessUtils.deleteRecursively(storageRoot);
	}

	static boolean isDockerAvailable() {
		try {
			return DockerClientFactory.instance().isDockerAvailable();
		} catch (Throwable ignored) {
			return false;
		}
	}

	@Test
	void serverApiKeyTaskExecutesThroughRealAcpHostAdapterWithMcpSpillsApprovalAndWorktreeCommit() throws Exception {
		String owner = "Bearer " + tokenIssuer.sign(b -> b.subject(UUID.randomUUID().toString()).claim("email", "srv-acp@shiftwork.test"));
		JsonNode company = json.readTree(mvc.perform(post("/api/companies")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Server ACP Co\",\"goal\":\"Unify ACP\"}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		UUID companyId = UUID.fromString(company.get("id").asString());

		mvc.perform(post("/api/companies/" + companyId + "/connections")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"label\":\"Org Key\",\"provider\":\"OPENAI\",\"authKind\":\"SERVER_API_KEY\",\"scope\":\"COMPANY_SHARED_ORG_API\",\"secretValue\":\"sk-srv-acp-key-123456\",\"isDefault\":true}"))
			.andExpect(status().isCreated());

		JsonNode agent = json.readTree(mvc.perform(post("/api/companies/" + companyId + "/agents")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of(
					"name", "Server ACP Builder",
					"jobTitle", "Engineer",
					"provider", "OPENAI",
					"engineId", "codex-acp"
				))))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		UUID agentId = UUID.fromString(agent.get("id").asString());

		JsonNode task = json.readTree(mvc.perform(post("/api/companies/" + companyId + "/tasks")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("title", "Build ACP feature", "assignedAgentId", agentId.toString()))))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		UUID taskId = UUID.fromString(task.get("id").asString());

		JsonNode started = json.readTree(mvc.perform(post("/api/companies/" + companyId + "/tasks/" + taskId + "/runs")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		UUID runId = UUID.fromString(started.get("id").asString());

		// Wait for ServerRunExecutor -> AcpHostAdapter to reach AWAITING_APPROVAL
		String approvalId = null;
		for (int i = 0; i < 60; i++) {
			JsonNode current = json.readTree(mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId)
					.header(HttpHeaders.AUTHORIZATION, owner))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			if ("AWAITING_APPROVAL".equals(current.get("status").asString()) && current.hasNonNull("pendingApprovalId")) {
				approvalId = current.get("pendingApprovalId").asString();
				break;
			}
			Thread.sleep(100);
		}
		assertNotNull(approvalId, "Server ACP run should pause in AWAITING_APPROVAL");

		mvc.perform(post("/api/companies/" + companyId + "/approvals/" + approvalId + "/decide")
				.header(HttpHeaders.AUTHORIZATION, owner)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"decision\":\"APPROVED\",\"selectedOptionId\":\"allow-srv\"}"))
			.andExpect(status().isOk());

		JsonNode completed = null;
		for (int i = 0; i < 60; i++) {
			JsonNode current = json.readTree(mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId)
					.header(HttpHeaders.AUTHORIZATION, owner))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			if ("SUCCEEDED".equals(current.get("status").asString())) {
				completed = current;
				break;
			}
			Thread.sleep(100);
		}
		assertNotNull(completed, "Server ACP run should complete SUCCEEDED after approval");
		assertEquals("Server ACP finished: allow-srv", completed.get("outputText").asString());
		assertEquals("COMPLETED_UNMERGED", completed.path("workspace").path("state").asString());
		assertEquals("srv-sess-1", completed.path("acpSessionId").asString());

		// Ephemeral worktree directory is removed after auto-commit (B-06), while branch diff persists in repo
		assertFalse(Files.exists(storageRoot.resolve("workspaces").resolve(companyId.toString()).resolve("worktrees").resolve(runId.toString())));
		var diff = workspaces.inspectBranchDiff(companyId, null, "shiftwork/run/" + runId, true);
		assertTrue(diff.patchText().contains("server-acp:true"));

		JsonNode spills = json.readTree(mvc.perform(get("/api/companies/" + companyId + "/runs/" + runId + "/spills")
				.header(HttpHeaders.AUTHORIZATION, owner))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertEquals(1, spills.size());
		assertTrue(spills.get(0).get("byteSize").asLong() > 4096L);
	}
}
