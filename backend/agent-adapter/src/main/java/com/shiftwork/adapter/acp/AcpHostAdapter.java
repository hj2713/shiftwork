package com.shiftwork.adapter.acp;

import com.shiftwork.adapter.acp.AcpPermissionPolicy.Decision;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.common.process.CredentialSandbox;
import com.shiftwork.common.process.ProcessUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.AcpModels.RuntimePhase;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.ConnectionHealth;
import com.shiftwork.domain.ProviderConnectionResolver.ResolvedCredential;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.RunFailureKind;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.RuntimeCapabilities;
import com.shiftwork.domain.UsageRecord;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Host-side Universal ACP adapter that launches ACP-speaking coding engines over stdio NDJSON JSON-RPC 2.0,
 * attaches {@code shiftwork-mcp}, enforces worktree/ToS guardrails, and spills large outputs (>4 KB).
 */
public class AcpHostAdapter implements AgentRuntimeAdapter {

	public static final int DEFAULT_MAX_SPILL_INLINE_BYTES = 4096;

	public record SpillReference(UUID spillId, long byteSize, int lineCount, String streamKind, String preview) {}

	@FunctionalInterface
	public interface SpillRecorder {
		SpillReference record(UUID companyId, UUID runId, String streamKind, String content, String stepId, String toolName);
	}

	public record PermissionEscalationRequest(
		UUID companyId,
		UUID runId,
		String requestId,
		String toolName,
		String category,
		String reason,
		String allowOptionId,
		String rejectOptionId,
		String rawParamsJson
	) {}

	public record PermissionEscalationDecision(boolean approved, String selectedOptionId, UUID approvalId, String note) {}

	@FunctionalInterface
	public interface PermissionEscalationHandler {
		PermissionEscalationDecision escalate(PermissionEscalationRequest request);
	}

	@FunctionalInterface
	public interface SessionRecorder {
		void record(UUID runId, String engineId, String sessionId);
	}

	public record ExecutionHooks(
		List<String> commandOverride,
		SpillRecorder spillRecorder,
		PermissionEscalationHandler permissionEscalationHandler,
		SessionRecorder sessionRecorder
	) {
		public static ExecutionHooks empty() {
			return new ExecutionHooks(null, null, null, null);
		}
	}

	private record ActiveRunHandle(Process process, AcpJsonRpcClient client, AtomicBoolean cancelled, String sessionId) {}

	private final JsonMapper json;
	private final List<String> defaultCommandOverride;
	private final ConcurrentHashMap<UUID, ActiveRunHandle> activeRuns = new ConcurrentHashMap<>();

	public AcpHostAdapter(JsonMapper json) {
		this(json, null);
	}

	public AcpHostAdapter(JsonMapper json, List<String> defaultCommandOverride) {
		this.json = json;
		this.defaultCommandOverride = defaultCommandOverride == null ? null : List.copyOf(defaultCommandOverride);
	}

	@Override
	public String adapterKey() {
		return "acp-host";
	}

	public boolean hasExplicitCommandOverride() {
		return defaultCommandOverride != null && !defaultCommandOverride.isEmpty();
	}

	public boolean hasConfiguredOrInstalledEngine(String engineId) {
		if (defaultCommandOverride != null && !defaultCommandOverride.isEmpty()) {
			return true;
		}
		return AcpEngineRegistry.find(engineId).map(spec -> spec.resolveInstalledCommand() != null).orElse(false);
	}

	@Override
	public boolean supports(ProviderKind provider, ConnectionAuthKind authKind) {
		return authKind == ConnectionAuthKind.SERVER_API_KEY
			|| authKind == ConnectionAuthKind.LOCAL_API_KEY
			|| authKind == ConnectionAuthKind.CLOUD_SIWC_OAUTH
			|| authKind == ConnectionAuthKind.LOCAL_CHATGPT_SUBSCRIPTION
			|| authKind == ConnectionAuthKind.LOCAL_CLAUDE_SUBSCRIPTION
			|| authKind == ConnectionAuthKind.LOCAL_ANTIGRAVITY_SUBSCRIPTION;
	}

	@Override
	public RuntimeCapabilities capabilities(ProviderKind provider, ConnectionAuthKind authKind) {
		return RuntimeCapabilities.forMode(provider, authKind);
	}

