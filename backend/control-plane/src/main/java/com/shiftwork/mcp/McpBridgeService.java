package com.shiftwork.mcp;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.database.repository.DocumentRepository.Document;
import com.shiftwork.domain.AcpModels.RunSpillPage;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ApprovalModels.ApprovalActionKind;
import com.shiftwork.domain.ApprovalModels.ApprovalRequest;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.TaskStatus;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.domain.VerificationModels.RunVerificationRecord;
import com.shiftwork.doc.DocumentService;
import com.shiftwork.governance.ApprovalService;
import com.shiftwork.run.RunService;
import com.shiftwork.run.RunSpillService;
import com.shiftwork.run.RunVerificationService;
import com.shiftwork.run.RunVerificationService.IncomingWebPreviewResult;
import com.shiftwork.security.AgentToolPrincipal;
import com.shiftwork.task.AgentTaskToolService;
import com.shiftwork.task.AgentTaskToolService.AgentTaskContextView;
import com.shiftwork.tools.GmailReadService;
import com.shiftwork.tools.GmailReadService.GmailSearchResult;
import com.shiftwork.tools.ToolGrantService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Control-plane backing service for the {@code shiftwork-mcp} stdio bridge.
 * Enforces D-129 capability-token identity, agent permission policy, and run scoping on every call.
 */
@Service
public class McpBridgeService {

	private final AgentService agents;
	private final RunService runs;
	private final AgentTaskToolService taskTools;
	private final ApprovalService approvals;
	private final DocumentService documents;
	private final RunSpillService spills;
	private final GmailReadService gmail;
	private final ToolGrantService toolGrants;
	private final RunVerificationService verifications;

	public record PublishArtifactResult(
		String outcomeStatus,
		Document document,
		ApprovalRequest approval
	) {}

	public McpBridgeService(
		AgentService agents,
		RunService runs,
		AgentTaskToolService taskTools,
		ApprovalService approvals,
		DocumentService documents,
		RunSpillService spills,
		GmailReadService gmail,
		ToolGrantService toolGrants
	) {
		this(agents, runs, taskTools, approvals, documents, spills, gmail, toolGrants, null);
	}

	@Autowired
	public McpBridgeService(
		AgentService agents,
		RunService runs,
		AgentTaskToolService taskTools,
		ApprovalService approvals,
		DocumentService documents,
		RunSpillService spills,
		GmailReadService gmail,
		ToolGrantService toolGrants,
		RunVerificationService verifications
	) {
		this.agents = agents;
		this.runs = runs;
		this.taskTools = taskTools;
		this.approvals = approvals;
		this.documents = documents;
		this.spills = spills;
		this.gmail = gmail;
		this.toolGrants = toolGrants;
		this.verifications = verifications;
	}

