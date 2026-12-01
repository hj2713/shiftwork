package com.shiftwork.chat;

import com.shiftwork.chat.orchestration.ChatPromptBuilder;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.tool.gmail.GmailToolAdapter;
import com.shiftwork.tools.GmailReadService;
import com.shiftwork.tools.ToolGrantService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatPromptBuilderTest {

	@Test
	void includesReplyToMessageContextEvenWhenReferencedMessageIsOlderThanRecentWindow() {
		ToolGrantService toolGrants = mock(ToolGrantService.class);
		GmailReadService gmail = mock(GmailReadService.class);
		GmailToolAdapter gmailToolAdapter = new GmailToolAdapter("https://gmail.googleapis.com",
			JsonMapper.builder().build(), null, s -> s);
		UUID agentId = UUID.randomUUID();
		when(toolGrants.mintRunCapabilities(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(agentId)))
			.thenReturn(Optional.empty());

		ChatPromptBuilder builder = new ChatPromptBuilder(toolGrants, gmail, gmailToolAdapter);
		UUID companyId = UUID.randomUUID();
		UUID threadId = UUID.randomUUID();
		UUID oldMessageId = UUID.randomUUID();
		UUID replyMsgId = UUID.randomUUID();
		Instant now = Instant.now();

		var settings = AgentSettings.defaults("Writer", "Technical Writer");
		var agent = new AgentProfile(agentId, companyId, UUID.randomUUID(), "Owner", null, null, settings, now, now);

		var participant = new ChatParticipantAgent(agentId, "Writer", "writer", "Technical Writer",
			AgentStatus.ACTIVE, "cap-v1", "cobalt");
		var thread = new ChatThreadSummary(threadId, companyId, ChatThreadKind.AGENT_DM, "Writer",
			agentId, null, List.of(participant), 25L, "Move launch to Thursday", now);

		var olderMsg = new ChatMessage(oldMessageId, threadId, 1L, ChatSenderKind.AGENT, null, agentId,
			"Writer", null, null, 0, "Original schedule: Launch is Tuesday.", null, null, now);
		var recentReply = new ChatMessage(replyMsgId, threadId, 25L, ChatSenderKind.HUMAN, UUID.randomUUID(), null,
			"Owner", oldMessageId, null, 0, "Actually move this to Thursday.", null, null, now);

		var built = builder.build(companyId, agent, List.of(), thread, List.of(recentReply), 0, RunTrigger.CHAT,
			recentReply.bodyText(), Map.of(oldMessageId, olderMsg, replyMsgId, recentReply), replyMsgId);

		assertTrue(built.promptBody().contains("## Replying To\n[Writer]: Original schedule: Launch is Tuesday."),
			built.promptBody());
		assertTrue(built.promptBody().contains("[Owner (replying to Writer: \"Original schedule: Launch is Tuesday.\")]: Actually move this to Thursday."),
			built.promptBody());
	}
}
