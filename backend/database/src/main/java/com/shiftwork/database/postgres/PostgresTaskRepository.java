package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.TaskPriority;
import com.shiftwork.domain.TaskStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresTaskRepository implements TaskRepository {
	private static final String SELECT = """
		select t.*, array(select link.document_id from shiftwork_work.task_documents link
			         where link.company_id = t.company_id and link.task_id = t.id order by link.position) as linked_doc_ids, a.name as agent_name, active.status as active_status,
		       coalesce(u.display_name, u.email) as author,
		       report.id as report_id, report.output_text as report_text, report.auth_kind as report_auth,
		       source_chat.thread_id as source_chat_thread_id, source_chat.message_id as source_chat_message_id
		  from shiftwork_work.tasks t
		  left join shiftwork_agent.agents a on a.id = t.assigned_agent_id and a.company_id = t.company_id
		  left join shiftwork_auth.users u on u.id = t.created_by_user_id
		  left join shiftwork_work.task_runs active on active.id = t.active_run_id
		  left join lateral (
		       select r.id, r.output_text, r.auth_kind
		       from shiftwork_work.task_runs r
		       where r.task_id = t.id and r.company_id = t.company_id and r.finished_at is not null
		         and r.output_text is not null
		       order by r.finished_at desc, r.id
		       limit 1
		  ) report on true
		  left join lateral (
		       select m.thread_id, m.id as message_id
		       from shiftwork_work.chat_messages m
		       where m.company_id = t.company_id and m.linked_task_id = t.id
		       order by m.created_at asc, m.id
		       limit 1
		  ) source_chat on true
		  where t.company_id = ?
		""";

	private final DSLContext db;

	PostgresTaskRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public List<Summary> list(UUID company, TaskStatus status, UUID agent, Integer limit) {
		String statusName = status == null ? null : status.name();
		return db.fetch(SELECT + """
			 and (cast(? as text) is null or t.status = ?)
			 and (cast(? as uuid) is null or t.assigned_agent_id = ?)
			 order by t.updated_at desc, t.id limit cast(? as integer)
			""", company, statusName, statusName, agent, agent, limit).map(PostgresTaskRepository::summary);
	}

	@Override
	public Optional<Detail> find(UUID company, UUID id, boolean lock) {
		return db.fetchOptional(SELECT + " and t.id = ?" + (lock ? " for update of t" : ""), company, id)
			.map(PostgresTaskRepository::detail);
	}

	@Override
	public boolean lockDocuments(UUID company, List<UUID> ids) {
		if (ids.isEmpty()) return true;
		return db.fetch("""
			select id from shiftwork_work.company_documents
			 where company_id = ? and id = any(cast(? as uuid[]))
			 order by id for key share
			""", company, ids.toArray(UUID[]::new)).size() == ids.size();
	}

	@Override
	@Transactional
	public Detail create(UUID company, UUID user, Changes values) {
		int sequence = db.fetchSingle("""
			insert into shiftwork_company.company_counters as counters(company_id, next_task_seq)
			values (?, 2)
			on conflict (company_id) do update set next_task_seq = counters.next_task_seq + 1
			returning next_task_seq - 1
			""", company).get(0, int.class);
		UUID id = UUID.randomUUID();
		db.execute("""
			insert into shiftwork_work.tasks(id, company_id, task_key, title, description, status, priority,
				assigned_agent_id, created_by_user_id, override_connection_id, due_at, goal_snapshot)
			select ?, c.id, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as timestamptz), c.goal
			  from shiftwork_company.companies c where c.id = ?
			""", id, "SW-" + sequence, values.title(), values.description(), values.status().name(),
			values.priority().name(), values.assignedAgentId(), user, values.overrideConnectionId(), values.dueAt(), company);
		writeLinks(company, id, values.linkedDocIds());
		return find(company, id, false).orElseThrow();
	}

	@Override
	public Detail update(UUID company, UUID id, Changes values) {
		db.execute("""
			update shiftwork_work.tasks set title = ?, description = ?, status = ?, priority = ?,
				assigned_agent_id = ?, override_connection_id = ?, due_at = cast(? as timestamptz), updated_at = now()
			where company_id = ? and id = ?
			""", values.title(), values.description(), values.status().name(), values.priority().name(),
			values.assignedAgentId(), values.overrideConnectionId(), values.dueAt(), company, id);
		if (values.linkedDocIds() != null) writeLinks(company, id, values.linkedDocIds());
		return find(company, id, false).orElseThrow();
	}

	private void writeLinks(UUID company, UUID task, List<UUID> ids) {
		db.execute("delete from shiftwork_work.task_documents where company_id = ? and task_id = ?", company, task);
		if (ids.isEmpty()) return;
		db.execute("""
			insert into shiftwork_work.task_documents(company_id, task_id, document_id, position)
			select ?, ?, doc_id, ordinal::integer
			  from unnest(cast(? as uuid[])) with ordinality as links(doc_id, ordinal)
			""", company, task, ids.toArray(UUID[]::new));
	}

	private static Summary summary(Record row) {
		return new Summary(row.get("id", UUID.class), row.get("company_id", UUID.class),
			row.get("task_key", String.class), row.get("title", String.class), row.get("status", TaskStatus.class),
			row.get("priority", TaskPriority.class), row.get("assigned_agent_id", UUID.class),
			row.get("agent_name", String.class), row.get("active_run_id", UUID.class),
			row.get("active_status", RunStatus.class), row.get("updated_at", Instant.class));
	}

	private static Detail detail(Record row) {
		String auth = row.get("report_auth", String.class);
		String source = auth == null ? null : auth.equals("MANUAL_HANDOFF") ? "MANUAL_HANDOFF" : "CONNECTED_RUN";
		UUID sourceThreadId = row.get("source_chat_thread_id", UUID.class);
		UUID sourceMessageId = row.get("source_chat_message_id", UUID.class);
		SourceChat sourceChat = sourceThreadId != null && sourceMessageId != null
			? new SourceChat(sourceThreadId, sourceMessageId) : null;
		return new Detail(summary(row), row.get("description", String.class), row.get("goal_snapshot", String.class),
			List.of(row.get("linked_doc_ids", UUID[].class)),
			row.get("report_text", String.class), row.get("report_id", UUID.class), source, row.get("author", String.class),
			row.get("created_at", Instant.class), row.get("override_connection_id", UUID.class), row.get("due_at", Instant.class),
			sourceChat);
	}
}
