package com.shiftwork.chat.orchestration;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.ChatModels.*;
import com.shiftwork.domain.ChatThreadKind;
import com.shiftwork.domain.RunTrigger;
import com.shiftwork.domain.ToolCapabilityFlag;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.governance.AgentMemoryService;
import com.shiftwork.governance.TieredMemoryService;
import com.shiftwork.task.TaskContextPromptEnricher;
import com.shiftwork.tool.gmail.GmailToolAdapter;
import com.shiftwork.tools.GmailReadService;
import com.shiftwork.tools.ToolGrantService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Compiles agent instructions, authorized tool context, multi-agent room rosters,
 * and recent conversation history into execution prompts for chat runs.
 */
@Component
public class ChatPromptBuilder {

	public static final int MAX_HOP_DEPTH = 3;

	private final ToolGrantService toolGrants;
	private final GmailReadService gmail;
	private final GmailToolAdapter gmailToolAdapter;
	private final AgentMemoryService agentMemories;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private TieredMemoryService tieredMemory;
	private final ObjectProvider<TaskContextPromptEnricher> taskEnricherProvider;
	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.shiftwork.run.Phase4HarnessService phase4Harness;

	@Autowired
	public ChatPromptBuilder(ToolGrantService toolGrants, GmailReadService gmail, GmailToolAdapter gmailToolAdapter,
		ObjectProvider<AgentMemoryService> agentMemoriesProvider,
		ObjectProvider<TaskContextPromptEnricher> taskEnricherProvider) {
		this.toolGrants = toolGrants;
		this.gmail = gmail;
		this.gmailToolAdapter = gmailToolAdapter;
		this.agentMemories = agentMemoriesProvider == null ? null : agentMemoriesProvider.getIfAvailable();
		this.taskEnricherProvider = taskEnricherProvider;
	}

	public ChatPromptBuilder(ToolGrantService toolGrants, GmailReadService gmail, GmailToolAdapter gmailToolAdapter,
		ObjectProvider<AgentMemoryService> agentMemoriesProvider) {
		this(toolGrants, gmail, gmailToolAdapter, agentMemoriesProvider, null);
	}

	public ChatPromptBuilder(ToolGrantService toolGrants, GmailReadService gmail, GmailToolAdapter gmailToolAdapter) {
		this(toolGrants, gmail, gmailToolAdapter, null, null);
	}

	public record BuiltPrompt(
		String compiledInstructions,
		String promptBody,
		List<ToolCallTraceSummary> toolTrace,
		List<RunLogEntry> initialLogs
	) {}

	public BuiltPrompt build(UUID companyId, AgentProfile agent, List<AgentProfile.Instruction> instructions,
		ChatThreadSummary thread, List<ChatMessage> history, int hopDepth, RunTrigger trigger, String focusPrompt) {
		return build(companyId, agent, instructions, thread, history, hopDepth, trigger, focusPrompt, Map.of(), null);
	}

