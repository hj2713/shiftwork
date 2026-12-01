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
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RunTaskContractUnitTest {

	@Test
	void runServiceRejectsHumanAssignedTasksAndPinsContractVersion() {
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
		UUID taskId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);

		when(repo.lockTask(companyId, taskId)).thenReturn(Optional.of(new TaskRunRepository.TaskInput(
			taskId, null, null, null, "SW-1", "Human task", "Do manually", "",
			null, TaskStatus.TODO, TaskAssigneeType.USER, 2, "- [ ] Sign off")));

		ApiException humanEx = assertThrows(ApiException.class,
			() -> runs.handoff(user, companyId, taskId, null, new RunController.Handoff(
				RunController.HandoffAction.GENERATE_PACKET, null, null, null, null)));
		assertEquals(HttpStatus.CONFLICT, humanEx.status());
		assertEquals("TASK_ASSIGNED_TO_HUMAN", humanEx.code());

		when(repo.lockTask(companyId, taskId)).thenReturn(Optional.of(new TaskRunRepository.TaskInput(
			taskId, agentId, null, null, "SW-1", "Agent task", "Build it", "",
			null, TaskStatus.TODO, TaskAssigneeType.AGENT, 2, "- [ ] Tests pass")));
		when(repo.lockAgent(companyId, agentId)).thenReturn(AgentStatus.ACTIVE);
		AgentProfile profile = new AgentProfile(agentId, companyId, ownerId, "Owner", null, null,
			AgentSettings.defaults("Writer", "Writer"), Instant.now(), Instant.now());
		when(agents.runtimeAgent(companyId, agentId)).thenReturn(profile);
		when(repo.insert(any())).thenAnswer(inv -> {
			TaskRunRepository.Start start = inv.getArgument(0);
			assertEquals(2, start.taskContractVersion());
			assertNotNull(start.manualPacket());
			assertTrue(start.manualPacket().packetMarkdown().contains("Acceptance criteria"));
			assertEquals(List.of("Tests pass"), start.manualPacket().acceptanceChecklist());
			return new TaskRun(start.id(), start.id().toString().substring(0, 8), companyId, taskId, "SW-1",
				agentId, "Writer", RunTrigger.ON_DEMAND, RunStatus.AWAITING_MANUAL, false, null, null,
				null, null, null, null, null, null, start.manualPacket(), null, null, Instant.now(),
				null, ConnectionAuthKind.MANUAL_HANDOFF, start.taskContractVersion());
		});

		TaskRun created = runs.handoff(user, companyId, taskId, null, new RunController.Handoff(
			RunController.HandoffAction.GENERATE_PACKET, null, null, null, null));
		assertEquals(2, created.taskContractVersion());
	}
}