	@Override
	public ConnectionVerificationResult verifyConnection(ResolvedCredential credential, String testModel) {
		if (credential == null) {
			return new ConnectionVerificationResult(ConnectionHealth.NEEDS_REAUTH,
				"Credential is missing", List.of(), null, RunFailureKind.AUTH_EXPIRED);
		}
		String engineId = AcpEngineRegistry.defaultEngineIdFor(credential.provider());
		var spec = AcpEngineRegistry.find(engineId).orElse(null);
		if (spec == null || spec.resolveInstalledCommand() == null) {
			return new ConnectionVerificationResult(ConnectionHealth.OFFLINE,
				"ACP engine binary '" + engineId + "' is not installed on this host",
				List.of(), null, RunFailureKind.CAPABILITY_UNSUPPORTED);
		}
		return new ConnectionVerificationResult(ConnectionHealth.HEALTHY,
			"ACP engine " + spec.displayName() + " ready", List.of(), 0L, null);
	}

	@Override
	public RunExecutionResult execute(RunRequest request, ResolvedCredential credential, RunEventSink sink) {
		return execute(request, credential, sink, ExecutionHooks.empty());
	}

	public RunExecutionResult execute(
		RunRequest request,
		ResolvedCredential credential,
		RunEventSink sink,
		ExecutionHooks hooks
	) {
		ExecutionHooks effectiveHooks = hooks == null ? ExecutionHooks.empty() : hooks;
		Map<String, String> ctx = request.nonSecretContext() == null ? Map.of() : request.nonSecretContext();

		if (credential != null && AcpEngineRegistry.isConsumerOAuthForbiddenOnServer(credential.authKind())
			&& !"true".equalsIgnoreCase(ctx.get("localDevCliAllowed"))) {
			return new RunExecutionResult(
				RunStatus.FAILED,
				RunFailureKind.POLICY_OR_TIER_BLOCKED,
				"Consumer OAuth subscription must run on a paired local runner",
				null,
				"ToS guardrail: consumer " + credential.authKind() + " cannot run via cloud/server token transport; pair a local runner.",
				null,
				null
			);
		}

		ProviderKind provider = credential != null ? credential.provider() : ProviderKind.OPENAI;
		String engineId = AcpEngineRegistry.resolveEngineId(provider, ctx.get("engineId"));
		List<String> command = resolveCommand(engineId, effectiveHooks.commandOverride());
		if (command == null || command.isEmpty()) {
			return new RunExecutionResult(
				RunStatus.FAILED,
				RunFailureKind.CAPABILITY_UNSUPPORTED,
				"ACP runtime binary not found",
				null,
				"No installed ACP binary found for engine '" + engineId + "'",
				null,
				null
			);
		}

		Path worktree = resolveWorktree(ctx.get("worktreePath"));
		int maxInlineBytes = parsePositiveInt(ctx.get("maxSpillInlineBytes"), DEFAULT_MAX_SPILL_INLINE_BYTES);
		AtomicInteger seq = new AtomicInteger(1);
		AtomicBoolean cancelled = new AtomicBoolean(false);

		try (var sandbox = CredentialSandbox.create("shiftwork-acp-")) {
			Path workingDir = worktree != null ? worktree : sandbox.workDir();
			ProcessBuilder pb = new ProcessBuilder(command);
			pb.directory(workingDir.toFile());
			pb.redirectErrorStream(false);

			Map<String, String> cleanEnv = pb.environment();
			cleanEnv.clear();
			cleanEnv.put("PATH", defaultPathEnv());
			cleanEnv.put("TERM", "dumb");
			cleanEnv.put("NO_COLOR", "1");
			CredentialSandbox.applyDirectoryEnvironment(cleanEnv, sandbox.homeDir(),
				buildProviderEnv(credential, ctx));

			Process process = pb.start();
			StringBuilder stderrBuf = new StringBuilder();
			Thread stderrReader = Thread.ofVirtual().name("acp-stderr").start(() -> readStderr(process, stderrBuf));

			StringBuilder outputBuf = new StringBuilder();
			StringBuilder lineBuf = new StringBuilder();
			AtomicLong inTokens = new AtomicLong(-1);
			AtomicLong cachedTokens = new AtomicLong(-1);
			AtomicLong outTokens = new AtomicLong(-1);
			final String[] activeSessionId = { TextUtils.isBlank(ctx.get("resumeSessionId")) ? null : ctx.get("resumeSessionId").strip() };

			emitStatus(request.runId(), seq, sink, "RUNNING", RuntimePhase.CONNECTING, null, engineId, null,
				"Connecting to " + engineId);

			final AcpJsonRpcClient[] clientRef = new AcpJsonRpcClient[1];
			AcpJsonRpcClient client = new AcpJsonRpcClient(
				process,
				json,
				notification -> handleNotification(
					request, seq, sink, effectiveHooks.spillRecorder(), maxInlineBytes,
					outputBuf, lineBuf, inTokens, cachedTokens, outTokens, notification
				),
				serverReq -> handleServerRequest(
					request, seq, sink, worktree, effectiveHooks.permissionEscalationHandler(), serverReq,
					() -> cancelRunClient(activeSessionId[0], clientRef[0])
				)
			);
			clientRef[0] = client;
			activeRuns.put(request.runId(), new ActiveRunHandle(process, client, cancelled, activeSessionId[0]));

			Thread timeoutWatch = startTimeoutWatch(request, process, client, cancelled, activeSessionId);
			try {
				long rpcTimeoutMs = Math.max(10_000L, request.timeoutSec() * 1000L);
				client.request("initialize", Map.of(
					"protocolVersion", 1,
					"clientCapabilities", Map.of(
						"fs", Map.of("readTextFile", true, "writeTextFile", true),
						"terminal", true
					),
					"clientInfo", Map.of("name", "shiftwork", "version", "2.0.0")
				), Math.min(30_000L, rpcTimeoutMs));

				String sessionId = openOrResumeSession(
					client, workingDir, ctx, activeSessionId[0], request.runId(), engineId, effectiveHooks.sessionRecorder(),
					Math.min(30_000L, rpcTimeoutMs)
				);
				activeSessionId[0] = sessionId;
				activeRuns.put(request.runId(), new ActiveRunHandle(process, client, cancelled, sessionId));

				emitStatus(request.runId(), seq, sink, "RUNNING", RuntimePhase.THINKING, null, engineId, null,
					"Session active");

				// Prefix-cache discipline: keep static compiled instructions in the stable first block
				// and mutable task/wakeup context in the trailing block.
				List<Map<String, String>> promptBlocks = buildPrefixCachedPromptBlocks(request);
				var promptParams = new LinkedHashMap<String, Object>();
				promptParams.put("sessionId", sessionId);
				promptParams.put("prompt", promptBlocks);
				if (!TextUtils.isBlank(request.model())) {
					promptParams.put("model", request.model());
				}

				JsonNode promptResult = client.request("session/prompt", promptParams, rpcTimeoutMs);
				flushLineBuffer(request.runId(), seq, sink, lineBuf);

				if (cancelled.get()) {
					return new RunExecutionResult(RunStatus.CANCELLED, RunFailureKind.CANCELLED,
						"Run cancelled", safeOutput(outputBuf), "Cancelled", null,
						usageRecord(request.runId(), credential, request.model(), inTokens, cachedTokens, outTokens));
				}

				extractPromptUsage(promptResult, inTokens, cachedTokens, outTokens);
				String resultText = safeOutput(outputBuf);
				if (resultText.isBlank() && promptResult != null) {
					String fallback = promptResult.path("text").asString("");
					if (fallback.isBlank()) fallback = promptResult.path("outputText").asString("");
					if (!fallback.isBlank()) resultText = fallback;
				}
				String stopReason = promptResult == null ? "end_turn" : promptResult.path("stopReason").asString("end_turn");
				if ("cancelled".equalsIgnoreCase(stopReason)) {
					return new RunExecutionResult(RunStatus.CANCELLED, RunFailureKind.CANCELLED,
						"Run cancelled by agent", resultText, "Cancelled", null,
						usageRecord(request.runId(), credential, request.model(), inTokens, cachedTokens, outTokens));
				}

				emitStatus(request.runId(), seq, sink, "RUNNING", RuntimePhase.COMPLETED, null, engineId, null,
					"Completed (" + stopReason + ")");
				return new RunExecutionResult(
					RunStatus.SUCCEEDED,
					null,
					"Completed via " + engineId,
					resultText,
					null,
					null,
					usageRecord(request.runId(), credential, request.model(), inTokens, cachedTokens, outTokens)
				);
			} finally {
				timeoutWatch.interrupt();
				activeRuns.remove(request.runId());
				client.close();
				ProcessUtils.terminateProcessTree(process, Duration.ofSeconds(Math.max(1, request.graceSec())));
				try {
					stderrReader.join(500);
				} catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
			}
		} catch (Exception ex) {
			if (cancelled.get()) {
				return new RunExecutionResult(RunStatus.CANCELLED, RunFailureKind.CANCELLED,
					"Run cancelled", null, "Cancelled", null, null);
			}
			String msg = ex.getMessage() == null ? "ACP execution failed" : ex.getMessage();
			return new RunExecutionResult(RunStatus.FAILED, RunFailureKind.UNKNOWN,
				"ACP execution error", null, msg, null, null);
		}
	}

