package com.shiftwork.task;

import com.shiftwork.chat.ChatService;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.TaskClarificationStatus;
import com.shiftwork.domain.TaskPhase2Models.TaskClarification;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Enriches task run prompts with recent {@code TASK_THREAD} discussion and clarification Q&amp;A.
 */
@Component
public class TaskContextPromptEnricher {

	private final ChatService chat;
	private final ObjectProvider<TaskClarificationService> clarificationsProvider;
	private final TaskService tasks;

	TaskContextPromptEnricher(ChatService chat, ObjectProvider<TaskClarificationService> clarificationsProvider,
		TaskService tasks) {
		this.chat = chat;
		this.clarificationsProvider = clarificationsProvider;
		this.tasks = tasks;
	}

	public String buildTaskContextSection(UUID companyId, UUID taskId) {
		if (companyId == null || taskId == null) return "";
		StringBuilder sb = new StringBuilder();

		TaskClarificationService clarificationService = clarificationsProvider == null
			? null : clarificationsProvider.getIfAvailable();
		List<TaskClarification> clarList = clarificationService == null
			? List.of() : clarificationService.listForPrompt(companyId, taskId);
		if (!clarList.isEmpty()) {
			sb.append("## Clarifications\n");
			int start = Math.max(0, clarList.size() - 10);
			for (int i = start; i < clarList.size(); i++) {
				TaskClarification c = clarList.get(i);
				sb.append("- [").append(c.status().name()).append("] ")
					.append(c.requestedByLabel()).append(" asked: ")
					.append(c.questionPayload().question());
				if (c.status() == TaskClarificationStatus.ANSWERED && c.answerPayload() != null) {
					String ans = !TextUtils.isBlank(c.answerPayload().selectedOption())
						? c.answerPayload().selectedOption()
						: c.answerPayload().answerText();
					sb.append(" -> Answer (by ").append(TextUtils.defaultIfBlank(c.resolvedByLabel(), "Resolver"))
						.append("): ").append(TextUtils.stripToEmpty(ans));
				}
				sb.append("\n");
			}
		}

		var threadOpt = chat.findTaskThread(companyId, taskId);
		if (threadOpt.isPresent()) {
			List<ChatMessage> msgs = chat.recentMessagesForPrompt(companyId, threadOpt.get().id(), 10);
			if (!msgs.isEmpty()) {
				if (!sb.isEmpty()) sb.append("\n");
				sb.append("## Recent Task Blackboard Discussion\n");
				for (ChatMessage m : msgs) {
					sb.append("- [").append(m.senderDisplayName()).append("]: ")
						.append(TextUtils.truncate(m.bodyText(), 1000)).append("\n");
				}
			}
		}
		return sb.toString();
	}

	public String buildTaskHeaderForThread(UUID companyId, UUID taskId) {
		if (companyId == null || taskId == null) return "";
		try {
			var detail = tasks.runtimeTask(companyId, taskId, null);
			StringBuilder sb = new StringBuilder("## Task Context\n");
			sb.append("- Key: ").append(detail.summary().issueKey()).append("\n");
			sb.append("- Title: ").append(detail.summary().title()).append("\n");
			sb.append("- Status: ").append(detail.summary().status()).append("\n");
			sb.append("- Contract Version: v").append(detail.summary().contractVersion()).append("\n");
			if (!TextUtils.isBlank(detail.description())) {
				sb.append("- Description: ").append(TextUtils.truncate(detail.description(), 2000)).append("\n");
			}
			if (!TextUtils.isBlank(detail.acceptanceCriteria())) {
				sb.append("- Acceptance Criteria:\n").append(TextUtils.truncate(detail.acceptanceCriteria(), 2000)).append("\n");
			}
			return sb.toString();
		} catch (RuntimeException ex) {
			return "";
		}
	}
}
