package com.shiftwork.run;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.SuperAgentRouterService;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.Phase4HarnessRepository.FeatureMilestoneInput;
import com.shiftwork.domain.Phase4HarnessModels.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}")
class Phase4HarnessController {

	private final CompanyService companies;
	private final Phase4HarnessService harness;
	private final SuperAgentRouterService router;
	private final SpeculativeExecutionService speculative;

	Phase4HarnessController(
		CompanyService companies,
		Phase4HarnessService harness,
		SuperAgentRouterService router,
		SpeculativeExecutionService speculative
	) {
		this.companies = companies;
		this.harness = harness;
		this.router = router;
		this.speculative = speculative;
	}

	record TriageRequest(
		@NotNull UUID threadId,
		@NotBlank @Size(max = 32000) @Pattern(regexp = "[^\\x00]*") String body,
		List<UUID> targetAgentIds,
		UUID replyToMessageId,
		Boolean executeDispatch
	) {}

	record CreateEntityLinkRequest(
		@NotNull EntityLinkType sourceType,
		@NotBlank @Size(max = 200) String sourceId,
		@NotNull EntityLinkType targetType,
		@NotBlank @Size(max = 200) String targetId,
		@NotBlank @Size(max = 64) String relation,
		Map<String, Object> metadata
	) {}

	record UpsertSubscriptionRequest(
		@NotNull UUID agentId,
		UUID taskId,
		UUID runId,
		@Size(max = 200) String acpSessionId,
		@Size(max = 255) String branchName,
		SubscriptionMode mode,
		ChannelContext channelContext,
		Instant ttlExpiresAt
	) {}

	record UpdateSubscriptionModeRequest(@NotNull SubscriptionMode mode) {}

	record SyncMilestonesRequest(
		UUID taskId,
		@Size(max = 255) String initScriptPath,
		@NotNull @Size(max = 200) List<@Valid MilestoneItemInput> items
	) {}

	record MilestoneItemInput(
		@NotBlank @Size(max = 120) String featureKey,
		@Size(max = 64) String category,
		@NotBlank @Size(max = 2000) String description,
		List<@Size(max = 500) String> steps,
		Boolean passes,
		@Size(max = 64) String verifiedCommitSha,
		Integer sortOrder
	) {}

	record UpdateMilestonePassRequest(
		@NotNull Boolean passes,
		@Size(max = 64) String verifiedCommitSha
	) {}

	record StartSpeculativeRequest(
		UUID taskId,
		UUID approvalId,
		@NotNull UUID agentId
	) {}

	record SpeculativeGuardRequest(
		@NotBlank @Size(max = 200) String actionName,
		@NotNull Boolean isMutation
	) {}

	record CompleteSpeculativeRequest(
		@Size(max = 8000) String findingsSummary,
		Boolean consumed
	) {}

	@PostMapping("/router/triage")
	SuperAgentRouterService.TriageOutcome triage(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody TriageRequest input
	) {
		return router.triageAndRoute(user, companyId, input.threadId(), input.body(),
			input.targetAgentIds(), input.replyToMessageId(), Boolean.TRUE.equals(input.executeDispatch()));
	}

	@GetMapping("/router/decisions")
	List<RouterDecision> listRouterDecisions(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit
	) {
		return router.listDecisions(user, companyId, limit);
	}

	@GetMapping("/reference-graph")
	ReferenceGraphLookup referenceGraph(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam EntityLinkType rootType,
		@RequestParam String rootId,
		@RequestParam(defaultValue = "2") @Min(1) @Max(5) int maxDepth
	) {
		companies.requireOwner(user, companyId);
		return harness.traverseReferenceGraph(companyId, rootType, rootId, maxDepth);
	}

	@PostMapping("/reference-graph/links")
	@ResponseStatus(HttpStatus.CREATED)
	EntityLink createLink(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody CreateEntityLinkRequest input
	) {
		UUID ownerId = companies.requireOwner(user, companyId);
		return harness.linkEntities(companyId, input.sourceType(), input.sourceId(),
			input.targetType(), input.targetId(), input.relation(), input.metadata(),
			EntityActorType.USER, ownerId);
	}

	@GetMapping("/threads/{threadId}/subscriptions")
	List<ThreadSubscription> listThreadSubscriptions(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId
	) {
		companies.requireOwner(user, companyId);
		return harness.findActiveSubscriptions(companyId, threadId, null);
	}

