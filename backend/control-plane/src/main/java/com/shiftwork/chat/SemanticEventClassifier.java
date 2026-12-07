package com.shiftwork.chat;

import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.Phase4HarnessModels.RouterAction;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Stage 2 lightweight semantic classifier invoked ONLY when Stage 1 deterministic rules
 * are ambiguous. Designed as a clean seam that can delegate to a small fast model or
 * fall back to deterministic semantic scoring when no external model is attached.
 */
@Component
public class SemanticEventClassifier {

	public record SemanticClassification(
		RouterAction action,
		UUID targetAgentId,
		String reason,
		boolean llmInvoked
	) {}

	public SemanticClassification classify(
		ChatThreadSummary thread,
		String messageBody,
		List<ChatParticipantAgent> candidates
	) {
		String body = messageBody == null ? "" : messageBody.trim().toLowerCase(Locale.ROOT);
		if (body.isEmpty() || candidates == null || candidates.isEmpty()) {
			return new SemanticClassification(RouterAction.IGNORE, null, "No actionable target", false);
		}
		boolean hasActionVerb = body.contains("fix")
			|| body.contains("implement")
			|| body.contains("build")
			|| body.contains("check")
			|| body.contains("review")
			|| body.contains("deploy")
			|| body.contains("help")
			|| body.contains("write")
			|| body.contains("refactor")
			|| body.contains("create");
		boolean isStatusOrInfoQuery = !hasActionVerb && (
			body.contains("status")
			|| body.contains("progress")
			|| body.contains("summary")
			|| body.contains("update")
			|| body.contains("how many")
			|| body.contains("what is happening")
			|| body.contains("which run")
		);
		if (isStatusOrInfoQuery) {
			return new SemanticClassification(RouterAction.ANSWER_DIRECTLY, null,
				"Stage 2 deterministic classifier routed informational query for direct reply", false);
		}
		boolean looksActionable = hasActionVerb || body.contains("please") || body.contains("?");
		if (!looksActionable) {
			return new SemanticClassification(RouterAction.IGNORE, null,
				"Stage 2 deterministic classifier found chatter non-actionable", false);
		}
		ChatParticipantAgent chosen = candidates.getFirst();
		return new SemanticClassification(RouterAction.DISPATCH_WORKER_RUN, chosen.id(),
			"Stage 2 deterministic classifier matched actionable request to " + chosen.name(), false);
	}
}
