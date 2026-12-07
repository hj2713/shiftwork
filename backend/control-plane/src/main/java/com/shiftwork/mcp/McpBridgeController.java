package com.shiftwork.mcp;

import com.shiftwork.api.ApiException;
import com.shiftwork.domain.AcpModels.RunSpillPage;
import com.shiftwork.domain.ApprovalModels.ApprovalActionKind;
import com.shiftwork.domain.ApprovalModels.ApprovalRequest;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.VerificationModels.RunVerificationRecord;
import com.shiftwork.run.RunVerificationService.IncomingWebPreviewResult;
import com.shiftwork.security.AgentToolPrincipal;
import com.shiftwork.task.AgentTaskToolService;
import com.shiftwork.task.AgentTaskToolService.AgentTaskContextView;
import com.shiftwork.tools.GmailReadService.GmailSearchResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mcp/tools")
class McpBridgeController {

	private static final String CAPABILITY_HEADER = "X-Shiftwork-Capability-Token";

	private final McpBridgeService service;

	McpBridgeController(McpBridgeService service) {
		this.service = service;
	}

	record TaskStatusRequest(UUID taskId) {}

	record CreateSubtaskRequest(
		@NotBlank @Size(max = 240) @Pattern(regexp = "[^\\x00]*") String title,
		@Size(max = 20000) @Pattern(regexp = "[^\\x00]*") String description,
		TaskPriority priority,
		UUID parentTaskId,
		@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String acceptanceCriteria,
		UUID assignedAgentId,
		@Size(max = 120) @Pattern(regexp = "[^\\x00]*") String idempotencyKey
	) {}

	record RequestApprovalRequest(
		ApprovalActionKind actionKind,
		@NotBlank @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String summary,
		Object payloadDiff,
		@Size(max = 32) String riskTier,
		@Size(max = 120) @Pattern(regexp = "[^\\x00]*") String acpPermissionRequestId,
		Boolean pauseRun,
		Boolean inPlace
	) {}

	record PublishArtifactRequest(
		@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String title,
		@NotBlank @Size(max = 200_000) @Pattern(regexp = "[^\\x00]*") String content
	) {}

	record SpillReadRequest(
		@NotNull UUID spillId,
		@Size(max = 32) String cursor,
		@Min(1) Integer startLine,
		@Min(1) @Max(500) Integer limit,
		@Size(max = 512) String grep,
		@Min(0) Long byteOffset,
		@Min(1) @Max(65536) Integer maxBytes
	) {}

	record GmailSearchRequest(
		UUID toolConnectionId,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String query,
		@Min(1) @Max(20) Integer maxResults
	) {}

	@PostMapping("/task-status")
	AgentTaskContextView taskStatus(@AuthenticationPrincipal AgentToolPrincipal principal,
		@RequestBody(required = false) TaskStatusRequest input) {
		return service.taskStatus(principal, input == null ? null : input.taskId());
	}

	@PostMapping("/create-subtask")
	AgentTaskToolService.CreateTaskResult createSubtask(@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody CreateSubtaskRequest input) {
		return service.createSubtask(principal, input.title(), input.description(), input.priority(),
			input.parentTaskId(), input.acceptanceCriteria(), input.assignedAgentId(), input.idempotencyKey());
	}

	@PostMapping("/request-approval")
	@ResponseStatus(HttpStatus.CREATED)
	ApprovalRequest requestApproval(@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody RequestApprovalRequest input) {
		return service.requestApproval(principal, input.actionKind(), input.summary(), input.payloadDiff(),
			input.riskTier(), input.acpPermissionRequestId(), input.pauseRun(), input.inPlace());
	}

	@GetMapping("/approvals/{approvalId}")
	ApprovalRequest getApproval(@AuthenticationPrincipal AgentToolPrincipal principal,
		@PathVariable UUID approvalId) {
		return service.getApproval(principal, approvalId);
	}

