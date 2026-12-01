package com.shiftwork.run;

import com.shiftwork.adapter.core.AdapterRegistry;
import com.shiftwork.adapter.core.AgentRuntimeAdapter;
import com.shiftwork.agent.AgentService;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.audit.errors.ServiceErrorNormalizer;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ChatGptAuthProperties;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.connection.LocalCliCredentialStore;
import com.shiftwork.connection.OpenAiSiwcOAuthService;
import com.shiftwork.connection.ProviderConnectionResolverService;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ServerRunLeaseRecoveryTest {

	@Test
	void ignoresStaleServerCompletionWhenClaimIdentityNoLongerMatches() {
		TaskRunRepository repo = mock(TaskRunRepository.class);
		AuditRepository auditRepo = mock(AuditRepository.class);
		AuditService audit = new AuditService(auditRepo, new OutputRedactor());
		AtomicReference<RunStatus> listenerStatus = new AtomicReference<>();

		@SuppressWarnings("unchecked")
		ObjectProvider<List<RunLifecycleListener>> listeners = mock(ObjectProvider.class);
		when(listeners.getIfAvailable()).thenReturn(List.of(new RunLifecycleListener() {
			@Override
			public void onRunCompleted(UUID companyId, UUID runId, RunStatus status, String outputText,
				String failureMessage, Long inputTokens, Long outputTokens) {
				listenerStatus.set(status);
			}
		}));

		RunService runs = new RunService(repo, mock(AgentService.class), mock(CompanyService.class),
			mock(ConnectionService.class), mock(ProviderConnectionResolverService.class), audit,
			new OutputRedactor(), JsonMapper.builder().build(), listeners);

		UUID companyId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID staleClaimId = UUID.randomUUID();

		when(repo.completeServerRunIfClaimed(eq(runId), eq(companyId), eq(taskId), eq(staleClaimId),
			eq(BillingModel.API_METERED), any())).thenReturn(Optional.empty());

		boolean applied = runs.completeServerRun(companyId, runId, taskId, staleClaimId, agentId,
			BillingModel.API_METERED, new TaskRunRepository.Result(RunStatus.SUCCEEDED, null, "Done",
				"Output", null, null, 10L, null, 5L));

		assertFalse(applied);
		assertNull(listenerStatus.get());
		verifyNoInteractions(auditRepo);
	}

	@Test
	void reapsExpiredServerRunsAndNotifiesLifecycleListeners() {
		TaskRunRepository repo = mock(TaskRunRepository.class);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());
		AtomicReference<RunStatus> completedStatus = new AtomicReference<>();
		AtomicReference<String> completedFailure = new AtomicReference<>();

		@SuppressWarnings("unchecked")
		ObjectProvider<List<RunLifecycleListener>> listeners = mock(ObjectProvider.class);
		when(listeners.getIfAvailable()).thenReturn(List.of(new RunLifecycleListener() {
			@Override
			public void onRunCompleted(UUID companyId, UUID runId, RunStatus status, String outputText,
				String failureMessage, Long inputTokens, Long outputTokens) {
				completedStatus.set(status);
				completedFailure.set(failureMessage);
			}
		}));

		RunService runs = new RunService(repo, mock(AgentService.class), mock(CompanyService.class),
			mock(ConnectionService.class), mock(ProviderConnectionResolverService.class), audit,
			new OutputRedactor(), JsonMapper.builder().build(), listeners);

		UUID runId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		when(repo.reapExpiredServerRuns(50)).thenReturn(List.of(
			new TaskRunRepository.ReapedServerRun(runId, companyId, agentId, taskId, "Server execution lease expired")));

		runs.reapExpiredServerRuns();

		assertEquals(RunStatus.TIMED_OUT, completedStatus.get());
		assertEquals("Server execution lease expired", completedFailure.get());
	}

	@Test
	void serverRunExecutorPassesClaimIdentityWhenCompleting() {
		RunService runs = mock(RunService.class);
		ConnectionService connections = mock(ConnectionService.class);
		LocalCliCredentialStore localCli = mock(LocalCliCredentialStore.class);
		OpenAiSiwcOAuthService oauth = mock(OpenAiSiwcOAuthService.class);
		ChatGptAuthProperties props = mock(ChatGptAuthProperties.class);
		AdapterRegistry registry = mock(AdapterRegistry.class);
		AgentRuntimeAdapter adapter = mock(AgentRuntimeAdapter.class);
		ServiceErrorNormalizer normalizer = new ServiceErrorNormalizer(List.of(), new OutputRedactor(), JsonMapper.builder().build());

		UUID runId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		UUID connectionId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID claimId = UUID.randomUUID();

		var payload = new RunnerProtocol.RunPayload(runId, companyId, agentId, taskId, "SW-1",
			"Task", "Instructions", "Prompt", ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY,
			"gpt-4.1-mini", ThinkingEffort.AUTO, false, 60, 10);
		var claim = new TaskRunRepository.ServerRunClaim(runId, companyId, taskId, connectionId, ownerId, payload, claimId);

		when(props.isLocalChatGptAvailable()).thenReturn(false);
		when(props.isLocalCliAvailable()).thenReturn(false);
		when(props.isCloudSiwcConfigured()).thenReturn(false);
		when(connections.isServerApiKeyAvailable()).thenReturn(true);
		when(runs.claimServerRuns(anyInt(), eq(false), eq(false), eq(true))).thenReturn(List.of(claim));
		when(registry.resolve(ProviderKind.OPENAI, ConnectionAuthKind.SERVER_API_KEY)).thenReturn(Optional.of(adapter));
		when(connections.resolveServerApiKeySecret(connectionId)).thenReturn("sk-test-secret-value-12345");
		when(runs.isCancelRequested(companyId, runId)).thenReturn(false);
		when(adapter.execute(any(), any(), any())).thenReturn(new AgentRuntimeAdapter.RunExecutionResult(
			RunStatus.SUCCEEDED, null, "Done", "Result text", null, null,
			new UsageRecord(runId, 1, runId + ":1", BillingModel.API_METERED, ProviderKind.OPENAI,
				"gpt-4.1-mini", 10L, null, 5L, null)));

		ServerRunExecutor executor = new ServerRunExecutor(runs, connections, localCli, oauth, props,
			registry, normalizer, new OutputRedactor(), JsonMapper.builder().build());
		try {
			executor.dispatchAvailable();
			verify(runs, Mockito.timeout(3000)).completeServerRun(
				eq(companyId), eq(runId), eq(taskId), eq(claimId), eq(agentId), eq(BillingModel.API_METERED), any());
		} finally {
			executor.stop();
		}
	}
}
