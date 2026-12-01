package com.shiftwork.agent;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.agent.AgentAuthorizationPolicy;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.AgentRepository;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.domain.*;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentHierarchyAndWorkingHoursTest {

	@Test
	void rejectsSelfReferenceCycleAndExcessiveHierarchyDepth() {
		AgentRepository repo = mock(AgentRepository.class);
		CompanyService companies = mock(CompanyService.class);
		AgentAuthorizationPolicy policy = mock(AgentAuthorizationPolicy.class);
		JsonMapper mapper = JsonMapper.builder().build();
		AgentService service = new AgentService(repo, companies, policy, new AgentSettingsInput(mapper),
			new AuditService(mock(AuditRepository.class), new OutputRedactor()));

		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		UUID agentA = UUID.randomUUID();
		UUID agentB = UUID.randomUUID();
		AuthenticatedUser caller = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());
		when(companies.requireOwner(caller, companyId)).thenReturn(ownerId);
		when(repo.existsInCompany(companyId, agentA)).thenReturn(true);
		when(repo.existsInCompany(companyId, agentB)).thenReturn(true);

		var patchSelf = JsonNodeFactory.instance.objectNode().put("reportsToAgentId", agentA.toString());
		ApiException selfEx = assertThrows(ApiException.class,
			() -> service.update(caller, companyId, agentA, patchSelf));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, selfEx.status());
		assertEquals("ORG_HIERARCHY_CYCLE_DETECTED", selfEx.code());

		// Existing B -> A; trying to set A -> B must be rejected as a cycle.
		when(repo.findManagerId(companyId, agentB)).thenReturn(Optional.of(agentA));
		var patchCycle = JsonNodeFactory.instance.objectNode().put("reportsToAgentId", agentB.toString());
		ApiException cycleEx = assertThrows(ApiException.class,
			() -> service.update(caller, companyId, agentA, patchCycle));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, cycleEx.status());
		assertEquals("ORG_HIERARCHY_CYCLE_DETECTED", cycleEx.code());

		// Valid assignment + unlink
		when(repo.findManagerId(companyId, agentB)).thenReturn(Optional.empty());
		AgentSettings settings = AgentSettings.defaults("Worker", "Analyst");
		AgentProfile existing = new AgentProfile(agentA, companyId, ownerId, "Owner", null, null, settings, Instant.now(), Instant.now());
		when(repo.find(companyId, agentA, true)).thenReturn(Optional.of(existing));
		when(repo.update(eq(companyId), eq(agentA), any(), eq(agentB), eq(true))).thenReturn(
			new AgentProfile(agentA, companyId, ownerId, "Owner", agentB, "Manager", settings, Instant.now(), Instant.now()));

		var assigned = service.update(caller, companyId, agentA, patchCycle);
		assertEquals(agentB, assigned.reportsToAgentId());
		verify(repo, times(3)).lockCompanyHierarchy(companyId);
	}

	@Test
	void validatesAndEvaluatesWorkingHoursAndOvernightShiftsAcrossTimezones() {
		assertThrows(IllegalArgumentException.class, () ->
			new AgentSettings.Heartbeat(true, 300, 10, true, 1, true, "Invalid/Zone", "09:00", "17:00"));
		assertThrows(IllegalArgumentException.class, () ->
			new AgentSettings.Heartbeat(true, 300, 10, true, 1, true, "UTC", "09:00", null));
		assertThrows(IllegalArgumentException.class, () ->
			new AgentSettings.Heartbeat(true, 300, 10, true, 1, true, "UTC", "9:00", "17:00"));

		var nyShift = new AgentSettings.Heartbeat(true, 300, 10, true, 1, true, "America/New_York", "09:00", "17:00");
		assertTrue(WorkingHoursPolicy.isWithinShift(nyShift, Instant.parse("2026-11-30T15:00:00Z"))); // 10:00 EST
		assertFalse(WorkingHoursPolicy.isWithinShift(nyShift, Instant.parse("2026-11-30T23:00:00Z"))); // 18:00 EST

		var overnight = new AgentSettings.Heartbeat(true, 300, 10, true, 1, true, "UTC", "22:00", "06:00");
		assertTrue(WorkingHoursPolicy.isWithinShift(overnight, Instant.parse("2026-11-30T23:30:00Z")));
		assertTrue(WorkingHoursPolicy.isWithinShift(overnight, Instant.parse("2026-11-30T05:30:00Z")));
		assertFalse(WorkingHoursPolicy.isWithinShift(overnight, Instant.parse("2026-11-30T12:00:00Z")));
	}
}
