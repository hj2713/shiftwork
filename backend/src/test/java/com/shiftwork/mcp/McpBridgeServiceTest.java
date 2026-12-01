package com.shiftwork.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.database.repository.DocumentRepository.Document;
import com.shiftwork.doc.DocumentService;
import com.shiftwork.domain.AcpModels.RunSpillPage;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.AgentSettings;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ApprovalModels.ApprovalActionKind;
import com.shiftwork.domain.ApprovalModels.ApprovalRequest;
import com.shiftwork.domain.ApprovalModels.ApprovalStatus;
import com.shiftwork.domain.ProviderKind;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.domain.ThinkingEffort;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.governance.ApprovalService;
import com.shiftwork.run.RunService;
import com.shiftwork.run.RunSpillService;
import com.shiftwork.security.AgentToolPrincipal;
import com.shiftwork.task.AgentTaskToolService;
import com.shiftwork.tools.GmailReadService;
import com.shiftwork.tools.ToolGrantService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class McpBridgeServiceTest {

	@Test
	void enforcesCapabilitiesForGmailPublishArtifactAndRunScopedSpills() {
		AgentService agents = mock(AgentService.class);
		RunService runs = mock(RunService.class);
		AgentTaskToolService taskTools = mock(AgentTaskToolService.class);
		ApprovalService approvals = mock(ApprovalService.class);
		DocumentService documents = mock(DocumentService.class);
		RunSpillService spills = mock(RunSpillService.class);
		GmailReadService gmail = mock(GmailReadService.class);
		ToolGrantService toolGrants = mock(ToolGrantService.class);

		UUID companyId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();
		UUID ownerId = UUID.randomUUID();
		UUID taskId = UUID.randomUUID();
		var principal = new AgentToolPrincipal(runId, companyId, ownerId, agentId);

		var noPublishPerms = new AgentSettings.Permissions(
			false, false, false, false, false, true, false, List.of());
		var hb = new AgentSettings.Heartbeat(false, 60, 0, false, 1, false, null, null, null);
		var profile = new AgentProfile(
			agentId, companyId, ownerId, "Owner", null, null,
			new AgentSettings("Dev", "Eng", AgentSettings.Role.ENGINEER, null, AgentStatus.ACTIVE,
				"cap-v1", "tangerine-cobalt", ProviderKind.OPENAI, null, null, true, null, "gpt-5", ThinkingEffort.MEDIUM,
				300, 15, noPublishPerms, hb, "codex-acp"),
			Instant.now(), Instant.now()
		);
		when(agents.runtimeAgent(companyId, agentId)).thenReturn(profile);

		var service = new McpBridgeService(agents, runs, taskTools, approvals, documents, spills, gmail, toolGrants);

		// Unauthorized Gmail fails deterministically
		when(toolGrants.findFirstGrantedConnectionId(agentId, ToolKind.GMAIL_READONLY)).thenReturn(Optional.empty());
		ApiException gmailEx = assertThrows(ApiException.class,
			() -> service.gmailSearch(principal, "tok", null, "status", 5));
		assertEquals(HttpStatus.FORBIDDEN, gmailEx.status());
		assertEquals("TOOL_ACCESS_DENIED", gmailEx.code());

		// Unauthorized doc publish fails
		ApiException pubEx = assertThrows(ApiException.class,
			() -> service.publishArtifact(principal, "Spec", "Content"));
		assertEquals(HttpStatus.FORBIDDEN, pubEx.status());

		// With requireApprovalForDocPublish=true, creates PUBLISH_DOC approval instead of publishing immediately
		var approvalPerms = new AgentSettings.Permissions(
			true, false, false, false, false, true, true, List.of());
		var approvalProfile = new AgentProfile(
			agentId, companyId, ownerId, "Owner", null, null,
			new AgentSettings("Dev", "Eng", AgentSettings.Role.ENGINEER, null, AgentStatus.ACTIVE,
				"cap-v1", "tangerine-cobalt", ProviderKind.OPENAI, null, null, true, null, "gpt-5", ThinkingEffort.MEDIUM,
				300, 15, approvalPerms, hb, "codex-acp"),
			Instant.now(), Instant.now()
		);
		when(agents.runtimeAgent(companyId, agentId)).thenReturn(approvalProfile);
		TaskRun runMock = mock(TaskRun.class);
		when(runMock.taskId()).thenReturn(taskId);
		when(runs.getForAgentRun(companyId, runId)).thenReturn(runMock);
		UUID aprId = UUID.randomUUID();
		when(approvals.createAcpPermissionApproval(eq(companyId), eq(agentId), eq(runId), eq(taskId),
			eq(ApprovalActionKind.PUBLISH_DOC), any(), any(), eq("LOW"), isNull()))
			.thenReturn(new ApprovalRequest(aprId, companyId, agentId, "Dev", taskId, runId,
				ApprovalActionKind.PUBLISH_DOC, "Publish doc", null, "LOW", ApprovalStatus.PENDING,
				Instant.now(), null, null));

		var pendingRes = service.publishArtifact(principal, "Spec", "Body");
		assertEquals("APPROVAL_REQUIRED", pendingRes.outcomeStatus());
		assertEquals(aprId, pendingRes.approval().id());

		// Direct publish when permitted without doc approval
		var directPerms = new AgentSettings.Permissions(
			true, false, false, false, false, true, false, List.of());
		var directProfile = new AgentProfile(
			agentId, companyId, ownerId, "Owner", null, null,
			new AgentSettings("Dev", "Eng", AgentSettings.Role.ENGINEER, null, AgentStatus.ACTIVE,
				"cap-v1", "tangerine-cobalt", ProviderKind.OPENAI, null, null, true, null, "gpt-5", ThinkingEffort.MEDIUM,
				300, 15, directPerms, hb, "codex-acp"),
			Instant.now(), Instant.now()
		);
		when(agents.runtimeAgent(companyId, agentId)).thenReturn(directProfile);
		when(documents.createForAgentRun(companyId, ownerId, agentId, runId, "Report", "All green"))
			.thenReturn(new Document(UUID.randomUUID(), companyId, "Report", "report", "All green", 1, Instant.now(), Instant.now()));

		var okRes = service.publishArtifact(principal, "Report", "All green");
		assertEquals("PUBLISHED", okRes.outcomeStatus());
		assertEquals("Report", okRes.document().title());

		// Spill read delegates strictly scoped to (companyId, runId)
		UUID spillId = UUID.randomUUID();
		var expectedPage = new RunSpillPage(spillId, runId, companyId, "stdout", 5000, 100, "sha",
			"utf-8", 1, 10, "11", true, "lines", List.of());
		when(spills.readSpillPageDirect(companyId, runId, spillId, null, 1, 10, null, null, null))
			.thenReturn(expectedPage);
		var page = service.readSpill(principal, spillId, null, 1, 10, null, null, null);
		assertEquals(spillId, page.spillId());
	}
}