	@Override
	public void cancel(UUID runId) {
		var handle = activeRuns.get(runId);
		if (handle == null) {
			return;
		}
		handle.cancelled().set(true);
		cancelRunClient(handle.sessionId(), handle.client());
		ProcessUtils.terminateProcessTree(handle.process(), Duration.ofSeconds(2));
	}

	private void cancelRunClient(String sessionId, AcpJsonRpcClient client) {
		if (client != null && sessionId != null && !sessionId.isBlank()) {
			client.notify("session/cancel", Map.of("sessionId", sessionId));
		}
	}

	private String openOrResumeSession(
		AcpJsonRpcClient client,
		Path workingDir,
		Map<String, String> ctx,
		String resumeSessionId,
		UUID runId,
		String engineId,
		SessionRecorder sessionRecorder,
		long timeoutMs
	) throws Exception {
		List<Map<String, Object>> mcpServers = buildMcpServersConfig(ctx);
		if (resumeSessionId != null && !resumeSessionId.isBlank()) {
			try {
				var resumeParams = new LinkedHashMap<String, Object>();
				resumeParams.put("sessionId", resumeSessionId);
				resumeParams.put("cwd", workingDir.toString());
				resumeParams.put("mcpServers", mcpServers);
				JsonNode resumed = client.request("session/resume", resumeParams, timeoutMs);
				String id = resumed.path("sessionId").asString(resumeSessionId);
				if (sessionRecorder != null && !id.isBlank()) {
					sessionRecorder.record(runId, engineId, id);
				}
				return id;
			} catch (Exception ignored) {
				// Fallback to fresh session if resume token expired or engine lacks session state.
			}
		}
		var newParams = new LinkedHashMap<String, Object>();
		newParams.put("cwd", workingDir.toString());
		newParams.put("mcpServers", mcpServers);
		JsonNode created = client.request("session/new", newParams, timeoutMs);
		String id = created.path("sessionId").asString("");
		if (id.isBlank()) {
			throw new IllegalStateException("ACP engine did not return sessionId on session/new");
		}
		if (sessionRecorder != null) {
			sessionRecorder.record(runId, engineId, id);
		}
		return id;
	}

