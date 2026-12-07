package com.shiftwork.chat;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.content.ChatContentPartParser;
import com.shiftwork.chat.message.ChatHandoffParser;
import com.shiftwork.chat.message.ChatMentionResolver;
import com.shiftwork.chat.orchestration.ChatPromptBuilder;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.database.repository.ChatRepository.ChatRunContext;
import com.shiftwork.domain.AgentProfile;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ChatModels.*;
import com.shiftwork.domain.ChatThreadKind;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.RunTrigger;
import com.shiftwork.domain.TaskActorType;
import com.shiftwork.domain.TaskWakeupReason;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.run.RunLifecycleListener;
import com.shiftwork.run.RunService;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.task.TaskWakeupService;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
	private final ChatContentPartParser contentPartParser;
	private final ChatPromptBuilder promptBuilder;
	private final OutputRedactor redactor;
	private final JsonMapper json;
	private final ObjectProvider<TaskWakeupService> wakeupServiceProvider;
	@Autowired(required = false)
	private EventFilterService eventFilter;
	@Autowired(required = false)
	private com.shiftwork.run.Phase4HarnessService phase4Harness;

	private final ConcurrentHashMap<UUID, ChatRunContext> runContextCache = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<RunLogEntry>> logBuffers = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, AtomicInteger> tokenSequences = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, OutputRedactor.StreamRedactor> streamRedactors = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, StreamingBlockFilter> blockFilters = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<ChatStreamService.StreamedRunPart>> streamedParts = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, List<ToolCallTraceSummary>> runToolsCache = new ConcurrentHashMap<>();

	@Autowired
	ChatRunOrchestrator(ChatService chat, ChatStreamService streams, com.shiftwork.company.CompanyService companies,
		AgentService agents, RunService runs, ChatMentionResolver mentions, ChatHandoffParser handoffParser,
		ChatContentPartParser contentPartParser, ChatPromptBuilder promptBuilder, OutputRedactor redactor,
		JsonMapper json, ObjectProvider<TaskWakeupService> wakeupServiceProvider) {
		this.chat = chat;
		this.streams = streams;
		this.companies = companies;
		this.agents = agents;
		this.runs = runs;
		this.mentions = mentions;
		this.handoffParser = handoffParser;
		this.contentPartParser = contentPartParser;
		this.promptBuilder = promptBuilder;
		this.redactor = redactor;
		this.json = json;
		this.wakeupServiceProvider = wakeupServiceProvider;
	}

	ChatRunOrchestrator(ChatService chat, ChatStreamService streams, com.shiftwork.company.CompanyService companies,
		AgentService agents, RunService runs, ChatMentionResolver mentions, ChatHandoffParser handoffParser,
		ChatContentPartParser contentPartParser, ChatPromptBuilder promptBuilder, OutputRedactor redactor, JsonMapper json) {
		this(chat, streams, companies, agents, runs, mentions, handoffParser, contentPartParser,
			promptBuilder, redactor, json, null);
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

		EventFilterService.FilterOutcome filterOutcome = eventFilter != null
			? eventFilter.evaluateHumanMessage(companyId, thread, body, targetAgentIds)
			: null;
		List<ChatParticipantAgent> targets = filterOutcome != null
			? filterOutcome.targetAgents()
			: mentions.resolveHumanTargets(thread, body, targetAgentIds);
		ChatMessage userMessage = chat.appendHumanMessage(companyId, threadId, ownerId, body, replyToMessageId);
		streams.emitMessage(threadId, userMessage);

		if (phase4Harness != null) {
			phase4Harness.linkEntities(companyId,
				com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.THREAD, threadId.toString(),
				com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.MESSAGE, userMessage.id().toString(),
				"CONTAINS_MESSAGE", Map.of(),
				com.shiftwork.domain.Phase4HarnessModels.EntityActorType.USER, ownerId);
		}
		if (filterOutcome != null && filterOutcome.action() == com.shiftwork.domain.Phase4HarnessModels.RouterAction.IGNORE) {
			if (phase4Harness != null) {
				phase4Harness.recordRouterDecision(companyId, threadId, thread.taskId(), userMessage.id(),
					filterOutcome.stage(), filterOutcome.action(), null, null,
					filterOutcome.reason(), filterOutcome.llmInvoked(), filterOutcome.latencyMs());
			}
			return new PostChatMessageResponse(userMessage, List.of());
		}
		if (filterOutcome != null && filterOutcome.action() == com.shiftwork.domain.Phase4HarnessModels.RouterAction.ANSWER_DIRECTLY) {
			String directReply = buildDirectRouterReply(companyId, thread);
			ChatMessage replyMsg = chat.appendSystemMessage(companyId, threadId, userMessage.id(), null, 0, directReply);
			streams.emitMessage(threadId, replyMsg);
			if (phase4Harness != null) {
				phase4Harness.recordRouterDecision(companyId, threadId, thread.taskId(), userMessage.id(),
					filterOutcome.stage(), filterOutcome.action(), null, null,
					filterOutcome.reason(), filterOutcome.llmInvoked(), filterOutcome.latencyMs());
			}
			return new PostChatMessageResponse(userMessage, List.of());
		}

		List<ChatTriggeredRun> triggered = new ArrayList<>();
		TaskWakeupService wakeupService = (thread.threadKind() == ChatThreadKind.TASK_THREAD && thread.taskId() != null
			&& wakeupServiceProvider != null) ? wakeupServiceProvider.getIfAvailable() : null;
		for (ChatParticipantAgent target : targets) {
			if (target.status() != AgentStatus.ACTIVE) {
				ChatMessage note = chat.appendSystemMessage(companyId, threadId, userMessage.id(), null, 0,
					target.name() + " is " + target.status().name().toLowerCase(Locale.ROOT) + " and did not run.");
				streams.emitMessage(threadId, note);
				continue;
			}
			UUID triggeredRunId = null;
			if (wakeupService != null) {
				var outcome = wakeupService.evaluateAndScheduleWakeup(
					companyId, thread.taskId(), target.id(), TaskWakeupReason.MENTION,
					TaskActorType.USER, ownerId, null, userMessage.id(), null, null,
					null, null, 0, "chat:" + userMessage.id() + ":" + target.id(), body, true);
				if (outcome.triggeredRunId() != null) {
					triggeredRunId = outcome.triggeredRunId();
					var run = runs.get(user, companyId, triggeredRunId);
					triggered.add(new ChatTriggeredRun(run.id(), target.id(), target.name(), run.status(), 0,
						findTraceId(run.id())));
				}
			} else {
				var run = enqueueChatRun(companyId, thread, userMessage.id(), ownerId, target.id(),
					null, null, 0, RunTrigger.CHAT, body);
				triggeredRunId = run.id();
				triggered.add(new ChatTriggeredRun(run.id(), target.id(), target.name(), run.status(), 0,
					findTraceId(run.id())));
			}
			if (phase4Harness != null) {
				com.shiftwork.domain.Phase4HarnessModels.ChannelContext chCtx = thread.threadKind() == ChatThreadKind.TASK_THREAD
					? com.shiftwork.domain.Phase4HarnessModels.ChannelContext.TASK_LOG
					: com.shiftwork.domain.Phase4HarnessModels.ChannelContext.CHAT_CHANNEL;
				var sub = phase4Harness.subscribe(companyId, threadId, thread.taskId(), target.id(),
					triggeredRunId, null, null,
					com.shiftwork.domain.Phase4HarnessModels.SubscriptionMode.ACTIVE, chCtx, null);
				if (triggeredRunId != null) {
					phase4Harness.touchSubscriptionWoken(sub.id(), triggeredRunId);
					phase4Harness.linkEntities(companyId,
						com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.THREAD, threadId.toString(),
						com.shiftwork.domain.Phase4HarnessModels.EntityLinkType.RUN, triggeredRunId.toString(),
						"DISPATCHED_RUN", Map.of("agentId", target.id().toString()),
						com.shiftwork.domain.Phase4HarnessModels.EntityActorType.SYSTEM, null);
				}
				if (filterOutcome != null) {
					phase4Harness.recordRouterDecision(companyId, threadId, thread.taskId(), userMessage.id(),
						filterOutcome.stage(), filterOutcome.action(), target.id(), triggeredRunId,
						filterOutcome.reason(), filterOutcome.llmInvoked(), filterOutcome.latencyMs());
				}
			}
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
			runToolsCache.put(created.id(), built.toolTrace());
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

	public Map<UUID, List<ChatStreamService.StreamedRunPart>> activeStreamedParts(UUID threadId) {
		Map<UUID, List<ChatStreamService.StreamedRunPart>> active = new LinkedHashMap<>();
		for (var entry : runContextCache.entrySet()) {
			if (threadId.equals(entry.getValue().chatThreadId())) {
				var parts = streamedParts.get(entry.getKey());
				if (parts != null && !parts.isEmpty()) {
					active.put(entry.getKey(), List.copyOf(parts));
				}
			}
		}
		return active;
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
					processStreamedText(ctx, buf, text, true);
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
				processStreamedText(ctx, buf, flushed, status == RunStatus.SUCCEEDED);
			}
			buf.add(new RunLogEntry(Instant.now(), "run_completed",
				"status=" + status + (failureMessage != null ? " failure=" + redactor.redact(failureMessage) : "")
					+ (inputTokens != null || outputTokens != null ? " tokens=(" + inputTokens + "," + outputTokens + ")" : "")));
			if (!TextUtils.isBlank(outputText)) {
				buf.add(new RunLogEntry(Instant.now(), "output", redactor.redact(outputText)));
			}

			if (status == RunStatus.SUCCEEDED) {
				String raw = TextUtils.stripToEmpty(outputText);
				List<ChatParticipantAgent> participants = chat.listThreadParticipants(companyId, ctx.chatThreadId());
				var handoff = handoffParser.parse(raw, participants, ctx.agentId());
				List<ToolCallTraceSummary> executedTools = runToolsCache.getOrDefault(
					runId, chat.findRunToolCallsSummary(companyId, runId));
				var parsedContent = contentPartParser.parse(handoff.cleanBody(), companyId, runId,
					ctx.traceId(), executedTools);
				for (String warning : parsedContent.warnings()) {
					buf.add(new RunLogEntry(Instant.now(), "part_validation_warning", warning));
				}
				chat.persistRunLog(companyId, runId, List.copyOf(buf));

				String cleanBody = parsedContent.bodyText().isBlank() ? "(Completed)" : parsedContent.bodyText();
				UUID targetId = handoff.target() == null ? null : handoff.target().id();
				ChatMessage agentMsg = chat.appendAgentMessage(companyId, ctx.chatThreadId(), ctx.agentId(),
					ctx.chatMessageId(), runId, ctx.hopDepth(), cleanBody, parsedContent.contentParts(), targetId);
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
							var t = threadOpt.get();
							TaskWakeupService wakeupService = (t.threadKind() == ChatThreadKind.TASK_THREAD && t.taskId() != null
								&& wakeupServiceProvider != null) ? wakeupServiceProvider.getIfAvailable() : null;
							if (wakeupService != null) {
								wakeupService.evaluateAndScheduleWakeup(
									companyId, t.taskId(), handoff.target().id(), TaskWakeupReason.MENTION,
									TaskActorType.AGENT, ctx.requestedByUserId(), ctx.agentId(),
									agentMsg.id(), runId, null, ctx.traceId(), runId, ctx.hopDepth() + 1,
									"handoff:" + agentMsg.id() + ":" + handoff.target().id(), handoff.brief(), false);
							} else {
								enqueueChatRun(companyId, t, agentMsg.id(), ctx.requestedByUserId(),
									handoff.target().id(), runId, ctx.traceId(), ctx.hopDepth() + 1,
									RunTrigger.HANDOFF, handoff.brief());
							}
						}
					}
				}
			} else {
				chat.persistRunLog(companyId, runId, List.copyOf(buf));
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
			blockFilters.remove(runId);
			streamedParts.remove(runId);
			runToolsCache.remove(runId);
		}
	}

	private void processStreamedText(ChatRunContext ctx, CopyOnWriteArrayList<RunLogEntry> buf,
		String text, boolean emitToStream) {
		StreamingBlockFilter filter = blockFilters.computeIfAbsent(ctx.runId(), ignored -> new StreamingBlockFilter());
		List<ToolCallTraceSummary> executedTools = runToolsCache.getOrDefault(ctx.runId(), List.of());
		int start = 0;
		while (start < text.length()) {
			int nl = text.indexOf('\n', start);
			String line = nl < 0 ? text.substring(start) : text.substring(start, nl + 1);
			start = nl < 0 ? text.length() : nl + 1;
			var result = filter.acceptLine(line);
			if (result.proseLine() != null && !result.proseLine().isEmpty()) {
				buf.add(new RunLogEntry(Instant.now(), "token", result.proseLine()));
				if (emitToStream) {
					int seq = tokenSequences.computeIfAbsent(ctx.runId(), ignored -> new AtomicInteger(1)).getAndIncrement();
					streams.emitRunToken(ctx.chatThreadId(), ctx.runId(), ctx.agentId(), ctx.agentName(), seq, result.proseLine());
				}
			}
			if (result.completedPartJson() != null) {
				int order = result.partOrder();
				var parsed = contentPartParser.parseSingleBlock(result.completedPartJson(), "part-" + order,
					ctx.companyId(), ctx.runId(), ctx.traceId(), executedTools);
				if (parsed.part() != null) {
					var part = parsed.part();
					var eventPart = new ChatStreamService.StreamedRunPart(
						ctx.runId(), ctx.agentId(), ctx.agentName(), part.id(), order, "COMPLETE", part);
					streamedParts.computeIfAbsent(ctx.runId(), ignored -> new CopyOnWriteArrayList<>()).add(eventPart);
					if (emitToStream) {
						streams.emitRunPart(ctx.chatThreadId(), eventPart);
					}
				} else if (parsed.warning() != null) {
					buf.add(new RunLogEntry(Instant.now(), "part_validation_warning", parsed.warning()));
				}
			}
		}
	}

	private static final class StreamingBlockFilter {
		private enum Mode { PROSE, PART, HANDOFF }
		private Mode mode = Mode.PROSE;
		private final StringBuilder blockJson = new StringBuilder();
		private boolean hasPendingProse;
		private int nextPartOrder;

		record FilterOutput(String proseLine, String completedPartJson, int partOrder) {}

		synchronized FilterOutput acceptLine(String line) {
			String trimmed = line.strip();
			if (mode == Mode.PROSE) {
				if (trimmed.startsWith("```shiftwork-part")) {
					if (hasPendingProse) {
						nextPartOrder++;
						hasPendingProse = false;
					}
					mode = Mode.PART;
					blockJson.setLength(0);
					return new FilterOutput(null, null, -1);
				}
				if (trimmed.startsWith("```shiftwork-handoff")) {
					mode = Mode.HANDOFF;
					blockJson.setLength(0);
					return new FilterOutput(null, null, -1);
				}
				if (!trimmed.isEmpty()) {
					hasPendingProse = true;
				}
				return new FilterOutput(line, null, -1);
			}
			if ("```".equals(trimmed)) {
				Mode closed = mode;
				mode = Mode.PROSE;
				if (closed == Mode.PART) {
					String payload = blockJson.toString();
					blockJson.setLength(0);
					return new FilterOutput(null, payload, nextPartOrder++);
				}
				blockJson.setLength(0);
				return new FilterOutput(null, null, -1);
			}
			if (mode == Mode.PART) {
				blockJson.append(line);
			}
			return new FilterOutput(null, null, -1);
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

	private String buildDirectRouterReply(UUID companyId, ChatThreadSummary thread) {
		List<String> parts = new ArrayList<>();
		long activeAgents = thread.participantAgents() == null ? 0L
			: thread.participantAgents().stream().filter(p -> p.status() == AgentStatus.ACTIVE).count();
		parts.add("Router status: " + countLabel((int) activeAgents, "active participant"));
		if (phase4Harness != null) {
			var subs = phase4Harness.findActiveSubscriptions(companyId, thread.id(), thread.taskId());
			if (!subs.isEmpty()) {
				parts.add(countLabel(subs.size(), "active thread subscription"));
			}
			if (thread.taskId() != null) {
				var progress = phase4Harness.getTaskMilestones(companyId, thread.taskId());
				if (progress.total() > 0) {
					parts.add("milestones " + progress.passed() + "/" + progress.total() + " passed");
				}
			}
		}
		return String.join(" · ", parts) + ". Mention an agent with @name to delegate a worker run.";
	}
}
