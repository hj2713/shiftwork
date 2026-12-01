package com.shiftwork.company;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.auth.CurrentUserService;
import com.shiftwork.connection.ConnectionService;
import com.shiftwork.connection.ProviderConnectionResolverService;
import com.shiftwork.database.repository.AuditRepository;
import com.shiftwork.database.repository.CompanyRepository;
import com.shiftwork.database.repository.CompanyRepository.EmergencyPauseState;
import com.shiftwork.database.repository.TaskRunRepository;
import com.shiftwork.domain.*;
import com.shiftwork.run.RunService;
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

class CompanyGovernanceAndHierarchyTest {

	@Test
	void enforcesEmergencyKillSwitchAndBlocksNewStartsWhilePaused() {
		CompanyRepository companyRepo = mock(CompanyRepository.class);
		TaskRunRepository runRepo = mock(TaskRunRepository.class);
		AuditService audit = new AuditService(mock(AuditRepository.class), new OutputRedactor());
		CurrentUserService currentUser = mock(CurrentUserService.class);
		CompanyService companyService = new CompanyService(currentUser, companyRepo);

		UUID ownerId = UUID.randomUUID();
		UUID companyId = UUID.randomUUID();
		AuthenticatedUser caller = new AuthenticatedUser("https://issuer.example.test/auth/v1",
			ownerId, "owner@shiftwork.test", "Owner", Instant.now());

		when(currentUser.findUserId(caller)).thenReturn(Optional.of(ownerId));
		when(companyRepo.findOwnedBy(companyId, ownerId)).thenReturn(Optional.of(
			new CompanyRepository.Company(companyId, "Acme", null, Instant.now())));
		when(companyRepo.setEmergencyPause(companyId, ownerId, true, "Incident"))
			.thenReturn(Optional.of(new EmergencyPauseState(companyId, true, "Incident", Instant.now(), 0)));
		when(runRepo.cancelCompanyRuns(eq(companyId), anyString())).thenReturn(List.of(
			new TaskRunRepository.CancelOutcome(UUID.randomUUID(), companyId, null, UUID.randomUUID(), null,
				RunStatus.CANCELLED, true, false, "Incident"),
			new TaskRunRepository.CancelOutcome(UUID.randomUUID(), companyId, null, UUID.randomUUID(), null,
				RunStatus.RUNNING, false, true, "Incident")));

		RunService runService = new RunService(runRepo, mock(AgentService.class), companyService,
			mock(ConnectionService.class), mock(ProviderConnectionResolverService.class),
			audit, new OutputRedactor(), JsonMapper.builder().build());

		CompanyKillSwitchService killSwitch = new CompanyKillSwitchService(companyService, runService, audit);
		EmergencyPauseState state = killSwitch.apply(caller, companyId, true, "Incident");
		assertTrue(state.paused());
		assertEquals(2, state.cancelledRuns());

		when(companyRepo.isEmergencyPaused(companyId)).thenReturn(true);
		ApiException ex = assertThrows(ApiException.class,
			() -> runService.createChatRun(companyId, UUID.randomUUID(), ownerId,
				UUID.randomUUID(), UUID.randomUUID(), null, null, 0, RunTrigger.CHAT, "Test", "", "Hi"));
		assertEquals(HttpStatus.CONFLICT, ex.status());
		assertEquals("COMPANY_EMERGENCY_PAUSED", ex.code());
	}
}