	@PostMapping("/publish-artifact")
	McpBridgeService.PublishArtifactResult publishArtifact(@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody PublishArtifactRequest input) {
		return service.publishArtifact(principal, input.title(), input.content());
	}

	@PostMapping("/spill-read")
	RunSpillPage spillRead(@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody SpillReadRequest input) {
		return service.readSpill(principal, input.spillId(), input.cursor(), input.startLine(),
			input.limit(), input.grep(), input.byteOffset(), input.maxBytes());
	}

	@PostMapping("/gmail-search")
	GmailSearchResult gmailSearch(@AuthenticationPrincipal AgentToolPrincipal principal,
		HttpServletRequest request,
		@Valid @RequestBody(required = false) GmailSearchRequest input) {
		String rawToken = extractToken(request);
		return service.gmailSearch(
			principal,
			rawToken,
			input == null ? null : input.toolConnectionId(),
			input == null ? "" : input.query(),
			input == null ? null : input.maxResults()
		);
	}

	@PostMapping("/verify-web-preview")
	@ResponseStatus(HttpStatus.CREATED)
	RunVerificationRecord verifyWebPreview(@AuthenticationPrincipal AgentToolPrincipal principal,
		@RequestBody IncomingWebPreviewResult input) {
		return service.recordWebPreviewVerification(principal, input);
	}

	record SyncFeatureMilestonesMcpRequest(
		@Size(max = 255) String initScriptPath,
		@NotNull @Size(max = 200) java.util.List<com.shiftwork.database.repository.Phase4HarnessRepository.FeatureMilestoneInput> items
	) {}

	@PostMapping("/sync-milestones")
	com.shiftwork.domain.Phase4HarnessModels.FeatureMilestoneProgress syncMilestones(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody SyncFeatureMilestonesMcpRequest input
	) {
		return service.syncFeatureMilestones(principal, input.initScriptPath(), input.items());
	}

	record MemoryRecallMcpRequest(String query, Integer limit) {}
	record MemoryWriteMcpRequest(
		com.shiftwork.domain.Phase5HarnessModels.MemoryTier tier,
		com.shiftwork.domain.Phase5HarnessModels.MemoryScope scope,
		@NotBlank String memoryKey,
		String title,
		@NotBlank String content,
		java.util.List<String> tags,
		Integer importance
	) {}
	record SkillSaveMcpRequest(
		@NotBlank String slug,
		String title,
		String summary,
		@NotBlank String skillMarkdown,
		java.util.List<String> triggerKeywords
	) {}

	@PostMapping("/memory-recall")
	McpBridgeService.MemoryRecallResult recallMemory(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@RequestBody(required = false) MemoryRecallMcpRequest input
	) {
		return service.recallMemory(principal, input == null ? "" : input.query(), input == null ? 8 : input.limit());
	}

	@PostMapping("/memory-write")
	com.shiftwork.domain.Phase5HarnessModels.MemoryRecord writeMemory(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody MemoryWriteMcpRequest input
	) {
		return service.writeMemory(principal, input.tier(), input.scope(), input.memoryKey(),
			input.title(), input.content(), input.tags(), input.importance());
	}

	@PostMapping("/skill-save")
	@ResponseStatus(HttpStatus.CREATED)
	com.shiftwork.domain.Phase5HarnessModels.LearnedSkill saveSkill(
		@AuthenticationPrincipal AgentToolPrincipal principal,
		@Valid @RequestBody SkillSaveMcpRequest input
	) {
		return service.saveSkill(principal, input.slug(), input.title(), input.summary(),
			input.skillMarkdown(), input.triggerKeywords());
	}

	private static String extractToken(HttpServletRequest request) {
		String explicit = request.getHeader(CAPABILITY_HEADER);
		if (explicit != null && !explicit.isBlank()) {
			return explicit.strip();
		}
		String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
			String candidate = auth.substring(7).strip();
			if (!candidate.isEmpty()) {
				return candidate;
			}
		}
		throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CAPABILITY_TOKEN", "Capability token header is required");
	}
}