	private List<Map<String, Object>> buildMcpServersConfig(Map<String, String> ctx) {
		String mcpCmd = ctx.get("mcpBridgeCommand");
		if (TextUtils.isBlank(mcpCmd)) {
			return List.of();
		}
		var envList = new ArrayList<Map<String, String>>();
		putMcpEnv(envList, "SHIFTWORK_API_URL", ctx.get("mcpBridgeUrl"));
		putMcpEnv(envList, "SHIFTWORK_MCP_TOKEN", ctx.get("mcpBridgeToken"));
		putMcpEnv(envList, "SHIFTWORK_RUN_ID", ctx.get("runId"));
		putMcpEnv(envList, "SHIFTWORK_COMPANY_ID", ctx.get("companyId"));

		List<String> args = new ArrayList<>();
		String argsJson = ctx.get("mcpBridgeArgsJson");
		if (!TextUtils.isBlank(argsJson)) {
			try {
				JsonNode parsed = json.readTree(argsJson);
				if (parsed.isArray()) {
					for (var item : parsed) {
						if (item.isString()) args.add(item.asString());
					}
				}
			} catch (Exception ignored) {}
		}

		return List.of(Map.of(
			"name", "shiftwork-mcp",
			"command", mcpCmd,
			"args", List.copyOf(args),
			"env", List.copyOf(envList)
		));
	}

	private static void putMcpEnv(List<Map<String, String>> list, String name, String value) {
		if (!TextUtils.isBlank(value)) {
			list.add(Map.of("name", name, "value", value));
		}
	}

