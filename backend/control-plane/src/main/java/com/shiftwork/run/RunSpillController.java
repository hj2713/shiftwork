package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.AcpModels.RunSpillPage;
import com.shiftwork.domain.AcpModels.RunSpillSummary;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RunSpillController {
	private final RunSpillService spills;

	RunSpillController(RunSpillService spills) {
		this.spills = spills;
	}

	@GetMapping({"/api/runs/{runId}/spills", "/api/companies/{companyId}/runs/{runId}/spills"})
	List<RunSpillSummary> list(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID runId) {
		return spills.listSpills(user, companyId, runId);
	}

	@GetMapping({"/api/runs/{runId}/spills/{spillId}", "/api/companies/{companyId}/runs/{runId}/spills/{spillId}"})
	RunSpillPage read(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID runId,
		@PathVariable UUID spillId,
		@RequestParam(required = false) String cursor,
		@RequestParam(required = false) Integer startLine,
		@RequestParam(required = false) Integer limit,
		@RequestParam(required = false) String grep,
		@RequestParam(required = false) Long byteOffset,
		@RequestParam(required = false) Integer maxBytes) {
		return spills.readSpillPage(user, companyId, runId, spillId, cursor, startLine, limit, grep, byteOffset, maxBytes);
	}
}
