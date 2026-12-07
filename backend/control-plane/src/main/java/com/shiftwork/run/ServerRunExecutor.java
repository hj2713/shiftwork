package com.shiftwork.run;

import com.shiftwork.adapter.acp.AcpEngineRegistry;
import com.shiftwork.adapter.acp.AcpHostAdapter;
import com.shiftwork.adapter.cli.CliKind;
import com.shiftwork.adapter.core.AdapterRegistry;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.errors.ServiceErrorNormalizer;
import com.shiftwork.connection.ChatGptAuthProperties;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.connection.LocalCliCredentialStore;
import com.shiftwork.connection.OpenAiSiwcOAuthService;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.AcpModels.RuntimePhase;
import com.shiftwork.domain.ApprovalModels.ApprovalStatus;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.tools.ToolGrantService;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Dispatches eligible queued server runs across local CLI adapters ({@link LocalCliCredentialStore})
 * and cloud model adapters ({@link AdapterRegistry}).
 */
@Service
public class ServerRunExecutor implements RunLifecycleListener {
	private static final Logger LOG = LoggerFactory.getLogger(ServerRunExecutor.class);
	private static final int MAX_CONCURRENT = 16;
	private static final int SERVER_LEASE_SECONDS = 60;

	private static final class ActiveExecution {
		final UUID claimId;
		final Thread workerThread;
		final AgentRuntimeAdapter adapter;
		final Object cancelLock = new Object();
		boolean inAdapter;

		ActiveExecution(UUID claimId, Thread workerThread, AgentRuntimeAdapter adapter) {
			this.claimId = claimId;
			this.workerThread = workerThread;
			this.adapter = adapter;
		}
	}

	private final RunService runs;
	private final ConnectionService connections;
	private final LocalCliCredentialStore localCli;
	private final OpenAiSiwcOAuthService oauth;
	private final ChatGptAuthProperties authProperties;
	private final AdapterRegistry adapterRegistry;
	private final ServiceErrorNormalizer errorNormalizer;
	private final OutputRedactor redactor;
	private final JsonMapper json;
	private final AcpHostAdapter acpHostAdapter;
	private final RunSpillService runSpillService;
	private final ToolGrantService toolGrantService;
	private final RunVerificationService verificationService;
	private final IndependentEvaluatorService evaluatorService;
	private final boolean serverAcpEnabled;
	private final String publicApiUrl;
	private final String mcpCommand;
	private final String mcpScriptPath;
	private final String siwcResponsesUrl;
	private final Semaphore slots = new Semaphore(MAX_CONCURRENT);
	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
	private final ConcurrentHashMap<UUID, ActiveExecution> activeExecutions = new ConcurrentHashMap<>();

	ServerRunExecutor(RunService runs, ConnectionService connections, LocalCliCredentialStore localCli,
		OpenAiSiwcOAuthService oauth, ChatGptAuthProperties authProperties, AdapterRegistry adapterRegistry,
		ServiceErrorNormalizer errorNormalizer, OutputRedactor redactor, JsonMapper json) {
		this(runs, connections, localCli, oauth, authProperties, adapterRegistry, errorNormalizer, redactor, json,
			null, null, null, null, null, false, "http://127.0.0.1:8080", "node", "../runner/src/shiftwork-mcp.mjs",
			"https://api.openai.com/v1/responses");
	}