	private void handleNotification(
		RunRequest request,
		AtomicInteger seq,
		RunEventSink sink,
		SpillRecorder spillRecorder,
		int maxInlineBytes,
		StringBuilder outputBuf,
		StringBuilder lineBuf,
		AtomicLong inTokens,
		AtomicLong cachedTokens,
		AtomicLong outTokens,
		JsonNode msg
	) {
		if (!"session/update".equals(msg.path("method").asString(""))) {
			return;
		}
		JsonNode params = msg.path("params");
		JsonNode update = params.hasNonNull("update") ? params.get("update") : params;
		String updateType = update.path("sessionUpdate").asString("");
		switch (updateType) {
			case "agent_message_chunk" -> {
				String text = extractTextContent(update.path("content"));
				if (!text.isEmpty()) {
					if (outputBuf.length() < 2_097_152) {
						int remaining = 2_097_152 - outputBuf.length();
						outputBuf.append(text.length() <= remaining ? text : text.substring(0, remaining));
					}
					appendTokensToSink(request.runId(), seq, sink, lineBuf, text);
				}
			}
			case "agent_thought_chunk" -> {
				String thought = extractTextContent(update.path("content"));
				if (!thought.isBlank()) {
					emitStatus(request.runId(), seq, sink, "RUNNING", RuntimePhase.THINKING, null, null, null,
						truncate(thought.strip(), 200));
				}
			}
			case "plan" -> {
				String summary = "Updated execution plan (" + update.path("entries").size() + " steps)";
				emitStatus(request.runId(), seq, sink, "RUNNING", RuntimePhase.PLANNING, null, null, null, summary);
			}
			case "tool_call" -> {
				String stepId = update.path("toolCallId").asString(null);
				String title = update.path("title").asString(update.path("toolName").asString("Tool"));
				String kind = update.path("kind").asString("tool");
				String status = mapStepStatus(update.path("status").asString("in_progress"));
				var payload = new LinkedHashMap<String, Object>();
				payload.put("toolName", title);
				payload.put("summary", title);
				if (stepId != null && !stepId.isBlank()) payload.put("stepId", stepId);
				payload.put("category", kind);
				payload.put("stepStatus", status);
				emitJsonEvent(request.runId(), seq, sink, "tool_call", payload);
			}
			case "tool_call_update" -> {
				String stepId = update.path("toolCallId").asString(null);
				String title = update.path("title").asString(update.path("toolName").asString("Tool"));
				String kind = update.path("kind").asString("tool");
				String status = mapStepStatus(update.path("status").asString("completed"));
				String rawOut = extractToolContentText(update.path("content"));
				var payload = new LinkedHashMap<String, Object>();
				payload.put("toolName", title);
				payload.put("summary", title);
				if (stepId != null && !stepId.isBlank()) payload.put("stepId", stepId);
				payload.put("category", kind);
				payload.put("stepStatus", status);
				if (!rawOut.isEmpty()) {
					byte[] utf8 = rawOut.getBytes(StandardCharsets.UTF_8);
					if (utf8.length > maxInlineBytes && spillRecorder != null) {
						try {
							SpillReference spill = spillRecorder.record(
								request.companyId(), request.runId(), "tool_output", rawOut, stepId, title);
							payload.put("spillId", spill.spillId().toString());
							payload.put("spillByteSize", spill.byteSize());
							payload.put("spillLineCount", spill.lineCount());
							payload.put("streamKind", spill.streamKind());
							payload.put("preview", spill.preview());
						} catch (RuntimeException spillEx) {
							payload.put("stepStatus", "FAILED");
							payload.put("preview", truncate(rawOut, Math.min(2048, maxInlineBytes)));
							payload.put("summary", title + " (spill upload failed; truncated)");
						}
					} else {
						payload.put("preview", truncate(rawOut, Math.min(2048, maxInlineBytes)));
					}
				}
				emitJsonEvent(request.runId(), seq, sink, "tool_result", payload);
			}
			case "usage_update" -> extractPromptUsage(update, inTokens, cachedTokens, outTokens);
			default -> {}
		}
	}

