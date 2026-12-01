package com.shiftwork.company;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.CompanyWorkspaceInfo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/companies/{companyId}/workspace")
class CompanyWorkspaceController {

	private final CompanyWorkspaceService workspaces;

	CompanyWorkspaceController(CompanyWorkspaceService workspaces) {
		this.workspaces = workspaces;
	}

	record UpdateWorkspaceRequest(
		@Min(1) @Max(16) Integer maxConcurrentRuns,
		@Size(min = 1, max = 120) @Pattern(regexp = "[A-Za-z0-9._/-]+") String defaultBranch
	) {}

	record PruneResponse(int prunedCount) {}

	@GetMapping
	CompanyWorkspaceInfo get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return workspaces.getForOwner(user, companyId);
	}

	@PatchMapping
	CompanyWorkspaceInfo update(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody UpdateWorkspaceRequest request
	) {
		return workspaces.updateForOwner(user, companyId, request.maxConcurrentRuns(), request.defaultBranch());
	}

	@PostMapping("/prune")
	PruneResponse prune(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return new PruneResponse(workspaces.pruneForOwner(user, companyId));
	}
}
