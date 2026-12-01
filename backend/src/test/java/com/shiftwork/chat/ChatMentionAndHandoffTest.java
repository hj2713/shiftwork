package com.shiftwork.chat;

import com.shiftwork.api.ApiException;
import com.shiftwork.chat.message.ChatHandoffParser;
import com.shiftwork.chat.message.ChatMentionResolver;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.ChatThreadKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ChatMentionAndHandoffTest {

	private final ChatMentionResolver mentions = new ChatMentionResolver();
	private final ChatHandoffParser handoffParser = new ChatHandoffParser(mentions, JsonMapper.builder().build());

	@Test
	void resolvesSlugAndDisplayNameMentionsInMultiAgentChannels() {
		UUID researcherId = UUID.randomUUID();
		UUID writerId = UUID.randomUUID();
		var researcher = new ChatParticipantAgent(researcherId, "Lead Researcher", "lead-researcher",
			"Research", AgentStatus.ACTIVE, "cap-v1", "cobalt");
		var writer = new ChatParticipantAgent(writerId, "Tech Writer", "tech-writer",
			"Writer", AgentStatus.PAUSED, "cap-v1", "amber");
		var channel = new ChatThreadSummary(UUID.randomUUID(), UUID.randomUUID(), ChatThreadKind.COMPANY_CHANNEL,
			"General", null, null, List.of(researcher, writer), 0L, null, Instant.now());

		var targets = mentions.resolveHumanTargets(channel, "Hey @lead-researcher and @Tech Writer check this", null);
		assertEquals(2, targets.size());

		var pausedOnly = new ChatThreadSummary(UUID.randomUUID(), UUID.randomUUID(), ChatThreadKind.COMPANY_CHANNEL,
			"General", null, null, List.of(writer), 0L, null, Instant.now());
		assertThrows(ApiException.class,
			() -> mentions.resolveHumanTargets(pausedOnly, "Ping @tech-writer", null));
	}

	@Test
	void parsesHandoffBlockAndRejectsSelfHandoffs() {
		UUID researcherId = UUID.randomUUID();
		UUID writerId = UUID.randomUUID();
		var researcher = new ChatParticipantAgent(researcherId, "Researcher", "researcher",
			"Research", AgentStatus.ACTIVE, "cap-v1", "cobalt");
		var writer = new ChatParticipantAgent(writerId, "Writer", "writer",
			"Writer", AgentStatus.ACTIVE, "cap-v1", "amber");
		List<ChatParticipantAgent> participants = List.of(researcher, writer);

		String raw = "Findings attached.\n```shiftwork-handoff\n{\"toAgentSlug\":\"writer\",\"brief\":\"Draft post\"}\n```";
		var parsed = handoffParser.parse(raw, participants, researcherId);
		assertEquals("Findings attached.", parsed.cleanBody());
		assertNotNull(parsed.target());
		assertEquals(writerId, parsed.target().id());
		assertEquals("Draft post", parsed.brief());

		String selfRaw = "Done.\n```shiftwork-handoff\n{\"toAgentSlug\":\"researcher\",\"brief\":\"Loop\"}\n```";
		var selfParsed = handoffParser.parse(selfRaw, participants, researcherId);
		assertNull(selfParsed.target());
	}
}
