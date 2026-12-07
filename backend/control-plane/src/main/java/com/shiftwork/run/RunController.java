package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.AuditEvent;
import com.shiftwork.domain.BillingModel;
import com.shiftwork.database.repository.TaskRepository.Summary;
import com.shiftwork.task.TaskService;
import java.math.BigDecimal;
import java.time.Instant;
import com.shiftwork.domain.TaskRun;
import com.shiftwork.governance.CostBudgetService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
class RunController {
	private final RunService runs;
	private final TaskService tasks;
	private final CostBudgetService costBudgets;

	RunController(RunService runs, TaskService tasks, CostBudgetService costBudgets) {
		this.runs = runs;
		this.tasks = tasks;
		this.costBudgets = costBudgets;
	}

	record Start(UUID agentId, UUID overrideConnectionId, Boolean allowManualFallback) {}
	enum HandoffAction { GENERATE_PACKET, SUBMIT_RESULT }
	record Handoff(HandoffAction action,
		@Size(max = 262144) @Pattern(regexp = "[^\\x00]*") String resultText,
		@Size(max = 262144) @Pattern(regexp = "[^\\x00]*") String outputText,
		@Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String summary, Boolean markTaskDone) {}

	@PostMapping({"/api/companies/{companyId}/tasks/{taskId}/start", "/api/companies/{companyId}/tasks/{taskId}/runs"})
	@ResponseStatus(HttpStatus.CREATED)
	TaskRun start(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId, @PathVariable UUID taskId,
		@RequestBody(required = false) Start input) {
		return runs.start(user, companyId, taskId, input == null ? new Start(null, null, null) : input);
	}

	@PostMapping({"/api/companies/{companyId}/tasks/{taskId}/manual-handoff", "/api/companies/{companyId}/runs/{runId}/manual-handoff"})
	TaskRun handoff(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable(required = false) UUID taskId, @PathVariable(required = false) UUID runId, @Valid @RequestBody Handoff input) {
		return runs.handoff(user, companyId, taskId, runId, input);
	}

