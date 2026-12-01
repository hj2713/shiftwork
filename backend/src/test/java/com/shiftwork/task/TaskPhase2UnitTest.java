package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.ChatService;
import com.shiftwork.chat.ChatStreamService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.TaskClarificationRepository;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskPhase2Models.ClarificationAnswer;
import com.shiftwork.domain.TaskPhase2Models.ClarificationQuestion;
import com.shiftwork.domain.TaskPhase2Models.TaskClarification;
import com.shiftwork.run.RunService;
import com.shiftwork.security.OutputRedactor;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskPhase2UnitTest {

	private final TaskWakeupPolicy policy = new TaskWakeupPolicy();

	@Test
	void wakeupPolicyEnforcesAllFourAntiLoopLayersAndHumanBypass() {
		UUID agentA = UUID.randomUUID();
		UUID agentB = UUID.randomUUID();
		UUID run1 = UUID.randomUUID();

		// Terminal task -> SUPPRESS
		var terminal = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.DONE, null, agentA, AgentStatus.ACTIVE,
			TaskActorType.USER, null, null, 0, Set.of(), 0, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.SUPPRESS, terminal.kind());
		assertEquals("TERMINAL_TASK", terminal.reasonCode());

		// Layer 1: Self-comment suppression
		var selfComment = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.IN_PROGRESS, null, agentA, AgentStatus.ACTIVE,
			TaskActorType.AGENT, agentA, null, 0, Set.of(), 0, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.SUPPRESS, selfComment.kind());
		assertEquals("SELF_COMMENT_SUPPRESSED", selfComment.reasonCode());

		// Layer 1: Same active run suppression
		var sameRun = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.IN_PROGRESS, run1, agentA, AgentStatus.ACTIVE,
			TaskActorType.AGENT, agentB, run1, 0, Set.of(), 0, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.SUPPRESS, sameRun.kind());
		assertEquals("SAME_ACTIVE_RUN_SUPPRESSED", sameRun.reasonCode());

		// Layer 3: 2-strike exponential backoff 2m -> 4m -> 8m -> 16m -> 30m max
		var strike1 = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.TODO, null, agentA, AgentStatus.ACTIVE,
			TaskActorType.AGENT, agentB, null, 0, Set.of(), 1, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.ALLOW, strike1.kind());

		long[] expectedMinutes = {2L, 4L, 8L, 16L, 30L, 30L};
		for (int i = 0; i < expectedMinutes.length; i++) {
			int streak = 2 + i;
			var throttled = policy.evaluate(new TaskWakeupPolicy.Input(
				TaskStatus.TODO, null, agentA, AgentStatus.ACTIVE,
				TaskActorType.AGENT, agentB, null, 0, Set.of(), streak, false));
			assertEquals(TaskWakeupPolicy.DecisionKind.THROTTLE, throttled.kind());
			assertEquals(Duration.ofMinutes(expectedMinutes[i]), throttled.backoff());
		}

		// Layer 4: Hop depth limit and cycle guard
		var hopLimit = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.TODO, null, agentA, AgentStatus.ACTIVE,
			TaskActorType.AGENT, agentB, null, TaskWakeupPolicy.MAX_HOP_DEPTH, Set.of(), 0, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.SUPPRESS, hopLimit.kind());
		assertEquals("DELEGATION_HOP_LIMIT_REACHED", hopLimit.reasonCode());

		var cycle = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.TODO, null, agentA, AgentStatus.ACTIVE,
			TaskActorType.AGENT, agentB, null, 1, Set.of(agentA), 0, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.SUPPRESS, cycle.kind());
		assertEquals("DELEGATION_CYCLE_GUARD", cycle.reasonCode());

		// Human / manual wake bypasses throttle and cycle guards and resets streak to 0
		var humanBypass = policy.evaluate(new TaskWakeupPolicy.Input(
			TaskStatus.TODO, null, agentA, AgentStatus.ACTIVE,
			TaskActorType.USER, null, null, 3, Set.of(agentA), 5, false));
		assertEquals(TaskWakeupPolicy.DecisionKind.ALLOW, humanBypass.kind());
		assertEquals(0, humanBypass.effectiveStreak());
	}

	@Test
	@SuppressWarnings("unchecked")
	void clarificationServiceEnforcesHumanOnlyAndNotCreatorResolverPolicies() {
		TaskClarificationRepository clarRepo = mock(TaskClarificationRepository.class);
		TaskService tasks = mock(TaskService.class);
		CompanyService companies = mock(CompanyService.class);
		AgentService agents = mock(AgentService.class);
		ChatService chat = mock(ChatService.class);
		ChatStreamService streams = mock(ChatStreamService.class);
		RunService runs = mock(RunService.class);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());
		ObjectProvider<TaskWakeupService> wakeupProvider = mock(ObjectProvider.class);

		TaskClarificationService service = new TaskClarificationService(
			clarRepo, tasks, companies, agents, chat, streams, runs, audit, wakeupProvider);

		UUID companyId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID clarIdHumanOnly = UUID.randomUUID();
		UUID clarIdNotCreator = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());

		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);
		when(tasks.get(user, companyId, taskId, false)).thenReturn(new Detail(
			new Summary(taskId, companyId, "SW-1", "Clarify auth", TaskStatus.BLOCKED, TaskPriority.MEDIUM,
				agentId, "Writer", null, null, Instant.now()),
			null, null, List.of(), null, null, null, "Owner", Instant.now(), null, null, null));
		when(agents.runtimeAgent(companyId, agentId)).thenReturn(new AgentProfile(
			agentId, companyId, ownerId, "Owner", null, null,
			AgentSettings.defaults("Writer", "Writer"), Instant.now(), Instant.now()));

		TaskClarification humanOnly = new TaskClarification(
			clarIdHumanOnly, companyId, taskId, null, TaskActorType.AGENT, null, agentId, null, "Writer",
			TaskClarificationAddresseeType.USER, ownerId, "Owner", null, null,
			TaskClarificationResolverPolicy.HUMAN_ONLY,
			new ClarificationQuestion("Deploy to prod?", List.of("Yes", "No"), true),
			TaskClarificationStatus.PENDING, null, null, null, null, null, null,
			null, null, null, null, null, Instant.now(), Instant.now());
		when(clarRepo.find(companyId, clarIdHumanOnly, true)).thenReturn(Optional.of(humanOnly));

		ApiException humanOnlyEx = assertThrows(ApiException.class, () -> service.answer(
			user, companyId, taskId, clarIdHumanOnly,
			new ClarificationAnswer("Yes", "Yes", Map.of()), agentId));
		assertEquals(HttpStatus.FORBIDDEN, humanOnlyEx.status());
		assertEquals("CLARIFICATION_HUMAN_ONLY", humanOnlyEx.code());

		TaskClarification notCreator = new TaskClarification(
			clarIdNotCreator, companyId, taskId, null, TaskActorType.USER, ownerId, null, null, "Owner",
			TaskClarificationAddresseeType.USER, ownerId, "Owner", null, null,
			TaskClarificationResolverPolicy.NOT_CREATOR,
			new ClarificationQuestion("Approve own change?", List.of(), true),
			TaskClarificationStatus.PENDING, null, null, null, null, null, null,
			null, null, null, null, null, Instant.now(), Instant.now());
		when(clarRepo.find(companyId, clarIdNotCreator, true)).thenReturn(Optional.of(notCreator));

		ApiException selfResolveEx = assertThrows(ApiException.class, () -> service.answer(
			user, companyId, taskId, clarIdNotCreator,
			new ClarificationAnswer("Approved", null, Map.of()), null));
		assertEquals(HttpStatus.FORBIDDEN, selfResolveEx.status());
		assertEquals("CLARIFICATION_SELF_RESOLVE_FORBIDDEN", selfResolveEx.code());
	}
}
