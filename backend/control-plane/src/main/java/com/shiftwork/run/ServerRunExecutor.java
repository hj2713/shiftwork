package com.shiftwork.run;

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
import com.shiftwork.security.OutputRedactor;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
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
import org.springframework.beans.factory.annotation.Autowired;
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
	private final Semaphore slots = new Semaphore(MAX_CONCURRENT);
	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
	private final ConcurrentHashMap<UUID, ActiveExecution> activeExecutions = new ConcurrentHashMap<>();

	@Autowired
	ServerRunExecutor(RunService runs, ConnectionService connections, LocalCliCredentialStore localCli,
		OpenAiSiwcOAuthService oauth, ChatGptAuthProperties authProperties, AdapterRegistry adapterRegistry,
		ServiceErrorNormalizer errorNormalizer, OutputRedactor redactor, JsonMapper json) {
		this.runs = runs;
		this.connections = connections;
		this.localCli = localCli;
		this.oauth = oauth;
		this.authProperties = authProperties;
		this.adapterRegistry = adapterRegistry;
		this.errorNormalizer = errorNormalizer;
		this.redactor = redactor;
		this.json = json;
	}

	void dispatchAvailable() {
		boolean local = authProperties.isLocalChatGptAvailable() || authProperties.isLocalCliAvailable();
		boolean cloud = authProperties.isCloudSiwcConfigured();
		boolean apiKey = connections.isServerApiKeyAvailable();
		if (!local && !cloud && !apiKey) return;
		int available = slots.availablePermits();
		if (available <= 0) return;
		var claimed = runs.claimServerRuns(Math.min(available, 8), local, cloud, apiKey);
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
			CliKind cliKind = CliKind.fromAuthKind(payload.authKind());
			if (cliKind != null) {
				executeLocalCli(claim, billing, cliKind);
			} else if (payload.authKind() == ConnectionAuthKind.CLOUD_SIWC_OAUTH
				|| payload.authKind() == ConnectionAuthKind.SERVER_API_KEY) {
				executeWithCloudAdapter(claim, billing);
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

	private void executeLocalCli(TaskRunRepository.ServerRunClaim claim, BillingModel billing, CliKind kind) {
		if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
			cancelRun(claim, billing, "Stopped by owner.");
			return;
		}
		var payload = claim.payload();
		var seq = new AtomicInteger(1);
		var streamRedactor = redactor.newStreamRedactor();
		var lineAccumulator = new StringBuilder();
		var outcome = localCli.executeRun(kind, claim.connectionId(), payload,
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

	private void executeWithCloudAdapter(TaskRunRepository.ServerRunClaim claim, BillingModel billing) {
		var payload = claim.payload();
		AgentRuntimeAdapter adapter = adapterRegistry.resolve(payload.provider(), payload.authKind()).orElse(null);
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
		executeWithAdapter(claim, billing, adapter, cred);
	}

	private void executeWithAdapter(TaskRunRepository.ServerRunClaim claim, BillingModel billing,
		AgentRuntimeAdapter adapter, ProviderConnectionResolver.ResolvedCredential cred) {
		var active = new ActiveExecution(claim.claimId(), Thread.currentThread(), adapter);
		activeExecutions.put(claim.runId(), active);
		if (runs.isCancelRequested(claim.companyId(), claim.runId())) {
			cancelRun(claim, billing, "Stopped by owner.");
			return;
		}
		var payload = claim.payload();
		var request = new AgentRuntimeAdapter.RunRequest(
			payload.runId(), payload.companyId(), payload.agentId(), payload.taskId(), payload.taskKey(),
			payload.title(), payload.compiledInstructions(), payload.promptBody(), payload.model(),
			payload.thinkingEffort(), payload.webSearchEnabled(), payload.timeoutSec(), payload.graceSec(),
			false, List.of(), Map.of());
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
			try {
				result = adapter.execute(request, cred, event -> {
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
				});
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

	@PreDestroy
	void stop() {
		workers.shutdownNow();
	}
}