	public AgentTaskContextView taskStatus(AgentToolPrincipal principal, UUID taskId) {
		requireActiveAgent(principal);
		UUID resolvedTaskId = taskId;
		if (resolvedTaskId == null) {
			var run = runs.getForAgentRun(principal.companyId(), principal.runId());
			resolvedTaskId = run.taskId();
		}
		if (resolvedTaskId == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "TASK_ID_REQUIRED",
				"Current run has no linked task and no taskId was provided.");
		}
		return taskTools.getContext(principal, principal.companyId(), resolvedTaskId);
	}

	@Transactional
	public AgentTaskToolService.CreateTaskResult createSubtask(
		AgentToolPrincipal principal,
		String title,
		String description,
		TaskPriority priority,
		UUID parentTaskId,
		String acceptanceCriteria,
		UUID assignedAgentId,
		String idempotencyKey
	) {
		requireActiveAgent(principal);
		UUID effectiveParent = parentTaskId;
		if (effectiveParent == null) {
			var run = runs.getForAgentRun(principal.companyId(), principal.runId());
			effectiveParent = run.taskId();
		}
		var input = new AgentTaskToolService.CreateTaskInput(
			title,
			description,
			TaskStatus.TODO,
			priority,
			assignedAgentId != null ? com.shiftwork.domain.TaskAssigneeType.AGENT : null,
			null,
			assignedAgentId,
			acceptanceCriteria,
			List.of(),
			List.of(),
			effectiveParent,
			idempotencyKey,
			false,
			false,
			null
		);
		return taskTools.createTask(principal, principal.companyId(), input);
	}

	@Transactional
	public ApprovalRequest requestApproval(
		AgentToolPrincipal principal,
		ApprovalActionKind actionKind,
		String summary,
		Object payloadDiff,
		String riskTier,
		String acpPermissionRequestId,
		Boolean pauseRun,
		Boolean inPlace
	) {
		requireActiveAgent(principal);
		var run = runs.getForAgentRun(principal.companyId(), principal.runId());
		ApprovalActionKind kind = actionKind == null ? ApprovalActionKind.TOOL_PERMISSION : actionKind;
		ApprovalRequest created = approvals.createAcpPermissionApproval(
			principal.companyId(),
			principal.agentId(),
			principal.runId(),
			run.taskId(),
			kind,
			summary,
			payloadDiff,
			riskTier == null || riskTier.isBlank() ? "MEDIUM" : riskTier,
			acpPermissionRequestId
		);
		if (Boolean.TRUE.equals(pauseRun)) {
			runs.pauseRunForApproval(principal.companyId(), principal.runId(), created.id(),
				inPlace == null || Boolean.TRUE.equals(inPlace), summary);
		}
		return created;
	}

	public ApprovalRequest getApproval(AgentToolPrincipal principal, UUID approvalId) {
		requireActiveAgent(principal);
		return approvals.findForRun(principal.companyId(), principal.runId(), approvalId)
			.orElseThrow(ApiException::notFound);
	}

	@Transactional
	public PublishArtifactResult publishArtifact(AgentToolPrincipal principal, String title, String content) {
		AgentProfile caller = requireActiveAgent(principal);
		if (!caller.settings().permissions().canPublishDocs()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED",
				"Agent is not permitted to publish company documents.");
		}
		if (caller.settings().permissions().requireApprovalForDocPublish()) {
			var run = runs.getForAgentRun(principal.companyId(), principal.runId());
			String preview = content.length() > 500 ? content.substring(0, 500) : content;
			ApprovalRequest approval = approvals.createAcpPermissionApproval(
				principal.companyId(),
				principal.agentId(),
				principal.runId(),
				run.taskId(),
				ApprovalActionKind.PUBLISH_DOC,
				"Publish document artifact: " + title,
				Map.of("title", title, "content", content, "contentPreview", preview),
				"LOW",
				null
			);
			return new PublishArtifactResult("APPROVAL_REQUIRED", null, approval);
		}
		Document doc = documents.createForAgentRun(
			principal.companyId(),
			principal.ownerUserId(),
			principal.agentId(),
			principal.runId(),
			title,
			content
		);
		return new PublishArtifactResult("PUBLISHED", doc, null);
	}

	public RunSpillPage readSpill(
		AgentToolPrincipal principal,
		UUID spillId,
		String cursor,
		Integer startLine,
		Integer limit,
		String grep,
		Long byteOffset,
		Integer maxBytes
	) {
		requireActiveAgent(principal);
		return spills.readSpillPageDirect(
			principal.companyId(),
			principal.runId(),
			spillId,
			cursor,
			startLine,
			limit,
			grep,
			byteOffset,
			maxBytes
		);
	}

	public GmailSearchResult gmailSearch(
		AgentToolPrincipal principal,
		String rawCapabilityToken,
		UUID requestedToolConnectionId,
		String query,
		Integer maxResults
	) {
		requireActiveAgent(principal);
		UUID connectionId = requestedToolConnectionId != null
			? requestedToolConnectionId
			: toolGrants.findFirstGrantedConnectionId(principal.agentId(), ToolKind.GMAIL_READONLY)
				.orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "TOOL_ACCESS_DENIED",
					"Agent does not have an active Gmail read grant."));
		int capped = maxResults == null ? 5 : Math.max(1, Math.min(20, maxResults));
		return gmail.searchRecent(
			rawCapabilityToken,
			connectionId,
			principal.ownerUserId(),
			principal.companyId(),
			principal.agentId(),
			query == null ? "" : query,
			capped
		);
	}

	public RunVerificationRecord recordWebPreviewVerification(
		AgentToolPrincipal principal,
		IncomingWebPreviewResult input
	) {
		requireActiveAgent(principal);
		if (verifications == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "VERIFICATION_UNAVAILABLE",
				"Web preview verification service is not configured.");
		}
		return verifications.recordWebPreviewVerification(principal.companyId(), principal.runId(), input);
	}

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.shiftwork.run.Phase4HarnessService phase4Harness;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.shiftwork.governance.TieredMemoryService tieredMemory;

	public record MemoryRecallResult(
		List<com.shiftwork.domain.Phase5HarnessModels.MemoryRecord> memories,
		List<com.shiftwork.domain.Phase5HarnessModels.LearnedSkill> skills
	) {}

	public MemoryRecallResult recallMemory(AgentToolPrincipal principal, String query, Integer limit) {
		requireActiveAgent(principal);
		if (tieredMemory == null) {
			return new MemoryRecallResult(List.of(), List.of());
		}
		int capped = Math.max(1, Math.min(limit == null ? 8 : limit, 20));
		var memories = tieredMemory.searchMemories(principal.companyId(), principal.agentId(), query, capped);
		memories.forEach(m -> tieredMemory.recordMemoryAccess(m.id()));
		var skills = tieredMemory.searchActiveSkills(principal.companyId(), query, capped);
		return new MemoryRecallResult(memories, skills);
	}

	public com.shiftwork.domain.Phase5HarnessModels.MemoryRecord writeMemory(
		AgentToolPrincipal principal,
		com.shiftwork.domain.Phase5HarnessModels.MemoryTier tier,
		com.shiftwork.domain.Phase5HarnessModels.MemoryScope scope,
		String memoryKey,
		String title,
		String content,
		List<String> tags,
		Integer importance
	) {
		requireActiveAgent(principal);
		if (tieredMemory == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MEMORY_UNAVAILABLE",
				"Tiered memory service is not configured.");
		}
		var run = runs.getForAgentRun(principal.companyId(), principal.runId());
		return tieredMemory.upsertMemory(
			null,
			principal.companyId(),
			principal.agentId(),
			run.taskId(),
			tier == null ? com.shiftwork.domain.Phase5HarnessModels.MemoryTier.EPISODIC : tier,
			scope == null ? com.shiftwork.domain.Phase5HarnessModels.MemoryScope.AGENT : scope,
			memoryKey,
			title,
			content,
			tags,
			importance == null ? 60 : importance,
			0.9,
			false,
			principal.runId(),
			null
		);
	}

	public com.shiftwork.domain.Phase5HarnessModels.LearnedSkill saveSkill(
		AgentToolPrincipal principal,
		String slug,
		String title,
		String summary,
		String skillMarkdown,
		List<String> triggerKeywords
	) {
		requireActiveAgent(principal);
		if (tieredMemory == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MEMORY_UNAVAILABLE",
				"Tiered memory service is not configured.");
		}
		return tieredMemory.saveLearnedSkill(
			null,
			principal.companyId(),
			principal.agentId(),
			slug,
			title,
			summary,
			skillMarkdown,
			triggerKeywords,
			0.85,
			principal.runId(),
			com.shiftwork.domain.Phase5HarnessModels.SkillStatus.ACTIVE
		);
	}

	public com.shiftwork.domain.Phase4HarnessModels.FeatureMilestoneProgress syncFeatureMilestones(
		AgentToolPrincipal principal,
		String initScriptPath,
		List<com.shiftwork.database.repository.Phase4HarnessRepository.FeatureMilestoneInput> items
	) {
		requireActiveAgent(principal);
		if (phase4Harness == null) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "HARNESS_UNAVAILABLE",
				"Phase 4 harness service is not configured.");
		}
		var run = runs.getForAgentRun(principal.companyId(), principal.runId());
		return phase4Harness.upsertFeatureMilestones(
			principal.companyId(), run.taskId(), principal.runId(), initScriptPath, items);
	}

	private AgentProfile requireActiveAgent(AgentToolPrincipal principal) {
		if (principal == null || principal.companyId() == null || principal.agentId() == null || principal.runId() == null) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CAPABILITY_TOKEN", "Missing capability token principal.");
		}
		AgentProfile agent = agents.runtimeAgent(principal.companyId(), principal.agentId());
		if (agent.settings().status() != AgentStatus.ACTIVE) {
			throw new ApiException(HttpStatus.FORBIDDEN, "AGENT_NOT_ACTIVE", "Agent is not active.");
		}
		return agent;
	}
}
