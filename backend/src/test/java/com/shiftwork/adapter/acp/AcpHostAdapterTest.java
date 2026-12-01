package com.shiftwork.adapter.acp;

import static org.junit.jupiter.api.Assertions.*;

import com.shiftwork.adapter.acp.AcpHostAdapter.ExecutionHooks;
import com.shiftwork.adapter.acp.AcpHostAdapter.PermissionEscalationDecision;
import com.shiftwork.adapter.acp.AcpHostAdapter.SpillReference;
import com.shiftwork.adapter.acp.AcpPermissionPolicy.Decision;
import com.shiftwork.adapter.core.AgentRuntimeAdapter.RunEvent;
import com.shiftwork.adapter.core.AgentRuntimeAdapter.RunRequest;
import com.shiftwork.adapter.core.AgentRuntimeAdapter.ToolPermission;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ConnectionScope;
import com.shiftwork.domain.ProviderConnectionResolver.ResolutionTier;
import com.shiftwork.domain.ProviderConnectionResolver.ResolvedCredential;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.RuntimeCapabilities;
import com.shiftwork.domain.ThinkingEffort;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class AcpHostAdapterTest {

	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void providerTosGuardrailBlocksConsumerOAuthOnServerWithoutLocalDevFlag(@TempDir Path worktree) {
		var adapter = new AcpHostAdapter(json);
		var cred = new ResolvedCredential(
			UUID.randomUUID(), ResolutionTier.RESPONSIBLE_USER_DEFAULT, ProviderKind.ANTHROPIC,
			ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION, ConnectionScope.USER_PERSONAL,
			BillingModel.SUBSCRIPTION_ALLOWANCE, UUID.randomUUID(), null, null, null, null,
			RuntimeCapabilities.forMode(ProviderKind.ANTHROPIC, ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION)
		);
		var req = new RunRequest(
			UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SW-1",
			"Title", "Instructions", "Prompt", null, ThinkingEffort.MEDIUM,
			false, 30, 1, false, List.of(), Map.of("worktreePath", worktree.toString())
		);
		var res = adapter.execute(req, cred, ev -> {});
		assertEquals(RunStatus.FAILED, res.terminalStatus());
		assertEquals(RunFailureKind.POLICY_OR_TIER_BLOCKED, res.failureKind());
		assertTrue(res.failureMessage().contains("ToS guardrail"));
	}

	@Test
	void permissionPolicyAutoAllowsWorktreeReadsAndDeniesEscapes(@TempDir Path worktree) throws Exception {
		Files.writeString(worktree.resolve("app.java"), "class App {}");
		var readOk = AcpPermissionPolicy.evaluate(
			worktree, "read_file", "read", json.readTree("{\"path\":\"app.java\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.AUTO_ALLOW, readOk.decision());

		var editOk = AcpPermissionPolicy.evaluate(
			worktree, "edit_file", "edit", json.readTree("{\"filePath\":\"app.java\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.AUTO_ALLOW, editOk.decision());

		var editDeniedWithoutFlag = AcpPermissionPolicy.evaluate(
			worktree, "edit_file", "edit", json.readTree("{\"filePath\":\"app.java\"}"),
			List.of());
		assertEquals(Decision.ESCALATE_APPROVAL, editDeniedWithoutFlag.decision());

		var escape = AcpPermissionPolicy.evaluate(
			worktree, "read_file", "read", json.readTree("{\"path\":\"../../etc/passwd\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.DENY_OUT_OF_WORKTREE, escape.decision());

		var shell = AcpPermissionPolicy.evaluate(
			worktree, "bash", "execute", json.readTree("{\"command\":\"ls -la\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.ESCALATE_APPROVAL, shell.decision());

		// B-09 bypass vectors: file alias, file:// URI, .git internals, omitted path, and allowWorkspaceWrite=false
		var aliasEscape = AcpPermissionPolicy.evaluate(
			worktree, "read_file", "read", json.readTree("{\"file\":\"/etc/passwd\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.DENY_OUT_OF_WORKTREE, aliasEscape.decision());

		var uriEscape = AcpPermissionPolicy.evaluate(
			worktree, "read_file", "read", json.readTree("{\"uri\":\"file:///etc/hosts\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.DENY_OUT_OF_WORKTREE, uriEscape.decision());

		var gitHead = AcpPermissionPolicy.evaluate(
			worktree, "read_file", "read", json.readTree("{\"path\":\"src/../.git/HEAD\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.ESCALATE_APPROVAL, gitHead.decision());

		var missingReadPath = AcpPermissionPolicy.evaluate(
			worktree, "read_file", "read", json.readTree("{\"note\":\"no path\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE));
		assertEquals(Decision.ESCALATE_APPROVAL, missingReadPath.decision());

		var writePolicyDisabled = AcpPermissionPolicy.evaluate(
			worktree, "edit_file", "edit", json.readTree("{\"path\":\"app.java\"}"),
			List.of(ToolPermission.LOCAL_WORKSPACE_WRITE), false);
		assertEquals(Decision.ESCALATE_APPROVAL, writePolicyDisabled.decision());
	}

	@Test
	void acpHostExecutesMockStdioAgentHandlesPermissionsSpillsResumeAndHugePrompts(@TempDir Path dir) throws Exception {
		Path script = dir.resolve("mock-acp.mjs");
		Files.writeString(script, """
			import { createInterface } from 'node:readline';
			const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });
			const send = obj => process.stdout.write(JSON.stringify(obj) + '\\n');
			let reqId = 100;
			const pending = new Map();
			const ask = (method, params) => new Promise(res => {
			  const id = reqId++;
			  pending.set(id, res);
			  send({ jsonrpc: '2.0', id, method, params });
			});
			rl.on('line', async line => {
			  if (!line.trim()) return;
			  const msg = JSON.parse(line);
			  if (!msg.method && pending.has(msg.id)) {
			    const cb = pending.get(msg.id);
			    pending.delete(msg.id);
			    cb(msg.result);
			    return;
			  }
			  if (msg.method === 'initialize') {
			    send({ jsonrpc: '2.0', id: msg.id, result: { protocolVersion: 1 } });
			  } else if (msg.method === 'session/new') {
			    send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: 'acp-sess-1' } });
			  } else if (msg.method === 'session/resume') {
			    send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: msg.params.sessionId + '-resumed' } });
			  } else if (msg.method === 'session/prompt') {
			    const blocks = msg.params.prompt || [];
			    const hugeOk = blocks.length === 2 && blocks[1].text.length > 200000;
			    send({
			      jsonrpc: '2.0',
			      method: 'session/update',
			      params: { update: { sessionUpdate: 'tool_call_update', toolCallId: 'tc-big', title: 'pytest', kind: 'execute', status: 'completed', content: [{ type: 'text', text: 'B'.repeat(6000) }] } }
			    });
			    const pEscape = await ask('session/request_permission', {
			      toolCall: { toolCallId: 'tc-e', title: 'read_file', kind: 'read' },
			      path: '../outside.txt',
			      options: [{ optionId: 'allow-1', kind: 'allow_once' }, { optionId: 'deny-1', kind: 'reject_once' }]
			    });
			    const pBash = await ask('session/request_permission', {
			      toolCall: { toolCallId: 'tc-b', title: 'bash', kind: 'execute' },
			      command: 'git status',
			      options: [{ optionId: 'allow-bash', kind: 'allow_once' }, { optionId: 'deny-bash', kind: 'reject_once' }]
			    });
			    send({
			      jsonrpc: '2.0',
			      method: 'session/update',
			      params: { update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: `${msg.params.sessionId}|${hugeOk}|${pEscape.outcome.optionId}|${pBash.outcome.optionId}\\n` } } }
			    });
			    send({ jsonrpc: '2.0', id: msg.id, result: { stopReason: 'end_turn', usage: { inputTokens: 300, cachedInputTokens: 200, outputTokens: 40 } } });
			  }
			});
			""");

		Path worktree = dir.resolve("wt");
		Files.createDirectory(worktree);

		var adapter = new AcpHostAdapter(json);
		var cred = new ResolvedCredential(
			UUID.randomUUID(), ResolutionTier.RESPONSIBLE_USER_DEFAULT, ProviderKind.OPENAI,
			ConnectionAuthKind.SERVER_API_KEY, ConnectionScope.COMPANY_SHARED_ORG_API,
			BillingModel.API_METERED, UUID.randomUUID(), null, null, "sk-test-secret-1234567890", null,
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY)
		);

		String hugePrompt = "A".repeat(210_000);
		var events = new CopyOnWriteArrayList<RunEvent>();
		var spills = new AtomicInteger();
		var recordedSessions = new CopyOnWriteArrayList<String>();
		UUID runId = UUID.randomUUID();

		var req = new RunRequest(
			runId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SW-42",
			"Huge prompt task", "STATIC_SYSTEM_PREFIX", hugePrompt, "gpt-5", ThinkingEffort.MEDIUM,
			false, 30, 1, false, List.of(ToolPermission.LOCAL_WORKSPACE_WRITE),
			Map.of(
				"engineId", "codex-acp",
				"worktreePath", worktree.toString(),
				"resumeSessionId", "prev-sess",
				"maxSpillInlineBytes", "4096"
			)
		);

		UUID approvalId = UUID.randomUUID();
		var hooks = new ExecutionHooks(
			List.of("node", script.toString()),
			(cId, rId, streamKind, content, stepId, toolName) -> {
				spills.incrementAndGet();
				return new SpillReference(UUID.randomUUID(), content.length(), 1, streamKind, "preview...");
			},
			esc -> new PermissionEscalationDecision(true, esc.allowOptionId(), approvalId, "Approved"),
			(rId, engId, sessId) -> recordedSessions.add(sessId)
		);

		var result = adapter.execute(req, cred, events::add, hooks);
		assertEquals(RunStatus.SUCCEEDED, result.terminalStatus());
		assertEquals("prev-sess-resumed|true|deny-1|allow-bash", result.outputText());
		assertEquals(1, spills.get());
		assertEquals(List.of("prev-sess-resumed"), recordedSessions);
		assertNotNull(result.usage());
		assertEquals(200L, result.usage().cachedInputTokens());
		assertTrue(events.stream().anyMatch(e -> "tool_result".equals(e.eventType()) && e.payloadJson().contains("spillId")));
		assertTrue(events.stream().anyMatch(e -> "status".equals(e.eventType())
			&& e.payloadJson().contains("\"runtimePhase\":\"COMPLETED\"")
			&& e.payloadJson().contains("\"status\":\"RUNNING\"")));
	}
}
