package com.shiftwork.chat;

import com.shiftwork.chat.message.ChatMentionResolver;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.ChatThreadKind;
import com.shiftwork.domain.Phase4HarnessModels.EventFilterStage;
import com.shiftwork.domain.Phase4HarnessModels.RouterAction;
import com.shiftwork.domain.Phase4HarnessModels.ThreadSubscription;
import com.shiftwork.run.Phase4HarnessService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 2-Stage Event Filter:
 * - Stage 1 (Deterministic): Zero-LLM checks (DM, explicit @mention/target, active ThreadSubscription,
 *   known casual chatter / cooldown).
 * - Stage 2 (Lightweight Semantic Classifier): Invoked ONLY when Stage 1 is ambiguous.
 */
@Service
public class EventFilterService {

	private static final Set<String> CASUAL_NOISE = Set.of(
		"ok", "okay", "k", "thanks", "thank you", "thx", "ty", "cool", "nice", "got it",
		"sounds good", "lgtm", "lol", "haha", "yep", "yes", "no", "np", "+1", "👍"
	);
	private static final Duration THREAD_COOLDOWN = Duration.ofSeconds(2);
	private static final int MAX_COOLDOWN_ENTRIES = 1000;

	private final ChatMentionResolver mentions;
	private final Phase4HarnessService harness;
	private final SemanticEventClassifier semanticClassifier;
	private final ConcurrentHashMap<String, Instant> lastRouteByThreadAgent = new ConcurrentHashMap<>();

	public EventFilterService(
		ChatMentionResolver mentions,
		Phase4HarnessService harness,
		SemanticEventClassifier semanticClassifier
	) {
		this.mentions = mentions;
		this.harness = harness;
		this.semanticClassifier = semanticClassifier;
	}

	public record FilterOutcome(
		EventFilterStage stage,
		RouterAction action,
		List<ChatParticipantAgent> targetAgents,
		List<ThreadSubscription> matchedSubscriptions,
		boolean llmInvoked,
		String reason,
		int latencyMs
	) {}