	@GetMapping({"/api/runs/{runId}", "/api/companies/{companyId}/runs/{runId}"})
	TaskRun get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required = false) UUID companyId,
		@PathVariable UUID runId) {
		return runs.get(user, companyId, runId);
	}

	record SteerRequest(
		@jakarta.validation.constraints.NotBlank @Size(max = 16000) @Pattern(regexp = "[^\\x00]*") String guidance
	) {}

	record StopRequest(
		Boolean preserveWorktree,
		@Size(max = 500) @Pattern(regexp = "[^\\x00]*") String reason
	) {}

	@PostMapping({"/api/runs/{runId}/cancel", "/api/companies/{companyId}/runs/{runId}/cancel"})
	TaskRun cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required = false) UUID companyId,
		@PathVariable UUID runId) {
		return runs.cancel(user, companyId, runId);
	}

	@PostMapping({"/api/runs/{runId}/steer", "/api/companies/{companyId}/runs/{runId}/steer"})
	com.shiftwork.domain.Phase4HarnessModels.SteeringCommand steer(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID runId,
		@Valid @RequestBody SteerRequest input
	) {
		return runs.steerRun(user, companyId, runId, input.guidance());
	}

	@PostMapping({"/api/runs/{runId}/stop", "/api/companies/{companyId}/runs/{runId}/stop"})
	TaskRun stop(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable(required = false) UUID companyId,
		@PathVariable UUID runId,
		@Valid @RequestBody(required = false) StopRequest input
	) {
		boolean preserve = input == null || input.preserveWorktree() == null || input.preserveWorktree();
		String reason = input == null ? null : input.reason();
		return runs.stopRun(user, companyId, runId, preserve, reason);
	}

	@GetMapping({"/api/agents/{agentId}/runs", "/api/companies/{companyId}/agents/{agentId}/runs"})
	List<TaskRun> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId, @RequestParam(required = false) RunStatus status,
		@RequestParam(defaultValue = "200") int limit, @RequestParam(required = false) UUID cursor) {
		return runs.list(user, companyId, agentId, status, limit, cursor);
	}

	@GetMapping(
		value = {"/api/agents/{agentId}/activity", "/api/companies/{companyId}/agents/{agentId}/activity"},
		params = "!export")
	List<AuditEvent> activity(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId, @RequestParam(required = false) String action,
		@RequestParam(required = false) String entityType, @RequestParam(required = false) Instant from,
		@RequestParam(required = false) Instant to, @RequestParam(required = false) UUID userId) {
		return runs.activity(user, companyId, agentId, action, entityType, from, to, userId);
	}

	@GetMapping(
		value = {"/api/agents/{agentId}/activity", "/api/companies/{companyId}/agents/{agentId}/activity"},
		params = "export=csv",
		produces = "text/csv")
	ResponseEntity<String> activityCsv(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable(required = false) UUID companyId,
		@PathVariable UUID agentId, @RequestParam(required = false) String action,
		@RequestParam(required = false) String entityType, @RequestParam(required = false) Instant from,
		@RequestParam(required = false) Instant to, @RequestParam(required = false) UUID userId) {
		List<AuditEvent> events = runs.activity(user, companyId, agentId, action, entityType, from, to, userId);
		StringBuilder csv = new StringBuilder("id,createdAt,eventCode,entityType,entityId,actorLabel,summary,runId,taskId\n");
		for (AuditEvent event : events) {
			csv.append(csvCell(event.id())).append(',')
				.append(csvCell(event.createdAt())).append(',')
				.append(csvCell(event.eventCode())).append(',')
				.append(csvCell(event.entityType())).append(',')
				.append(csvCell(event.entityId())).append(',')
				.append(csvCell(event.actorLabel())).append(',')
				.append(csvCell(event.summary())).append(',')
				.append(csvCell(event.runId())).append(',')
				.append(csvCell(event.taskId())).append('\n');
		}
		return ResponseEntity.ok()
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"agent-activity.csv\"")
			.header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=utf-8")
			.body(csv.toString());
	}

	private static String csvCell(Object raw) {
		if (raw == null) return "";
		String s = raw.toString();
		if (!s.isEmpty() && (s.charAt(0) == '=' || s.charAt(0) == '+' || s.charAt(0) == '-' || s.charAt(0) == '@')) {
			s = "'" + s;
		}
		return "\"" + s.replace("\"", "\"\"") + "\"";
	}

	record AgentOverview(int eventsThisWeek, int recentRunsTotal, int recentRunsFailed, BigDecimal monthToDateCostUsd,
		BillingModel monthToDateBillingModel, BigDecimal monthlyBudgetLimitUsd, BigDecimal monthlyBudgetUsedUsd,
		List<Summary> recentTasks) {}

	@GetMapping("/api/companies/{companyId}/agents/{agentId}/overview")
	AgentOverview overview(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID agentId) {
		var metrics = runs.overview(user, companyId, agentId);
		var finance = costBudgets.agentOverviewFinance(companyId, agentId);
		return new AgentOverview(metrics.eventsThisWeek(), metrics.recentRunsTotal(), metrics.recentRunsFailed(),
			finance.monthToDateCostUsd(), finance.monthToDateBillingModel(),
			finance.monthlyBudgetLimitUsd(), finance.monthlyBudgetUsedUsd(),
			tasks.list(user, companyId, null, agentId, 5));
	}

	record SmokeTest(@Size(max = 4000) @Pattern(regexp = "[^\\x00]*") String prompt) {}

	@PostMapping("/api/companies/{companyId}/agents/{agentId}/test")
	TaskRun smokeTest(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID companyId,
		@PathVariable UUID agentId, @Valid @RequestBody(required = false) SmokeTest request) {
		return runs.smokeTest(user, companyId, agentId, request == null ? null : request.prompt());
	}
}
