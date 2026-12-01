package com.shiftwork.run;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.connection.ProviderConnectionResolverService;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ProviderConnectionResolver.ConnectionSummary;
import com.shiftwork.domain.ProviderConnectionResolver.ResolutionContext;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RunAcceptanceAndBoundaryTest {

	@Test
	void archivedAgentIsExplicitlyRejectedForTaskAndChatStartsAndSkippedByScheduler() {
		TaskRunRepository repo = mock(TaskRunRepository.class);
		AgentService agents = mock(AgentService.class);
		CompanyService companies = mock(CompanyService.class);
		ConnectionService connections = mock(ConnectionService.class);
		ProviderConnectionResolverService resolver = new ProviderConnectionResolverService(connections);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());

		RunService runs = new RunService(repo, agents, companies, connections, resolver, audit,
			new OutputRedactor(), JsonMapper.builder().build());

		UUID companyId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);
		when(repo.lockTask(companyId, taskId)).thenReturn(Optional.of(new TaskRunRepository.TaskInput(
			taskId, agentId, null, null, "SW-9", "Task", "Body", "", Instant.now().minusSeconds(60), TaskStatus.TODO)));
		when(repo.lockAgent(companyId, agentId)).thenReturn(AgentStatus.ARCHIVED);

		ApiException startEx = assertThrows(ApiException.class,
			() -> runs.start(user, companyId, taskId, new RunController.Start(null, null, false)));
		assertEquals(HttpStatus.CONFLICT, startEx.status());
		assertEquals("AGENT_NOT_ACTIVE", startEx.code());

		ApiException chatEx = assertThrows(ApiException.class,
			() -> runs.createChatRun(companyId, agentId, ownerId, UUID.randomUUID(), UUID.randomUUID(),
				null, null, 0, RunTrigger.CHAT, "Chat", "", "Hello"));
		assertEquals(HttpStatus.CONFLICT, chatEx.status());
		assertEquals("AGENT_NOT_ACTIVE", chatEx.code());

		runs.schedule(new TaskRunRepository.ScheduledTask(companyId, taskId));
		verify(repo, never()).insert(any());
	}

	@Test
	void enforcesTwoUserPersonalSubscriptionIsolationAnd429CooldownRelease() {
		ConnectionService connections = mock(ConnectionService.class);
		ProviderConnectionResolverService resolver = new ProviderConnectionResolverService(connections);

		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID userA = UUID.randomUUID();
		UUID userB = UUID.randomUUID();
		UUID userADefaultId = UUID.randomUUID();
		UUID userAOverrideId = UUID.randomUUID();

		var userADefault = new ConnectionSummary(userADefaultId, null, userA, "User A", "User A ChatGPT",
			ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionScope.USER_PERSONAL,
			ConnectionHealth.HEALTHY, "1111", null, null, null, null, Instant.now(), null, null,
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH),
			Instant.now(), Instant.now());

		when(connections.isCloudSiwcAvailable()).thenReturn(true);
		when(connections.eligible(userB, companyId, userAOverrideId)).thenReturn(Optional.empty());
		when(connections.defaultFor(userB, null)).thenReturn(Optional.empty());
		when(connections.defaultFor(userB, companyId)).thenReturn(Optional.empty());
		when(connections.defaultFor(userA, null)).thenReturn(Optional.of(userADefault));

		var userBResolution = resolver.inspect(new ResolutionContext(
			companyId, agentId, userB, null, userAOverrideId, null, ProviderKind.OPENAI, false));
		assertNull(userBResolution.resolvedConnection());
		assertTrue(userBResolution.trace().stream().anyMatch(step ->
			step.tier() == ProviderConnectionResolver.ResolutionTier.AGENT_OVERRIDE
				&& "USER_BOUNDARY_BLOCKED".equals(step.reason())));

		// When rate limit reset timestamp is in the future, connection is blocked; once elapsed, it releases.
		var futureLimited = new ConnectionSummary(userADefaultId, null, userA, "User A", "User A ChatGPT",
			ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionScope.USER_PERSONAL,
			ConnectionHealth.RATE_LIMITED, "1111", null, null, null, Instant.now().plusSeconds(120),
			Instant.now(), RunFailureKind.RATE_LIMITED_WINDOW, "Rate limited",
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH),
			Instant.now(), Instant.now());
		when(connections.defaultFor(userA, null)).thenReturn(Optional.of(futureLimited));
		var blockedRes = resolver.inspect(new ResolutionContext(
			companyId, agentId, userA, null, null, null, ProviderKind.OPENAI, false));
		assertNull(blockedRes.resolvedConnection());
		assertEquals("RATE_LIMITED", blockedRes.blockedReason());

		var expiredLimited = new ConnectionSummary(userADefaultId, null, userA, "User A", "User A ChatGPT",
			ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH, ConnectionScope.USER_PERSONAL,
			ConnectionHealth.RATE_LIMITED, "1111", null, null, null, Instant.now().minusSeconds(5),
			Instant.now(), RunFailureKind.RATE_LIMITED_WINDOW, "Cooldown elapsed",
			RuntimeCapabilities.forMode(ProviderKind.OPENAI, ConnectionAuthKind.CLOUD_SIWC_OAUTH),
			Instant.now(), Instant.now());
		when(connections.defaultFor(userA, null)).thenReturn(Optional.of(expiredLimited));
		var releasedRes = resolver.inspect(new ResolutionContext(
			companyId, agentId, userA, null, null, null, ProviderKind.OPENAI, false));
		assertNotNull(releasedRes.resolvedConnection());
		assertEquals(userADefaultId, releasedRes.resolvedConnection().id());
	}
}