	private JsonNode handleServerRequest(
		RunRequest request,
		AtomicInteger seq,
		RunEventSink sink,
		Path worktree,
		PermissionEscalationHandler escalationHandler,
		JsonNode serverReq,
		Runnable onRejectStop
	) {
		if (!"session/request_permission".equals(serverReq.path("method").asString(""))) {
			return json.valueToTree(Map.of());
		}
		JsonNode params = serverReq.path("params");
		JsonNode toolCall = params.path("toolCall");
		String toolName = toolCall.path("title").asString(toolCall.path("toolName").asString("tool"));
		String kind = toolCall.path("kind").asString("");
		JsonNode options = params.path("options");

		boolean allowWorkspaceWrite = request.nonSecretContext() == null
			|| !"false".equalsIgnoreCase(request.nonSecretContext().get("allowWorkspaceWrite"));
		var eval = AcpPermissionPolicy.evaluate(worktree, toolName, kind, params, request.allowedTools(), allowWorkspaceWrite);
		String allowId = AcpPermissionPolicy.selectOptionId(options, true);
		String rejectId = AcpPermissionPolicy.selectOptionId(options, false);

		if (eval.decision() == Decision.AUTO_ALLOW) {
			return permissionSelectedResult(allowId);
		}

		if (eval.decision() == Decision.DENY_OUT_OF_WORKTREE) {
			var warn = new LinkedHashMap<String, Object>();
			warn.put("toolName", eval.toolName());
			warn.put("summary", eval.reason());
			warn.put("category", eval.category());
			warn.put("stepStatus", "FAILED");
			emitJsonEvent(request.runId(), seq, sink, "tool_result", warn);
			return permissionSelectedResult(rejectId);
		}

		if (escalationHandler != null) {
			emitStatus(request.runId(), seq, sink, "AWAITING_APPROVAL", RuntimePhase.AWAITING_APPROVAL,
				toolCall.path("toolCallId").asString(null), null, null,
				"Approval required: " + eval.toolName());
			String reqId = serverReq.path("id").asString("");
			var decision = escalationHandler.escalate(new PermissionEscalationRequest(
				request.companyId(),
				request.runId(),
				reqId,
				eval.toolName(),
				eval.category(),
				eval.reason(),
				allowId,
				rejectId,
				safeJsonString(params)
			));
			if (decision != null && decision.approved()) {
				String chosen = TextUtils.isBlank(decision.selectedOptionId()) ? allowId : decision.selectedOptionId();
				emitStatus(request.runId(), seq, sink, "RUNNING", RuntimePhase.RESUMING,
					toolCall.path("toolCallId").asString(null), null,
					decision.approvalId() == null ? null : decision.approvalId().toString(),
					"Resuming after approval");
				return permissionSelectedResult(chosen);
			}
			if (onRejectStop != null) {
				onRejectStop.run();
			}
			return json.valueToTree(Map.of("outcome", Map.of("outcome", "cancelled")));
		}

		return permissionSelectedResult(rejectId);
	}

	private JsonNode permissionSelectedResult(String optionId) {
		return json.valueToTree(Map.of(
			"outcome", Map.of(
				"outcome", "selected",
				"optionId", optionId
			)
		));
	}

	private Thread startTimeoutWatch(
		RunRequest request,
		Process process,
		AcpJsonRpcClient client,
		AtomicBoolean cancelled,
		String[] activeSessionId
	) {
		long timeoutMs = Math.max(10_000L, request.timeoutSec() * 1000L);
		return Thread.ofVirtual().name("acp-timeout").start(() -> {
			try {
				Thread.sleep(timeoutMs);
				cancelled.set(true);
				cancelRunClient(activeSessionId[0], client);
				ProcessUtils.terminateProcessTree(process, Duration.ofSeconds(Math.max(1, request.graceSec())));
			} catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
		});
	}

	private List<String> resolveCommand(String engineId, List<String> explicitOverride) {
		if (explicitOverride != null && !explicitOverride.isEmpty()) {
			return explicitOverride;
		}
		if (defaultCommandOverride != null && !defaultCommandOverride.isEmpty()) {
			return defaultCommandOverride;
		}
		var spec = AcpEngineRegistry.find(engineId).orElse(null);
		if (spec == null) {
			return null;
		}
		var resolved = spec.resolveInstalledCommand();
		return resolved == null ? null : resolved.argv();
	}

	private static List<Map<String, String>> buildPrefixCachedPromptBlocks(RunRequest request) {
		var blocks = new ArrayList<Map<String, String>>(2);
		if (!TextUtils.isBlank(request.compiledInstructions())) {
			blocks.add(Map.of("type", "text", "text", request.compiledInstructions()));
		}
		String body = request.promptBody() == null ? "" : request.promptBody();
		if (body.isBlank() && !TextUtils.isBlank(request.title())) {
			body = request.title();
		}
		blocks.add(Map.of("type", "text", "text", body));
		return List.copyOf(blocks);
	}

