package com.shiftwork.chat;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.message.ChatHandoffParser;
import com.shiftwork.chat.message.ChatMentionResolver;
import com.shiftwork.chat.orchestration.ChatPromptBuilder;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.ChatRepository.ChatRunContext;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ChatModels.*;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.RunTrigger;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.run.RunLifecycleListener;
import com.shiftwork.run.RunService;
import com.shiftwork.security.OutputRedactor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ChatRunOrchestrator implements RunLifecycleListener {

	private static final int PROMPT_HISTORY_LIMIT = 20;

	private final ChatService chat;
	private final ChatStreamService streams;
	private final com.shiftwork.company.CompanyService companies;
	private final AgentService agents;
	private final RunService runs;
	private final ChatMentionResolver mentions;
	private final ChatHandoffParser handoffParser;
	private final ChatPromptBuilder promptBuilder;
	private final OutputRedactor redactor;
	private final JsonMapper json;

	private final ConcurrentHashMap<UUID, ChatRunContext> runContextCache = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<RunLogEntry>> logBuffers = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, AtomicInteger> tokenSequences = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, OutputRedactor.StreamRedactor> streamRedactors = new ConcurrentHashMap<>();

	ChatRunOrchestrator(ChatService chat, ChatStreamService streams, com.shiftwork.company.CompanyService companies,
		AgentService agents, RunService runs, ChatMentionResolver mentions, ChatHandoffParser handoffParser,
		ChatPromptBuilder promptBuilder, OutputRedactor redactor, JsonMapper json) {
		this.chat = chat;
		this.streams = streams;
		this.companies = companies;
		this.agents = agents;
		this.runs = runs;
		this.mentions = mentions;
		this.handoffParser = handoffParser;
		this.promptBuilder = promptBuilder;
		this.redactor = redactor;
		this.json = json;
	}

	public record PostChatMessageResponse(ChatMessage userMessage, List<ChatTriggeredRun> triggeredRuns) {}

	public PostChatMessageResponse postHumanMessage(AuthenticatedUser user, UUID companyId, UUID threadId,
		String body, List<UUID> targetAgentIds, UUID replyToMessageId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		ChatThreadSummary thread = chat.getThread(user, companyId, threadId);
		if (replyToMessageId != null) {
			var reply = chat.findMessage(companyId, replyToMessageId).orElseThrow(ApiException::notFound);
			if (!threadId.equals(reply.threadId())) {
				throw ApiException.notFound();
			}
		}

		List<ChatParticipantAgent> targets = mentions.resolveHumanTargets(thread, body, targetAgentIds);
		ChatMessage userMessage = chat.appendHumanMessage(companyId, threadId, ownerId, body, replyToMessageId);
		streams.emitMessage(threadId, userMessage);

		List<ChatTriggeredRun> triggered = new ArrayList<>();
		for (ChatParticipantAgent target : targets) {
			if (target.status() != AgentStatus.ACTIVE) {
				ChatMessage note = chat.appendSystemMessage(companyId, threadId, userMessage.id(), null, 0,
					target.name() + " is " + target.status().name().toLowerCase(Locale.ROOT) + " and did not run.");
				streams.emitMessage(threadId, note);
				continue;
			}
			var run = enqueueChatRun(companyId, thread, userMessage.id(), ownerId, target.id(),
				null, null, 0, RunTrigger.CHAT, body);
			triggered.add(new ChatTriggeredRun(run.id(), target.id(), target.name(), run.status(), 0,
				findTraceId(run.id())));
		}
		return new PostChatMessageResponse(userMessage, List.copyOf(triggered));
	}

	public CancelChatRunsResponse cancelThreadRuns(AuthenticatedUser user, UUID companyId, UUID threadId,
		List<UUID> runIds, boolean cancelQueued) {
		UUID ownerId = companies.requireOwner(user, companyId);
		chat.getThread(user, companyId, threadId);
		var batch = runs.cancelChatThreadRuns(ownerId, companyId, threadId, runIds, cancelQueued);
		List<AgentTraceSpan> traces = chat.listTraces(user, companyId, threadId);
		Map<UUID, AgentTraceSpan> byRunId = new LinkedHashMap<>();
		for (AgentTraceSpan span : traces) {
			byRunId.put(span.runId(), span);
		}

		List<AgentTraceSpan> stoppingRuns = new ArrayList<>();
		List<AgentTraceSpan> cancelledRuns = new ArrayList<>();
		List<AgentTraceSpan> newlyStopping = new ArrayList<>();
		List<AgentTraceSpan> newlyCancelled = new ArrayList<>();

		for (var outcome : batch.outcomes()) {
			AgentTraceSpan span = byRunId.get(outcome.runId());
			if (span == null) continue;
			if (outcome.statusAfter() == RunStatus.RUNNING) {
				stoppingRuns.add(span);
				if (outcome.newlyRequestedCancel()) {
					newlyStopping.add(span);
				}
			} else if (outcome.statusAfter() == RunStatus.CANCELLED && outcome.newlyCancelled()) {
				cancelledRuns.add(span);
				newlyCancelled.add(span);
			}
		}

		List<AgentTraceSpan> remainingQueuedRuns = new ArrayList<>();
		for (UUID queuedId : batch.remainingQueuedRunIds()) {
			AgentTraceSpan span = byRunId.get(queuedId);
			if (span != null) {
				remainingQueuedRuns.add(span);
			}
		}

		ChatMessage systemMessage = null;
		if (!newlyStopping.isEmpty() || !newlyCancelled.isEmpty()) {
			String summary = buildCancelSummary(newlyStopping, newlyCancelled, remainingQueuedRuns);
			systemMessage = chat.appendSystemMessage(companyId, threadId, null, null, 0, summary);
			streams.emitMessage(threadId, systemMessage);
		}
		return new CancelChatRunsResponse(threadId, cancelQueued, stoppingRuns, cancelledRuns,
			remainingQueuedRuns, systemMessage);
	}

	private com.shiftwork.domain.TaskRun enqueueChatRun(UUID companyId, ChatThreadSummary thread,
		UUID triggerMessageId, UUID requestedByUserId, UUID agentId, UUID parentRunId, UUID traceId,
		int hopDepth, RunTrigger trigger, String focusPrompt) {
		AgentProfile agent = agents.runtimeAgent(companyId, agentId);
		List<AgentProfile.Instruction> instructions = agents.runtimeInstructions(agentId);
		List<ChatMessage> history = chat.recentMessagesForPrompt(companyId, thread.id(), PROMPT_HISTORY_LIMIT);
		Map<UUID, ChatMessage> replyTargets = resolveReplyTargets(companyId, thread.id(), history, triggerMessageId);

		var built = promptBuilder.build(companyId, agent, instructions, thread, history, hopDepth, trigger,
			focusPrompt, replyTargets, triggerMessageId);
		var created = runs.createChatRun(companyId, agentId, requestedByUserId, thread.id(),
			triggerMessageId, parentRunId, traceId, hopDepth, trigger,
			thread.title(), built.compiledInstructions(), built.promptBody());

		if (!built.toolTrace().isEmpty()) {
			chat.updateRunToolCallsSummary(companyId, created.id(), built.toolTrace());
			for (var t : built.toolTrace()) {
				streams.emitRunTool(thread.id(), created.id(), agentId, agent.settings().name(), t);
			}
		}

		UUID effectiveTraceId = traceId == null ? created.id() : traceId;
		var ctx = new ChatRunContext(created.id(), companyId, thread.id(), triggerMessageId,
			parentRunId, effectiveTraceId, agentId, agent.settings().name(), hopDepth, requestedByUserId);
		runContextCache.put(created.id(), ctx);
		var buf = logBuffers.computeIfAbsent(created.id(), ignored -> new CopyOnWriteArrayList<>());
		buf.add(new RunLogEntry(Instant.now(), "prompt_assembled",
			redactor.redact("Prompt prepared for " + agent.settings().name() + " (hop " + hopDepth + "): "
				+ TextUtils.truncate(focusPrompt, 400))));
		buf.addAll(built.initialLogs());

		streams.emitRunStarted(thread.id(), created.id(), parentRunId, effectiveTraceId,
			agentId, agent.settings().name(), hopDepth, created.status());
		return created;
	}

	@Override
	public void onRunStarted(UUID companyId, UUID runId) {
		resolveContext(runId).ifPresent(ctx -> streams.emitRunStarted(
			ctx.chatThreadId(), ctx.runId(), ctx.parentRunId(), ctx.traceId(),
			ctx.agentId(), ctx.agentName(), ctx.hopDepth(), RunStatus.RUNNING));
	}

	@Override
	public void onRunCancelling(UUID companyId, UUID runId) {
		resolveContext(runId).ifPresent(ctx -> {
			var buf = logBuffers.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>());
			buf.add(new RunLogEntry(Instant.now(), "cancel_requested", "Cancellation requested by owner."));
			streams.emitRunStatus(ctx.chatThreadId(), ctx.runId(), ctx.parentRunId(), ctx.traceId(),
				ctx.agentId(), ctx.agentName(), ctx.hopDepth(), RunStatus.RUNNING, true);
		});
	}

	@Override
	public void onRunEvent(UUID runId, String eventType, String payloadJson) {
		var ctxOpt = resolveContext(runId);
		if (ctxOpt.isEmpty()) return;
		var ctx = ctxOpt.get();
		var buf = logBuffers.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>());
		try {
			JsonNode node = json.readTree(payloadJson);
			if ("token".equals(eventType)) {
				String raw = node.path("text").asString("");
				String text = streamRedactors.computeIfAbsent(runId, ignored -> redactor.newStreamRedactor()).process(raw);
				if (!text.isEmpty()) {
					int seq = tokenSequences.computeIfAbsent(runId, ignored -> new AtomicInteger(1)).getAndIncrement();
					buf.add(new RunLogEntry(Instant.now(), "token", text));
					streams.emitRunToken(ctx.chatThreadId(), runId, ctx.agentId(), ctx.agentName(), seq, text);
				}
			} else if ("tool_call".equals(eventType)) {
				String toolName = redactor.redact(node.path("toolName").asString("Tool"));
				String summary = redactor.redact(node.path("summary").asString(""));
				buf.add(new RunLogEntry(Instant.now(), "tool_call", toolName + ": " + summary));
				streams.emitRunTool(ctx.chatThreadId(), runId, ctx.agentId(), ctx.agentName(),
					new ToolCallTraceSummary(ToolKind.GMAIL_READONLY, toolName, "", true, summary));
			} else {
				buf.add(new RunLogEntry(Instant.now(), eventType, redactor.redact(payloadJson)));
			}
		} catch (RuntimeException ignored) {
			buf.add(new RunLogEntry(Instant.now(), eventType, redactor.redact(payloadJson)));
		}
	}

	@Override
	public void onRunCompleted(UUID companyId, UUID runId, RunStatus status, String outputText,
		String failureMessage, Long inputTokens, Long outputTokens) {
		var ctxOpt = resolveContext(runId);
		if (ctxOpt.isEmpty()) return;
		var ctx = ctxOpt.get();
		try {
			var buf = logBuffers.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>());
			var streamRedactor = streamRedactors.remove(runId);
			String flushed = streamRedactor == null ? "" : streamRedactor.flush();
			if (!flushed.isEmpty()) {
				buf.add(new RunLogEntry(Instant.now(), "token", flushed));
				if (status == RunStatus.SUCCEEDED) {
					int seq = tokenSequences.computeIfAbsent(runId, ignored -> new AtomicInteger(1)).getAndIncrement();
					streams.emitRunToken(ctx.chatThreadId(), runId, ctx.agentId(), ctx.agentName(), seq, flushed);
				}
			}
			buf.add(new RunLogEntry(Instant.now(), "run_completed",
				"status=" + status + (failureMessage != null ? " failure=" + redactor.redact(failureMessage) : "")
					+ (inputTokens != null || outputTokens != null ? " tokens=(" + inputTokens + "," + outputTokens + ")" : "")));
			if (!TextUtils.isBlank(outputText)) {
				buf.add(new RunLogEntry(Instant.now(), "output", redactor.redact(outputText)));
			}
			chat.persistRunLog(companyId, runId, List.copyOf(buf));

			if (status == RunStatus.SUCCEEDED) {
				String raw = TextUtils.stripToEmpty(outputText);
				List<ChatParticipantAgent> participants = chat.listThreadParticipants(companyId, ctx.chatThreadId());
				var handoff = handoffParser.parse(raw, participants, ctx.agentId());
				String cleanBody = handoff.cleanBody().isBlank() ? "(Completed)" : handoff.cleanBody();
				UUID targetId = handoff.target() == null ? null : handoff.target().id();
				ChatMessage agentMsg = chat.appendAgentMessage(companyId, ctx.chatThreadId(), ctx.agentId(),
					ctx.chatMessageId(), runId, ctx.hopDepth(), cleanBody, targetId);
				streams.emitRunCompleted(ctx.chatThreadId(), runId, ctx.agentId(), ctx.agentName(), status, agentMsg, null);
				streams.emitMessage(ctx.chatThreadId(), agentMsg);

				if (handoff.target() != null) {
					if (ctx.hopDepth() >= ChatPromptBuilder.MAX_HOP_DEPTH) {
						ChatMessage limitMsg = chat.appendSystemMessage(companyId, ctx.chatThreadId(), agentMsg.id(),
							runId, ctx.hopDepth(), "Agent handoff limit reached (3 hops). Reply to continue.");
						streams.emitMessage(ctx.chatThreadId(), limitMsg);
					} else if (handoff.target().status() != AgentStatus.ACTIVE) {
						ChatMessage pausedMsg = chat.appendSystemMessage(companyId, ctx.chatThreadId(), agentMsg.id(),
							runId, ctx.hopDepth(), handoff.target().name() + " is not active; handoff skipped.");
						streams.emitMessage(ctx.chatThreadId(), pausedMsg);
					} else {
						var threadOpt = chat.findThreadOptional(companyId, ctx.requestedByUserId(), ctx.chatThreadId());
						if (threadOpt.isPresent()) {
							enqueueChatRun(companyId, threadOpt.get(), agentMsg.id(), ctx.requestedByUserId(),
								handoff.target().id(), runId, ctx.traceId(), ctx.hopDepth() + 1,
								RunTrigger.HANDOFF, handoff.brief());
						}
					}
				}
			} else {
				String cleanFailure = status == RunStatus.CANCELLED
					? TextUtils.defaultIfBlank(failureMessage, "Stopped by owner.")
					: failureMessage;
				streams.emitRunCompleted(ctx.chatThreadId(), runId, ctx.agentId(), ctx.agentName(), status,
					null, cleanFailure);
			}
		} finally {
			runContextCache.remove(runId);
			logBuffers.remove(runId);
			tokenSequences.remove(runId);
			streamRedactors.remove(runId);
		}
	}

	private Map<UUID, ChatMessage> resolveReplyTargets(UUID companyId, UUID threadId,
		List<ChatMessage> history, UUID triggerMessageId) {
		Map<UUID, ChatMessage> byId = new LinkedHashMap<>();
		for (ChatMessage m : history) {
			byId.put(m.id(), m);
		}
		if (triggerMessageId != null && !byId.containsKey(triggerMessageId)) {
			chat.findMessage(companyId, triggerMessageId)
				.filter(m -> threadId.equals(m.threadId()))
				.ifPresent(m -> byId.put(m.id(), m));
		}
		List<UUID> missingReplyIds = new ArrayList<>();
		for (ChatMessage m : List.copyOf(byId.values())) {
			if (m.replyToMessageId() != null && !byId.containsKey(m.replyToMessageId())) {
				missingReplyIds.add(m.replyToMessageId());
			}
		}
		for (UUID replyId : missingReplyIds) {
			chat.findMessage(companyId, replyId)
				.filter(m -> threadId.equals(m.threadId()))
				.ifPresent(m -> byId.put(m.id(), m));
		}
		return Map.copyOf(byId);
	}

	private static String buildCancelSummary(List<AgentTraceSpan> stopping, List<AgentTraceSpan> cancelled,
		List<AgentTraceSpan> remainingQueued) {
		List<String> parts = new ArrayList<>();
		if (!stopping.isEmpty()) {
			String names = formatAgentNames(stopping);
			if (!cancelled.isEmpty()) {
				parts.add("Stopping " + names + " and cancelled " + countLabel(cancelled.size(), "queued run")
					+ " (" + formatAgentNames(cancelled) + ")");
			} else {
				parts.add("Stopping " + names);
			}
		} else if (!cancelled.isEmpty()) {
			parts.add("Cancelled " + countLabel(cancelled.size(), "queued run")
				+ " (" + formatAgentNames(cancelled) + ")");
		}
		if (!remainingQueued.isEmpty()) {
			parts.add(remainingQueued.size() + " queued "
				+ (remainingQueued.size() == 1 ? "run remains" : "runs remain")
				+ " in queue (" + formatAgentNames(remainingQueued) + ")");
		}
		return String.join(". ", parts) + ".";
	}

	private static String formatAgentNames(List<AgentTraceSpan> spans) {
		return spans.stream().map(AgentTraceSpan::agentName).distinct().collect(Collectors.joining(", "));
	}

	private static String countLabel(int count, String singular) {
		return count == 1 ? "1 " + singular : count + " " + singular + "s";
	}

	private Optional<ChatRunContext> resolveContext(UUID runId) {
		ChatRunContext cached = runContextCache.get(runId);
		if (cached != null) return Optional.of(cached);
		var loaded = chat.findChatRunContext(runId);
		loaded.ifPresent(ctx -> runContextCache.put(runId, ctx));
		return loaded;
	}

	private UUID findTraceId(UUID runId) {
		var cached = runContextCache.get(runId);
		return cached != null ? cached.traceId() : runId;
	}
}