	@Autowired
	ServerRunExecutor(RunService runs, ConnectionService connections, LocalCliCredentialStore localCli,
		OpenAiSiwcOAuthService oauth, ChatGptAuthProperties authProperties, AdapterRegistry adapterRegistry,
		ServiceErrorNormalizer errorNormalizer, OutputRedactor redactor, JsonMapper json,
		ObjectProvider<AcpHostAdapter> acpHostAdapterProvider,
		ObjectProvider<RunSpillService> runSpillServiceProvider,
		ObjectProvider<ToolGrantService> toolGrantServiceProvider,
		ObjectProvider<RunVerificationService> verificationServiceProvider,
		ObjectProvider<IndependentEvaluatorService> evaluatorServiceProvider,
		@Value("${shiftwork.acp.server-enabled:true}") boolean serverAcpEnabled,
		@Value("${shiftwork.public-api-url:http://127.0.0.1:8080}") String publicApiUrl,
		@Value("${shiftwork.acp.mcp-command:node}") String mcpCommand,
		@Value("${shiftwork.acp.mcp-script-path:../runner/src/shiftwork-mcp.mjs}") String mcpScriptPath,
		@Value("${shiftwork.openai-siwc.responses-url:https://api.openai.com/v1/responses}") String siwcResponsesUrl) {
		this.runs = runs;
		this.connections = connections;
		this.localCli = localCli;
		this.oauth = oauth;
		this.authProperties = authProperties;
		this.adapterRegistry = adapterRegistry;
		this.errorNormalizer = errorNormalizer;
		this.redactor = redactor;
		this.json = json;
		this.acpHostAdapter = acpHostAdapterProvider == null ? null : acpHostAdapterProvider.getIfAvailable();
		this.runSpillService = runSpillServiceProvider == null ? null : runSpillServiceProvider.getIfAvailable();
		this.toolGrantService = toolGrantServiceProvider == null ? null : toolGrantServiceProvider.getIfAvailable();
		this.verificationService = verificationServiceProvider == null ? null : verificationServiceProvider.getIfAvailable();
		this.evaluatorService = evaluatorServiceProvider == null ? null : evaluatorServiceProvider.getIfAvailable();
		this.serverAcpEnabled = serverAcpEnabled;
		this.publicApiUrl = publicApiUrl;
		this.mcpCommand = mcpCommand;
		this.mcpScriptPath = mcpScriptPath;
		this.siwcResponsesUrl = siwcResponsesUrl;
	}

	void dispatchAvailable() {
		boolean localChatGpt = authProperties.isLocalChatGptAvailable();
		boolean localCli = authProperties.isLocalCliAvailable();
		boolean cloud = authProperties.isCloudSiwcConfigured();
		boolean apiKey = connections.isServerApiKeyAvailable();
		if (!localChatGpt && !localCli && !cloud && !apiKey) return;
		int available = slots.availablePermits();
		if (available <= 0) return;
		int claimLimit = Math.min(available, 8);
		var claimed = localChatGpt == localCli
			? runs.claimServerRuns(claimLimit, localChatGpt, cloud, apiKey)
			: runs.claimServerRuns(claimLimit, localChatGpt, localCli, cloud, apiKey);
		for (var claim : claimed) {
			if (!slots.tryAcquire()) {
				failRun(claim, billingFor(claim.payload().authKind()), RunFailureKind.RETRYABLE_TRANSIENT, "Execution queue busy");
				continue;
			}
			try {
				workers.execute(() -> executeClaim(claim));
			} catch (RuntimeException ex) {
				slots.release();
				failRun(claim, billingFor(claim.payload().authKind()), RunFailureKind.RETRYABLE_TRANSIENT, "Could not start execution worker");
			}
		}
	}

	private static BillingModel billingFor(ConnectionAuthKind authKind) {
		return switch (authKind) {
			case CLOUD_SIWC_OAUTH -> BillingModel.SUBSCRIPTION_ALLOWANCE;
			case SERVER_API_KEY -> BillingModel.API_METERED;
			default -> BillingModel.LOCAL_BYO;
		};
	}

	@Override
	public void onRunCancelling(UUID companyId, UUID runId) {
		if (runId == null) return;
		var active = activeExecutions.get(runId);
		if (active == null) return;
		if (active.adapter != null) {
			active.adapter.cancel(runId);
			synchronized (active.cancelLock) {
				if (active.inAdapter) {
					active.workerThread.interrupt();
				}
			}
		}
	}

	@Scheduled(fixedDelayString = "${shiftwork.run.lease-renew-interval-ms:15000}")
	void renewActiveLeases() {
		if (activeExecutions.isEmpty()) return;
		var snapshot = new java.util.LinkedHashMap<UUID, UUID>();
		for (var entry : activeExecutions.entrySet()) {
			if (entry.getValue().claimId != null) {
				snapshot.put(entry.getKey(), entry.getValue().claimId);
			}
		}
		if (!snapshot.isEmpty()) {
			runs.renewServerRunLeases(snapshot, SERVER_LEASE_SECONDS);
		}
	}

