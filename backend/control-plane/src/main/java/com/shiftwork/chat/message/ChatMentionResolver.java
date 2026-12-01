package com.shiftwork.chat.message;

import com.shiftwork.api.ApiException;
import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.ChatThreadKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Resolves which participating agents should run in response to a human chat message,
 * handling 1:1 DMs, explicit target selections, {@code @slug} mentions, and {@code @Display Name} mentions.
 */
@Component
public class ChatMentionResolver {

	private static final Pattern MENTION_PATTERN = Pattern.compile("@([A-Za-z0-9][A-Za-z0-9_-]{0,79})");

	public List<ChatParticipantAgent> resolveHumanTargets(ChatThreadSummary thread, String body,
		List<UUID> explicitTargetAgentIds) {
		Map<UUID, ChatParticipantAgent> byId = new LinkedHashMap<>();
		for (ChatParticipantAgent p : NullSafe.orEmpty(thread.participantAgents())) {
			byId.put(p.id(), p);
		}
		if (thread.threadKind() == ChatThreadKind.AGENT_DM && thread.primaryAgentId() != null) {
			ChatParticipantAgent primary = byId.get(thread.primaryAgentId());
			if (primary == null) throw ApiException.notFound();
			if (primary.status() != AgentStatus.ACTIVE) {
				throw ApiException.conflict("AGENT_NOT_ACTIVE", primary.name() + " is not active.");
			}
			return List.of(primary);
		}

		Set<UUID> selected = new LinkedHashSet<>();
		for (UUID id : NullSafe.orEmpty(explicitTargetAgentIds)) {
			if (id == null) continue;
			if (!byId.containsKey(id)) {
				throw ApiException.invalid("INVALID_TARGET_AGENT", "Target agent does not participate in this thread.");
			}
			selected.add(id);
		}
		if (!TextUtils.isBlank(body)) {
			Matcher matcher = MENTION_PATTERN.matcher(body);
			while (matcher.find()) {
				matchParticipant(thread.participantAgents(), matcher.group(1))
					.ifPresent(p -> selected.add(p.id()));
			}
			String lowerBody = body.toLowerCase(Locale.ROOT);
			for (ChatParticipantAgent p : NullSafe.orEmpty(thread.participantAgents())) {
				if (lowerBody.contains("@" + p.name().toLowerCase(Locale.ROOT))) {
					selected.add(p.id());
				}
			}
		}

		if (selected.isEmpty()) return List.of();
		List<ChatParticipantAgent> resolved = new ArrayList<>(selected.size());
		for (UUID id : selected) {
			resolved.add(byId.get(id));
		}
		boolean anyActive = resolved.stream().anyMatch(p -> p.status() == AgentStatus.ACTIVE);
		if (!anyActive) {
			throw ApiException.conflict("AGENT_NOT_ACTIVE", "Target agent is paused or archived.");
		}
		return List.copyOf(resolved);
	}

	public Optional<ChatParticipantAgent> matchParticipant(List<ChatParticipantAgent> participants, String token) {
		if (TextUtils.isBlank(token)) return Optional.empty();
		String norm = token.strip().toLowerCase(Locale.ROOT);
		String normSlug = TextUtils.slugify(norm);
		for (ChatParticipantAgent p : NullSafe.orEmpty(participants)) {
			if (p.slug().equalsIgnoreCase(norm)
				|| TextUtils.slugify(p.name()).equals(normSlug)
				|| p.name().equalsIgnoreCase(norm)) {
				return Optional.of(p);
			}
		}
		return Optional.empty();
	}
}
