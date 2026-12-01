package com.shiftwork.chat.message;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extracts structured {@code shiftwork-handoff} blocks from agent replies so one agent
 * can hand off work to another participating agent in a thread.
 */
@Component
public class ChatHandoffParser {

	private static final Pattern HANDOFF_BLOCK = Pattern.compile("(?s)```shiftwork-handoff\\s*(\\{.*?\\})\\s*```");

	private final ChatMentionResolver mentionResolver;
	private final JsonMapper json;

	public ChatHandoffParser(ChatMentionResolver mentionResolver, JsonMapper json) {
		this.mentionResolver = mentionResolver;
		this.json = NullSafe.requireNonNull(json, "json");
	}

	public record ParsedHandoff(String cleanBody, ChatParticipantAgent target, String brief) {}

	public ParsedHandoff parse(String rawOutput, List<ChatParticipantAgent> participants, UUID selfAgentId) {
		String safe = NullSafe.orEmpty(rawOutput);
		Matcher m = HANDOFF_BLOCK.matcher(safe);
		if (!m.find()) {
			return new ParsedHandoff(safe, null, null);
		}
		String jsonPayload = m.group(1);
		String clean = (safe.substring(0, m.start()) + safe.substring(m.end())).strip();
		try {
			JsonNode node = json.readTree(jsonPayload);
			String slug = node.path("toAgentSlug").asString("");
			String brief = node.path("brief").asString("");
			if (slug.isBlank()) return new ParsedHandoff(clean, null, null);
			var target = mentionResolver.matchParticipant(participants, slug)
				.filter(p -> !p.id().equals(selfAgentId))
				.orElse(null);
			return new ParsedHandoff(clean, target, brief);
		} catch (RuntimeException ex) {
			return new ParsedHandoff(safe, null, null);
		}
	}
}