	public FilterOutcome evaluateHumanMessage(
		UUID companyId,
		ChatThreadSummary thread,
		String body,
		List<UUID> explicitTargetAgentIds
	) {
		long startNs = System.nanoTime();

		// Stage 1a: Explicit @mention, DM primary agent, or explicit targetAgentIds
		List<ChatParticipantAgent> explicitTargets = mentions.resolveHumanTargets(thread, body, explicitTargetAgentIds);
		if (!explicitTargets.isEmpty()) {
			return new FilterOutcome(
				EventFilterStage.STAGE_1_DETERMINISTIC,
				RouterAction.DISPATCH_WORKER_RUN,
				explicitTargets,
				List.of(),
				false,
				thread.threadKind() == ChatThreadKind.AGENT_DM
					? "Direct DM target matched"
					: "Explicit @mention or targetAgentIds matched",
				elapsedMs(startNs)
			);
		}

		// Stage 1b: Casual social chatter / empty noise -> skip immediately with zero LLM calls
		String normalized = normalizeChatter(body);
		if (normalized.isEmpty() || CASUAL_NOISE.contains(normalized)) {
			return new FilterOutcome(
				EventFilterStage.STAGE_1_DETERMINISTIC,
				RouterAction.IGNORE,
				List.of(),
				List.of(),
				false,
				"Stage 1 deterministic filter skipped non-actionable chatter",
				elapsedMs(startNs)
			);
		}

		// Stage 1c: Active Thread Subscriptions fast-path
		List<ThreadSubscription> activeSubs = harness.findActiveSubscriptions(companyId, thread.id(), thread.taskId());
		if (!activeSubs.isEmpty()) {
			List<ChatParticipantAgent> activeParticipants = thread.participantAgents() == null
				? List.of() : thread.participantAgents();
			List<ChatParticipantAgent> subTargets = activeSubs.stream()
				.map(sub -> activeParticipants.stream()
					.filter(p -> p.id().equals(sub.agentId()) && p.status() == AgentStatus.ACTIVE)
					.findFirst().orElse(null))
				.filter(java.util.Objects::nonNull)
				.toList();
			if (!subTargets.isEmpty()) {
				return new FilterOutcome(
					EventFilterStage.STAGE_1_DETERMINISTIC,
					RouterAction.ROUTE_TO_SUBSCRIBER,
					subTargets,
					activeSubs,
					false,
					"Stage 1 Thread Subscription fast-path matched " + subTargets.size() + " active subscriber(s)",
					elapsedMs(startNs)
				);
			}
		}

		// Stage 1d: General company channel without mentions/subscriptions -> deterministic skip unless question/ask
		List<ChatParticipantAgent> activeParticipants = (thread.participantAgents() == null ? List.<ChatParticipantAgent>of() : thread.participantAgents())
			.stream().filter(p -> p.status() == AgentStatus.ACTIVE).toList();
		if (activeParticipants.isEmpty()) {
			return new FilterOutcome(
				EventFilterStage.STAGE_1_DETERMINISTIC,
				RouterAction.IGNORE,
				List.of(),
				List.of(),
				false,
				"No active participant agents in thread",
				elapsedMs(startNs)
			);
		}
		if (thread.threadKind() == ChatThreadKind.COMPANY_CHANNEL && !looksPotentiallyAmbiguous(body)) {
			return new FilterOutcome(
				EventFilterStage.STAGE_1_DETERMINISTIC,
				RouterAction.IGNORE,
				List.of(),
				List.of(),
				false,
				"Stage 1 deterministic filter ignored unaddressed general chatter",
				elapsedMs(startNs)
			);
		}

		// Stage 2: Ambiguous event -> Lightweight Semantic Classifier
		var semantic = semanticClassifier.classify(thread, body, activeParticipants);
		if (semantic.action() == RouterAction.ANSWER_DIRECTLY) {
			return new FilterOutcome(
				EventFilterStage.STAGE_2_SEMANTIC,
				RouterAction.ANSWER_DIRECTLY,
				List.of(),
				List.of(),
				semantic.llmInvoked(),
				semantic.reason(),
				elapsedMs(startNs)
			);
		}
		if (semantic.action() == RouterAction.IGNORE || semantic.targetAgentId() == null) {
			return new FilterOutcome(
				EventFilterStage.STAGE_2_SEMANTIC,
				RouterAction.IGNORE,
				List.of(),
				List.of(),
				semantic.llmInvoked(),
				semantic.reason(),
				elapsedMs(startNs)
			);
		}
		ChatParticipantAgent chosen = activeParticipants.stream()
			.filter(p -> p.id().equals(semantic.targetAgentId()))
			.findFirst().orElse(null);
		if (chosen == null) {
			return new FilterOutcome(
				EventFilterStage.STAGE_2_SEMANTIC,
				RouterAction.IGNORE,
				List.of(),
				List.of(),
				semantic.llmInvoked(),
				"Semantic classifier target agent is not an active thread participant",
				elapsedMs(startNs)
			);
		}
		String cooldownKey = thread.id() + ":" + chosen.id();
		Instant now = Instant.now();
		if (lastRouteByThreadAgent.size() >= MAX_COOLDOWN_ENTRIES) {
			lastRouteByThreadAgent.entrySet().removeIf(
				entry -> Duration.between(entry.getValue(), now).compareTo(THREAD_COOLDOWN) >= 0);
			if (lastRouteByThreadAgent.size() >= MAX_COOLDOWN_ENTRIES) {
				lastRouteByThreadAgent.clear();
			}
		}
		Instant prev = lastRouteByThreadAgent.get(cooldownKey);
		if (prev != null && Duration.between(prev, now).compareTo(THREAD_COOLDOWN) < 0 && thread.threadKind() == ChatThreadKind.COMPANY_CHANNEL) {
			return new FilterOutcome(
				EventFilterStage.STAGE_1_DETERMINISTIC,
				RouterAction.IGNORE,
				List.of(),
				List.of(),
				false,
				"Stage 1 cooldown prevented duplicate rapid wakeup",
				elapsedMs(startNs)
			);
		}
		lastRouteByThreadAgent.put(cooldownKey, now);
		return new FilterOutcome(
			EventFilterStage.STAGE_2_SEMANTIC,
			semantic.action(),
			List.of(chosen),
			List.of(),
			semantic.llmInvoked(),
			semantic.reason(),
			elapsedMs(startNs)
		);
	}

	private static boolean looksPotentiallyAmbiguous(String body) {
		if (body == null) return false;
		String lower = body.toLowerCase(Locale.ROOT);
		return lower.contains("?") || lower.contains("please") || lower.contains("can someone")
			|| lower.contains("fix ") || lower.contains("build ") || lower.contains("deploy")
			|| lower.contains("investigate") || lower.contains("status") || lower.contains("progress")
			|| lower.contains("summary") || lower.contains("update");
	}

	private static String normalizeChatter(String body) {
		if (body == null) return "";
		return body.trim().toLowerCase(Locale.ROOT).replaceAll("[!.?]+$", "").trim();
	}

	private static int elapsedMs(long startNs) {
		return (int) Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
	}
}
