package com.shiftwork.task;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.chat.ChatRunOrchestrator;
import com.shiftwork.chat.ChatService;
import com.shiftwork.chat.ChatStreamService;
import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ChatRepository.ChatMessageResult;
import com.shiftwork.database.repository.CompanyRepository.CompanyMember;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.ChatModels.AgentTraceSpan;
import com.shiftwork.domain.ChatModels.ChatMessage;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.TaskModels.TaskActivityEntry;
import com.shiftwork.domain.TaskModels.TaskParticipant;
import com.shiftwork.domain.TaskPhase2Models.*;
import com.shiftwork.run.RunService;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class TaskBlackboardService {

	private static final Pattern MENTION_TOKEN = Pattern.compile("(?<![\\p{L}\\p{N}_])@([\\p{L}\\p{N}][\\p{L}\\p{N}_.-]{0,63})");

	private final TaskService tasks;
	private final CompanyService companies;
	private final AgentService agents;
	private final ChatService chat;
	private final ChatStreamService streams;
	private final ChatRunOrchestrator chatOrchestrator;
	private final TaskClarificationService clarificationService;
	private final TaskWakeupService wakeupService;
	private final AuditService audit;
	private final ObjectProvider<RunService> runServiceProvider;

	@Autowired
	TaskBlackboardService(
		TaskService tasks,
		CompanyService companies,
		AgentService agents,
		ChatService chat,
		ChatStreamService streams,
		ChatRunOrchestrator chatOrchestrator,
		TaskClarificationService clarificationService,
		TaskWakeupService wakeupService,
		AuditService audit,
		ObjectProvider<RunService> runServiceProvider
	) {
		this.tasks = tasks;
		this.companies = companies;
		this.agents = agents;
		this.chat = chat;
		this.streams = streams;
		this.chatOrchestrator = chatOrchestrator;
		this.clarificationService = clarificationService;
		this.wakeupService = wakeupService;
		this.audit = audit;
		this.runServiceProvider = runServiceProvider;
	}

	TaskBlackboardService(
		TaskService tasks,
		CompanyService companies,
		AgentService agents,
		ChatService chat,
		ChatStreamService streams,
		ChatRunOrchestrator chatOrchestrator,
		TaskClarificationService clarificationService,
		TaskWakeupService wakeupService,
		AuditService audit
	) {
		this(tasks, companies, agents, chat, streams, chatOrchestrator, clarificationService, wakeupService, audit, null);
	}

	public record PostCommentInput(
		String body,
		List<UUID> mentionAgentIds,
		List<UUID> mentionUserIds,
		UUID replyToMessageId,
		String clientRequestId,
		UUID actingAgentId,
		UUID actingRunId,
		Integer hopDepth
	) {}

	public record TriggeredWakeupOutcome(
		UUID agentId,
		String agentName,
		TaskWakeupStatus status,
		UUID runId,
		String suppressionReason,
		boolean coalesced,
		boolean deduplicated
	) {}

	public record PostCommentResult(
		UUID threadId,
		ChatMessage message,
		List<UUID> mentionedAgentIds,
		List<UUID> mentionedUserIds,
		List<TriggeredWakeupOutcome> wakeups,
		boolean deduplicated
	) {}

	@Transactional
	public ChatThreadSummary getOrCreateThread(AuthenticatedUser user, UUID companyId, UUID taskId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		TaskRepository.Detail task = tasks.get(user, companyId, taskId, false);
		return ensureTaskThread(ownerId, companyId, task, List.of());
	}

	@Transactional
	public void postSystemOrActorTaskNote(UUID companyId, UUID taskId, TaskActorType actorType,
		UUID actorUserId, UUID actorAgentId, UUID runId, String body) {
		if (TextUtils.isBlank(body)) return;
		TaskRepository.Detail task = tasks.runtimeTask(companyId, taskId, actorUserId);
		UUID ownerId = actorUserId != null ? actorUserId : task.responsibleUserId();
		if (ownerId == null) return;
		ChatThreadSummary thread = ensureTaskThread(ownerId, companyId, task,
			actorAgentId != null ? List.of(actorAgentId) : List.of());
		ChatMessage msg = actorType == TaskActorType.AGENT && actorAgentId != null
			? chat.appendAgentMessageIdempotent(companyId, thread.id(), actorAgentId, null, runId, 0, body, null).message()
			: actorType == TaskActorType.USER && actorUserId != null
				? chat.appendHumanMessageIdempotent(companyId, thread.id(), actorUserId, body, null, null).message()
				: chat.appendSystemMessage(companyId, thread.id(), null, runId, 0, body);
		if (msg != null) {
			streams.emitMessage(thread.id(), msg);
		}
	}

	public TaskBlackboardResponse getTimeline(AuthenticatedUser user, UUID companyId, UUID taskId,
		BlackboardFilter filter, Long beforeSeq, Integer limit) {
		return getTimeline(user, companyId, taskId, filter, beforeSeq, null, limit);
	}

	public TaskBlackboardResponse getTimeline(AuthenticatedUser user, UUID companyId, UUID taskId,
		BlackboardFilter filter, Long beforeSeq, String beforeCursor, Integer limit) {
		TaskRepository.Detail task = tasks.get(user, companyId, taskId, false);
		BlackboardFilter effectiveFilter = filter == null ? BlackboardFilter.ALL : filter;
		int clampedLimit = limit == null ? 100 : Math.max(1, Math.min(limit, 200));
		int fetchSize = clampedLimit + 1;

		CursorPoint cursor = parseCursor(beforeCursor);
		boolean useSeqCursorOnly = cursor == null && beforeSeq != null
			&& (effectiveFilter == BlackboardFilter.ACTIVITY || effectiveFilter == BlackboardFilter.DISCUSSION);

		Optional<ChatThreadSummary> threadOpt = chat.findTaskThread(companyId, taskId);
		List<BlackboardItem> merged = new ArrayList<>();

		if ((effectiveFilter == BlackboardFilter.ALL || effectiveFilter == BlackboardFilter.DISCUSSION)
			&& threadOpt.isPresent()) {
			List<ChatMessage> msgs = useSeqCursorOnly
				? chat.listThreadMessagesBeforeSeqForInternal(companyId, threadOpt.get().id(), beforeSeq, fetchSize)
				: chat.listThreadMessagesBeforeTimestampForInternal(companyId, threadOpt.get().id(),
					cursor == null ? null : cursor.createdAt(), cursor == null ? null : cursor.id(), fetchSize);
			for (ChatMessage msg : msgs) {
				merged.add(new BlackboardItem(BlackboardItemKind.MESSAGE, msg.id(), msg.createdAt(), msg.seq(),
					msg, null, null));
			}
		}

		if (effectiveFilter == BlackboardFilter.ALL || effectiveFilter == BlackboardFilter.ACTIVITY) {
			var page = useSeqCursorOnly
				? tasks.runtimeListActivity(companyId, taskId, null, beforeSeq, fetchSize)
				: tasks.runtimeListActivityBeforeTimestamp(companyId, taskId, null,
					cursor == null ? null : cursor.createdAt(), cursor == null ? null : cursor.id(), fetchSize);
			for (TaskActivityEntry entry : page.items()) {
				merged.add(new BlackboardItem(BlackboardItemKind.ACTIVITY, entry.id(), entry.createdAt(), entry.seq(),
					null, entry, null));
			}
		}

		List<TaskClarification> allClar = clarificationService.listForPrompt(companyId, taskId);
		if (effectiveFilter == BlackboardFilter.ALL || effectiveFilter == BlackboardFilter.CLARIFICATIONS) {
			List<TaskClarification> filteredClar = cursor == null
				? allClar
				: allClar.stream().filter(c -> isBeforeCursor(c.createdAt(), c.id(), cursor)).toList();
			List<TaskClarification> boundedClar = CollectionUtils.tail(filteredClar, fetchSize);
			for (TaskClarification clar : boundedClar) {
				merged.add(new BlackboardItem(BlackboardItemKind.CLARIFICATION, clar.id(), clar.createdAt(), null,
					null, null, clar));
			}
		}

		merged.sort(Comparator.comparing(BlackboardItem::createdAt)
			.thenComparing(i -> i.seq() == null ? 0L : i.seq())
			.thenComparing(i -> i.id().toString()));
		boolean hasMore = merged.size() > clampedLimit;
		List<BlackboardItem> sliced = CollectionUtils.tail(merged, clampedLimit);
		String nextCursor = null;
		Long nextSeq = null;
		if (hasMore && !sliced.isEmpty()) {
			BlackboardItem oldest = sliced.getFirst();
			nextCursor = oldest.createdAt().toString() + "|" + oldest.id();
			nextSeq = oldest.seq();
		}
		List<TaskClarification> pending = allClar.stream()
			.filter(c -> c.status() == TaskClarificationStatus.PENDING)
			.toList();
		TaskWakeupStatusSummary wakeupStatus = wakeupService.statusForTask(companyId, task);
		return new TaskBlackboardResponse(
			threadOpt.map(ChatThreadSummary::id).orElse(null),
			sliced, pending, wakeupStatus, hasMore, nextCursor, nextSeq);
	}

	private record CursorPoint(Instant createdAt, UUID id) {}

	private static CursorPoint parseCursor(String raw) {
		if (raw == null || raw.isBlank()) return null;
		String clean = raw.strip();
		int sep = clean.indexOf('|');
		try {
			if (sep > 0) {
				Instant ts = Instant.parse(clean.substring(0, sep));
				UUID id = UUID.fromString(clean.substring(sep + 1));
				return new CursorPoint(ts, id);
			}
			return new CursorPoint(Instant.parse(clean), null);
		} catch (RuntimeException ex) {
			throw ApiException.invalid("INVALID_CURSOR", "Invalid timeline cursor");
		}
	}

	private static boolean isBeforeCursor(Instant createdAt, UUID id, CursorPoint cursor) {
		int cmp = createdAt.compareTo(cursor.createdAt());
		if (cmp < 0) return true;
		if (cmp > 0) return false;
		return cursor.id() != null && id != null && id.compareTo(cursor.id()) < 0;
	}

	@Transactional
	public PostCommentResult postComment(AuthenticatedUser user, UUID companyId, UUID taskId, PostCommentInput input) {
		UUID ownerId = companies.requireOwner(user, companyId);
		TaskRepository.Detail task = tasks.get(user, companyId, taskId, false);
		PostCommentInput sanitizedInput = input == null ? null : new PostCommentInput(
			input.body(), input.mentionAgentIds(), input.mentionUserIds(), input.replyToMessageId(),
			input.clientRequestId(), input.actingAgentId(), input.actingRunId(), 0);
		return postCommentInternal(ownerId, companyId, task, sanitizedInput);
	}

	@Transactional
	public PostCommentResult postAgentComment(UUID companyId, UUID ownerUserId, UUID agentId, UUID runId,
		UUID taskId, PostCommentInput input) {
		TaskRepository.Detail task = tasks.runtimeTask(companyId, taskId, null);
		PostCommentInput scopedInput = new PostCommentInput(
			input.body(), input.mentionAgentIds(), input.mentionUserIds(), input.replyToMessageId(),
			input.clientRequestId(), agentId, runId, input.hopDepth());
		return postCommentInternal(ownerUserId, companyId, task, scopedInput);
	}

	private PostCommentResult postCommentInternal(UUID ownerId, UUID companyId, TaskRepository.Detail task,
		PostCommentInput input) {
		UUID taskId = task.summary().id();
		if (input == null || TextUtils.isBlank(input.body())) {
			throw ApiException.invalid("INVALID_INPUT", "Comment body is required");
		}
		String body = input.body().strip();

		TaskActorType senderType;
		UUID senderUserId = null;
		UUID senderAgentId = null;
		String senderLabel;
		if (input.actingAgentId() != null) {
			AgentProfile agent = agents.runtimeAgent(companyId, input.actingAgentId());
			if (agent.settings().status() != AgentStatus.ACTIVE) {
				throw ApiException.invalid("AGENT_NOT_ACTIVE", "Acting agent must be ACTIVE");
			}
			if (input.actingRunId() != null && runServiceProvider != null) {
				RunService runService = runServiceProvider.getIfAvailable();
				if (runService != null) {
					TaskRun run = runService.findRuntimeRun(companyId, input.actingRunId())
						.orElseThrow(() -> ApiException.invalid("INVALID_RUN_CONTEXT", "actingRunId was not found in company"));
					if (!agent.id().equals(run.agentId())) {
						throw ApiException.invalid("INVALID_RUN_CONTEXT", "actingRunId does not belong to actingAgentId");
					}
				}
			}
			senderType = TaskActorType.AGENT;
			senderAgentId = agent.id();
			senderLabel = agent.settings().name();
		} else {
			senderType = TaskActorType.USER;
			senderUserId = ownerId;
			senderLabel = resolveMemberName(companyId, ownerId);
		}

		MentionResolution mentions = resolveMentions(companyId, body,
			input.mentionAgentIds(), input.mentionUserIds());

		ChatThreadSummary thread = ensureTaskThread(ownerId, companyId, task, mentions.agentIds());

		if (input.replyToMessageId() != null) {
			chat.findMessage(companyId, input.replyToMessageId())
				.filter(m -> thread.id().equals(m.threadId()))
				.orElseThrow(() -> ApiException.invalid("INVALID_REPLY_TARGET",
					"replyToMessageId does not belong to this task thread"));
		}

		String cleanRequestId = TextUtils.stripToNull(input.clientRequestId());
		int hopDepth = input.hopDepth() == null ? 0 : Math.max(0, input.hopDepth());
		ChatMessageResult msgResult = senderType == TaskActorType.AGENT
			? chat.appendAgentMessageIdempotent(companyId, thread.id(), senderAgentId, input.replyToMessageId(),
				input.actingRunId(), hopDepth, body, cleanRequestId)
			: chat.appendHumanMessageIdempotent(companyId, thread.id(), senderUserId, body,
				input.replyToMessageId(), cleanRequestId);

		if (msgResult.deduplicated()) {
			return new PostCommentResult(thread.id(), msgResult.message(), mentions.agentIds(),
				mentions.userIds(), List.of(), true);
		}

		ChatMessage posted = msgResult.message();
		streams.emitMessage(thread.id(), posted);
		audit.record(companyId, senderAgentId, input.actingRunId(), senderUserId,
			AuditAction.TASK_COMMENT_POSTED, "TASK", taskId, "Posted comment on task blackboard");

		// Auto-add mentioned actors as COLLABORATOR participants and TASK_THREAD participants
		for (UUID agentId : mentions.agentIds()) {
			chat.addThreadParticipant(companyId, thread.id(), agentId);
			tasks.autoAddParticipantFromMention(companyId, taskId, TaskParticipantType.AGENT, null, agentId,
				senderType, senderUserId, senderAgentId);
		}
		for (UUID userId : mentions.userIds()) {
			tasks.autoAddParticipantFromMention(companyId, taskId, TaskParticipantType.USER, userId, null,
				senderType, senderUserId, senderAgentId);
		}
		if (!mentions.labels().isEmpty()) {
			TaskActivityActorType actType = senderType == TaskActorType.AGENT
				? TaskActivityActorType.AGENT : TaskActivityActorType.USER;
			tasks.recordMentionActivity(companyId, taskId, actType, senderUserId, senderAgentId, senderLabel,
				"Mentioned " + String.join(", ", mentions.labels()),
				Map.of(
					"messageId", posted.id().toString(),
					"mentionedAgentIds", mentions.agentIds().stream().map(UUID::toString).toList(),
					"mentionedUserIds", mentions.userIds().stream().map(UUID::toString).toList()));
			var latest = tasks.runtimeListActivity(companyId, taskId, null, null, 1).items();
			if (!latest.isEmpty()) {
				streams.emitTaskActivity(thread.id(), latest.getFirst());
			}
		}

		// Determine wakeup targets (explicitly @mentioned agents + assigned agent if not self/terminal)
		Map<UUID, TaskWakeupReason> targets = new LinkedHashMap<>();
		for (UUID agentId : mentions.agentIds()) {
			targets.put(agentId, TaskWakeupReason.MENTION);
		}
		if (task.summary().assignedAgentId() != null) {
			targets.putIfAbsent(task.summary().assignedAgentId(), TaskWakeupReason.COMMENT);
		}

		List<TriggeredWakeupOutcome> wakeups = new ArrayList<>();
		for (Map.Entry<UUID, TaskWakeupReason> entry : targets.entrySet()) {
			UUID targetAgentId = entry.getKey();
			TaskWakeupReason reason = entry.getValue();
			var outcome = wakeupService.evaluateAndScheduleWakeup(
				companyId, taskId, targetAgentId, reason,
				senderType, senderUserId, senderAgentId,
				posted.id(), input.actingRunId(), null,
				null, input.actingRunId(), hopDepth,
				"comment:" + posted.id() + ":" + targetAgentId,
				senderLabel + ": " + TextUtils.truncate(body, 1500),
				false);
			if (outcome.request() != null) {
				wakeups.add(new TriggeredWakeupOutcome(
					targetAgentId,
					outcome.request().agentName(),
					outcome.request().status(),
					outcome.triggeredRunId(),
					outcome.request().suppressionReason(),
					outcome.coalesced(),
					outcome.deduplicated()));
			}
		}

		return new PostCommentResult(thread.id(), posted, mentions.agentIds(), mentions.userIds(),
			List.copyOf(wakeups), false);
	}

	public SseEmitter openStream(AuthenticatedUser user, UUID companyId, UUID taskId, Long afterSeq) {
		ChatThreadSummary thread = getOrCreateThread(user, companyId, taskId);
		long cursor = afterSeq == null ? 0L : Math.max(0L, afterSeq);
		List<ChatMessage> replay = chat.listThreadMessagesForInternal(companyId, thread.id(), cursor, 200);
		List<AgentTraceSpan> activeRuns = chat.listActiveThreadTraces(user, companyId, thread.id());
		return streams.open(thread.id(), replay, activeRuns, chatOrchestrator.activeStreamedParts(thread.id()));
	}

	private ChatThreadSummary ensureTaskThread(UUID ownerId, UUID companyId, TaskRepository.Detail task,
		List<UUID> extraAgentIds) {
		List<UUID> seedAgents = new ArrayList<>();
		if (task.summary().assignedAgentId() != null) {
			seedAgents.add(task.summary().assignedAgentId());
		}
		for (TaskParticipant participant : task.participants()) {
			if (participant.participantType() == TaskParticipantType.AGENT && participant.agentId() != null) {
				seedAgents.add(participant.agentId());
			}
		}
		if (extraAgentIds != null) {
			seedAgents.addAll(extraAgentIds);
		}
		UUID threadOwner = task.responsibleUserId() != null ? task.responsibleUserId() : ownerId;
		String title = task.summary().issueKey() + " · " + task.summary().title();
		return chat.findOrCreateTaskThread(companyId, threadOwner, task.summary().id(), title,
			CollectionUtils.deduplicatePreserveOrder(seedAgents)).thread();
	}

	private record MentionResolution(List<UUID> agentIds, List<UUID> userIds, List<String> labels) {}

	private MentionResolution resolveMentions(UUID companyId, String body,
		List<UUID> explicitAgentIds, List<UUID> explicitUserIds) {
		List<AgentProfile> companyAgents = agents.runtimeList(companyId, null);
		List<CompanyMember> companyMembers = companies.runtimeListMembers(companyId);

		Map<UUID, AgentProfile> agentById = new LinkedHashMap<>();
		for (AgentProfile a : companyAgents) agentById.put(a.id(), a);
		Map<UUID, CompanyMember> memberByUserId = new LinkedHashMap<>();
		for (CompanyMember m : companyMembers) memberByUserId.put(m.userId(), m);

		Set<UUID> mentionedAgents = new LinkedHashSet<>();
		Set<UUID> mentionedUsers = new LinkedHashSet<>();
		List<String> labels = new ArrayList<>();

		if (explicitAgentIds != null) {
			for (UUID id : explicitAgentIds) {
				if (id == null) continue;
				AgentProfile profile = agentById.get(id);
				if (profile == null) throw ApiException.notFound();
				if (profile.settings().status() == AgentStatus.ARCHIVED) {
					throw ApiException.invalid("AGENT_ARCHIVED", "Archived agents cannot be mentioned");
				}
				if (mentionedAgents.add(id)) {
					labels.add("@" + profile.settings().name());
				}
			}
		}
		if (explicitUserIds != null) {
			for (UUID id : explicitUserIds) {
				if (id == null) continue;
				CompanyMember member = memberByUserId.get(id);
				if (member == null) {
					throw ApiException.invalid("USER_NOT_COMPANY_MEMBER", "Mentioned user is not a company member");
				}
				if (mentionedUsers.add(id)) {
					labels.add("@" + TextUtils.defaultIfBlank(member.displayName(), member.email()));
				}
			}
		}

		// Match full @Agent Name (case-insensitive boundary check)
		String lowerBody = body.toLowerCase(Locale.ROOT);
		for (AgentProfile agent : companyAgents) {
			if (agent.settings().status() == AgentStatus.ARCHIVED) continue;
			String handle = "@" + agent.settings().name().toLowerCase(Locale.ROOT);
			if (containsHandle(lowerBody, handle) && mentionedAgents.add(agent.id())) {
				labels.add("@" + agent.settings().name());
			}
		}

		// Match single-token @handle for agents (normalized) and company members
		Matcher matcher = MENTION_TOKEN.matcher(body);
		while (matcher.find()) {
			String token = matcher.group(1).toLowerCase(Locale.ROOT);
			for (AgentProfile agent : companyAgents) {
				if (agent.settings().status() == AgentStatus.ARCHIVED) continue;
				String slug = agent.settings().name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]+", "-");
				String compact = agent.settings().name().toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
				if ((token.equals(agent.settings().name().toLowerCase(Locale.ROOT))
					|| token.equals(slug)
					|| token.equals(compact))
					&& mentionedAgents.add(agent.id())) {
					labels.add("@" + agent.settings().name());
				}
			}
			for (CompanyMember member : companyMembers) {
				String display = member.displayName() == null ? "" : member.displayName().toLowerCase(Locale.ROOT);
				String displayCompact = display.replaceAll("\\s+", "");
				String emailLocal = member.email() != null && member.email().contains("@")
					? member.email().substring(0, member.email().indexOf('@')).toLowerCase(Locale.ROOT)
					: "";
				if ((token.equals(displayCompact) || token.equals(emailLocal))
					&& mentionedUsers.add(member.userId())) {
					labels.add("@" + TextUtils.defaultIfBlank(member.displayName(), member.email()));
				}
			}
		}

		return new MentionResolution(List.copyOf(mentionedAgents), List.copyOf(mentionedUsers), List.copyOf(labels));
	}

	private static boolean containsHandle(String lowerBody, String lowerHandle) {
		int idx = lowerBody.indexOf(lowerHandle);
		while (idx >= 0) {
			int end = idx + lowerHandle.length();
			boolean boundaryBefore = idx == 0 || !Character.isLetterOrDigit(lowerBody.charAt(idx - 1));
			boolean boundaryAfter = end == lowerBody.length() || !Character.isLetterOrDigit(lowerBody.charAt(end));
			if (boundaryBefore && boundaryAfter) return true;
			idx = lowerBody.indexOf(lowerHandle, idx + 1);
		}
		return false;
	}

	private String resolveMemberName(UUID companyId, UUID userId) {
		for (CompanyMember m : companies.runtimeListMembers(companyId)) {
			if (userId.equals(m.userId())) {
				return TextUtils.defaultIfBlank(m.displayName(), TextUtils.defaultIfBlank(m.email(), "Owner"));
			}
		}
		return "Owner";
	}
}
