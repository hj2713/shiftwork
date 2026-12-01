package com.shiftwork.governance;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ApprovalRepository;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.CostBudgetRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ApprovalModels.*;
import com.shiftwork.domain.CostModels.*;
import com.shiftwork.run.RunLifecycleListener;
import com.shiftwork.security.OutputRedactor;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CostBudgetAndApprovalTest {

	@Test
	void enforcesNullCostUnlessApiMeteredAndTriggersBudgetCircuitBreaker() {
		assertNull(MeteredCostCalculator.estimateUsd(BillingModel.SUBSCRIPTION_ALLOWANCE, ProviderKind.OPENAI, "gpt-5-codex", 1000L, 100L, 500L));
		assertNull(MeteredCostCalculator.estimateUsd(BillingModel.LOCAL_BYO, ProviderKind.ANTHROPIC, "claude-sonnet-4-5", 1000L, null, 500L));
		assertNull(MeteredCostCalculator.estimateUsd(BillingModel.MANUAL_UNKNOWN, ProviderKind.MANUAL, null, 1000L, null, 500L));
		assertThrows(IllegalArgumentException.class, () ->
			new UsageRecord(UUID.randomUUID(), 1, "k", BillingModel.LOCAL_BYO, ProviderKind.OPENAI, "gpt-5", 10L, null, 10L, new BigDecimal("0.01")));

		BigDecimal metered = MeteredCostCalculator.estimateUsd(
			BillingModel.API_METERED, ProviderKind.OPENAI, "gpt-4.1-mini", 1_000_000L, 0L, 1_000_000L);
		assertNotNull(metered);
		assertEquals(new BigDecimal("2.000000"), metered);

		CostBudgetRepository repo = mock(CostBudgetRepository.class);
		CompanyService companies = mock(CompanyService.class);
		AgentService agents = mock(AgentService.class);
		AuditRepository auditRepo = mock(AuditRepository.class);
		AuditService audit = new AuditService(auditRepo, new OutputRedactor());
		CostBudgetService service = new CostBudgetService(repo, companies, agents, audit);

		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);

		assertThrows(ApiException.class, () -> service.upsertAgentBudget(user, companyId, agentId, new BigDecimal("10.00"), 90, 80));

		when(repo.evaluateBudget(eq(companyId), eq(agentId), any()))
			.thenReturn(new CostBudgetRepository.BudgetCheckResult(true, true, true, new BigDecimal("12.00"), new BigDecimal("10.00")));
		when(repo.autoPauseAgentForBudget(companyId, agentId)).thenReturn(true);

		ApiException blocked = assertThrows(ApiException.class, () -> service.assertWithinBudget(companyId, agentId));
		assertEquals(HttpStatus.CONFLICT, blocked.status());
		assertEquals("BUDGET_EXCEEDED", blocked.code());

		service.checkCircuitBreaker(companyId, agentId, BillingModel.API_METERED);
		verify(repo).autoPauseAgentForBudget(companyId, agentId);
	}

	@Test
	void approvalDecisionResumesOrCancelsRunAndRejectsDuplicateDecision() {
		ApprovalRepository repo = mock(ApprovalRepository.class);
		CompanyService companies = mock(CompanyService.class);
		AgentService agents = mock(AgentService.class);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());
		AtomicReference<RunStatus> cancelledNotification = new AtomicReference<>();

		@SuppressWarnings("unchecked")
		ObjectProvider<List<RunLifecycleListener>> listeners = mock(ObjectProvider.class);
		when(listeners.getIfAvailable()).thenReturn(List.of(new RunLifecycleListener() {
			@Override
			public void onRunCompleted(UUID companyId, UUID runId, RunStatus status, String outputText,
				String failureMessage, Long inputTokens, Long outputTokens) {
				cancelledNotification.set(status);
			}
		}));

		ApprovalService service = new ApprovalService(repo, companies, agents, audit, JsonMapper.builder().build(), listeners);

		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID approvalId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwnerOrCurrentUserId(user, companyId)).thenReturn(ownerId);

		when(repo.decide(approvalId, ownerId, ApprovalDecision.REJECTED, "No external send"))
			.thenReturn(Optional.of(new ApprovalRepository.DecisionOutcome(
				approvalId, companyId, agentId, null, runId, ApprovalActionKind.EXTERNAL_SEND,
				ApprovalDecision.REJECTED, false, true)));

		var outcome = service.decide(user, companyId, approvalId, ApprovalDecision.REJECTED, "No external send");
		assertTrue(outcome.runCancelled());
		assertEquals(RunStatus.CANCELLED, cancelledNotification.get());

		when(repo.decide(approvalId, ownerId, ApprovalDecision.APPROVED, null))
			.thenThrow(new IllegalStateException("APPROVAL_ALREADY_DECIDED"));
		ApiException dupEx = assertThrows(ApiException.class,
			() -> service.decide(user, companyId, approvalId, ApprovalDecision.APPROVED, null));
		assertEquals(HttpStatus.CONFLICT, dupEx.status());
		assertEquals("APPROVAL_ALREADY_DECIDED", dupEx.code());
	}
}