	public BuiltPrompt build(UUID companyId, AgentProfile agent, List<AgentProfile.Instruction> instructions,
		ChatThreadSummary thread, List<ChatMessage> history, int hopDepth, RunTrigger trigger, String focusPrompt,
		Map<UUID, ChatMessage> replyTargets, UUID triggerMessageId) {
		String compiled = compileInstructions(instructions);
		if (tieredMemory != null) {
			String tieredBlock = tieredMemory.buildBudgetedMemoryBlock(companyId, agent.id(),
				TieredMemoryService.CORE_MEMORY_BYTE_BUDGET);
			if (!tieredBlock.isBlank()) {
				compiled = compiled.isBlank() ? tieredBlock : compiled + "\n\n" + tieredBlock;
			}
		} else if (agentMemories != null) {
			var memories = agentMemories.runtimeMemories(companyId, agent.id());
			if (!memories.isEmpty()) {
				StringBuilder mem = new StringBuilder(compiled);
				for (var entry : memories) {
					if (!mem.isEmpty()) mem.append("\n\n");
					mem.append("## Working memory: ").append(entry.memoryKey()).append("\n\n").append(entry.content());
				}
				compiled = mem.toString();
			}
		}

		compiled = appendRichPartGuidance(compiled);
		if (thread.threadKind() == ChatThreadKind.TASK_THREAD) {
			compiled = compiled + "\n\n## Channel Context: TASK_LOG\nFormat progress as structured milestone updates tied to verifiable deliverables or feature_list.json items.";
		} else {
			compiled = compiled + "\n\n## Channel Context: CHAT_CHANNEL\nFormat your reply as a concise, conversational human summary suitable for a chat channel.";
		}

		List<ToolCallTraceSummary> toolTrace = new ArrayList<>();
		List<RunLogEntry> initialLogs = new ArrayList<>();
		String toolContext = buildAuthorizedToolContext(companyId, agent, focusPrompt, toolTrace, initialLogs);

		StringBuilder prompt = new StringBuilder();
		if (thread.threadKind() == ChatThreadKind.TASK_THREAD && thread.taskId() != null && taskEnricherProvider != null) {
			var enricher = taskEnricherProvider.getIfAvailable();
			if (enricher != null) {
				String taskHeader = enricher.buildTaskHeaderForThread(companyId, thread.taskId());
				if (!taskHeader.isBlank()) {
					prompt.append(taskHeader).append("\n");
				}
			}
			if (phase4Harness != null) {
				var graph = phase4Harness.traverseReferenceGraph(
					companyId, com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.TASK,
					thread.taskId().toString(), 2);
				if (!graph.links().isEmpty()) {
					prompt.append("## Related Deliverables (Reference Graph)\n");
					for (var link : graph.links().stream().limit(12).toList()) {
						prompt.append("- ").append(link.sourceType()).append(":").append(link.sourceId())
							.append(" --[").append(link.relation()).append("]--> ")
							.append(link.targetType()).append(":").append(link.targetId()).append("\n");
					}
					prompt.append("\n");
				}
			}
		}
		if (thread.threadKind() != ChatThreadKind.AGENT_DM && thread.participantAgents().size() > 1) {
			prompt.append("## Multi-Agent Room\nThread: ").append(thread.title())
				.append("\nYour slug: ").append(TextUtils.slugify(agent.settings().name()))
				.append("\nParticipants:\n");
			for (ChatParticipantAgent p : thread.participantAgents()) {
				if (!p.id().equals(agent.id())) {
					prompt.append("- ").append(p.name()).append(" (slug: ").append(p.slug())
						.append(", role: ").append(p.jobTitle()).append(", status: ").append(p.status()).append(")\n");
				}
			}
			prompt.append("\nIf you need another participant to continue after your reply (current hop ")
				.append(hopDepth).append(" of ").append(MAX_HOP_DEPTH)
				.append("), append a fenced block at the very end:\n```shiftwork-handoff\n{\"toAgentSlug\":\"target-slug\",\"brief\":\"What they should do next.\"}\n```\n\n");
		}
		if (!toolContext.isEmpty()) {
			prompt.append(toolContext);
		}
		Map<UUID, ChatMessage> targets = replyTargets == null ? Map.of() : replyTargets;
		ChatMessage triggerMsg = findTriggerMessage(history, targets, triggerMessageId);
		if (trigger == RunTrigger.CHAT && triggerMsg != null && triggerMsg.replyToMessageId() != null) {
			ChatMessage replyTarget = targets.get(triggerMsg.replyToMessageId());
			if (replyTarget != null) {
				prompt.append("## Replying To\n[")
					.append(replyTarget.senderDisplayName())
					.append("]: ")
					.append(TextUtils.truncate(replyTarget.bodyText(), 2000))
					.append("\n\n");
			}
		}
		prompt.append("## Recent Conversation\n");
		for (ChatMessage m : NullSafe.orEmpty(history)) {
			ChatMessage replyTarget = m.replyToMessageId() == null ? null : targets.get(m.replyToMessageId());
			if (replyTarget != null) {
				prompt.append("[").append(m.senderDisplayName())
					.append(" (replying to ").append(replyTarget.senderDisplayName())
					.append(": \"").append(TextUtils.truncate(TextUtils.singleLine(replyTarget.bodyText()), 180))
					.append("\")]: ").append(m.bodyText()).append("\n");
			} else {
				prompt.append("[").append(m.senderDisplayName()).append("]: ").append(m.bodyText()).append("\n");
			}
		}
		if (!TextUtils.isBlank(focusPrompt) && trigger == RunTrigger.HANDOFF) {
			prompt.append("\n## Handoff Brief\n").append(focusPrompt).append("\n");
		}
		return new BuiltPrompt(compiled, prompt.toString(), List.copyOf(toolTrace), List.copyOf(initialLogs));
	}

