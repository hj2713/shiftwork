package com.shiftwork.governance;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.ApprovalRepository.DecisionOutcome;
import com.shiftwork.domain.ApprovalModels.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class ApprovalController {

	private final ApprovalService service;

	ApprovalController(ApprovalService service) {
		this.service = service;
	}

	record CreateApprovalRequest(
		@NotNull UUID agentId,
		UUID runId,
		UUID taskId,
		@NotNull ApprovalActionKind actionKind,
		@NotBlank @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String summary,
		Object payloadDiffJson,
		@Size(max = 32) String riskTier) {}

	record DecideApprovalRequest(
		@NotNull ApprovalDecision decision,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String note) {}

	@GetMapping("/api/companies/{companyId}/approvals")
	List<ApprovalRequest> list(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false) ApprovalStatus status) {
		return service.list(user, companyId, status);
	}

	@PostMapping("/api/companies/{companyId}/approvals")
	@ResponseStatus(HttpStatus.CREATED)
	ApprovalRequest create(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody CreateApprovalRequest request) {
		return service.create(user, companyId, request.agentId(), request.runId(), request.taskId(),
			request.actionKind(), request.summary(), request.payloadDiffJson(), request.riskTier());
	}

	@PostMapping({"/api/approvals/{approvalId}/decide", "/api/companies/{companyId}/approvals/{approvalId}/decide"})
	DecisionOutcome decide(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID approvalId,
		@Valid @RequestBody DecideApprovalRequest request) {
		return service.decide(user, companyId, approvalId, request.decision(), request.note());
	}
}
