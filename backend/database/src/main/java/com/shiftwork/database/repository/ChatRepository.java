package com.shiftwork.database.repository;

import com.shiftwork.domain.ChatModels.*;
import com.shiftwork.domain.ChatSenderKind;
import com.shiftwork.domain.ChatThreadKind;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChatRepository extends ShiftworkRepository {
	record ChatRunContext(
		UUID runId,
		UUID companyId,
		UUID chatThreadId,
		UUID chatMessageId,
		UUID parentRunId,
		UUID traceId,
		UUID agentId,
		String agentName,
		int hopDepth,
		UUID requestedByUserId
	) {}

	record DmThreadResult(ChatThreadSummary thread, boolean created) {}

	List<ChatThreadSummary> listThreads(UUID companyId, UUID ownerUserId, ChatThreadKind kind, UUID agentId);

	Optional<ChatThreadSummary> findThread(UUID companyId, UUID ownerUserId, UUID threadId);

	Optional<ChatThreadSummary> findDmThread(UUID companyId, UUID ownerUserId, UUID primaryAgentId);

	DmThreadResult findOrCreateDmThread(UUID id, UUID companyId, UUID ownerUserId,
		UUID primaryAgentId, UUID taskId, String title);

	ChatThreadSummary createThread(UUID id, UUID companyId, UUID ownerUserId, ChatThreadKind kind,
		UUID primaryAgentId, UUID taskId, String title, List<UUID> participantAgentIds);

	Optional<ChatThreadSummary> updateThread(UUID companyId, UUID ownerUserId, UUID threadId,
		String title, List<UUID> participantAgentIds);

	int countCompanyAgents(UUID companyId, List<UUID> agentIds);

	List<ChatParticipantAgent> listThreadParticipants(UUID companyId, UUID threadId);

	List<ChatMessage> listMessages(UUID companyId, UUID threadId, long afterSeq, int limit);

	ChatMessage appendMessage(UUID id, UUID companyId, UUID threadId, ChatSenderKind senderKind,
		UUID senderUserId, UUID senderAgentId, UUID replyToMessageId, UUID runId, int hopDepth,
		String bodyText, UUID handoffTargetAgentId);

	Optional<ChatMessage> findMessage(UUID companyId, UUID messageId);

	boolean linkMessageTask(UUID companyId, UUID messageId, UUID taskId);

	List<AgentTraceSpan> listThreadTraces(UUID companyId, UUID threadId);

	List<AgentTraceSpan> listActiveThreadTraces(UUID companyId, UUID threadId);

	Optional<ChatRunContext> findChatRunContext(UUID runId);

	void updateRunToolCallsSummary(UUID companyId, UUID runId, List<ToolCallTraceSummary> toolCalls);

	void updateRunLogStorageUri(UUID companyId, UUID runId, String storageUri);

	Optional<String> findRunLogStorageUri(UUID companyId, UUID runId);
}