	private static ChatMessage findTriggerMessage(List<ChatMessage> history, Map<UUID, ChatMessage> targets,
		UUID triggerMessageId) {
		if (triggerMessageId == null) return null;
		for (ChatMessage m : NullSafe.orEmpty(history)) {
			if (triggerMessageId.equals(m.id())) return m;
		}
		return targets.get(triggerMessageId);
	}

	private String compileInstructions(List<AgentProfile.Instruction> instructions) {
		StringBuilder compiled = new StringBuilder();
		for (var file : NullSafe.orEmpty(instructions)) {
			if (!TextUtils.isBlank(file.content())) {
				compiled.append("## ").append(file.filename()).append("\n\n").append(file.content()).append("\n\n");
			}
		}
		return compiled.toString();
	}

	private static String appendRichPartGuidance(String compiled) {
		String guidance = """
			## Rich Output Parts (Optional)

			When returning structured tables, charts, KPI metric cards, or dashboards, you may emit fenced `shiftwork-part` JSON blocks (`version: 1`, allowed types: `table`, `chart`, `metric_cards`, `dashboard`). Never emit HTML or JavaScript. Keep prose outside the block so plain-text fallback stays readable.""";
		return compiled.isBlank() ? guidance : compiled + "\n\n" + guidance;
	}

	private String buildAuthorizedToolContext(UUID companyId, AgentProfile agent, String focusPrompt,
		List<ToolCallTraceSummary> toolTrace, List<RunLogEntry> initialLogs) {
		UUID preRunNonce = UUID.randomUUID();
		var mintedOpt = toolGrants.mintRunCapabilities(preRunNonce, agent.id());
		if (mintedOpt.isEmpty() || mintedOpt.get().grantedTools().isEmpty()) {
			return "";
		}
		var minted = mintedOpt.get();
		StringBuilder toolContext = new StringBuilder("## Authorized Tools\n");
		for (var tool : minted.grantedTools()) {
			if (tool.toolKind() == ToolKind.GMAIL_READONLY
				&& ToolCapabilityFlag.hasCapability(tool.capabilityMask(), ToolCapabilityFlag.GMAIL_READ_METADATA)) {
				toolContext.append("- Gmail read-only access for ").append(tool.accountLabel()).append("\n");
				if (gmailToolAdapter.shouldAutoInvokeForPrompt(focusPrompt)) {
					try {
						String query = focusPrompt == null ? "" : focusPrompt.replaceAll("@[A-Za-z0-9_-]+", "").strip();
						var res = gmail.searchRecent(minted.capabilityToken(), tool.toolConnectionId(),
							agent.responsibleUserId(), companyId, agent.id(), query, 5);
						toolTrace.add(res.traceSummary());
						initialLogs.add(new RunLogEntry(Instant.now(), "tool_call",
							"Gmail (" + res.accountLabel() + "): " + res.traceSummary().summary()));
						if (!res.messages().isEmpty()) {
							toolContext.append("\n### Recent Gmail Messages (").append(res.accountLabel()).append(")\n");
							for (var m : res.messages()) {
								toolContext.append("- From: ").append(m.from())
									.append(" | Subject: ").append(m.subject())
									.append(" | Date: ").append(m.date())
									.append("\n  Snippet: ").append(m.snippet()).append("\n");
								if (!TextUtils.isBlank(m.bodyExcerpt())) {
									toolContext.append("  Body: ").append(m.bodyExcerpt()).append("\n");
								}
							}
						}
					} catch (RuntimeException ex) {
						toolTrace.add(new ToolCallTraceSummary(ToolKind.GMAIL_READONLY, "SEARCH",
							tool.accountLabel(), false, ex.getMessage()));
						initialLogs.add(new RunLogEntry(Instant.now(), "tool_error",
							"Gmail access blocked: " + ex.getMessage()));
					}
				}
			}
		}
		toolContext.append("\n");
		return toolContext.toString();
	}
}
