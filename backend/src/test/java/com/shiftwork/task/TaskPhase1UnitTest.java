package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.database.repository.TaskRepository.Changes;
import com.shiftwork.database.repository.TaskRepository.Detail;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.TaskParticipant;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskPhase1UnitTest {

	@Test
	void contractHashIsDeterministicAndSensitiveToSpecFieldsAndDocOrder() {
		UUID docA = UUID.randomUUID();
		UUID docB = UUID.randomUUID();

		String h1 = TaskContractHash.compute("  Build Auth  ", "Spec", "- [ ] Tests pass", List.of(docA, docB));
		String h2 = TaskContractHash.compute("Build Auth", "Spec", "- [ ] Tests pass", List.of(docA, docB));
		assertEquals(64, h1.length());
		assertEquals(h1, h2);

		assertNotEquals(h1, TaskContractHash.compute("Build Auth v2", "Spec", "- [ ] Tests pass", List.of(docA, docB)));
		assertNotEquals(h1, TaskContractHash.compute("Build Auth", "Spec v2", "- [ ] Tests pass", List.of(docA, docB)));
		assertNotEquals(h1, TaskContractHash.compute("Build Auth", "Spec", "- [ ] New item", List.of(docA, docB)));
		assertNotEquals(h1, TaskContractHash.compute("Build Auth", "Spec", "- [ ] Tests pass", List.of(docB, docA)));
		assertNotEquals(
			TaskContractHash.compute("T", null, null, List.of()),
			TaskContractHash.compute("T", "", null, List.of()));
	}

	@Test
	void taskServiceEnforcesMutualExclusionArchivedAgentMembershipAndOptimisticVersion() {
		TaskRepository repo = mock(TaskRepository.class);
		CompanyService companies = mock(CompanyService.class);
		AgentService agents = mock(AgentService.class);
		ConnectionService connections = mock(ConnectionService.class);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());
		TaskService service = new TaskService(repo, companies, agents, connections, audit);

		UUID companyId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID foreignUserId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		AuthenticatedUser user = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());

		when(companies.requireOwner(user, companyId)).thenReturn(ownerId);
		when(companies.isMember(companyId, ownerId)).thenReturn(true);
		when(companies.isMember(companyId, foreignUserId)).thenReturn(false);

		ApiException bothEx = assertThrows(ApiException.class, () -> service.create(user, companyId,
			new Changes("Title", null, TaskStatus.TODO, TaskPriority.MEDIUM, TaskAssigneeType.AGENT,
				ownerId, agentId, null, null, List.of(), null, List.of(), null)));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, bothEx.status());
		assertEquals("ASSIGNEE_MUTUAL_EXCLUSION", bothEx.code());

		AgentSettings def = AgentSettings.defaults("Archived", "Worker");
		AgentSettings archivedSettings = new AgentSettings(def.name(), def.jobTitle(), def.roleType(), def.description(),
			AgentStatus.ARCHIVED, def.characterVersion(), def.paletteId(), def.provider(), def.preferredAuthKind(),
			def.connectionOverrideId(), def.useResponsibleUserDefault(), def.runnerId(), def.modelId(),
			def.thinkingEffort(), def.timeoutSec(), def.graceSec(), def.permissions(), def.heartbeat());
		when(agents.get(user, companyId, agentId)).thenReturn(new AgentProfile(
			agentId, companyId, ownerId, "Owner", null, null,
			archivedSettings, Instant.now(), Instant.now()));
		ApiException archivedEx = assertThrows(ApiException.class, () -> service.create(user, companyId,
			new Changes("Title", null, TaskStatus.TODO, TaskPriority.MEDIUM, TaskAssigneeType.AGENT,
				null, agentId, null, null, List.of(), null, List.of(), null)));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, archivedEx.status());
		assertEquals("AGENT_ARCHIVED", archivedEx.code());

		ApiException foreignEx = assertThrows(ApiException.class, () -> service.create(user, companyId,
			new Changes("Title", null, TaskStatus.TODO, TaskPriority.MEDIUM, TaskAssigneeType.USER,
				foreignUserId, null, null, null, List.of(), null, List.of(), null)));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, foreignEx.status());
		assertEquals("USER_NOT_COMPANY_MEMBER", foreignEx.code());

		Summary sum = new Summary(taskId, companyId, "SW-1", "Old", TaskStatus.TODO, TaskPriority.MEDIUM,
			TaskActorType.USER, null, TaskAssigneeType.AGENT, null, null, agentId, "Archived",
			null, null, null, false, 1, false, 3, List.of(), 0, Instant.now());
		Detail existing = new Detail(sum, null, null, List.of(), null, null, null, "Owner",
			Instant.now(), null, null, null);
		when(repo.find(companyId, taskId, ownerId, true)).thenReturn(Optional.of(existing));

		var staleNode = JsonMapper.builder().build().createObjectNode();
		staleNode.put("title", "New title");
		staleNode.put("expectedVersion", 2);
		ApiException conflictEx = assertThrows(ApiException.class,
			() -> service.update(user, companyId, taskId, new TaskController.Patch(staleNode)));
		assertEquals(HttpStatus.CONFLICT, conflictEx.status());
		assertEquals("VERSION_CONFLICT", conflictEx.code());

		var sameAgentNode = JsonMapper.builder().build().createObjectNode();
		sameAgentNode.put("title", "Updated title");
		sameAgentNode.put("expectedVersion", 3);
		when(repo.update(eq(companyId), eq(taskId), eq(ownerId), any(), eq(existing))).thenReturn(existing);
		assertDoesNotThrow(() -> service.update(user, companyId, taskId, new TaskController.Patch(sameAgentNode)));

		ApiException colorEx = assertThrows(ApiException.class,
			() -> service.createLabel(user, companyId, "Bug", "red"));
		assertEquals(HttpStatus.BAD_REQUEST, colorEx.status());

		when(repo.findParticipant(companyId, taskId, TaskParticipantType.USER, ownerId, TaskParticipantRole.REVIEWER))
			.thenReturn(Optional.of(new TaskParticipant(UUID.randomUUID(), TaskParticipantType.USER, ownerId, null,
				"Owner", "owner@shiftwork.test", TaskParticipantRole.REVIEWER, null, null, null,
				TaskActorType.USER, "Owner", Instant.now())));
		ApiException dupPartEx = assertThrows(ApiException.class,
			() -> service.addParticipant(user, companyId, taskId, TaskParticipantType.USER, ownerId, null,
				TaskParticipantRole.REVIEWER));
		assertEquals(HttpStatus.CONFLICT, dupPartEx.status());
		assertEquals("PARTICIPANT_ALREADY_EXISTS", dupPartEx.code());
	}
}