	@GetMapping("/tasks/{taskId}/subscriptions")
	List<ThreadSubscription> listTaskSubscriptions(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId
	) {
		companies.requireOwner(user, companyId);
		return harness.findActiveSubscriptions(companyId, null, taskId);
	}

	@PostMapping("/threads/{threadId}/subscriptions")
	@ResponseStatus(HttpStatus.CREATED)
	ThreadSubscription upsertSubscription(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID threadId,
		@Valid @RequestBody UpsertSubscriptionRequest input
	) {
		companies.requireOwner(user, companyId);
		return harness.subscribe(companyId, threadId, input.taskId(), input.agentId(), input.runId(),
			input.acpSessionId(), input.branchName(), input.mode(), input.channelContext(), input.ttlExpiresAt());
	}

	@PatchMapping("/subscriptions/{subscriptionId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void updateSubscriptionMode(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID subscriptionId,
		@Valid @RequestBody UpdateSubscriptionModeRequest input
	) {
		companies.requireOwner(user, companyId);
		harness.updateSubscriptionMode(companyId, subscriptionId, input.mode());
	}

	@GetMapping("/runs/{runId}/milestones")
	FeatureMilestoneProgress getRunMilestones(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId
	) {
		companies.requireOwner(user, companyId);
		return harness.getRunMilestones(companyId, runId);
	}

	@GetMapping("/tasks/{taskId}/milestones")
	FeatureMilestoneProgress getTaskMilestones(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID taskId
	) {
		companies.requireOwner(user, companyId);
		return harness.getTaskMilestones(companyId, taskId);
	}

	@PostMapping("/runs/{runId}/milestones")
	FeatureMilestoneProgress syncRunMilestones(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@Valid @RequestBody SyncMilestonesRequest input
	) {
		companies.requireOwner(user, companyId);
		List<FeatureMilestoneInput> mapped = input.items().stream()
			.map(item -> new FeatureMilestoneInput(
				item.featureKey(),
				item.category(),
				item.description(),
				item.steps(),
				Boolean.TRUE.equals(item.passes()),
				item.verifiedCommitSha(),
				item.sortOrder() == null ? 0 : item.sortOrder()
			))
			.toList();
		return harness.upsertFeatureMilestones(companyId, input.taskId(), runId, input.initScriptPath(), mapped);
	}

	@PatchMapping("/runs/{runId}/milestones/{featureKey}")
	FeatureMilestone updateMilestonePass(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@PathVariable String featureKey,
		@Valid @RequestBody UpdateMilestonePassRequest input
	) {
		companies.requireOwner(user, companyId);
		return harness.markMilestonePass(companyId, runId, featureKey, input.passes(), input.verifiedCommitSha())
			.orElseThrow(com.shiftwork.api.ApiException::notFound);
	}

	@PostMapping("/runs/{runId}/speculative")
	@ResponseStatus(HttpStatus.CREATED)
	SpeculativeSession startSpeculative(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId,
		@Valid @RequestBody StartSpeculativeRequest input
	) {
		companies.requireOwner(user, companyId);
		return speculative.startReadOnlySpeculation(companyId, input.taskId(), runId, input.approvalId(), input.agentId());
	}

	@GetMapping("/runs/{runId}/speculative")
	List<SpeculativeSession> listSpeculative(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId
	) {
		companies.requireOwner(user, companyId);
		return speculative.listByParentRun(companyId, runId);
	}

	@PostMapping("/speculative/{sessionId}/guard-check")
	SpeculativeSession checkSpeculativeGuard(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID sessionId,
		@Valid @RequestBody SpeculativeGuardRequest input
	) {
		companies.requireOwner(user, companyId);
		return speculative.guardAction(companyId, sessionId, input.actionName(), input.isMutation());
	}

	@PostMapping("/speculative/{sessionId}/complete")
	SpeculativeSession completeSpeculative(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID sessionId,
		@Valid @RequestBody(required = false) CompleteSpeculativeRequest input
	) {
		companies.requireOwner(user, companyId);
		return speculative.completeSpeculation(
			companyId,
			sessionId,
			input == null ? "" : input.findingsSummary(),
			input != null && Boolean.TRUE.equals(input.consumed())
		);
	}
}