	private static Map<String, String> buildProviderEnv(ResolvedCredential credential, Map<String, String> ctx) {
		var overrides = new LinkedHashMap<String, String>();
		if (credential != null
			&& (credential.authKind() == ConnectionAuthKind.SERVER_API_KEY || credential.authKind() == ConnectionAuthKind.LOCAL_API_KEY)
			&& !TextUtils.isBlank(credential.decryptedSecret())) {
			switch (credential.provider()) {
				case OPENAI, CUSTOM_OPENAI_COMPATIBLE -> overrides.put("OPENAI_API_KEY", credential.decryptedSecret());
				case ANTHROPIC -> overrides.put("ANTHROPIC_API_KEY", credential.decryptedSecret());
				case GEMINI -> overrides.put("GEMINI_API_KEY", credential.decryptedSecret());
				case MANUAL -> {}
			}
		}
		if (credential != null && !TextUtils.isBlank(credential.baseUrlOverride())) {
			if (credential.provider() == ProviderKind.OPENAI || credential.provider() == ProviderKind.CUSTOM_OPENAI_COMPATIBLE) {
				overrides.put("OPENAI_BASE_URL", credential.baseUrlOverride());
			} else if (credential.provider() == ProviderKind.ANTHROPIC) {
				overrides.put("ANTHROPIC_BASE_URL", credential.baseUrlOverride());
			}
		}
		if (!TextUtils.isBlank(ctx.get("mcpBridgeToken"))) {
			overrides.put("SHIFTWORK_MCP_TOKEN", ctx.get("mcpBridgeToken"));
		}
		return overrides;
	}

	private void appendTokensToSink(UUID runId, AtomicInteger seq, RunEventSink sink, StringBuilder lineBuf, String chunk) {
		if (sink == null) return;
		lineBuf.append(chunk);
		int newline;
		while ((newline = lineBuf.indexOf("\n")) >= 0) {
			String completeLine = lineBuf.substring(0, newline + 1);
			lineBuf.delete(0, newline + 1);
			emitJsonEvent(runId, seq, sink, "token", Map.of("text", completeLine));
		}
	}

	private void flushLineBuffer(UUID runId, AtomicInteger seq, RunEventSink sink, StringBuilder lineBuf) {
		if (sink == null || lineBuf.isEmpty()) return;
		String remainder = lineBuf.toString();
		lineBuf.setLength(0);
		if (!remainder.endsWith("\n")) {
			remainder = remainder + "\n";
		}
		emitJsonEvent(runId, seq, sink, "token", Map.of("text", remainder));
	}

	private void emitStatus(
		UUID runId,
		AtomicInteger seq,
		RunEventSink sink,
		String status,
		RuntimePhase phase,
		String stepId,
		String engineId,
		String approvalId,
		String summary
	) {
		if (sink == null) return;
		var payload = new LinkedHashMap<String, Object>();
		payload.put("status", status);
		if (phase != null) payload.put("runtimePhase", phase.name());
		if (!TextUtils.isBlank(stepId)) payload.put("stepId", stepId);
		if (!TextUtils.isBlank(engineId)) payload.put("engineId", engineId);
		if (!TextUtils.isBlank(approvalId)) payload.put("approvalId", approvalId);
		if (!TextUtils.isBlank(summary)) payload.put("summary", summary);
		emitJsonEvent(runId, seq, sink, "status", payload);
	}

	private void emitJsonEvent(UUID runId, AtomicInteger seq, RunEventSink sink, String type, Object payloadObj) {
		if (sink == null) return;
		sink.emit(new RunEvent(runId, seq.getAndIncrement(), type, safeJsonString(payloadObj), Instant.now()));
	}

	private String safeJsonString(Object obj) {
		try {
			return json.writeValueAsString(obj);
		} catch (Exception ex) {
			return "{}";
		}
	}

	private static String extractTextContent(JsonNode contentNode) {
		if (contentNode == null || contentNode.isNull()) return "";
		if (contentNode.isString()) return contentNode.asString("");
		if (contentNode.isObject()) return contentNode.path("text").asString("");
		if (contentNode.isArray()) {
			var sb = new StringBuilder();
			for (var item : contentNode) {
				if (item.isString()) {
					sb.append(item.asString(""));
				} else {
					String t = item.path("text").asString("");
					if (!t.isEmpty()) sb.append(t);
					else {
						String inner = item.path("content").path("text").asString("");
						sb.append(inner);
					}
				}
			}
			return sb.toString();
		}
		return "";
	}

