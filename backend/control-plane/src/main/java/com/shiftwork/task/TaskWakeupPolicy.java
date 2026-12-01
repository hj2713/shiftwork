package com.shiftwork.task;

import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.TaskActorType;
import com.shiftwork.domain.TaskStatus;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Deterministic 4-layer anti-loop wakeup evaluator for task threads and clarifications.
 */
@Component
public class TaskWakeupPolicy {

	public static final int MAX_HOP_DEPTH = 3;
	public static final int NO_PROGRESS_STRIKE_THRESHOLD = 2;
	private static final long BASE_BACKOFF_SECONDS = 120L;
	private static final long MAX_BACKOFF_SECONDS = 1800L;

	public enum DecisionKind {
		ALLOW,
		THROTTLE,
		SUPPRESS
	}

	public record Input(
		TaskStatus taskStatus,
		UUID activeRunId,
		UUID targetAgentId,
		AgentStatus targetAgentStatus,
		TaskActorType senderType,
		UUID senderAgentId,
		UUID sourceMessageRunId,
		int hopDepth,
		Set<UUID> ancestorAgentIds,
		int noProgressStreak,
		boolean forceHumanOverride
	) {}

	public record Decision(
		DecisionKind kind,
		String reasonCode,
		Duration backoff,
		int effectiveStreak
	) {
		public static Decision allow(int streak) {
			return new Decision(DecisionKind.ALLOW, null, Duration.ZERO, streak);
		}

		public static Decision throttle(Duration backoff, int streak) {
			return new Decision(DecisionKind.THROTTLE, "NO_PROGRESS_THROTTLE", backoff, streak);
		}

		public static Decision suppress(String reasonCode, int streak) {
			return new Decision(DecisionKind.SUPPRESS, reasonCode, Duration.ZERO, streak);
		}
	}

	public Decision evaluate(Input input) {
		if (input.taskStatus() == TaskStatus.DONE || input.taskStatus() == TaskStatus.CANCELLED) {
			return Decision.suppress("TERMINAL_TASK", input.noProgressStreak());
		}
		if (input.targetAgentStatus() != AgentStatus.ACTIVE) {
			return Decision.suppress("AGENT_NOT_ACTIVE", input.noProgressStreak());
		}

		// Layer 1: Self-comment and active-run suppression
		if (input.senderType() == TaskActorType.AGENT
			&& input.senderAgentId() != null
			&& input.senderAgentId().equals(input.targetAgentId())) {
			return Decision.suppress("SELF_COMMENT_SUPPRESSED", input.noProgressStreak());
		}
		if (input.sourceMessageRunId() != null && input.sourceMessageRunId().equals(input.activeRunId())) {
			return Decision.suppress("SAME_ACTIVE_RUN_SUPPRESSED", input.noProgressStreak());
		}

		boolean isHumanTrigger = input.forceHumanOverride() || input.senderType() == TaskActorType.USER;
		if (isHumanTrigger) {
			// Human comments and explicit manual wake overrides reset and bypass throttle & cycle guards
			return Decision.allow(0);
		}

		// Layer 4: Delegation / ping-pong cycle guard
		if (input.hopDepth() >= MAX_HOP_DEPTH) {
			return Decision.suppress("DELEGATION_HOP_LIMIT_REACHED", input.noProgressStreak());
		}
		if (input.ancestorAgentIds() != null && input.ancestorAgentIds().contains(input.targetAgentId())) {
			return Decision.suppress("DELEGATION_CYCLE_GUARD", input.noProgressStreak());
		}

		// Layer 3: 2-strike no-progress exponential backoff throttle (2m -> 4m -> 8m -> 16m -> 30m max)
		if (input.noProgressStreak() >= NO_PROGRESS_STRIKE_THRESHOLD) {
			int exp = Math.min(4, input.noProgressStreak() - NO_PROGRESS_STRIKE_THRESHOLD);
			long seconds = Math.min(MAX_BACKOFF_SECONDS, BASE_BACKOFF_SECONDS << exp);
			return Decision.throttle(Duration.ofSeconds(seconds), input.noProgressStreak());
		}

		return Decision.allow(input.noProgressStreak());
	}
}
