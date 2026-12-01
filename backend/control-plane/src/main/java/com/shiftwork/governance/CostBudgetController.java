package com.shiftwork.governance;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.CostModels.AgentCostSummary;
import com.shiftwork.domain.CostModels.BudgetPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class CostBudgetController {

	private final CostBudgetService service;

	CostBudgetController(CostBudgetService service) {
		this.service = service;
	}

	record UpsertBudgetRequest(
		BigDecimal monthlyLimitUsd,
		@Min(1) @Max(100) Integer warnPct,
		@Min(1) @Max(100) Integer hardPausePct) {}

	@GetMapping({"/api/agents/{agentId}/costs", "/api/companies/{companyId}/agents/{agentId}/costs"})
	AgentCostSummary agentCosts(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@RequestParam(required = false, defaultValue = "MTD") String window,
		@RequestParam(required = false) Instant from,
		@RequestParam(required = false) Instant to) {
		return service.agentCosts(user, companyId, agentId, window, from, to);
	}

	@GetMapping("/api/companies/{companyId}/costs")
	AgentCostSummary companyCosts(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false, defaultValue = "MTD") String window,
		@RequestParam(required = false) Instant from,
		@RequestParam(required = false) Instant to) {
		return service.companyCosts(user, companyId, window, from, to);
	}

	@GetMapping({"/api/agents/{agentId}/budgets", "/api/companies/{companyId}/agents/{agentId}/budgets"})
	BudgetPolicy getAgentBudget(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId) {
		return service.getAgentBudget(user, companyId, agentId);
	}

	@PutMapping({"/api/agents/{agentId}/budgets", "/api/companies/{companyId}/agents/{agentId}/budgets"})
	BudgetPolicy putAgentBudget(@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId,
		@Valid @RequestBody UpsertBudgetRequest request) {
		int warn = request.warnPct() == null ? 80 : request.warnPct();
		int pause = request.hardPausePct() == null ? 100 : request.hardPausePct();
		return service.upsertAgentBudget(user, companyId, agentId, request.monthlyLimitUsd(), warn, pause);
	}

	@GetMapping("/api/companies/{companyId}/budgets")
	BudgetPolicy getCompanyBudget(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId) {
		return service.getCompanyBudget(user, companyId);
	}

	@PutMapping("/api/companies/{companyId}/budgets")
	BudgetPolicy putCompanyBudget(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@Valid @RequestBody UpsertBudgetRequest request) {
		int warn = request.warnPct() == null ? 80 : request.warnPct();
		int pause = request.hardPausePct() == null ? 100 : request.hardPausePct();
		return service.upsertCompanyBudget(user, companyId, request.monthlyLimitUsd(), warn, pause);
	}
}