	private void executeClaim(TaskRunRepository.ServerRunClaim claim) {
		var payload = claim.payload();
		BillingModel billing = billingFor(payload.authKind());
		var active = new ActiveExecution(claim.claimId(), Thread.currentThread(), null);
		activeExecutions.put(claim.runId(), active);
		try {
			WorkspaceRef workspaceRef = runs.prepareServerRunWorkspace(claim.companyId(), claim.runId());
			CliKind cliKind = CliKind.fromAuthKind(payload.authKind());
			if (cliKind != null) {
				executeLocalCli(claim, billing, cliKind, workspaceRef);
			} else if (payload.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
				|| payload.authKind() == ConnectionAuthKind.SERVER_API_KEY) {
				executeWithCloudAdapter(claim, billing, workspaceRef);
			} else {
				failRun(claim, billing, RunFailureKind.CAPABILITY_UNSUPPORTED, "Unsupported execution mode");
			}
		} catch (Exception ex) {
			synchronized (active.cancelLock) {
				active.inAdapter = false;
				Thread.interrupted();
			}
			if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
				cancelRun(claim, billing, "Stopped by owner.");
			} else {
				var normalized = errorNormalizer.normalize("server-run-executor", ex);
				LOG.warn("Server execution failed for run {} ({}): {}", claim.runId(), ex.getClass().getSimpleName(), normalized.shortSummary());
				failRun(claim, billing, normalized.failureKind(), normalized.shortSummary());
			}
		} finally {
			var removed = activeExecutions.remove(claim.runId());
			if (removed != null) {
				synchronized (removed.cancelLock) {
					removed.inAdapter = false;
					Thread.interrupted();
				}
			} else {
				Thread.interrupted();
			}
			slots.release();
		}
	}

	private void executeLocalCli(TaskRunRepository.ServerRunClaim claim, BillingModel billing, CliKind kind,
		WorkspaceRef workspaceRef) {
		if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
			cancelRun(claim, billing, "Stopped by owner.");
			return;
		}
		var payload = claim.payload();
		String engineId = runs.resolveEngineIdForAgent(claim.companyId(), payload.agentId(), payload.provider(), payload.acp());
		if (shouldUseAcpForServerRun(payload, engineId, payload.authKind(), true)) {
			var cred = new ProviderConnectionResolver.ResolvedCredential(
				claim.connectionId(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
				payload.provider(), payload.authKind(), ConnectionScope.USER_PERSONAL,
				billing, claim.ownerUserId(), null, payload.model(), null, null,
				RuntimeCapabilities.forMode(payload.provider(), payload.authKind()));
			executeWithAdapter(claim, billing, acpHostAdapter, cred, workspaceRef);
			return;
		}
		var seq = new AtomicInteger(1);
		var streamRedactor = redactor.newStreamRedactor();
		var lineAccumulator = new StringBuilder();
		Path workDir = workspaceRef == null ? null : Path.of(workspaceRef.rootPath());
		var outcome = localCli.executeRun(kind, claim.connectionId(), workDir, payload,
			() -> runs.isCancelRequested(claim.companyId(), claim.runId()),
			line -> publishSafeTokenChunk(claim.runId(), seq, streamRedactor, lineAccumulator, line));
		flushSafeTokenTail(claim.runId(), seq, streamRedactor, lineAccumulator);
		Thread.interrupted();
		RunStatus status = outcome.cancelled() ? RunStatus.CANCELLED
			: outcome.timedOut() ? RunStatus.TIMED_OUT
			: outcome.succeeded() ? RunStatus.SUCCEEDED : RunStatus.FAILED;
		runs.completeServerRun(claim.companyId(), claim.runId(), claim.taskId(), claim.claimId(), claim.payload().agentId(), billing,
			new TaskRunRepository.Result(status, outcome.failureKind(),
				outcome.succeeded() ? "Completed with " + kind.completionLabel() : null,
				outcome.outputText(), outcome.failureMessage(), null, null, null, null));
	}

	private void publishSafeTokenChunk(UUID runId, AtomicInteger seq, OutputRedactor.StreamRedactor streamRedactor,
		StringBuilder lineAccumulator, String chunk) {
		String safe = streamRedactor.process(chunk);
		if (!safe.isEmpty()) {
			lineAccumulator.append(safe);
			emitAccumulatedLines(runId, seq, lineAccumulator);
		}
	}

	private void flushSafeTokenTail(UUID runId, AtomicInteger seq, OutputRedactor.StreamRedactor streamRedactor,
		StringBuilder lineAccumulator) {
		String tail = streamRedactor.flush();
		if (!tail.isEmpty()) {
			lineAccumulator.append(tail);
		}
		emitAccumulatedLines(runId, seq, lineAccumulator);
		if (!lineAccumulator.isEmpty()) {
			recordTokenEvent(runId, seq, lineAccumulator + "\n");
			lineAccumulator.setLength(0);
		}
	}

	private void emitAccumulatedLines(UUID runId, AtomicInteger seq, StringBuilder lineAccumulator) {
		int nl;
		while ((nl = lineAccumulator.indexOf("\n")) >= 0) {
			String completeLine = lineAccumulator.substring(0, nl + 1);
			lineAccumulator.delete(0, nl + 1);
			recordTokenEvent(runId, seq, completeLine);
		}
	}

	private void recordTokenEvent(UUID runId, AtomicInteger seq, String line) {
		try {
			runs.saveServerEvents(runId, List.of(new TaskRunRepository.Event(
				seq.getAndIncrement(), "token", json.writeValueAsString(Map.of("text", line)), Instant.now())));
		} catch (RuntimeException ignored) {}
	}

	private void executeWithCloudAdapter(TaskRunRepository.ServerRunClaim claim, BillingModel billing,
		WorkspaceRef workspaceRef) {
		var payload = claim.payload();
		String engineId = runs.resolveEngineIdForAgent(claim.companyId(), payload.agentId(), payload.provider(), payload.acp());
		boolean useAcp = shouldUseAcpForServerRun(payload, engineId, payload.authKind(), false);
		AgentRuntimeAdapter adapter = useAcp
			? acpHostAdapter
			: adapterRegistry.resolve(payload.provider(), payload.authKind()).orElse(null);
		if (adapter == null) {
			failRun(claim, billing, RunFailureKind.CAPABILITY_UNSUPPORTED,
				"No model adapter registered for " + payload.provider() + " / " + payload.authKind());
			return;
		}
		String secret;
		try {
			secret = payload.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
				? oauth.resolveValidAccessToken(claim.connectionId())
				: connections.resolveServerApiKeySecret(claim.connectionId());
		} catch (ApiException ex) {
			failRun(claim, billing, RunFailureKind.AUTH_EXPIRED, ex.getMessage());
			return;
		}
		var cred = new ProviderConnectionResolver.ResolvedCredential(
			claim.connectionId(), ProviderConnectionResolver.ResolutionTier.RESPONSIBLE_USER_DEFAULT,
			payload.provider(), payload.authKind(), ConnectionScope.USER_PERSONAL,
			billing, claim.ownerUserId(), null, payload.model(), secret, null,
			RuntimeCapabilities.forMode(payload.provider(), payload.authKind()));
		executeWithAdapter(claim, billing, adapter, cred, workspaceRef);
	}

	private boolean shouldUseAcpForServerRun(RunnerProtocol.RunPayload payload, String engineId,
		ConnectionAuthKind authKind, boolean localDevCli) {
		if (acpHostAdapter == null) return false;
		if (acpHostAdapter.hasExplicitCommandOverride()) {
			return true;
		}
		if (!serverAcpEnabled) return false;
		if (localDevCli && localCli.getClass() != LocalCliCredentialStore.class) {
			return false;
		}
		if (authKind == ConnectionAuthKind.CLOUD_SIWC_OAUTH
			&& siwcResponsesUrl != null && !siwcResponsesUrl.startsWith("https://api.openai.com")) {
			return false;
		}
		return acpHostAdapter.hasConfiguredOrInstalledEngine(engineId);
	}

	private void executeWithAdapter(TaskRunRepository.ServerRunClaim claim, BillingModel billing,
		AgentRuntimeAdapter adapter, ProviderConnectionResolver.ResolvedCredential cred, WorkspaceRef workspaceRef) {
		var active = new ActiveExecution(claim.claimId(), Thread.currentThread(), adapter);
		activeExecutions.put(claim.runId(), active);
		if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
			cancelRun(claim, billing, "Stopped by owner.");
			return;
		}
		var payload = claim.payload();
		String engineId = runs.resolveEngineIdForAgent(claim.companyId(), payload.agentId(), payload.provider(), payload.acp());
		boolean allowWrite = payload.acp() != null
			? payload.acp().allowWorkspaceWrite()
			: runs.allowWorkspaceWriteForAgent(claim.companyId(), payload.agentId());
		Map<String, String> nonSecretContext = new LinkedHashMap<>();
		if (workspaceRef != null) {
			nonSecretContext.put("workspaceBranch", workspaceRef.branchName() == null ? "" : workspaceRef.branchName());
			nonSecretContext.put("workspaceBaseBranch", workspaceRef.baseBranch() == null ? "" : workspaceRef.baseBranch());
			nonSecretContext.put("workspaceBaseCommitSha", workspaceRef.baseCommitSha() == null ? "" : workspaceRef.baseCommitSha());
			if (workspaceRef.rootPath() != null) {
				nonSecretContext.put("workspaceRootPath", workspaceRef.rootPath());
				nonSecretContext.put("worktreePath", workspaceRef.rootPath());
			}
		}
		if (adapter == acpHostAdapter) {
			nonSecretContext.put("engineId", engineId);
			nonSecretContext.put("allowWorkspaceWrite", Boolean.toString(allowWrite));
			if (payload.authKind() != null && payload.authKind().isLocalCliSubscription()
				&& (authProperties.isLocalChatGptAvailable() || authProperties.isLocalCliAvailable())) {
				nonSecretContext.put("localDevCliAllowed", "true");
			}
			nonSecretContext.put("maxSpillInlineBytes", Integer.toString(RunSpillService.DEFAULT_INLINE_CAP_BYTES));
			nonSecretContext.put("runId", payload.runId().toString());
			nonSecretContext.put("companyId", payload.companyId().toString());
			if (payload.acp() != null && payload.acp().resumeSessionId() != null) {
				nonSecretContext.put("resumeSessionId", payload.acp().resumeSessionId());
			}
			String mcpToken = payload.acp() != null && payload.acp().mcpBridgeToken() != null
				? payload.acp().mcpBridgeToken()
				: mintServerMcpToken(payload);
			if (mcpToken != null && !mcpToken.isBlank()) {
				nonSecretContext.put("mcpBridgeUrl", publicApiUrl);
				nonSecretContext.put("mcpBridgeToken", mcpToken);
			}
			String resolvedScript = resolveMcpScriptPath();
			if (resolvedScript != null && mcpCommand != null && !mcpCommand.isBlank()) {
				nonSecretContext.put("mcpBridgeCommand", mcpCommand);
				nonSecretContext.put("mcpBridgeArgsJson", safeJsonArray(List.of(resolvedScript)));
			}
		}
		List<AgentRuntimeAdapter.ToolPermission> allowedTools = allowWrite
			? List.of(AgentRuntimeAdapter.ToolPermission.LOCAL_WORKSPACE_WRITE)
			: List.of();
		var request = new AgentRuntimeAdapter.RunRequest(
			payload.runId(), payload.companyId(), payload.agentId(), payload.taskId(), payload.taskKey(),
			payload.title(), payload.compiledInstructions(), payload.promptBody(), payload.model(),
			payload.thinkingEffort(), payload.webSearchEnabled(), payload.timeoutSec(), payload.graceSec(),
			false, allowedTools, Map.copyOf(nonSecretContext));
		var watcher = Thread.ofVirtual().name("run-cancel-watch").start(() -> {
			while (!Thread.currentThread().isInterrupted()) {
				if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
					onRunCancelling(claim.companyId(), claim.runId());
					break;
				}
				try {
					Thread.sleep(500);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		});
		try {
			AgentRuntimeAdapter.RunExecutionResult result;
			synchronized (active.cancelLock) {
				if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
					cancelRun(claim, billing, "Stopped by owner.");
					return;
				}
				active.inAdapter = true;
			}
			var tokenRedactor = redactor.newStreamRedactor();
			var tokenLines = new StringBuilder();
			var eventSeq = new AtomicInteger(1);
			AgentRuntimeAdapter.RunEventSink sink = event -> {
				synchronized (active.cancelLock) {
					active.inAdapter = false;
					Thread.interrupted();
				}
				try {
					if ("token".equals(event.eventType())) {
						String text = json.readTree(event.payloadJson()).path("text").asString("");
						publishSafeTokenChunk(claim.runId(), eventSeq, tokenRedactor, tokenLines, text);
					} else {
						int seqValue = Math.max(event.sequence(), eventSeq.getAndIncrement());
						eventSeq.accumulateAndGet(seqValue + 1, Math::max);
						runs.saveServerEvents(claim.runId(), List.of(new TaskRunRepository.Event(
							seqValue, event.eventType(), event.payloadJson(), event.occurredAt())));
					}
				} catch (RuntimeException ignored) {
				} finally {
					synchronized (active.cancelLock) {
						active.inAdapter = true;
					}
				}
			};
			try {
				if (adapter == acpHostAdapter) {
					if (verificationService != null && payload.taskId() != null) {
						try {
							verificationService.ensureFrozenContractForRun(claim.companyId(), claim.runId());
						} catch (RuntimeException ignored) {}
					}
					result = acpHostAdapter.execute(request, cred, sink, buildAcpHooks(claim, payload, engineId));
					if (result.terminalStatus() == RunStatus.SUCCEEDED
						&& evaluatorService != null && evaluatorService.isEnabled()
						&& workspaceRef != null && hasWebDeliverable(workspaceRef)) {
						String builderSessionId = runs.findRuntimeRun(claim.companyId(), claim.runId())
							.map(TaskRun::acpSessionId).orElse(null);
						var evalOutcome = evaluatorService.evaluateWithBoundedRetries(
							claim.companyId(),
							claim.runId(),
							payload.agentId(),
							payload.taskId(),
							payload.taskKey(),
							payload.title(),
							payload.model(),
							engineId,
							cred,
							workspaceRef,
							nonSecretContext,
							builderSessionId,
							result,
							sink,
							() -> runs.isCancelRequested(claim.companyId(), claim.runId()),
							(failedRound, evalRound) -> {
								String revisionPrompt = payload.promptBody()
									+ "\n\n[Independent Evaluator Round " + failedRound + " FAILED]\n"
									+ "Summary: " + evalRound.summary() + "\n"
									+ "Findings: " + json.writeValueAsString(evalRound.findings()) + "\n"
									+ "Fix every listed defect cleanly and re-run verify_web_preview.";
								var revRequest = new AgentRuntimeAdapter.RunRequest(
									request.runId(), request.companyId(), request.agentId(), request.taskId(),
									request.taskKey(), request.title(), request.compiledInstructions(),
									revisionPrompt, request.model(), request.thinkingEffort(),
									request.webSearchEnabled(), request.timeoutSec(), request.graceSec(),
									false, request.allowedTools(), request.nonSecretContext());
								return acpHostAdapter.execute(revRequest, cred, sink, buildAcpHooks(claim, payload, engineId));
							}
						);
						result = evalOutcome.latestBuilderResult();
					}
				} else {
					result = adapter.execute(request, cred, sink);
				}
			} finally {
				synchronized (active.cancelLock) {
					active.inAdapter = false;
					Thread.interrupted();
				}
			}
			flushSafeTokenTail(claim.runId(), eventSeq, tokenRedactor, tokenLines);
			var usage = result.usage();
			runs.completeServerRun(claim.companyId(), claim.runId(), claim.taskId(), claim.claimId(), payload.agentId(), billing,
				new TaskRunRepository.Result(result.terminalStatus(), result.failureKind(), result.summary(),
					result.outputText(), result.failureMessage(), result.retryAfterSec(),
					usage == null ? null : usage.inputTokens(),
					usage == null ? null : usage.cachedInputTokens(),
					usage == null ? null : usage.outputTokens()));
		} finally {
			watcher.interrupt();
			synchronized (active.cancelLock) {
				active.inAdapter = false;
				Thread.interrupted();
			}
		}
	}

	private void cancelRun(TaskRunRepository.ServerRunClaim claim, BillingModel billing, String message) {
		runs.completeServerRun(claim.companyId(), claim.runId(), claim.taskId(), claim.claimId(), claim.payload().agentId(), billing,
			new TaskRunRepository.Result(RunStatus.CANCELLED, RunFailureKind.CANCELLED, "Run cancelled",
				null, message, null, null, null, null));
	}

	private void failRun(TaskRunRepository.ServerRunClaim claim, BillingModel billing, RunFailureKind kind, String message) {
		runs.completeServerRun(claim.companyId(), claim.runId(), claim.taskId(), claim.claimId(), claim.payload().agentId(), billing,
			new TaskRunRepository.Result(RunStatus.FAILED, kind, null, null, message, null, null, null, null));
	}

	private AcpHostAdapter.ExecutionHooks buildAcpHooks(TaskRunRepository.ServerRunClaim claim,
		RunnerProtocol.RunPayload payload, String engineId) {
		AcpHostAdapter.SpillRecorder spillRecorder = runSpillService == null ? null
			: (companyId, runId, streamKind, content, stepId, toolName) -> {
				var summary = runSpillService.createSpill(companyId, runId, streamKind, content, stepId, toolName);
				return new AcpHostAdapter.SpillReference(
					summary.spillId(), summary.byteSize(), summary.lineCount(),
					summary.streamKind(), summary.previewText());
			};
		AcpHostAdapter.SessionRecorder sessionRecorder = (runId, recEngineId, sessionId) ->
			runs.recordServerAcpSession(runId, recEngineId, sessionId, RuntimePhase.THINKING);
		AcpHostAdapter.PermissionEscalationHandler escalationHandler = req -> {
			Object parsedPayload = req.rawParamsJson();
			try {
				parsedPayload = json.readTree(req.rawParamsJson());
			} catch (Exception ignored) {}
			var created = runs.requestServerApproval(
				claim.companyId(), claim.runId(), claim.taskId(), payload.agentId(),
				req.reason() == null || req.reason().isBlank() ? "Approval required for " + req.toolName() : req.reason(),
				parsedPayload, "MEDIUM", req.requestId());
			long deadlineMs = System.currentTimeMillis() + Math.max(60_000L, payload.timeoutSec() * 1000L);
			while (System.currentTimeMillis() < deadlineMs) {
				if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
					return new AcpHostAdapter.PermissionEscalationDecision(false, req.rejectOptionId(), created.id(), "Cancelled");
				}
				var current = runs.findServerApproval(claim.companyId(), claim.runId(), created.id());
				if (current.isPresent()) {
					var approval = current.get();
					if (approval.status() == ApprovalStatus.APPROVED) {
						runs.recordServerAcpSession(claim.runId(), engineId, null, RuntimePhase.RESUMING);
						String chosen = approval.acpSelectedOptionId() != null && !approval.acpSelectedOptionId().isBlank()
							? approval.acpSelectedOptionId()
							: req.allowOptionId();
						return new AcpHostAdapter.PermissionEscalationDecision(
							true, chosen, created.id(), "Approved by " + approval.decidedByLabel());
					}
					if (approval.status() == ApprovalStatus.REJECTED) {
						return new AcpHostAdapter.PermissionEscalationDecision(
							false, req.rejectOptionId(), created.id(), "Rejected by " + approval.decidedByLabel());
					}
				}
				try {
					Thread.sleep(250L);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					return new AcpHostAdapter.PermissionEscalationDecision(false, req.rejectOptionId(), created.id(), "Interrupted");
				}
			}
			return new AcpHostAdapter.PermissionEscalationDecision(false, req.rejectOptionId(), created.id(), "Approval timed out");
		};
		return new AcpHostAdapter.ExecutionHooks(null, spillRecorder, escalationHandler, sessionRecorder);
	}

	private String mintServerMcpToken(RunnerProtocol.RunPayload payload) {
		if (toolGrantService == null) return null;
		try {
			long ttlSec = Math.max(900L, (long) payload.timeoutSec() + payload.graceSec() + 600L);
			return toolGrantService.mintAgentRunToken(payload.runId(), payload.agentId(), ttlSec).orElse(null);
		} catch (RuntimeException ex) {
			return null;
		}
	}

	private static boolean hasWebDeliverable(WorkspaceRef workspaceRef) {
		if (workspaceRef == null || workspaceRef.rootPath() == null || workspaceRef.rootPath().isBlank()) {
			return false;
		}
		Path root = Path.of(workspaceRef.rootPath());
		return Files.isRegularFile(root.resolve("index.html"))
			|| Files.isRegularFile(root.resolve("dist/index.html"))
			|| Files.isRegularFile(root.resolve("public/index.html"));
	}

	private String resolveMcpScriptPath() {
		if (mcpScriptPath == null || mcpScriptPath.isBlank()) return null;
		Path p = Path.of(mcpScriptPath);
		if (Files.exists(p)) return p.toAbsolutePath().normalize().toString();
		Path alt = Path.of("runner/src/shiftwork-mcp.mjs");
		if (Files.exists(alt)) return alt.toAbsolutePath().normalize().toString();
		return mcpScriptPath;
	}

	private String safeJsonArray(List<String> values) {
		try {
			return json.writeValueAsString(values);
		} catch (Exception ex) {
			return "[]";
		}
	}

	@PreDestroy
	void stop() {
		workers.shutdownNow();
	}
}
