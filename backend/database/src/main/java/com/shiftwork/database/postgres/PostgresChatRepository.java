package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.*;
import com.shiftwork.domain.ChatModels.*;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresChatRepository implements ChatRepository {
	private static final TypeReference<List<ToolCallTraceSummary>> TOOL_CALLS_TYPE = new TypeReference<>() {};
	private static final TypeReference<List<ChatContentPart>> CONTENT_PARTS_TYPE = new TypeReference<>() {};
	private static final String MESSAGE_SELECT = """
			select m.id, m.thread_id, m.seq, m.sender_kind, m.sender_user_id, m.sender_agent_id,
			       case
			         when m.sender_kind = 'HUMAN' then coalesce(u.display_name, u.email, 'Owner')
			         when m.sender_kind = 'AGENT' then coalesce(a.name, 'Agent')
			         else 'System'
			       end as sender_display_name,
			       m.reply_to_message_id,
			       (select count(*) from shiftwork_work.chat_messages r
			         where r.thread_id = m.thread_id and r.reply_to_message_id = m.id) as reply_count,
			       m.run_id, m.hop_depth, m.body_text, m.content_parts,
			       m.handoff_target_agent_id, m.linked_task_id, m.created_at
			  from shiftwork_work.chat_messages m
			  left join shiftwork_auth.users u on u.id = m.sender_user_id
			  left join shiftwork_agent.agents a on a.id = m.sender_agent_id
			""";

	private final DSLContext db;
	private final JsonMapper json;

	PostgresChatRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public List<ChatThreadSummary> listThreads(UUID companyId, UUID ownerUserId, ChatThreadKind kind, UUID agentId) {
		String kindFilter = kind == null ? null : kind.name();
		var rows = db.fetch("""
			select t.id, t.company_id, t.thread_kind, t.title, t.primary_agent_id, t.task_id,
			       greatest(t.next_seq - 1, 0) as last_seq,
			       (select left(m.body_text, 160) from shiftwork_work.chat_messages m
			         where m.thread_id = t.id order by m.seq desc limit 1) as last_preview,
			       t.updated_at
			  from shiftwork_work.chat_threads t
			 where t.company_id = ? and t.owner_user_id = ?
			   and (cast(? as text) is null or t.thread_kind = ?)
			   and (cast(? as uuid) is null or t.primary_agent_id = ?
			        or exists (select 1 from shiftwork_work.chat_thread_participants p
			                    where p.thread_id = t.id and p.agent_id = ?))
			 order by t.updated_at desc, t.id
			""", companyId, ownerUserId, kindFilter, kindFilter, agentId, agentId, agentId);
		return hydrateThreads(companyId, rows);
	}

	@Override
	public Optional<ChatThreadSummary> findThread(UUID companyId, UUID ownerUserId, UUID threadId) {
		var rows = db.fetch("""
			select t.id, t.company_id, t.thread_kind, t.title, t.primary_agent_id, t.task_id,
			       greatest(t.next_seq - 1, 0) as last_seq,
			       (select left(m.body_text, 160) from shiftwork_work.chat_messages m
			         where m.thread_id = t.id order by m.seq desc limit 1) as last_preview,
			       t.updated_at
			  from shiftwork_work.chat_threads t
			 where t.company_id = ? and t.owner_user_id = ? and t.id = ?
			""", companyId, ownerUserId, threadId);
		var list = hydrateThreads(companyId, rows);
		return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
	}

	@Override
	public Optional<ChatThreadSummary> findDmThread(UUID companyId, UUID ownerUserId, UUID primaryAgentId) {
		var rows = db.fetch("""
			select t.id, t.company_id, t.thread_kind, t.title, t.primary_agent_id, t.task_id,
			       greatest(t.next_seq - 1, 0) as last_seq,
			       (select left(m.body_text, 160) from shiftwork_work.chat_messages m
			         where m.thread_id = t.id order by m.seq desc limit 1) as last_preview,
			       t.updated_at
			  from shiftwork_work.chat_threads t
			 where t.company_id = ? and t.owner_user_id = ?
			   and t.thread_kind = 'AGENT_DM' and t.primary_agent_id = ?
			 order by t.updated_at desc, t.id
			 limit 1
			""", companyId, ownerUserId, primaryAgentId);
		var list = hydrateThreads(companyId, rows);
		return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
	}

	@Override
	@Transactional
	public DmThreadResult findOrCreateDmThread(UUID id, UUID companyId, UUID ownerUserId,
		UUID primaryAgentId, UUID taskId, String title) {
		Optional<UUID> insertedId = db.fetchOptional("""
			insert into shiftwork_work.chat_threads(id, company_id, owner_user_id, thread_kind, primary_agent_id, task_id, title)
			values (?, ?, ?, 'AGENT_DM', ?, ?, ?)
			on conflict (company_id, owner_user_id, primary_agent_id)
			    where thread_kind = 'AGENT_DM' and primary_agent_id is not null
			do nothing
			returning id
			""", id, companyId, ownerUserId, primaryAgentId, taskId, title)
			.map(r -> r.get(0, UUID.class));
		boolean created = insertedId.isPresent();
		UUID threadId = insertedId.orElseGet(() -> findDmThread(companyId, ownerUserId, primaryAgentId)
			.map(ChatThreadSummary::id)
			.orElseThrow());
		db.execute("""
			insert into shiftwork_work.chat_thread_participants(thread_id, company_id, agent_id)
			values (?, ?, ?)
			on conflict (thread_id, agent_id) do nothing
			""", threadId, companyId, primaryAgentId);
		return new DmThreadResult(findThread(companyId, ownerUserId, threadId).orElseThrow(), created);
	}

	@Override
	public Optional<ChatThreadSummary> findTaskThread(UUID companyId, UUID taskId) {
		var rows = db.fetch("""
			select t.id, t.company_id, t.thread_kind, t.title, t.primary_agent_id, t.task_id,
			       greatest(t.next_seq - 1, 0) as last_seq,
			       (select left(m.body_text, 160) from shiftwork_work.chat_messages m
			         where m.thread_id = t.id order by m.seq desc limit 1) as last_preview,
			       t.updated_at
			  from shiftwork_work.chat_threads t
			 where t.company_id = ? and t.thread_kind = 'TASK_THREAD' and t.task_id = ?
			 limit 1
			""", companyId, taskId);
		var list = hydrateThreads(companyId, rows);
		return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
	}

	@Override
	@Transactional
	public DmThreadResult findOrCreateTaskThread(UUID id, UUID companyId, UUID ownerUserId,
		UUID taskId, String title, List<UUID> participantAgentIds) {
		Optional<UUID> insertedId = db.fetchOptional("""
			insert into shiftwork_work.chat_threads(id, company_id, owner_user_id, thread_kind, primary_agent_id, task_id, title)
			values (?, ?, ?, 'TASK_THREAD', null, ?, ?)
			on conflict (company_id, task_id)
			    where thread_kind = 'TASK_THREAD' and task_id is not null
			do nothing
			returning id
			""", id, companyId, ownerUserId, taskId, title)
			.map(r -> r.get(0, UUID.class));
		boolean created = insertedId.isPresent();
		UUID threadId = insertedId.orElseGet(() -> findTaskThread(companyId, taskId)
			.map(ChatThreadSummary::id)
			.orElseThrow());
		if (participantAgentIds != null) {
			for (UUID agentId : participantAgentIds) {
				if (agentId != null) {
					addThreadParticipant(companyId, threadId, agentId);
				}
			}
		}
		return new DmThreadResult(findTaskThread(companyId, taskId).orElseThrow(), created);
	}

	@Override
	public void addThreadParticipant(UUID companyId, UUID threadId, UUID agentId) {
		db.execute("""
			insert into shiftwork_work.chat_thread_participants(thread_id, company_id, agent_id)
			values (?, ?, ?)
			on conflict (thread_id, agent_id) do nothing
			""", threadId, companyId, agentId);
	}

	@Override
	@Transactional
	public ChatThreadSummary createThread(UUID id, UUID companyId, UUID ownerUserId, ChatThreadKind kind,
		UUID primaryAgentId, UUID taskId, String title, List<UUID> participantAgentIds) {
		db.execute("""
			insert into shiftwork_work.chat_threads(id, company_id, owner_user_id, thread_kind, primary_agent_id, task_id, title)
			values (?, ?, ?, ?, ?, ?, ?)
			""", id, companyId, ownerUserId, kind.name(), primaryAgentId, taskId, title);
		if (participantAgentIds != null) {
			for (UUID agentId : participantAgentIds) {
				db.execute("""
					insert into shiftwork_work.chat_thread_participants(thread_id, company_id, agent_id)
					values (?, ?, ?)
					on conflict (thread_id, agent_id) do nothing
					""", id, companyId, agentId);
			}
		}
		return findThread(companyId, ownerUserId, id).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<ChatThreadSummary> updateThread(UUID companyId, UUID ownerUserId, UUID threadId,
		String title, List<UUID> participantAgentIds) {
		var existing = findThread(companyId, ownerUserId, threadId);
		if (existing.isEmpty()) return Optional.empty();
		if (title != null) {
			db.execute("""
				update shiftwork_work.chat_threads
				   set title = ?, updated_at = clock_timestamp()
				 where id = ? and company_id = ? and owner_user_id = ?
				""", title, threadId, companyId, ownerUserId);
		}
		if (participantAgentIds != null) {
			db.execute("delete from shiftwork_work.chat_thread_participants where thread_id = ? and company_id = ?",
				threadId, companyId);
			for (UUID agentId : participantAgentIds) {
				db.execute("""
					insert into shiftwork_work.chat_thread_participants(thread_id, company_id, agent_id)
					values (?, ?, ?)
					on conflict (thread_id, agent_id) do nothing
					""", threadId, companyId, agentId);
			}
		}
		return findThread(companyId, ownerUserId, threadId);
	}

	@Override
	public int countCompanyAgents(UUID companyId, List<UUID> agentIds) {
		if (agentIds == null || agentIds.isEmpty()) return 0;
		return db.fetchOne("""
			select count(*) from shiftwork_agent.agents
			 where company_id = ? and id = any(cast(? as uuid[]))
			""", companyId, agentIds.toArray(UUID[]::new)).get(0, int.class);
	}

	@Override
	public List<ChatParticipantAgent> listThreadParticipants(UUID companyId, UUID threadId) {
		return db.fetch("""
			select a.id, a.name, a.slug, a.job_title, a.status, a.avatar_character_version, a.avatar_palette_id
			  from shiftwork_work.chat_thread_participants p
			  join shiftwork_agent.agents a on a.id = p.agent_id and a.company_id = p.company_id
			 where p.company_id = ? and p.thread_id = ?
			 order by p.joined_at, a.name, a.id
			""", companyId, threadId).map(this::mapParticipant);
	}

	@Override
	public List<ChatMessage> listMessages(UUID companyId, UUID threadId, long afterSeq, int limit) {
		return db.fetch(MESSAGE_SELECT + """
			 where m.company_id = ? and m.thread_id = ? and m.seq > ?
			 order by m.seq asc
			 limit ?
			""", companyId, threadId, afterSeq, limit).map(this::mapMessage);
	}

	@Override
	public List<ChatMessage> listMessagesBefore(UUID companyId, UUID threadId, long beforeSeq, int limit) {
		return db.fetch("""
			select * from (
			""" + MESSAGE_SELECT + """
			 where m.company_id = ? and m.thread_id = ? and m.seq < ?
			 order by m.seq desc
			 limit ?
			) page
			order by page.seq asc
			""", companyId, threadId, beforeSeq, limit).map(this::mapMessage);
	}

	@Override
	public List<ChatMessage> listMessagesBeforeTimestamp(UUID companyId, UUID threadId,
		Instant beforeCreatedAt, UUID beforeId, int limit) {
		return db.fetch("""
			select * from (
			""" + MESSAGE_SELECT + """
			 where m.company_id = ? and m.thread_id = ?
			   and (cast(? as timestamptz) is null
			     or m.created_at < cast(? as timestamptz)
			     or (m.created_at = cast(? as timestamptz) and (cast(? as uuid) is null or m.id < cast(? as uuid))))
			 order by m.created_at desc, m.seq desc
			 limit ?
			) page
			order by page.seq asc
			""", companyId, threadId, beforeCreatedAt, beforeCreatedAt, beforeCreatedAt, beforeId, beforeId, limit)
			.map(this::mapMessage);
	}

	@Override
	public List<ChatMessage> listMessagesAround(UUID companyId, UUID threadId, long anchorSeq, int limit) {
		int beforeLimit = Math.max(1, (limit + 1) / 2);
		int afterLimit = Math.max(0, limit - beforeLimit);
		return db.fetch("""
			select * from (
			  (
			""" + MESSAGE_SELECT + """
			   where m.company_id = ? and m.thread_id = ? and m.seq <= ?
			   order by m.seq desc
			   limit ?
			  )
			  union all
			  (
			""" + MESSAGE_SELECT + """
			   where m.company_id = ? and m.thread_id = ? and m.seq > ?
			   order by m.seq asc
			   limit ?
			  )
			) window_rows
			order by window_rows.seq asc
			""", companyId, threadId, anchorSeq, beforeLimit, companyId, threadId, anchorSeq, afterLimit)
			.map(this::mapMessage);
	}

	@Override
	public List<ChatMessage> listDirectReplies(UUID companyId, UUID threadId, UUID parentMessageId, long afterSeq, int limit) {
		return db.fetch(MESSAGE_SELECT + """
			 where m.company_id = ? and m.thread_id = ? and m.reply_to_message_id = ? and m.seq > ?
			 order by m.seq asc
			 limit ?
			""", companyId, threadId, parentMessageId, afterSeq, limit).map(this::mapMessage);
	}

	@Override
	public int countDirectReplies(UUID companyId, UUID threadId, UUID parentMessageId) {
		return db.fetchOne("""
			select count(*)
			  from shiftwork_work.chat_messages
			 where company_id = ? and thread_id = ? and reply_to_message_id = ?
			""", companyId, threadId, parentMessageId).get(0, int.class);
	}

	@Override
	@Transactional
	public ChatMessage appendMessage(UUID id, UUID companyId, UUID threadId, ChatSenderKind senderKind,
		UUID senderUserId, UUID senderAgentId, UUID replyToMessageId, UUID runId, int hopDepth,
		String bodyText, List<ChatContentPart> contentParts, UUID handoffTargetAgentId) {
		return appendMessageIdempotent(id, companyId, threadId, senderKind, senderUserId, senderAgentId,
			replyToMessageId, runId, hopDepth, bodyText, contentParts, handoffTargetAgentId, null).message();
	}

	@Override
	@Transactional
	public ChatMessageResult appendMessageIdempotent(UUID id, UUID companyId, UUID threadId, ChatSenderKind senderKind,
		UUID senderUserId, UUID senderAgentId, UUID replyToMessageId, UUID runId, int hopDepth,
		String bodyText, List<ChatContentPart> contentParts, UUID handoffTargetAgentId, String clientRequestId) {
		if (clientRequestId != null && !clientRequestId.isBlank()) {
			var existing = findByClientRequestId(companyId, threadId, clientRequestId);
			if (existing.isPresent()) {
				return new ChatMessageResult(existing.get(), true);
			}
		}
		long seq = db.fetchOptional("""
			update shiftwork_work.chat_threads
			   set next_seq = next_seq + 1, updated_at = clock_timestamp()
			 where id = ? and company_id = ?
			 returning next_seq - 1
			""", threadId, companyId).map(r -> r.get(0, long.class)).orElseThrow();
		String partsJson = json.writeValueAsString(contentParts == null ? List.of() : contentParts);
		try {
			db.execute("""
				insert into shiftwork_work.chat_messages(
				    id, company_id, thread_id, seq, sender_kind, sender_user_id, sender_agent_id,
				    reply_to_message_id, run_id, hop_depth, body_text, content_parts, handoff_target_agent_id, client_request_id
				) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?)
				""", id, companyId, threadId, seq, senderKind.name(), senderUserId, senderAgentId,
				replyToMessageId, runId, hopDepth, bodyText, partsJson, handoffTargetAgentId,
				clientRequestId == null || clientRequestId.isBlank() ? null : clientRequestId);
			return new ChatMessageResult(findMessage(companyId, id).orElseThrow(), false);
		} catch (org.springframework.dao.DataIntegrityViolationException ex) {
			if (clientRequestId != null && !clientRequestId.isBlank()) {
				var existing = findByClientRequestId(companyId, threadId, clientRequestId);
				if (existing.isPresent()) {
					return new ChatMessageResult(existing.get(), true);
				}
			}
			throw ex;
		}
	}

	private Optional<ChatMessage> findByClientRequestId(UUID companyId, UUID threadId, String clientRequestId) {
		return db.fetchOptional(MESSAGE_SELECT + """
			 where m.company_id = ? and m.thread_id = ? and m.client_request_id = ?
			""", companyId, threadId, clientRequestId).map(this::mapMessage);
	}

	@Override
	public Optional<ChatMessage> findMessage(UUID companyId, UUID messageId) {
		return db.fetchOptional(MESSAGE_SELECT + """
			 where m.company_id = ? and m.id = ?
			""", companyId, messageId).map(this::mapMessage);
	}

	@Override
	public boolean linkMessageTask(UUID companyId, UUID messageId, UUID taskId) {
		int updated = db.execute("""
			update shiftwork_work.chat_messages
			   set linked_task_id = ?
			 where company_id = ? and id = ? and linked_task_id is null
			""", taskId, companyId, messageId);
		return updated == 1;
	}

	private static final String TRACE_SELECT = """
			select r.id as run_id, r.parent_run_id, coalesce(r.trace_id, r.id) as trace_id,
			       (select m.id from shiftwork_work.chat_messages m
			         where m.run_id = r.id and m.sender_kind = 'AGENT'
			         order by m.seq desc limit 1) as agent_message_id,
			       r.chat_message_id, r.agent_id, a.name as agent_name,
			       r.provider, r.auth_kind, r.billing_model, r.status, r.cancel_requested, r.hop_depth,
			       r.input_tokens, r.output_tokens, r.tool_calls_summary,
			       r.log_storage_uri, r.failure_message, r.started_at, r.finished_at
			  from shiftwork_work.task_runs r
			  join shiftwork_agent.agents a on a.id = r.agent_id and a.company_id = r.company_id
			 where r.company_id = ? and r.chat_thread_id = ?
			""";

	@Override
	public List<AgentTraceSpan> listThreadTraces(UUID companyId, UUID threadId) {
		return db.fetch(TRACE_SELECT + " order by r.created_at asc, r.hop_depth asc, r.id asc",
			companyId, threadId).map(this::mapTrace);
	}

	@Override
	public List<AgentTraceSpan> listActiveThreadTraces(UUID companyId, UUID threadId) {
		return db.fetch(TRACE_SELECT + """
			   and r.status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL')
			 order by r.created_at asc, r.hop_depth asc, r.id asc
			""", companyId, threadId).map(this::mapTrace);
	}

	@Override
	public Optional<ChatRunContext> findChatRunContext(UUID runId) {
		return db.fetchOptional("""
			select r.id, r.company_id, r.chat_thread_id, r.chat_message_id, r.parent_run_id,
			       coalesce(r.trace_id, r.id) as trace_id, r.agent_id, a.name as agent_name, r.hop_depth, r.requested_by_user_id
			  from shiftwork_work.task_runs r
			  join shiftwork_agent.agents a on a.id = r.agent_id and a.company_id = r.company_id
			 where r.id = ? and r.chat_thread_id is not null
			""", runId).map(row -> new ChatRunContext(
			row.get(0, UUID.class),
			row.get(1, UUID.class),
			row.get(2, UUID.class),
			row.get(3, UUID.class),
			row.get(4, UUID.class),
			row.get(5, UUID.class),
			row.get(6, UUID.class),
			row.get(7, String.class),
			row.get(8, int.class),
			row.get(9, UUID.class)
		));
	}

	@Override
	public List<ToolCallTraceSummary> findRunToolCallsSummary(UUID companyId, UUID runId) {
		return db.fetchOptional("""
			select tool_calls_summary from shiftwork_work.task_runs
			 where company_id = ? and id = ?
			""", companyId, runId)
			.map(r -> r.get(0, JSONB.class))
			.filter(j -> j != null && j.data() != null)
			.map(j -> json.readValue(j.data(), TOOL_CALLS_TYPE))
			.orElseGet(List::of);
	}

	@Override
	public void updateRunToolCallsSummary(UUID companyId, UUID runId, List<ToolCallTraceSummary> toolCalls) {
		db.execute("""
			update shiftwork_work.task_runs
			   set tool_calls_summary = cast(? as jsonb)
			 where company_id = ? and id = ?
			""", json.writeValueAsString(toolCalls == null ? List.of() : toolCalls), companyId, runId);
	}

	@Override
	public void updateRunLogStorageUri(UUID companyId, UUID runId, String storageUri) {
		db.execute("""
			update shiftwork_work.task_runs
			   set log_storage_uri = ?
			 where company_id = ? and id = ?
			""", storageUri, companyId, runId);
	}

	@Override
	public Optional<String> findRunLogStorageUri(UUID companyId, UUID runId) {
		return db.fetchOptional("""
			select log_storage_uri from shiftwork_work.task_runs
			 where company_id = ? and id = ?
			""", companyId, runId).map(row -> row.get(0, String.class)).filter(s -> s != null && !s.isBlank());
	}

	private List<ChatThreadSummary> hydrateThreads(UUID companyId, org.jooq.Result<Record> rows) {
		if (rows.isEmpty()) return List.of();
		List<UUID> threadIds = rows.map(r -> r.get("id", UUID.class));
		Map<UUID, List<ChatParticipantAgent>> byThread = new LinkedHashMap<>();
		for (UUID id : threadIds) byThread.put(id, new ArrayList<>());
		db.fetch("""
			select p.thread_id, a.id, a.name, a.slug, a.job_title, a.status,
			       a.avatar_character_version, a.avatar_palette_id
			  from shiftwork_work.chat_thread_participants p
			  join shiftwork_agent.agents a on a.id = p.agent_id and a.company_id = p.company_id
			 where p.company_id = ? and p.thread_id = any(cast(? as uuid[]))
			 order by p.joined_at, a.name, a.id
			""", companyId, threadIds.toArray(UUID[]::new)).forEach(r -> {
			UUID tid = r.get("thread_id", UUID.class);
			var list = byThread.get(tid);
			if (list != null) list.add(mapParticipant(r));
		});
		List<ChatThreadSummary> result = new ArrayList<>(rows.size());
		for (Record r : rows) {
			UUID id = r.get("id", UUID.class);
			result.add(new ChatThreadSummary(
				id,
				r.get("company_id", UUID.class),
				r.get("thread_kind", ChatThreadKind.class),
				r.get("title", String.class),
				r.get("primary_agent_id", UUID.class),
				r.get("task_id", UUID.class),
				byThread.getOrDefault(id, List.of()),
				r.get("last_seq", long.class),
				r.get("last_preview", String.class),
				r.get("updated_at", Instant.class)
			));
		}
		return result;
	}

	private ChatParticipantAgent mapParticipant(Record r) {
		UUID id = r.get("id", UUID.class);
		String name = r.get("name", String.class);
		String rawSlug = r.get("slug", String.class);
		String slug = (rawSlug == null || rawSlug.isBlank() || rawSlug.equalsIgnoreCase(id.toString()))
			? slugify(name) : rawSlug;
		return new ChatParticipantAgent(
			id,
			name,
			slug,
			r.get("job_title", String.class),
			r.get("status", AgentStatus.class),
			r.get("avatar_character_version", String.class),
			r.get("avatar_palette_id", String.class)
		);
	}

	private ChatMessage mapMessage(Record r) {
		JSONB partsJson = r.get("content_parts", JSONB.class);
		List<ChatContentPart> parts = partsJson == null || partsJson.data() == null
			? List.of() : json.readValue(partsJson.data(), CONTENT_PARTS_TYPE);
		Integer replyCount = r.get("reply_count", Integer.class);
		return new ChatMessage(
			r.get("id", UUID.class),
			r.get("thread_id", UUID.class),
			r.get("seq", long.class),
			r.get("sender_kind", ChatSenderKind.class),
			r.get("sender_user_id", UUID.class),
			r.get("sender_agent_id", UUID.class),
			r.get("sender_display_name", String.class),
			r.get("reply_to_message_id", UUID.class),
			replyCount == null ? 0 : replyCount,
			r.get("run_id", UUID.class),
			r.get("hop_depth", int.class),
			r.get("body_text", String.class),
			parts,
			r.get("handoff_target_agent_id", UUID.class),
			r.get("linked_task_id", UUID.class),
			r.get("created_at", Instant.class)
		);
	}

	private AgentTraceSpan mapTrace(Record r) {
		Instant started = r.get("started_at", Instant.class);
		Instant finished = r.get("finished_at", Instant.class);
		Long durationMs = started == null || finished == null ? null : Duration.between(started, finished).toMillis();
		UUID agentMsgId = r.get("agent_message_id", UUID.class);
		UUID triggerMsgId = r.get("chat_message_id", UUID.class);
		JSONB toolJson = r.get("tool_calls_summary", JSONB.class);
		List<ToolCallTraceSummary> toolCalls = toolJson == null || toolJson.data() == null
			? List.of() : json.readValue(toolJson.data(), TOOL_CALLS_TYPE);
		String logUri = r.get("log_storage_uri", String.class);
		return new AgentTraceSpan(
			r.get("run_id", UUID.class),
			r.get("parent_run_id", UUID.class),
			r.get("trace_id", UUID.class),
			agentMsgId != null ? agentMsgId : triggerMsgId,
			r.get("agent_id", UUID.class),
			r.get("agent_name", String.class),
			r.get("provider", ProviderKind.class),
			r.get("auth_kind", ConnectionAuthKind.class),
			r.get("billing_model", BillingModel.class),
			r.get("status", RunStatus.class),
			Boolean.TRUE.equals(r.get("cancel_requested", Boolean.class)),
			r.get("hop_depth", int.class),
			durationMs,
			r.get("input_tokens", Long.class),
			r.get("output_tokens", Long.class),
			toolCalls,
			logUri != null && !logUri.isBlank(),
			r.get("failure_message", String.class),
			started,
			finished
		);
	}

	private static String slugify(String name) {
		if (name == null) return "agent";
		String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
		return slug.isBlank() ? "agent" : slug;
	}
}
