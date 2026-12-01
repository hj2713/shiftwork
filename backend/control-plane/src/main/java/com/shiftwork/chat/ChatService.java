package com.shiftwork.chat;

import com.shiftwork.agent.AgentService;
import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditAction;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.CollectionUtils;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.common.util.TimeUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.database.repository.ChatRepository;
import com.shiftwork.database.repository.TaskRepository;
import com.shiftwork.domain.ChatModels.*;
import com.shiftwork.domain.ChatSenderKind;
import com.shiftwork.domain.ChatThreadKind;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.TaskStatus;
import com.shiftwork.run.RunService;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.storage.StorageService;
import com.shiftwork.task.TaskService;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ChatService {
	private final ChatRepository repo;
	private final CompanyService companies;
	private final AgentService agents;
	private final TaskService tasks;
	private final RunService runs;
	private final AuditService audit;
	private final StorageService storage;
	private final OutputRedactor redactor;
	private final JsonMapper json;

	ChatService(ChatRepository repo, CompanyService companies, AgentService agents, TaskService tasks,
		RunService runs, AuditService audit, StorageService storage, OutputRedactor redactor, JsonMapper json) {
		this.repo = repo;
		this.companies = companies;
		this.agents = agents;
		this.tasks = tasks;
		this.runs = runs;
		this.audit = audit;
		this.storage = storage;
		this.redactor = redactor;
		this.json = json;
	}

	public record ThreadCreationResult(ChatThreadSummary thread, boolean reused) {}

	public record RunLogResult(UUID runId, boolean storageAvailable, List<RunLogEntry> entries) {}

	public List<ChatThreadSummary> listThreads(AuthenticatedUser user, UUID companyId, ChatThreadKind kind, UUID agentId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		if (agentId != null) agents.get(user, companyId, agentId);
		return repo.listThreads(companyId, ownerId, kind, agentId);
	}

	@Transactional
	public ThreadCreationResult createThread(AuthenticatedUser user, UUID companyId, ChatThreadKind kind,
		String title, UUID primaryAgentId, List<UUID> participantAgentIds, UUID taskId, boolean reuseExisting) {
		UUID ownerId = companies.requireOwner(user, companyId);
		if (kind == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "threadKind is required");
		}
		if (kind == ChatThreadKind.AGENT_DM) {
			if (primaryAgentId == null) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "primaryAgentId is required for AGENT_DM");
			}
			var agent = agents.get(user, companyId, primaryAgentId);
			String cleanTitle = TextUtils.defaultIfBlank(title, agent.settings().name());
			var result = repo.findOrCreateDmThread(UUID.randomUUID(), companyId, ownerId,
				primaryAgentId, taskId, TextUtils.truncate(cleanTitle, 160));
			if (result.created()) {
				audit.record(companyId, primaryAgentId, null, ownerId, AuditAction.CHAT_THREAD_CREATED, "CHAT_THREAD",
					result.thread().id(), "Created 1:1 agent chat thread");
			}
			return new ThreadCreationResult(result.thread(), !result.created() && reuseExisting);
		}

		List<UUID> participants = CollectionUtils.deduplicatePreserveOrder(participantAgentIds);
		if (!participants.isEmpty() && repo.countCompanyAgents(companyId, participants) != participants.size()) {
			throw ApiException.notFound();
		}
		if (primaryAgentId != null) {
			agents.get(user, companyId, primaryAgentId);
			participants = CollectionUtils.prependIfMissing(primaryAgentId, participants);
		}
		String defaultTitle = kind == ChatThreadKind.TASK_THREAD ? "Task discussion" : "Team channel";
		String cleanTitle = TextUtils.defaultIfBlank(title, defaultTitle);
		var created = repo.createThread(UUID.randomUUID(), companyId, ownerId, kind, primaryAgentId, taskId,
			TextUtils.truncate(cleanTitle, 160), participants);
		audit.record(companyId, primaryAgentId, null, ownerId, AuditAction.CHAT_THREAD_CREATED, "CHAT_THREAD",
			created.id(), "Created multi-agent chat thread");
		return new ThreadCreationResult(created, false);
	}

	public ChatThreadSummary getThread(AuthenticatedUser user, UUID companyId, UUID threadId) {
		UUID ownerId = companies.requireOwner(user, companyId);
		return repo.findThread(companyId, ownerId, threadId).orElseThrow(ApiException::notFound);
	}

	public Optional<ChatThreadSummary> findThreadOptional(UUID companyId, UUID ownerUserId, UUID threadId) {
		return repo.findThread(companyId, ownerUserId, threadId);
	}

	@Transactional
	public ChatThreadSummary updateThread(AuthenticatedUser user, UUID companyId, UUID threadId,
		String title, List<UUID> participantAgentIds) {
		UUID ownerId = companies.requireOwner(user, companyId);
		String cleanTitle = null;
		if (title != null) {
			if (title.isBlank()) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Thread title cannot be blank");
			}
			cleanTitle = TextUtils.truncate(title.strip(), 160);
		}
		List<UUID> cleanParticipants = null;
		if (participantAgentIds != null) {
			cleanParticipants = CollectionUtils.deduplicatePreserveOrder(participantAgentIds);
			if (!cleanParticipants.isEmpty() && repo.countCompanyAgents(companyId, cleanParticipants) != cleanParticipants.size()) {
				throw ApiException.notFound();
			}
		}
		return repo.updateThread(companyId, ownerId, threadId, cleanTitle, cleanParticipants)
			.orElseThrow(ApiException::notFound);
	}

	public List<ChatMessage> listMessages(AuthenticatedUser user, UUID companyId, UUID threadId, Long afterSeq, Integer limit) {
		getThread(user, companyId, threadId);
		long seq = afterSeq == null ? 0L : Math.max(0L, afterSeq);
		int clampedLimit = limit == null ? 100 : Math.max(1, Math.min(limit, 200));
		return repo.listMessages(companyId, threadId, seq, clampedLimit);
	}

	public List<ChatMessage> recentMessagesForPrompt(UUID companyId, UUID threadId, int limit) {
		return CollectionUtils.tail(repo.listMessages(companyId, threadId, 0L, 200), limit);
	}

	public Optional<ChatMessage> findMessage(UUID companyId, UUID messageId) {
		return repo.findMessage(companyId, messageId);
	}

	@Transactional
	public ChatMessage appendHumanMessage(UUID companyId, UUID threadId, UUID userId, String bodyText, UUID replyToMessageId) {
		return repo.appendMessage(UUID.randomUUID(), companyId, threadId, ChatSenderKind.HUMAN,
			userId, null, replyToMessageId, null, 0, redactor.redact(bodyText), null);
	}

	@Transactional
	public ChatMessage appendAgentMessage(UUID companyId, UUID threadId, UUID agentId, UUID replyToMessageId,
		UUID runId, int hopDepth, String bodyText, UUID handoffTargetAgentId) {
		return repo.appendMessage(UUID.randomUUID(), companyId, threadId, ChatSenderKind.AGENT,
			null, agentId, replyToMessageId, runId, hopDepth, redactor.redact(bodyText), handoffTargetAgentId);
	}

	@Transactional
	public ChatMessage appendSystemMessage(UUID companyId, UUID threadId, UUID replyToMessageId,
		UUID runId, int hopDepth, String bodyText) {
		return repo.appendMessage(UUID.randomUUID(), companyId, threadId, ChatSenderKind.SYSTEM,
			null, null, replyToMessageId, runId, hopDepth, redactor.redact(bodyText), null);
	}

	@Transactional
	public TaskRepository.Summary turnIntoTask(AuthenticatedUser user, UUID companyId, UUID messageId,
		String title, UUID assignedAgentId, TaskPriority priority) {
		UUID ownerId = companies.requireOwner(user, companyId);
		ChatMessage msg = repo.findMessage(companyId, messageId).orElseThrow(ApiException::notFound);
		if (msg.linkedTaskId() != null) {
			throw ApiException.conflict("MESSAGE_ALREADY_LINKED_TO_TASK", "This message has already been converted into a task");
		}
		String taskTitle = !TextUtils.isBlank(title)
			? TextUtils.truncate(title.strip(), 240)
			: deriveTitle(msg.bodyText());
		UUID effectiveAgent = assignedAgentId != null ? assignedAgentId : msg.senderAgentId();
		var created = tasks.create(user, companyId, new TaskRepository.Changes(
			taskTitle,
			TextUtils.truncate(msg.bodyText(), 4000),
			TaskStatus.TODO,
			priority == null ? TaskPriority.MEDIUM : priority,
			effectiveAgent,
			null,
			null,
			List.of()
		));
		if (!repo.linkMessageTask(companyId, messageId, created.summary().id())) {
			throw ApiException.conflict("MESSAGE_ALREADY_LINKED_TO_TASK", "This message has already been converted into a task");
		}
		audit.record(companyId, effectiveAgent, msg.runId(), ownerId, AuditAction.CHAT_TURNED_INTO_TASK, "TASK",
			created.summary().id(), "Created task from chat message");
		return created.summary();
	}

	public List<AgentTraceSpan> listTraces(AuthenticatedUser user, UUID companyId, UUID threadId) {
		getThread(user, companyId, threadId);
		return repo.listThreadTraces(companyId, threadId);
	}

	public List<AgentTraceSpan> listActiveThreadTraces(AuthenticatedUser user, UUID companyId, UUID threadId) {
		getThread(user, companyId, threadId);
		return repo.listActiveThreadTraces(companyId, threadId);
	}

	public Optional<ChatRepository.ChatRunContext> findChatRunContext(UUID runId) {
		return repo.findChatRunContext(runId);
	}

	public List<ChatParticipantAgent> listThreadParticipants(UUID companyId, UUID threadId) {
		return repo.listThreadParticipants(companyId, threadId);
	}

	public void updateRunToolCallsSummary(UUID companyId, UUID runId, List<ToolCallTraceSummary> summary) {
		repo.updateRunToolCallsSummary(companyId, runId, summary);
	}

	public void persistRunLog(UUID companyId, UUID runId, List<RunLogEntry> entries) {
		String key = "run-logs/" + companyId + "/" + runId + ".ndjson";
		StringBuilder ndjson = new StringBuilder();
		for (RunLogEntry entry : CollectionUtils.safeCopy(entries)) {
			var safe = new RunLogEntry(
				entry.timestamp() == null ? Instant.now() : entry.timestamp(),
				TextUtils.defaultIfBlank(entry.eventType(), "event"),
				redactor.redact(TextUtils.stripToEmpty(entry.message()))
			);
			ndjson.append(json.writeValueAsString(safe)).append('\n');
		}
		storage.put(key, new ByteArrayInputStream(ndjson.toString().getBytes(StandardCharsets.UTF_8)));
		repo.updateRunLogStorageUri(companyId, runId, key);
	}

	public RunLogResult getRunExecutionLog(AuthenticatedUser user, UUID companyId, UUID runId) {
		runs.get(user, companyId, runId);
		var uriOpt = repo.findRunLogStorageUri(companyId, runId);
		if (uriOpt.isEmpty()) return new RunLogResult(runId, false, List.of());
		var streamOpt = storage.get(uriOpt.get());
		if (streamOpt.isEmpty()) return new RunLogResult(runId, false, List.of());
		List<RunLogEntry> entries = new ArrayList<>();
		try (var reader = new BufferedReader(new InputStreamReader(streamOpt.get(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.isBlank()) continue;
				JsonNode node = json.readTree(line);
				Instant ts = TimeUtils.parseInstantOrDefault(node.path("timestamp").asString(""), Instant.now());
				String eventType = node.path("eventType").asString("event");
				String message = redactor.redact(node.path("message").asString(""));
				entries.add(new RunLogEntry(ts, eventType, message));
			}
		} catch (IOException ex) {
			return new RunLogResult(runId, false, List.of());
		}
		return new RunLogResult(runId, true, List.copyOf(entries));
	}

	private static String deriveTitle(String body) {
		if (TextUtils.isBlank(body)) return "Chat follow-up task";
		return TextUtils.truncate(TextUtils.singleLine(body), 120);
	}
}