	private static String extractToolContentText(JsonNode contentNode) {
		if (contentNode == null || contentNode.isNull()) return "";
		String direct = extractTextContent(contentNode);
		if (!direct.isEmpty()) return direct;
		if (contentNode.isArray()) {
			var sb = new StringBuilder();
			for (var item : contentNode) {
				if (item.hasNonNull("diff") && item.path("diff").isObject()) {
					sb.append(item.path("diff").path("newText").asString(""));
				} else if (item.hasNonNull("text")) {
					sb.append(item.path("text").asString(""));
				}
			}
			return sb.toString();
		}
		return "";
	}

	private static void extractPromptUsage(JsonNode node, AtomicLong in, AtomicLong cached, AtomicLong out) {
		if (node == null || node.isNull()) return;
		JsonNode usage = node.hasNonNull("usage") ? node.get("usage") : node;
		if (usage.hasNonNull("inputTokens") && usage.path("inputTokens").isNumber()) {
			in.set(usage.path("inputTokens").asLong());
		} else if (usage.hasNonNull("input_tokens") && usage.path("input_tokens").isNumber()) {
			in.set(usage.path("input_tokens").asLong());
		}
		if (usage.hasNonNull("cachedInputTokens") && usage.path("cachedInputTokens").isNumber()) {
			cached.set(usage.path("cachedInputTokens").asLong());
		} else if (usage.hasNonNull("cached_input_tokens") && usage.path("cached_input_tokens").isNumber()) {
			cached.set(usage.path("cached_input_tokens").asLong());
		}
		if (usage.hasNonNull("outputTokens") && usage.path("outputTokens").isNumber()) {
			out.set(usage.path("outputTokens").asLong());
		} else if (usage.hasNonNull("output_tokens") && usage.path("output_tokens").isNumber()) {
			out.set(usage.path("output_tokens").asLong());
		}
	}

	private static UsageRecord usageRecord(UUID runId, ResolvedCredential credential, String modelId,
		AtomicLong in, AtomicLong cached, AtomicLong out) {
		long i = in.get();
		long c = cached.get();
		long o = out.get();
		if (i < 0 && o < 0) return null;
		BillingModel billing = credential != null ? credential.billingModel() : BillingModel.LOCAL_BYO;
		ProviderKind provider = credential != null ? credential.provider() : ProviderKind.OPENAI;
		return new UsageRecord(
			runId, 1, runId + ":1", billing, provider, modelId,
			i < 0 ? null : i, c < 0 ? null : c, o < 0 ? null : o, null);
	}

	private static String mapStepStatus(String raw) {
		if (raw == null) return "IN_PROGRESS";
		return switch (raw.strip().toLowerCase()) {
			case "pending" -> "PENDING";
			case "completed", "done", "succeeded" -> "COMPLETED";
			case "failed", "error" -> "FAILED";
			case "awaiting_approval" -> "AWAITING_APPROVAL";
			default -> "IN_PROGRESS";
		};
	}

	private static Path resolveWorktree(String worktreePath) {
		if (TextUtils.isBlank(worktreePath)) return null;
		Path candidate = Path.of(worktreePath.strip()).toAbsolutePath().normalize();
		return Files.isDirectory(candidate) ? candidate : null;
	}

	private static void readStderr(Process process, StringBuilder target) {
		try (var reader = new java.io.BufferedReader(
			new java.io.InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (target.length() < 8192) {
					target.append(ProcessUtils.stripAnsi(line)).append('\n');
				}
			}
		} catch (Exception ignored) {}
	}

	private static String safeOutput(StringBuilder sb) {
		String s = sb.toString().strip();
		return s;
	}

	private static String truncate(String text, int maxLen) {
		if (text == null || text.length() <= maxLen || maxLen <= 0) return text == null ? "" : text;
		int end = maxLen;
		if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(0, end) + "...";
	}

	private static int parsePositiveInt(String raw, int fallback) {
		if (TextUtils.isBlank(raw)) return fallback;
		try {
			int v = Integer.parseInt(raw.strip());
			return v > 0 ? v : fallback;
		} catch (NumberFormatException ignored) {
			return fallback;
		}
	}

	private static String defaultPathEnv() {
		String existing = System.getenv("PATH");
		return existing != null && !existing.isBlank() ? existing : "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin";
	}
}
