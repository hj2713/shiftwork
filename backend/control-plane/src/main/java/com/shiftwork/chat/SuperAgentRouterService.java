package com.shiftwork.chat;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.company.CompanyService;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.Phase4HarnessModels.*;
import com.shiftwork.run.Phase4HarnessService;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lightweight persistent Company Router: separates fast chat triage & routing decisions
 * from heavy isolated worktree Worker runs.
 */
@Service
public class SuperAgentRouterService {

	private final CompanyService companies;
	private final ChatService chat;
	private final EventFilterService eventFilter;
	private final Phase4HarnessService harness;
	private final ChatRunOrchestrator orchestrator;

	public SuperAgentRouterService(
		CompanyService companies,
		ChatService chat,
		EventFilterService eventFilter,
		Phase4HarnessService harness,
		ChatRunOrchestrator orchestrator
	) {
		this.companies = companies;
		this.chat = chat;
		this.eventFilter = eventFilter;
		this.harness = harness;
		this.orchestrator = orchestrator;
	}

	public record TriageOutcome(
		RouterDecision decision,
		ChatRunOrchestrator.PostChatMessageResponse postResponse
	) {}

	@Transactional
	public TriageOutcome triageAndRoute(
		AuthenticatedUser user,
		UUID companyId,
		UUID threadId,
		String body,
		List<UUID> targetAgentIds,
		UUID replyToMessageId,
		boolean executeDispatch
	) {
		companies.requireOwner(user, companyId);
		ChatThreadSummary thread = chat.getThread(user, companyId, threadId);
		if (executeDispatch) {
			var post = orchestrator.postHumanMessage(user, companyId, threadId, body, targetAgentIds, replyToMessageId);
			List<RouterDecision> recent = harness.listRouterDecisions(companyId, 1);
			RouterDecision latest = recent.isEmpty() ? null : recent.getFirst();
			return new TriageOutcome(latest, post);
		}
		var outcome = eventFilter.evaluateHumanMessage(companyId, thread, body, targetAgentIds);
		UUID targetId = outcome.targetAgents().isEmpty() ? null : outcome.targetAgents().getFirst().id();
		RouterDecision recorded = harness.recordRouterDecision(
			companyId, threadId, thread.taskId(), null,
			outcome.stage(), outcome.action(), targetId, null,
			outcome.reason(), outcome.llmInvoked(), outcome.latencyMs());
		return new TriageOutcome(recorded, null);
	}

	public List<RouterDecision> listDecisions(AuthenticatedUser user, UUID companyId, int limit) {
		companies.requireOwner(user, companyId);
		return harness.listRouterDecisions(companyId, limit);
	}
}
