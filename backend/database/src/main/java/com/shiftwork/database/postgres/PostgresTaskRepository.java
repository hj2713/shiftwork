package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.*;
import com.shiftwork.domain.TaskPhase2Models.TaskRadarSummary;
import com.shiftwork.domain.TaskPhase2Models.UnblockDescriptor;
import com.shiftwork.domain.TaskPhase3Models.*;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProductSummaryCounts;
import java.time.Instant;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresTaskRepository implements TaskRepository {

	private static final String SELECT = """
		select t.*,
		       array(select link.document_id from shiftwork_work.task_documents link
		              where link.company_id = t.company_id and link.task_id = t.id order by link.position) as linked_doc_ids,
		       a.name as agent_name, a.job_title as agent_job_title,
		       a.avatar_character_version as agent_avatar_char, a.avatar_palette_id as agent_avatar_palette,
		       au.display_name as assignee_user_display_name, au.email as assignee_user_email,
		       cu.display_name as created_user_display_name, cu.email as created_user_email,
		       ca.name as created_agent_name, ca.job_title as created_agent_job_title,
		       ca.avatar_character_version as created_agent_avatar_char, ca.avatar_palette_id as created_agent_avatar_palette,
		       active.status as active_status,
		       latest_run.id as latest_run_id, latest_run.status as latest_run_status,
		       latest_run.task_contract_version as latest_run_contract_version,
		       report.id as report_id, report.output_text as report_text, report.auth_kind as report_auth,
		       source_chat.thread_id as source_chat_thread_id, source_chat.message_id as source_chat_message_id,
		       trs.last_read_at as viewer_last_read_at, trs.archived_from_inbox_at as viewer_archived_at,
		       (select count(*) from shiftwork_work.task_participants tp
		         where tp.company_id = t.company_id and tp.task_id = t.id) as participant_count,
		       wu.display_name as waiting_user_display_name, wu.email as waiting_user_email,
		       wa.name as waiting_agent_name,
		       (select count(*) from shiftwork_work.task_clarifications tc
		         where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING') as pending_clarification_count,
		       pt.task_key as parent_task_key,
		       (select count(*) from shiftwork_work.tasks ch
		         where ch.company_id = t.company_id and ch.parent_task_id = t.id) as subtask_count,
		       (select count(*) from shiftwork_work.tasks ch
		         where ch.company_id = t.company_id and ch.parent_task_id = t.id and ch.status in ('DONE', 'CANCELLED')) as completed_subtask_count,
		       (select count(*) from shiftwork_work.task_relations tr
		          join shiftwork_work.tasks src on src.company_id = tr.company_id and src.id = tr.source_task_id
		         where tr.company_id = t.company_id and tr.target_task_id = t.id
		           and tr.relation_type = 'BLOCKS' and src.status <> 'DONE') as unresolved_blocker_count,
		       tt.name as task_type_name,
		       coalesce(wp_stats.total_count, 0) as wp_total_count,
		       coalesce(wp_stats.branch_count, 0) as wp_branch_count,
		       coalesce(wp_stats.commit_count, 0) as wp_commit_count,
		       coalesce(wp_stats.pr_count, 0) as wp_pr_count,
		       coalesce(wp_stats.preview_count, 0) as wp_preview_count,
		       coalesce(wp_stats.doc_count, 0) as wp_doc_count,
		       coalesce(wp_stats.artifact_count, 0) as wp_artifact_count
		  from shiftwork_work.tasks t
		  left join shiftwork_work.task_types tt on tt.company_id = t.company_id and tt.id = t.task_type_id
		  left join lateral (
		       select count(*) as total_count,
		              count(*) filter (where product_type = 'BRANCH') as branch_count,
		              count(*) filter (where product_type = 'COMMIT') as commit_count,
		              count(*) filter (where product_type = 'PULL_REQUEST') as pr_count,
		              count(*) filter (where product_type = 'PREVIEW_URL') as preview_count,
		              count(*) filter (where product_type = 'DOCUMENT') as doc_count,
		              count(*) filter (where product_type in ('ARTIFACT', 'RUNTIME_SERVICE')) as artifact_count
		         from shiftwork_work.task_work_products wp
		        where wp.company_id = t.company_id and wp.task_id = t.id
		  ) wp_stats on true
		  left join shiftwork_work.tasks pt on pt.company_id = t.company_id and pt.id = t.parent_task_id
		  left join shiftwork_agent.agents a on a.id = t.assigned_agent_id and a.company_id = t.company_id
		  left join shiftwork_auth.users au on au.id = t.assignee_user_id
		  left join shiftwork_auth.users cu on cu.id = t.created_by_user_id
		  left join shiftwork_agent.agents ca on ca.id = t.created_by_agent_id and ca.company_id = t.company_id
		  left join shiftwork_auth.users wu on wu.id = t.waiting_on_user_id
		  left join shiftwork_agent.agents wa on wa.id = t.waiting_on_agent_id and wa.company_id = t.company_id
		  left join shiftwork_work.task_runs active on active.id = t.active_run_id
		  left join lateral (
		       select r.id, r.status, r.task_contract_version
		         from shiftwork_work.task_runs r
		        where r.task_id = t.id and r.company_id = t.company_id
		        order by r.created_at desc, r.id desc
		        limit 1
		  ) latest_run on true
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
		  left join shiftwork_work.task_read_states trs
		         on trs.company_id = t.company_id and trs.task_id = t.id and trs.user_id = cast(? as uuid)
		 where t.company_id = ?
		""";

	private static final String UNREAD_PREDICATE = """
		(
		  (trs.last_read_at is not null and t.updated_at > trs.last_read_at
		    and (trs.archived_from_inbox_at is null or t.updated_at > trs.archived_from_inbox_at))
		  or
		  (trs.last_read_at is null and (
		    t.created_by_type <> 'USER'
		    or t.created_by_user_id is distinct from cast(? as uuid)
		    or t.updated_at > t.created_at
		  ))
		)
		""";

	private static final TypeReference<List<TaskActivityChange>> CHANGES_TYPE = new TypeReference<>() {};
	private static final TypeReference<Map<String, Object>> CUSTOM_FIELDS_TYPE = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresTaskRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public List<Summary> list(UUID company, UUID viewerUserId, TaskFilter filter) {
		String statusName = filter.status() == null ? null : filter.status().name();
		String priorityName = filter.priority() == null ? null : filter.priority().name();
		String assigneeTypeName = filter.assigneeType() == null ? null : filter.assigneeType().name();
		String createdByTypeName = filter.createdByType() == null ? null : filter.createdByType().name();
		String participantRoleName = filter.participantRole() == null ? null : filter.participantRole().name();
		String searchPattern = (filter.query() == null || filter.query().isBlank())
			? null
			: "%" + escapeLike(filter.query().strip()) + "%";

		var rows = db.fetch(SELECT + """
			 and (cast(? as text) is null or t.status = ?)
			 and (cast(? as text) is null or t.priority = ?)
			 and (cast(? as text) is null or t.assignee_type = ?)
			 and (cast(? as uuid) is null or t.assignee_user_id = ?)
			 and (cast(? as uuid) is null or t.assigned_agent_id = ?)
			 and (not ? or t.assignee_type = 'NONE')
			 and (cast(? as text) is null or t.created_by_type = ?)
			 and (cast(? as uuid) is null or exists (
			     select 1 from shiftwork_work.task_label_links ll
			      where ll.company_id = t.company_id and ll.task_id = t.id and ll.label_id = ?))
			 and (cast(? as uuid) is null or exists (
			     select 1 from shiftwork_work.task_participants tp
			      where tp.company_id = t.company_id and tp.task_id = t.id
			        and (tp.user_id = ? or tp.agent_id = ?)
			        and (cast(? as text) is null or tp.role = ?)))
			 and (cast(? as text) is null or exists (
			     select 1 from shiftwork_work.task_participants tp
			      where tp.company_id = t.company_id and tp.task_id = t.id
			        and tp.role = ?
			        and (not ? or cast(? as uuid) is null or (tp.participant_type = 'USER' and tp.user_id = ?))))
			 and (not ? or cast(? as uuid) is null or (
			     t.assignee_user_id = ?
			     or (t.created_by_type = 'USER' and t.created_by_user_id = ?)
			     or exists (select 1 from shiftwork_work.task_participants tp
			                 where tp.company_id = t.company_id and tp.task_id = t.id
			                   and tp.participant_type = 'USER' and tp.user_id = ?)))
			 and (not ? or cast(? as uuid) is null or """ + UNREAD_PREDICATE + """
			     )
			 and (not ? or cast(? as uuid) is null or (
			     t.assignee_user_id = ?
			     or (t.status = 'BLOCKED' and t.waiting_on_type = 'USER' and t.waiting_on_user_id = ?)
			     or exists (select 1 from shiftwork_work.task_clarifications tc
			                 where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING'
			                   and (tc.addressee_type = 'ANY_HUMAN'
			                     or (tc.addressee_type = 'USER' and tc.addressee_user_id = ?)))))
			 and (not ? or t.status = 'BLOCKED')
			 and (not ? or exists (
			     select 1 from shiftwork_work.task_clarifications tc
			      where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING'))
			 and (cast(? as uuid) is null or t.parent_task_id = ?)
			 and (not ? or t.parent_task_id is null)
			 and (not ? or (
			     t.status = 'TODO'
			     and t.blocked_reason is null
			     and not exists (
			         select 1 from shiftwork_work.task_clarifications tc
			          where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING')
			     and not exists (
			         select 1 from shiftwork_work.task_relations tr
			           join shiftwork_work.tasks src on src.company_id = tr.company_id and src.id = tr.source_task_id
			          where tr.company_id = t.company_id and tr.target_task_id = t.id
			            and tr.relation_type = 'BLOCKS' and src.status <> 'DONE')))
			 and (not ? or (
			     t.blocked_reason is null
			     and not exists (
			         select 1 from shiftwork_work.task_clarifications tc
			          where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING')
			     and not exists (
			         select 1 from shiftwork_work.task_relations tr
			           join shiftwork_work.tasks src on src.company_id = tr.company_id and src.id = tr.source_task_id
			          where tr.company_id = t.company_id and tr.target_task_id = t.id
			            and tr.relation_type = 'BLOCKS' and src.status <> 'DONE')))
			 and (cast(? as text) is null or upper(t.task_type_key) = upper(?))
			 and (cast(? as text) is null
			     or t.task_key ilike ? escape '\\'
			     or t.title ilike ? escape '\\'
			     or coalesce(t.description, '') ilike ? escape '\\')
			 order by
			   case when ? then (case t.priority when 'URGENT' then 4 when 'HIGH' then 3 when 'MEDIUM' then 2 else 1 end) else 0 end desc,
			   case when ? then t.due_at end asc nulls last,
			   case when ? then t.created_at end asc,
			   t.updated_at desc, t.id limit cast(? as integer)
			""",
			viewerUserId, company,
			statusName, statusName,
			priorityName, priorityName,
			assigneeTypeName, assigneeTypeName,
			filter.assigneeUserId(), filter.assigneeUserId(),
			filter.assignedAgentId(), filter.assignedAgentId(),
			filter.unassigned(),
			createdByTypeName, createdByTypeName,
			filter.labelId(), filter.labelId(),
			filter.participantId(), filter.participantId(), filter.participantId(), participantRoleName, participantRoleName,
			participantRoleName, participantRoleName, filter.involvingMe(), viewerUserId, viewerUserId,
			filter.involvingMe(), viewerUserId, viewerUserId, viewerUserId, viewerUserId,
			filter.unreadOnly(), viewerUserId, viewerUserId,
			filter.waitingOnMe(), viewerUserId, viewerUserId, viewerUserId, viewerUserId,
			filter.blockedOnly(),
			filter.needsClarification(),
			filter.parentTaskId(), filter.parentTaskId(),
			filter.rootOnly(),
			filter.readyOnly(),
			filter.unblockedOnly(),
			filter.taskTypeKey(), filter.taskTypeKey(),
			searchPattern, searchPattern, searchPattern, searchPattern,
			useReadySort(filter), useReadySort(filter), useReadySort(filter),
			filter.limit());

		if (rows.isEmpty()) return List.of();
		List<UUID> taskIds = rows.map(r -> r.get("id", UUID.class));
		Map<UUID, List<TaskLabel>> labelsByTask = loadLabelsForTasks(company, taskIds);
		return rows.map(row -> summary(row, viewerUserId, labelsByTask.getOrDefault(row.get("id", UUID.class), List.of())));
	}

	@Override
	public Optional<Detail> find(UUID company, UUID id, UUID viewerUserId, boolean lock) {
		var rowOpt = db.fetchOptional(
			SELECT + " and t.id = ?" + (lock ? " for update of t" : ""),
			viewerUserId, company, id);
		if (rowOpt.isEmpty()) return Optional.empty();
		List<TaskLabel> labels = loadLabelsForTasks(company, List.of(id)).getOrDefault(id, List.of());
		List<TaskParticipant> participants = listParticipants(company, id);
		return Optional.of(detail(rowOpt.get(), viewerUserId, labels, participants));
	}

	@Override
	public boolean lockDocuments(UUID company, List<UUID> ids) {
		if (ids == null || ids.isEmpty()) return true;
		return db.fetch("""
			select id from shiftwork_work.company_documents
			 where company_id = ? and id = any(cast(? as uuid[]))
			 order by id for key share
			""", company, ids.toArray(UUID[]::new)).size() == ids.size();
	}

	@Override
	public boolean lockLabels(UUID company, List<UUID> labelIds) {
		if (labelIds == null || labelIds.isEmpty()) return true;
		return db.fetch("""
			select id from shiftwork_work.task_labels
			 where company_id = ? and id = any(cast(? as uuid[]))
			 order by id for key share
			""", company, labelIds.toArray(UUID[]::new)).size() == labelIds.size();
	}

	@Override
	@Transactional
	public Detail create(UUID company, UUID user, Changes values) {
		return create(company, TaskActorType.USER, user, null, null, values);
	}

	@Override
	@Transactional
	public Detail create(UUID company, TaskActorType actorType, UUID userId, UUID agentId, UUID runId, Changes values) {
		int sequence = db.fetchSingle("""
			insert into shiftwork_company.company_counters as counters(company_id, next_task_seq)
			values (?, 2)
			on conflict (company_id) do update set next_task_seq = counters.next_task_seq + 1
			returning next_task_seq - 1
			""", company).get(0, int.class);
		UUID id = UUID.randomUUID();
		String taskKey = "SW-" + sequence;
		TaskActorType creatorType = actorType == null ? TaskActorType.USER : actorType;
		TaskAssigneeType assigneeType = values.assigneeType() != null
			? values.assigneeType()
			: values.assignedAgentId() != null ? TaskAssigneeType.AGENT
			: values.assigneeUserId() != null ? TaskAssigneeType.USER : TaskAssigneeType.NONE;
		List<UUID> docs = values.linkedDocIds() == null ? List.of() : values.linkedDocIds();
		List<UUID> labels = values.labelIds() == null ? List.of() : values.labelIds();
		String resolvedTypeKey = (values.taskTypeKey() == null || values.taskTypeKey().isBlank())
			? "GENERAL" : values.taskTypeKey().strip().toUpperCase(Locale.ROOT);
		UUID resolvedTypeId = values.taskTypeId();
		if (resolvedTypeId == null) {
			resolvedTypeId = db.fetchOptional(
				"select id from shiftwork_work.task_types where company_id = ? and upper(key) = ?",
				company, resolvedTypeKey).map(r -> r.get(0, UUID.class)).orElse(null);
		}
		TaskReviewPolicy resolvedReviewPolicy = values.reviewPolicy() == null ? TaskReviewPolicy.NONE : values.reviewPolicy();
		Map<String, Object> customFields = sanitizeCustomFields(values.customFields());
		Map<String, Object> contractCustomFields = TaskContractHash.filterContractRelevant(
			customFields, values.contractRelevantCustomKeys());
		String contractHash = TaskContractHash.compute(values.title(), values.description(), values.acceptanceCriteria(), docs, contractCustomFields);
		String customFieldsJson = json.writeValueAsString(customFields);
		String contractCustomFieldsJson = json.writeValueAsString(contractCustomFields);
		TaskStatus initialStatus = values.status() == null ? TaskStatus.TODO : values.status();
		boolean started = initialStatus == TaskStatus.IN_PROGRESS || initialStatus == TaskStatus.DONE;
		boolean completed = initialStatus == TaskStatus.DONE;
		boolean cancelled = initialStatus == TaskStatus.CANCELLED;

		UUID responsibleUserId = resolveResponsibleUser(company, creatorType, userId, agentId);
		int hierarchyDepth = 0;
		if (values.parentTaskId() != null) {
			var parentRow = db.fetchOptional("""
				select hierarchy_depth, task_key from shiftwork_work.tasks
				 where company_id = ? and id = ?
				""", company, values.parentTaskId()).orElseThrow();
			hierarchyDepth = parentRow.get(0, int.class) + 1;
			if (hierarchyDepth > 10) {
				throw new HierarchyDepthException("Task subtask hierarchy cannot exceed maximum depth of 10");
			}
		}

		db.execute("""
			insert into shiftwork_work.tasks(
			  id, company_id, task_key, title, description, status, priority,
			  created_by_type, created_by_user_id, created_by_agent_id, created_by_run_id, responsible_user_id,
			  assignee_type, assignee_user_id, assigned_agent_id, override_connection_id, due_at, goal_snapshot,
			  parent_task_id, hierarchy_depth,
			  task_type_id, task_type_key, custom_fields_json, review_policy,
			  started_at, completed_at, cancelled_at,
			  acceptance_criteria, contract_version, contract_hash, contract_updated_at,
			  created_at, updated_at)
			select ?, c.id, ?, ?, ?, ?, ?,
			       ?, ?, ?, ?, ?,
			       ?, ?, ?, ?, cast(? as timestamptz), c.goal,
			       cast(? as uuid), ?,
			       cast(? as uuid), ?, cast(? as jsonb), ?,
			       case when ? then clock_timestamp() else null end,
			       case when ? then clock_timestamp() else null end,
			       case when ? then clock_timestamp() else null end,
			       ?, 1, ?, clock_timestamp(),
			       clock_timestamp(), clock_timestamp()
			  from shiftwork_company.companies c where c.id = ?
			""",
			id, taskKey, values.title(), values.description(), initialStatus.name(), values.priority().name(),
			creatorType.name(), userId, agentId, runId, responsibleUserId,
			assigneeType.name(), values.assigneeUserId(), values.assignedAgentId(), values.overrideConnectionId(),
			values.dueAt(),
			values.parentTaskId(), hierarchyDepth,
			resolvedTypeId, resolvedTypeKey, customFieldsJson, resolvedReviewPolicy.name(),
			started, completed, cancelled,
			values.acceptanceCriteria(), contractHash, company);

		writeLinks(company, id, docs);
		writeLabelLinks(company, id, labels);

		String actorLabel = resolveActorLabel(company, creatorType, userId, agentId);
		db.execute("""
			insert into shiftwork_work.task_contract_revisions(
			  company_id, task_id, version, contract_hash, title, description, acceptance_criteria,
			  linked_doc_ids, custom_fields_json, author_type, author_user_id, author_agent_id, author_label, created_at)
			values (?, ?, 1, ?, ?, ?, ?, cast(? as uuid[]), cast(? as jsonb), ?, ?, ?, ?, clock_timestamp())
			""",
			company, id, contractHash, values.title(), values.description(), values.acceptanceCriteria(),
			docs.toArray(UUID[]::new), contractCustomFieldsJson, creatorType.name(), userId, agentId, actorLabel);

		List<TaskActivityChange> initialChanges = buildCreationChanges(company, values, assigneeType, docs, labels, resolvedTypeKey, customFields);
		TaskActivitySql.record(db, json, company, id,
			toActivityActorType(creatorType), userId, agentId, actorLabel, runId,
			"task.created", TaskActivityCategory.CHANGES, initialChanges,
			"Created task " + taskKey, Map.of("taskKey", taskKey));

		if (values.parentTaskId() != null) {
			TaskActivitySql.record(db, json, company, values.parentTaskId(),
				toActivityActorType(creatorType), userId, agentId, actorLabel, runId,
				"task.subtask_created", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("subtasks", null, id.toString(), null, taskKey + " · " + values.title())),
				"Added subtask " + taskKey + ": " + values.title(),
				Map.of("subtaskId", id.toString(), "subtaskKey", taskKey));
		}

		if (userId != null) {
			db.execute("""
				insert into shiftwork_work.task_read_states(company_id, task_id, user_id, last_read_at)
				select ?, ?, ?, updated_at from shiftwork_work.tasks where company_id = ? and id = ?
				on conflict (company_id, task_id, user_id) do update set last_read_at = excluded.last_read_at
				""", company, id, userId, company, id);
		}

		return find(company, id, userId, false).orElseThrow();
	}

	@Override
	@Transactional
	public Detail update(UUID company, UUID id, Changes values) {
		Detail old = find(company, id, null, true).orElseThrow();
		return update(company, id, null, values, old);
	}

	@Override
	@Transactional
	public Detail update(UUID company, UUID id, UUID actorUserId, Changes values, Detail old) {
		TaskActivityActorType actorType = actorUserId == null ? TaskActivityActorType.SYSTEM : TaskActivityActorType.USER;
		return update(company, id, actorType, actorUserId, null, null, values, old);
	}

	@Override
	@Transactional
	public Detail update(UUID company, UUID id, TaskActivityActorType actorType, UUID actorUserId, UUID actorAgentId,
		UUID actorRunId, Changes values, Detail old) {
		if (values.expectedVersion() != null && values.expectedVersion() != old.summary().version()) {
			throw new VersionConflictException(values.expectedVersion(), old.summary().version());
		}

		List<UUID> effectiveDocs = values.linkedDocIds() == null ? old.linkedDocIds() : values.linkedDocIds();
		List<UUID> effectiveLabels = values.labelIds() == null
			? old.summary().labels().stream().map(TaskLabel::id).toList()
			: values.labelIds();

		TaskAssigneeType nextAssigneeType = values.assigneeType() != null
			? values.assigneeType()
			: values.assignedAgentId() != null ? TaskAssigneeType.AGENT
			: values.assigneeUserId() != null ? TaskAssigneeType.USER : TaskAssigneeType.NONE;

		boolean parentChanged = !Objects.equals(old.summary().parentTaskId(), values.parentTaskId());
		int nextHierarchyDepth = old.summary().hierarchyDepth();
		if (parentChanged) {
			nextHierarchyDepth = validateAndComputeReparentDepth(company, id, values.parentTaskId(), old.summary().hierarchyDepth());
		}

		String nextTypeKey = (values.taskTypeKey() == null || values.taskTypeKey().isBlank())
			? old.summary().taskTypeKey()
			: values.taskTypeKey().strip().toUpperCase(Locale.ROOT);
		UUID nextTypeId = values.taskTypeId() != null ? values.taskTypeId() : old.summary().taskTypeId();
		if (values.taskTypeId() == null && !Objects.equals(old.summary().taskTypeKey(), nextTypeKey)) {
			nextTypeId = db.fetchOptional(
				"select id from shiftwork_work.task_types where company_id = ? and upper(key) = ?",
				company, nextTypeKey).map(r -> r.get(0, UUID.class)).orElse(null);
		}
		TaskReviewPolicy nextReviewPolicy = values.reviewPolicy() != null ? values.reviewPolicy() : old.summary().reviewPolicy();
		Map<String, Object> nextCustomFields = values.customFields() != null
			? sanitizeCustomFields(values.customFields())
			: sanitizeCustomFields(old.customFields());
		Map<String, Object> contractCustomFields = TaskContractHash.filterContractRelevant(
			nextCustomFields, values.contractRelevantCustomKeys());

		List<TaskActivityChange> changes = computeDiffs(company, old, values, nextAssigneeType, effectiveDocs, effectiveLabels,
			nextTypeKey, nextReviewPolicy, nextCustomFields);
		if (changes.isEmpty()) {
			return old;
		}

		String newContractHash = TaskContractHash.compute(values.title(), values.description(), values.acceptanceCriteria(),
			effectiveDocs, contractCustomFields);
		boolean contractChanged = !newContractHash.equals(old.contractHash());
		int nextContractVersion = contractChanged ? old.summary().contractVersion() + 1 : old.summary().contractVersion();
		String customFieldsJson = json.writeValueAsString(nextCustomFields);
		String contractCustomFieldsJson = json.writeValueAsString(contractCustomFields);

		boolean enterInProgress = values.status() == TaskStatus.IN_PROGRESS && old.startedAt() == null;
		boolean isDone = values.status() == TaskStatus.DONE;
		boolean isCancelled = values.status() == TaskStatus.CANCELLED;
		boolean wasDone = old.summary().status() == TaskStatus.DONE && old.completedAt() != null;
		boolean wasCancelled = old.summary().status() == TaskStatus.CANCELLED && old.cancelledAt() != null;

		boolean isBlocked = values.status() == TaskStatus.BLOCKED;
		String nextWaitingType = null;
		UUID nextWaitingUserId = null;
		UUID nextWaitingAgentId = null;
		String nextBlockedReason = null;
		String nextUnblockJson = null;
		if (isBlocked) {
			UnblockDescriptor prevDesc = old.summary().blockedDescriptor();
			TaskWaitingOnType wType = values.waitingOnType() != null
				? values.waitingOnType()
				: (prevDesc != null ? prevDesc.waitingOnType() : null);
			nextWaitingType = wType == null ? null : wType.name();
			if (wType == TaskWaitingOnType.USER) {
				nextWaitingUserId = values.waitingOnUserId() != null ? values.waitingOnUserId()
					: (prevDesc != null ? prevDesc.waitingOnUserId() : null);
			} else if (wType == TaskWaitingOnType.AGENT) {
				nextWaitingAgentId = values.waitingOnAgentId() != null ? values.waitingOnAgentId()
					: (prevDesc != null ? prevDesc.waitingOnAgentId() : null);
			}
			TaskBlockedReason reason = values.blockedReason() != null
				? values.blockedReason()
				: (prevDesc != null ? prevDesc.reasonCode() : null);
			nextBlockedReason = reason == null ? null : reason.name();
			String nextAction = values.nextAction() != null
				? values.nextAction()
				: (prevDesc != null ? prevDesc.nextAction() : null);
			if (wType != null || reason != null || nextAction != null) {
				Map<String, Object> descMap = new LinkedHashMap<>();
				if (wType != null) descMap.put("waitingOnType", wType.name());
				if (reason != null) descMap.put("reasonCode", reason.name());
				if (nextAction != null) descMap.put("nextAction", nextAction);
				if (prevDesc != null && prevDesc.clarificationId() != null) {
					descMap.put("clarificationId", prevDesc.clarificationId().toString());
				}
				nextUnblockJson = json.writeValueAsString(descMap);
			}
		}

		int updated = db.execute("""
			update shiftwork_work.tasks
			   set title = ?,
			       description = ?,
			       status = ?,
			       priority = ?,
			       assignee_type = ?,
			       assignee_user_id = ?,
			       assigned_agent_id = ?,
			       override_connection_id = ?,
			       due_at = cast(? as timestamptz),
			       acceptance_criteria = ?,
			       parent_task_id = cast(? as uuid),
			       hierarchy_depth = ?,
			       task_type_id = cast(? as uuid),
			       task_type_key = ?,
			       custom_fields_json = cast(? as jsonb),
			       review_policy = ?,
			       waiting_on_type = cast(? as text),
			       waiting_on_user_id = cast(? as uuid),
			       waiting_on_agent_id = cast(? as uuid),
			       blocked_reason = cast(? as text),
			       unblock_descriptor = cast(? as jsonb),
			       blocked_transition_at = case when ? then coalesce(blocked_transition_at, clock_timestamp()) else null end,
			       blocked_owner_notified_at = case when ? then blocked_owner_notified_at else null end,
			       started_at = case when ? then clock_timestamp() else started_at end,
			       completed_at = case when ? then coalesce(completed_at, clock_timestamp()) else null end,
			       cancelled_at = case when ? then coalesce(cancelled_at, clock_timestamp()) else null end,
			       contract_version = ?,
			       contract_hash = ?,
			       contract_updated_at = case when ? then clock_timestamp() else contract_updated_at end,
			       version = version + 1,
			       updated_at = clock_timestamp()
			 where company_id = ? and id = ? and version = ?
			""",
			values.title(), values.description(), values.status().name(), values.priority().name(),
			nextAssigneeType.name(), values.assigneeUserId(), values.assignedAgentId(),
			values.overrideConnectionId(), values.dueAt(), values.acceptanceCriteria(),
			values.parentTaskId(), nextHierarchyDepth,
			nextTypeId, nextTypeKey, customFieldsJson, nextReviewPolicy.name(),
			nextWaitingType, nextWaitingUserId, nextWaitingAgentId, nextBlockedReason, nextUnblockJson,
			isBlocked, isBlocked,
			enterInProgress, isDone, isCancelled,
			nextContractVersion, newContractHash, contractChanged,
			company, id, old.summary().version());

		if (updated != 1) {
			int currentVersion = db.fetchOptional(
				"select version from shiftwork_work.tasks where company_id = ? and id = ?", company, id)
				.map(r -> r.get(0, int.class)).orElse(old.summary().version());
			throw new VersionConflictException(
				values.expectedVersion() == null ? old.summary().version() : values.expectedVersion(),
				currentVersion);
		}

		if (parentChanged && nextHierarchyDepth != old.summary().hierarchyDepth()) {
			updateDescendantDepths(company, id, nextHierarchyDepth);
		}

		if (values.linkedDocIds() != null) writeLinks(company, id, values.linkedDocIds());
		if (values.labelIds() != null) writeLabelLinks(company, id, values.labelIds());

		TaskActivityActorType effectiveActivityActorType = actorType == null ? TaskActivityActorType.SYSTEM : actorType;
		TaskActorType contentActorType = effectiveActivityActorType == TaskActivityActorType.AGENT
			? TaskActorType.AGENT
			: effectiveActivityActorType == TaskActivityActorType.USER ? TaskActorType.USER : TaskActorType.SYSTEM;
		String actorLabel = resolveActorLabel(company, contentActorType, actorUserId, actorAgentId);

		String actionCode = resolveActionCode(changes, nextAssigneeType);
		String summaryText = summarizeChanges(changes);
		TaskActivitySql.record(db, json, company, id, effectiveActivityActorType, actorUserId, actorAgentId, actorLabel,
			actorRunId, actionCode, TaskActivityCategory.CHANGES, changes, summaryText, Map.of());

		if (contractChanged) {
			db.execute("""
				insert into shiftwork_work.task_contract_revisions(
				  company_id, task_id, version, contract_hash, title, description, acceptance_criteria,
				  linked_doc_ids, custom_fields_json, author_type, author_user_id, author_agent_id, author_label, created_at)
				values (?, ?, ?, ?, ?, ?, ?, cast(? as uuid[]), cast(? as jsonb), ?, ?, ?, ?, clock_timestamp())
				""",
				company, id, nextContractVersion, newContractHash, values.title(), values.description(),
				values.acceptanceCriteria(), effectiveDocs.toArray(UUID[]::new), contractCustomFieldsJson,
				contentActorType.name(), actorUserId, actorAgentId, actorLabel);

			int oldContractVer = old.summary().contractVersion();
			TaskActivitySql.record(db, json, company, id, effectiveActivityActorType, actorUserId, actorAgentId, actorLabel,
				actorRunId, "task.contract_updated", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("contractVersion", oldContractVer, nextContractVersion,
					"v" + oldContractVer, "v" + nextContractVersion)),
				"Updated acceptance contract to v" + nextContractVersion,
				Map.of("contractVersion", nextContractVersion, "contractHash", newContractHash));
		}

		if (actorUserId != null) {
			markReadToTaskUpdated(company, id, actorUserId);
		}

		return find(company, id, actorUserId, false).orElseThrow();
	}

	@Override
	public List<TaskParticipant> listParticipants(UUID company, UUID taskId) {
		return db.fetch("""
			select tp.id, tp.participant_type, tp.user_id, tp.agent_id, tp.role,
			       tp.added_by_type, tp.created_at,
			       coalesce(nullif(btrim(u.display_name), ''), u.email) as user_name, u.email as user_email,
			       a.name as agent_name, a.job_title as agent_job_title, a.status as agent_status,
			       a.avatar_character_version as agent_avatar_char, a.avatar_palette_id as agent_avatar_palette,
			       coalesce(aa.name, nullif(btrim(au.display_name), ''), au.email, 'System') as added_by_label
			  from shiftwork_work.task_participants tp
			  left join shiftwork_auth.users u on u.id = tp.user_id
			  left join shiftwork_agent.agents a on a.id = tp.agent_id and a.company_id = tp.company_id
			  left join shiftwork_auth.users au on au.id = tp.added_by_user_id
			  left join shiftwork_agent.agents aa on aa.id = tp.added_by_agent_id and aa.company_id = tp.company_id
			 where tp.company_id = ? and tp.task_id = ?
			 order by tp.created_at asc, tp.id asc
			""", company, taskId).map(PostgresTaskRepository::participant);
	}

	@Override
	public Optional<TaskParticipant> findParticipant(UUID company, UUID taskId, TaskParticipantType type,
		UUID actorId, TaskParticipantRole role) {
		return db.fetchOptional("""
			select tp.id, tp.participant_type, tp.user_id, tp.agent_id, tp.role,
			       tp.added_by_type, tp.created_at,
			       coalesce(nullif(btrim(u.display_name), ''), u.email) as user_name, u.email as user_email,
			       a.name as agent_name, a.job_title as agent_job_title, a.status as agent_status,
			       a.avatar_character_version as agent_avatar_char, a.avatar_palette_id as agent_avatar_palette,
			       coalesce(aa.name, nullif(btrim(au.display_name), ''), au.email, 'System') as added_by_label
			  from shiftwork_work.task_participants tp
			  left join shiftwork_auth.users u on u.id = tp.user_id
			  left join shiftwork_agent.agents a on a.id = tp.agent_id and a.company_id = tp.company_id
			  left join shiftwork_auth.users au on au.id = tp.added_by_user_id
			  left join shiftwork_agent.agents aa on aa.id = tp.added_by_agent_id and aa.company_id = tp.company_id
			 where tp.company_id = ? and tp.task_id = ? and tp.participant_type = ? and tp.role = ?
			   and ((tp.participant_type = 'USER' and tp.user_id = ?)
			     or (tp.participant_type = 'AGENT' and tp.agent_id = ?))
			""", company, taskId, type.name(), role.name(), actorId, actorId).map(PostgresTaskRepository::participant);
	}

	@Override
	public Optional<TaskParticipant> findParticipantById(UUID company, UUID taskId, UUID participantId) {
		return db.fetchOptional("""
			select tp.id, tp.participant_type, tp.user_id, tp.agent_id, tp.role,
			       tp.added_by_type, tp.created_at,
			       coalesce(nullif(btrim(u.display_name), ''), u.email) as user_name, u.email as user_email,
			       a.name as agent_name, a.job_title as agent_job_title, a.status as agent_status,
			       a.avatar_character_version as agent_avatar_char, a.avatar_palette_id as agent_avatar_palette,
			       coalesce(aa.name, nullif(btrim(au.display_name), ''), au.email, 'System') as added_by_label
			  from shiftwork_work.task_participants tp
			  left join shiftwork_auth.users u on u.id = tp.user_id
			  left join shiftwork_agent.agents a on a.id = tp.agent_id and a.company_id = tp.company_id
			  left join shiftwork_auth.users au on au.id = tp.added_by_user_id
			  left join shiftwork_agent.agents aa on aa.id = tp.added_by_agent_id and aa.company_id = tp.company_id
			 where tp.company_id = ? and tp.task_id = ? and tp.id = ?
			""", company, taskId, participantId).map(PostgresTaskRepository::participant);
	}

	@Override
	@Transactional
	public TaskParticipant addParticipant(UUID company, UUID taskId, TaskParticipantType type,
		UUID userId, UUID agentId, TaskParticipantRole role,
		TaskActorType addedByType, UUID addedByUserId, UUID addedByAgentId) {
		UUID id = UUID.randomUUID();
		try {
			db.execute("""
				insert into shiftwork_work.task_participants(
				  id, company_id, task_id, participant_type, user_id, agent_id, role,
				  added_by_type, added_by_user_id, added_by_agent_id, created_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, clock_timestamp())
				""", id, company, taskId, type.name(), userId, agentId, role.name(),
				addedByType.name(), addedByUserId, addedByAgentId);
		} catch (DataIntegrityViolationException ex) {
			throw new DuplicateParticipantException("Participant already assigned in this role");
		}
		db.execute("update shiftwork_work.tasks set version = version + 1, updated_at = clock_timestamp() where company_id = ? and id = ?",
			company, taskId);
		TaskParticipant saved = findParticipantById(company, taskId, id).orElseThrow();
		String actorLabel = resolveActorLabel(company, addedByType, addedByUserId, addedByAgentId);
		String roleLabel = formatRole(role);
		UUID targetActorId = type == TaskParticipantType.USER ? userId : agentId;
		TaskActivitySql.record(db, json, company, taskId,
			toActivityActorType(addedByType), addedByUserId, addedByAgentId, actorLabel,
			null, "task.participant_added", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("participants", null, targetActorId, null, saved.displayName() + " (" + roleLabel + ")")),
			"Added " + saved.displayName() + " as " + roleLabel,
			Map.of("participantType", type.name(), "role", role.name(), "actorId", targetActorId.toString()));
		if (addedByUserId != null) {
			markReadToTaskUpdated(company, taskId, addedByUserId);
		}
		return saved;
	}

	@Override
	@Transactional
	public boolean removeParticipant(UUID company, UUID taskId, UUID participantId,
		TaskActorType actorType, UUID actorUserId, UUID actorAgentId) {
		Optional<TaskParticipant> existingOpt = findParticipantById(company, taskId, participantId);
		if (existingOpt.isEmpty()) return false;
		TaskParticipant existing = existingOpt.get();
		int deleted = db.execute("""
			delete from shiftwork_work.task_participants
			 where company_id = ? and task_id = ? and id = ?
			""", company, taskId, participantId);
		if (deleted != 1) return false;
		db.execute("update shiftwork_work.tasks set version = version + 1, updated_at = clock_timestamp() where company_id = ? and id = ?",
			company, taskId);
		String actorLabel = resolveActorLabel(company, actorType, actorUserId, actorAgentId);
		String roleLabel = formatRole(existing.role());
		UUID targetActorId = existing.participantType() == TaskParticipantType.USER ? existing.userId() : existing.agentId();
		TaskActivitySql.record(db, json, company, taskId,
			toActivityActorType(actorType), actorUserId, actorAgentId, actorLabel,
			null, "task.participant_removed", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("participants", targetActorId, null, existing.displayName() + " (" + roleLabel + ")", null)),
			"Removed " + existing.displayName() + " from " + roleLabel,
			Map.of("participantType", existing.participantType().name(), "role", existing.role().name(), "actorId", targetActorId.toString()));
		if (actorUserId != null) {
			markReadToTaskUpdated(company, taskId, actorUserId);
		}
		return true;
	}

	@Override
	@Transactional
	public TaskReadState markRead(UUID company, UUID taskId, UUID userId) {
		var row = db.fetchSingle("""
			insert into shiftwork_work.task_read_states(company_id, task_id, user_id, last_read_at, archived_from_inbox_at)
			select company_id, id, ?, greatest(clock_timestamp(), updated_at), null
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			on conflict (company_id, task_id, user_id) do update
			   set last_read_at = greatest(clock_timestamp(), (select updated_at from shiftwork_work.tasks where company_id = ? and id = ?)),
			       archived_from_inbox_at = null
			returning last_read_at, archived_from_inbox_at
			""", userId, company, taskId, company, taskId);
		return new TaskReadState(taskId, userId, row.get(0, Instant.class), row.get(1, Instant.class), false);
	}

	@Override
	@Transactional
	public TaskReadState markUnread(UUID company, UUID taskId, UUID userId) {
		var row = db.fetchSingle("""
			insert into shiftwork_work.task_read_states(company_id, task_id, user_id, last_read_at, archived_from_inbox_at)
			select company_id, id, ?, updated_at - interval '1 millisecond', null
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			on conflict (company_id, task_id, user_id) do update
			   set last_read_at = (select updated_at from shiftwork_work.tasks where company_id = ? and id = ?) - interval '1 millisecond',
			       archived_from_inbox_at = null
			returning last_read_at, archived_from_inbox_at
			""", userId, company, taskId, company, taskId);
		return new TaskReadState(taskId, userId, row.get(0, Instant.class), row.get(1, Instant.class), true);
	}

	@Override
	@Transactional
	public TaskReadState archiveFromInbox(UUID company, UUID taskId, UUID userId) {
		var row = db.fetchSingle("""
			insert into shiftwork_work.task_read_states(company_id, task_id, user_id, last_read_at, archived_from_inbox_at)
			select company_id, id, ?, greatest(clock_timestamp(), updated_at), greatest(clock_timestamp(), updated_at)
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			on conflict (company_id, task_id, user_id) do update
			   set last_read_at = greatest(clock_timestamp(), (select updated_at from shiftwork_work.tasks where company_id = ? and id = ?)),
			       archived_from_inbox_at = greatest(clock_timestamp(), (select updated_at from shiftwork_work.tasks where company_id = ? and id = ?))
			returning last_read_at, archived_from_inbox_at
			""", userId, company, taskId, company, taskId, company, taskId);
		return new TaskReadState(taskId, userId, row.get(0, Instant.class), row.get(1, Instant.class), false);
	}

	@Override
	public TaskActivityPage listActivity(UUID company, UUID taskId, TaskActivityCategory category, Long beforeSeq, int limit) {
		String cat = category == null ? null : category.name();
		List<TaskActivityEntry> fetched = db.fetch("""
			select ta.id, ta.task_id, ta.seq, ta.actor_type, ta.actor_user_id, ta.actor_agent_id, ta.actor_label,
			       a.avatar_character_version as actor_avatar_char, a.avatar_palette_id as actor_avatar_palette,
			       ta.run_id, ta.action_code, ta.category, ta.changes_json, ta.summary, ta.metadata_json, ta.created_at
			  from shiftwork_work.task_activity ta
			  left join shiftwork_agent.agents a on a.id = ta.actor_agent_id and a.company_id = ta.company_id
			 where ta.company_id = ? and ta.task_id = ?
			   and (cast(? as text) is null or ta.category = ?)
			   and (cast(? as bigint) is null or ta.seq < ?)
			 order by ta.seq desc
			 limit ?
			""", company, taskId, cat, cat, beforeSeq, beforeSeq, limit + 1).map(this::activityEntry);
		boolean hasMore = fetched.size() > limit;
		List<TaskActivityEntry> items = hasMore ? List.copyOf(fetched.subList(0, limit)) : fetched;
		Long nextBefore = hasMore && !items.isEmpty() ? items.getLast().seq() : null;
		return new TaskActivityPage(items, hasMore, nextBefore);
	}

	@Override
	public TaskActivityPage listActivityBeforeTimestamp(UUID company, UUID taskId, TaskActivityCategory category,
		Instant beforeCreatedAt, UUID beforeId, int limit) {
		String cat = category == null ? null : category.name();
		List<TaskActivityEntry> fetched = db.fetch("""
			select ta.id, ta.task_id, ta.seq, ta.actor_type, ta.actor_user_id, ta.actor_agent_id, ta.actor_label,
			       a.avatar_character_version as actor_avatar_char, a.avatar_palette_id as actor_avatar_palette,
			       ta.run_id, ta.action_code, ta.category, ta.changes_json, ta.summary, ta.metadata_json, ta.created_at
			  from shiftwork_work.task_activity ta
			  left join shiftwork_agent.agents a on a.id = ta.actor_agent_id and a.company_id = ta.company_id
			 where ta.company_id = ? and ta.task_id = ?
			   and (cast(? as text) is null or ta.category = ?)
			   and (cast(? as timestamptz) is null
			     or ta.created_at < cast(? as timestamptz)
			     or (ta.created_at = cast(? as timestamptz) and (cast(? as uuid) is null or ta.id < cast(? as uuid))))
			 order by ta.created_at desc, ta.seq desc
			 limit ?
			""", company, taskId, cat, cat, beforeCreatedAt, beforeCreatedAt, beforeCreatedAt, beforeId, beforeId, limit + 1)
			.map(this::activityEntry);
		boolean hasMore = fetched.size() > limit;
		List<TaskActivityEntry> items = hasMore ? List.copyOf(fetched.subList(0, limit)) : fetched;
		Long nextBefore = hasMore && !items.isEmpty() ? items.getLast().seq() : null;
		return new TaskActivityPage(items, hasMore, nextBefore);
	}

	@Override
	public List<TaskContractRevision> listContractRevisions(UUID company, UUID taskId) {
		return db.fetch("""
			select id, task_id, version, contract_hash, title, description, acceptance_criteria,
			       linked_doc_ids, custom_fields_json, author_type, author_user_id, author_agent_id, author_label, created_at
			  from shiftwork_work.task_contract_revisions
			 where company_id = ? and task_id = ?
			 order by version desc
			""", company, taskId).map(r -> new TaskContractRevision(
			r.get("id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("version", int.class),
			r.get("contract_hash", String.class),
			r.get("title", String.class),
			r.get("description", String.class),
			r.get("acceptance_criteria", String.class),
			List.of(r.get("linked_doc_ids", UUID[].class)),
			parseCustomFields(r.get("custom_fields_json", JSONB.class)),
			r.get("author_type", TaskActorType.class),
			r.get("author_user_id", UUID.class),
			r.get("author_agent_id", UUID.class),
			r.get("author_label", String.class),
			r.get("created_at", Instant.class)
		));
	}

	@Override
	public List<TaskLabel> listLabels(UUID company) {
		return db.fetch("""
			select id, company_id, name, slug, color, created_at
			  from shiftwork_work.task_labels
			 where company_id = ?
			 order by lower(name), id
			""", company).map(PostgresTaskRepository::label);
	}

	@Override
	public Optional<TaskLabel> findLabel(UUID company, UUID labelId) {
		return db.fetchOptional("""
			select id, company_id, name, slug, color, created_at
			  from shiftwork_work.task_labels
			 where company_id = ? and id = ?
			""", company, labelId).map(PostgresTaskRepository::label);
	}

	@Override
	@Transactional
	public TaskLabel createLabel(UUID company, String name, String slug, String color) {
		UUID id = UUID.randomUUID();
		try {
			db.execute("""
				insert into shiftwork_work.task_labels(id, company_id, name, slug, color, created_at)
				values (?, ?, ?, ?, ?, clock_timestamp())
				""", id, company, name, slug, color);
		} catch (DataIntegrityViolationException ex) {
			throw new DuplicateLabelException("A label with that name or slug already exists");
		}
		return findLabel(company, id).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<TaskLabel> updateLabel(UUID company, UUID labelId, String name, String slug, String color) {
		try {
			int updated = db.execute("""
				update shiftwork_work.task_labels
				   set name = coalesce(cast(? as text), name),
				       slug = coalesce(cast(? as text), slug),
				       color = coalesce(cast(? as text), color)
				 where company_id = ? and id = ?
				""", name, slug, color, company, labelId);
			if (updated != 1) return Optional.empty();
			return findLabel(company, labelId);
		} catch (DataIntegrityViolationException ex) {
			throw new DuplicateLabelException("A label with that name or slug already exists");
		}
	}

	@Override
	@Transactional
	public boolean deleteLabel(UUID company, UUID labelId) {
		return db.execute("""
			delete from shiftwork_work.task_labels
			 where company_id = ? and id = ?
			""", company, labelId) == 1;
	}

	@Override
	@Transactional
	public boolean attachLabel(UUID company, UUID taskId, UUID labelId, UUID actorUserId) {
		Optional<TaskLabel> labelOpt = findLabel(company, labelId);
		if (labelOpt.isEmpty()) return false;
		int inserted = db.execute("""
			insert into shiftwork_work.task_label_links(company_id, task_id, label_id, created_at)
			values (?, ?, ?, clock_timestamp())
			on conflict (company_id, task_id, label_id) do nothing
			""", company, taskId, labelId);
		if (inserted == 1) {
			db.execute("update shiftwork_work.tasks set version = version + 1, updated_at = clock_timestamp() where company_id = ? and id = ?",
				company, taskId);
			TaskLabel lbl = labelOpt.get();
			String actorLabel = resolveActorLabel(company, TaskActorType.USER, actorUserId, null);
			TaskActivitySql.record(db, json, company, taskId,
				actorUserId == null ? TaskActivityActorType.SYSTEM : TaskActivityActorType.USER,
				actorUserId, null, actorLabel, null, "task.label_added", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("labels", null, lbl.id(), null, lbl.name())),
				"Added label " + lbl.name(),
				Map.of("labelId", lbl.id().toString(), "labelName", lbl.name()));
			if (actorUserId != null) markReadToTaskUpdated(company, taskId, actorUserId);
		}
		return true;
	}

	@Override
	public TaskRadarSummary radarSummary(UUID company, UUID viewerUserId) {
		var row = db.fetchSingle("""
			select count(*) filter (where t.status not in ('DONE', 'CANCELLED') and (
			           t.assignee_user_id = ?
			           or (t.status = 'BLOCKED' and t.waiting_on_type = 'USER' and t.waiting_on_user_id = ?)
			           or exists (select 1 from shiftwork_work.task_clarifications tc
			                       where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING'
			                         and (tc.addressee_type = 'ANY_HUMAN'
			                           or (tc.addressee_type = 'USER' and tc.addressee_user_id = ?)))
			       )) as needs_input_count,
			       count(*) filter (where t.status not in ('DONE', 'CANCELLED') and t.assignee_user_id = ?) as assigned_to_me_count,
			       count(*) filter (where t.status = 'BLOCKED' and t.waiting_on_type = 'USER' and t.waiting_on_user_id = ?) as waiting_on_user_count,
			       (select count(*) from shiftwork_work.task_clarifications tc
			         where tc.company_id = ? and tc.status = 'PENDING') as pending_clarifications_count,
			       count(*) filter (where t.status = 'BLOCKED') as blocked_count
			  from shiftwork_work.tasks t
			 where t.company_id = ?
			""", viewerUserId, viewerUserId, viewerUserId, viewerUserId, viewerUserId, company, company);
		return new TaskRadarSummary(
			row.get(0, int.class),
			row.get(1, int.class),
			row.get(2, int.class),
			row.get(3, int.class),
			row.get(4, int.class));
	}

	@Override
	public void recordMentionActivity(UUID company, UUID taskId, TaskActivityActorType actorType,
		UUID actorUserId, UUID actorAgentId, String actorLabel, String summary, Map<String, Object> metadata) {
		TaskActivitySql.record(db, json, company, taskId, actorType, actorUserId, actorAgentId, actorLabel,
			null, "task.mentioned", TaskActivityCategory.CHANGES, List.of(), summary, metadata);
	}

	@Override
	@Transactional
	public boolean detachLabel(UUID company, UUID taskId, UUID labelId, UUID actorUserId) {
		Optional<TaskLabel> labelOpt = findLabel(company, labelId);
		if (labelOpt.isEmpty()) return false;
		int deleted = db.execute("""
			delete from shiftwork_work.task_label_links
			 where company_id = ? and task_id = ? and label_id = ?
			""", company, taskId, labelId);
		if (deleted == 1) {
			db.execute("update shiftwork_work.tasks set version = version + 1, updated_at = clock_timestamp() where company_id = ? and id = ?",
				company, taskId);
			TaskLabel lbl = labelOpt.get();
			String actorLabel = resolveActorLabel(company, TaskActorType.USER, actorUserId, null);
			TaskActivitySql.record(db, json, company, taskId,
				actorUserId == null ? TaskActivityActorType.SYSTEM : TaskActivityActorType.USER,
				actorUserId, null, actorLabel, null, "task.label_removed", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("labels", lbl.id(), null, lbl.name(), null)),
				"Removed label " + lbl.name(),
				Map.of("labelId", lbl.id().toString(), "labelName", lbl.name()));
			if (actorUserId != null) markReadToTaskUpdated(company, taskId, actorUserId);
		}
		return true;
	}

	private void markReadToTaskUpdated(UUID company, UUID taskId, UUID userId) {
		db.execute("""
			insert into shiftwork_work.task_read_states(company_id, task_id, user_id, last_read_at)
			select company_id, id, ?, updated_at
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			on conflict (company_id, task_id, user_id) do update
			   set last_read_at = greatest(task_read_states.last_read_at, excluded.last_read_at)
			""", userId, company, taskId);
	}

	private Map<UUID, List<TaskLabel>> loadLabelsForTasks(UUID company, List<UUID> taskIds) {
		if (taskIds.isEmpty()) return Map.of();
		var rows = db.fetch("""
			select ll.task_id, l.id, l.company_id, l.name, l.slug, l.color, l.created_at
			  from shiftwork_work.task_label_links ll
			  join shiftwork_work.task_labels l on l.company_id = ll.company_id and l.id = ll.label_id
			 where ll.company_id = ? and ll.task_id = any(cast(? as uuid[]))
			 order by lower(l.name), l.id
			""", company, taskIds.toArray(UUID[]::new));
		Map<UUID, List<TaskLabel>> result = new LinkedHashMap<>();
		for (Record r : rows) {
			UUID taskId = r.get("task_id", UUID.class);
			result.computeIfAbsent(taskId, k -> new ArrayList<>()).add(label(r));
		}
		return result;
	}

	private void writeLinks(UUID company, UUID task, List<UUID> ids) {
		db.execute("delete from shiftwork_work.task_documents where company_id = ? and task_id = ?", company, task);
		if (ids == null || ids.isEmpty()) return;
		db.execute("""
			insert into shiftwork_work.task_documents(company_id, task_id, document_id, position)
			select ?, ?, doc_id, ordinal::integer
			  from unnest(cast(? as uuid[])) with ordinality as links(doc_id, ordinal)
			""", company, task, ids.toArray(UUID[]::new));
	}

	private void writeLabelLinks(UUID company, UUID task, List<UUID> labelIds) {
		db.execute("delete from shiftwork_work.task_label_links where company_id = ? and task_id = ?", company, task);
		if (labelIds == null || labelIds.isEmpty()) return;
		db.execute("""
			insert into shiftwork_work.task_label_links(company_id, task_id, label_id, created_at)
			select ?, ?, label_id, clock_timestamp()
			  from unnest(cast(? as uuid[])) as links(label_id)
			on conflict (company_id, task_id, label_id) do nothing
			""", company, task, labelIds.toArray(UUID[]::new));
	}

	private UUID resolveResponsibleUser(UUID company, TaskActorType creatorType, UUID userId, UUID agentId) {
		if (userId != null) return userId;
		if (creatorType == TaskActorType.AGENT && agentId != null) {
			var fromAgent = db.fetchOptional(
				"select responsible_user_id from shiftwork_agent.agents where company_id = ? and id = ?",
				company, agentId).map(r -> r.get(0, UUID.class));
			if (fromAgent.isPresent()) return fromAgent.get();
		}
		return db.fetchOptional(
			"select user_id from shiftwork_company.company_memberships where company_id = ? and role = 'OWNER' order by user_id limit 1",
			company).map(r -> r.get(0, UUID.class)).orElse(null);
	}

	private String resolveActorLabel(UUID company, TaskActorType actorType, UUID userId, UUID agentId) {
		return switch (actorType) {
			case USER -> userId == null ? "Owner" : db.fetchOptional(
				"select coalesce(nullif(btrim(display_name), ''), email) from shiftwork_auth.users where id = ?", userId)
				.map(r -> r.get(0, String.class)).orElse("Owner");
			case AGENT -> agentId == null ? "Agent" : db.fetchOptional(
				"select name from shiftwork_agent.agents where company_id = ? and id = ?", company, agentId)
				.map(r -> r.get(0, String.class)).orElse("Agent");
			case SYSTEM -> "System";
		};
	}

	private List<TaskActivityChange> buildCreationChanges(UUID company, Changes values, TaskAssigneeType assigneeType,
		List<UUID> docs, List<UUID> labels, String resolvedTypeKey, Map<String, Object> customFields) {
		List<TaskActivityChange> changes = new ArrayList<>();
		changes.add(new TaskActivityChange("title", null, values.title(), null, values.title()));
		if (resolvedTypeKey != null && !"GENERAL".equals(resolvedTypeKey)) {
			changes.add(new TaskActivityChange("taskType", null, resolvedTypeKey, null, resolvedTypeKey));
		}
		TaskStatus status = values.status() == null ? TaskStatus.TODO : values.status();
		changes.add(new TaskActivityChange("status", null, status.name(), null, formatStatus(status)));
		changes.add(new TaskActivityChange("priority", null, values.priority().name(), null, formatPriority(values.priority())));
		if (assigneeType != TaskAssigneeType.NONE) {
			UUID assigneeId = assigneeType == TaskAssigneeType.AGENT ? values.assignedAgentId() : values.assigneeUserId();
			String assigneeName = resolveAssigneeName(company, assigneeType, values.assigneeUserId(), values.assignedAgentId());
			changes.add(new TaskActivityChange("assignee", null, assigneeId, "Unassigned", assigneeName));
		}
		if (values.dueAt() != null) {
			changes.add(new TaskActivityChange("dueAt", null, values.dueAt().toString(), null, values.dueAt().toString()));
		}
		if (!docs.isEmpty()) {
			changes.add(new TaskActivityChange("linkedDocIds", List.of(), docs, "None", resolveDocNames(company, docs)));
		}
		if (values.acceptanceCriteria() != null && !values.acceptanceCriteria().isBlank()) {
			changes.add(new TaskActivityChange("acceptanceCriteria", null, values.acceptanceCriteria(), null, snippet(values.acceptanceCriteria())));
		}
		if (customFields != null && !customFields.isEmpty()) {
			for (var entry : customFields.entrySet()) {
				changes.add(new TaskActivityChange("customFields." + entry.getKey(), null, entry.getValue(),
					null, snippet(String.valueOf(entry.getValue()))));
			}
		}
		if (!labels.isEmpty()) {
			changes.add(new TaskActivityChange("labels", List.of(), labels, "None", resolveLabelNames(company, labels)));
		}
		if (values.parentTaskId() != null) {
			String parentKey = db.fetchOptional("select task_key from shiftwork_work.tasks where company_id = ? and id = ?",
				company, values.parentTaskId()).map(r -> r.get(0, String.class)).orElse(values.parentTaskId().toString());
			changes.add(new TaskActivityChange("parentTaskId", null, values.parentTaskId().toString(), null, parentKey));
		}
		return changes;
	}

	private List<TaskActivityChange> computeDiffs(UUID company, Detail old, Changes next,
		TaskAssigneeType nextAssigneeType, List<UUID> effectiveDocs, List<UUID> effectiveLabels,
		String nextTypeKey, TaskReviewPolicy nextReviewPolicy, Map<String, Object> nextCustomFields) {
		List<TaskActivityChange> diffs = new ArrayList<>();
		if (!Objects.equals(old.summary().title(), next.title())) {
			diffs.add(new TaskActivityChange("title", old.summary().title(), next.title(),
				old.summary().title(), next.title()));
		}
		if (!Objects.equals(old.description(), next.description())) {
			diffs.add(new TaskActivityChange("description", old.description(), next.description(),
				snippet(old.description()), snippet(next.description())));
		}
		if (old.summary().status() != next.status()) {
			diffs.add(new TaskActivityChange("status", old.summary().status().name(), next.status().name(),
				formatStatus(old.summary().status()), formatStatus(next.status())));
		}
		if (old.summary().priority() != next.priority()) {
			diffs.add(new TaskActivityChange("priority", old.summary().priority().name(), next.priority().name(),
				formatPriority(old.summary().priority()), formatPriority(next.priority())));
		}
		UUID oldAssigneeId = old.summary().assigneeType() == TaskAssigneeType.AGENT
			? old.summary().assignedAgentId()
			: old.summary().assigneeUserId();
		UUID nextAssigneeId = nextAssigneeType == TaskAssigneeType.AGENT
			? next.assignedAgentId()
			: next.assigneeUserId();
		if (old.summary().assigneeType() != nextAssigneeType || !Objects.equals(oldAssigneeId, nextAssigneeId)) {
			String oldLabel = old.summary().assignee() == null ? "Unassigned" : old.summary().assignee().displayName();
			String nextLabel = resolveAssigneeName(company, nextAssigneeType, next.assigneeUserId(), next.assignedAgentId());
			diffs.add(new TaskActivityChange("assignee", oldAssigneeId, nextAssigneeId, oldLabel, nextLabel));
		}
		if (!Objects.equals(old.dueAt(), next.dueAt())) {
			diffs.add(new TaskActivityChange("dueAt",
				old.dueAt() == null ? null : old.dueAt().toString(),
				next.dueAt() == null ? null : next.dueAt().toString(),
				old.dueAt() == null ? "None" : old.dueAt().toString(),
				next.dueAt() == null ? "None" : next.dueAt().toString()));
		}
		if (!Objects.equals(old.overrideConnectionId(), next.overrideConnectionId())) {
			diffs.add(new TaskActivityChange("overrideConnectionId",
				old.overrideConnectionId(), next.overrideConnectionId(),
				old.overrideConnectionId() == null ? "Default" : old.overrideConnectionId().toString(),
				next.overrideConnectionId() == null ? "Default" : next.overrideConnectionId().toString()));
		}
		if (next.linkedDocIds() != null && !Objects.equals(old.linkedDocIds(), effectiveDocs)) {
			diffs.add(new TaskActivityChange("linkedDocIds", old.linkedDocIds(), effectiveDocs,
				resolveDocNames(company, old.linkedDocIds()), resolveDocNames(company, effectiveDocs)));
		}
		if (!Objects.equals(old.acceptanceCriteria(), next.acceptanceCriteria())) {
			diffs.add(new TaskActivityChange("acceptanceCriteria", old.acceptanceCriteria(), next.acceptanceCriteria(),
				snippet(old.acceptanceCriteria()), snippet(next.acceptanceCriteria())));
		}
		if (next.labelIds() != null) {
			List<UUID> oldLabels = old.summary().labels().stream().map(TaskLabel::id).toList();
			if (!new LinkedHashSet<>(oldLabels).equals(new LinkedHashSet<>(effectiveLabels))) {
				diffs.add(new TaskActivityChange("labels", oldLabels, effectiveLabels,
					resolveLabelNames(company, oldLabels), resolveLabelNames(company, effectiveLabels)));
			}
		}
		if (next.status() == TaskStatus.BLOCKED && (next.blockedReason() != null || next.waitingOnType() != null
			|| next.waitingOnUserId() != null || next.waitingOnAgentId() != null || next.nextAction() != null)) {
			UnblockDescriptor prev = old.summary().blockedDescriptor();
			TaskBlockedReason prevReason = prev == null ? null : prev.reasonCode();
			TaskWaitingOnType prevWaiting = prev == null ? null : prev.waitingOnType();
			UUID prevWaitingUser = prev == null ? null : prev.waitingOnUserId();
			UUID prevWaitingAgent = prev == null ? null : prev.waitingOnAgentId();
			String prevNextAction = prev == null ? null : prev.nextAction();
			boolean descriptorChanged = (next.blockedReason() != null && next.blockedReason() != prevReason)
				|| (next.waitingOnType() != null && next.waitingOnType() != prevWaiting)
				|| (next.waitingOnUserId() != null && !Objects.equals(next.waitingOnUserId(), prevWaitingUser))
				|| (next.waitingOnAgentId() != null && !Objects.equals(next.waitingOnAgentId(), prevWaitingAgent))
				|| (next.nextAction() != null && !Objects.equals(next.nextAction(), prevNextAction));
			if (descriptorChanged) {
				diffs.add(new TaskActivityChange("blockedDescriptor",
					prevReason == null ? null : prevReason.name(),
					next.blockedReason() == null ? null : next.blockedReason().name(),
					prevWaiting == null ? "None" : prevWaiting.name(),
					next.waitingOnType() == null ? "None" : next.waitingOnType().name()));
			}
		}
		if (!Objects.equals(old.summary().parentTaskId(), next.parentTaskId())) {
			String nextParentKey = next.parentTaskId() == null ? "None" : db.fetchOptional(
				"select task_key from shiftwork_work.tasks where company_id = ? and id = ?", company, next.parentTaskId())
				.map(r -> r.get(0, String.class)).orElse(next.parentTaskId().toString());
			diffs.add(new TaskActivityChange("parentTaskId",
				old.summary().parentTaskId(), next.parentTaskId(),
				old.summary().parentTaskKey() != null ? old.summary().parentTaskKey() : "None",
				nextParentKey));
		}
		if (!Objects.equals(old.summary().taskTypeKey(), nextTypeKey)) {
			diffs.add(new TaskActivityChange("taskType",
				old.summary().taskTypeKey(), nextTypeKey,
				old.summary().taskTypeKey(), nextTypeKey));
		}
		if (old.summary().reviewPolicy() != nextReviewPolicy) {
			diffs.add(new TaskActivityChange("reviewPolicy",
				old.summary().reviewPolicy().name(), nextReviewPolicy.name(),
				old.summary().reviewPolicy().name(), nextReviewPolicy.name()));
		}
		Map<String, Object> oldCustom = old.customFields() == null ? Map.of() : old.customFields();
		Set<String> allKeys = new LinkedHashSet<>(oldCustom.keySet());
		allKeys.addAll(nextCustomFields.keySet());
		for (String key : allKeys) {
			Object prevVal = oldCustom.get(key);
			Object nextVal = nextCustomFields.get(key);
			if (!Objects.equals(prevVal, nextVal)) {
				diffs.add(new TaskActivityChange("customFields." + key,
					prevVal, nextVal,
					prevVal == null ? "None" : snippet(String.valueOf(prevVal)),
					nextVal == null ? "Cleared" : snippet(String.valueOf(nextVal))));
			}
		}
		return diffs;
	}

	private static Map<String, Object> sanitizeCustomFields(Map<String, Object> raw) {
		if (raw == null || raw.isEmpty()) return Map.of();
		Map<String, Object> clean = new LinkedHashMap<>();
		for (var entry : raw.entrySet()) {
			if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
				clean.put(entry.getKey().strip(), entry.getValue());
			}
		}
		return clean;
	}

	private Map<String, Object> parseCustomFields(JSONB jsonb) {
		if (jsonb == null || jsonb.data() == null || jsonb.data().isBlank()) return Map.of();
		try {
			Map<String, Object> parsed = json.readValue(jsonb.data(), CUSTOM_FIELDS_TYPE);
			return parsed == null ? Map.of() : parsed;
		} catch (RuntimeException ex) {
			return Map.of();
		}
	}

	private String resolveAssigneeName(UUID company, TaskAssigneeType type, UUID userId, UUID agentId) {
		if (type == TaskAssigneeType.USER && userId != null) {
			return resolveActorLabel(company, TaskActorType.USER, userId, null);
		}
		if (type == TaskAssigneeType.AGENT && agentId != null) {
			return resolveActorLabel(company, TaskActorType.AGENT, null, agentId);
		}
		return "Unassigned";
	}

	private String resolveDocNames(UUID company, List<UUID> docIds) {
		if (docIds == null || docIds.isEmpty()) return "None";
		var titles = db.fetch("""
			select id, title from shiftwork_work.company_documents
			 where company_id = ? and id = any(cast(? as uuid[]))
			""", company, docIds.toArray(UUID[]::new));
		Map<UUID, String> byId = new HashMap<>();
		for (Record r : titles) byId.put(r.get(0, UUID.class), r.get(1, String.class));
		return docIds.stream().map(id -> byId.getOrDefault(id, id.toString())).reduce((a, b) -> a + ", " + b).orElse("None");
	}

	private String resolveLabelNames(UUID company, List<UUID> labelIds) {
		if (labelIds == null || labelIds.isEmpty()) return "None";
		var names = db.fetch("""
			select id, name from shiftwork_work.task_labels
			 where company_id = ? and id = any(cast(? as uuid[]))
			""", company, labelIds.toArray(UUID[]::new));
		Map<UUID, String> byId = new HashMap<>();
		for (Record r : names) byId.put(r.get(0, UUID.class), r.get(1, String.class));
		return labelIds.stream().map(id -> byId.getOrDefault(id, id.toString())).reduce((a, b) -> a + ", " + b).orElse("None");
	}

	private static String resolveActionCode(List<TaskActivityChange> changes, TaskAssigneeType nextAssigneeType) {
		if (changes.size() == 1) {
			return switch (changes.getFirst().field()) {
				case "status" -> "task.status_changed";
				case "priority" -> "task.priority_changed";
				case "assignee" -> nextAssigneeType == TaskAssigneeType.NONE ? "task.unassigned" : "task.assigned";
				case "labels" -> "task.labels_updated";
				default -> "task.updated";
			};
		}
		return "task.updated";
	}

	private static String summarizeChanges(List<TaskActivityChange> changes) {
		if (changes.size() == 1) {
			TaskActivityChange c = changes.getFirst();
			return switch (c.field()) {
				case "status" -> "Changed status from " + c.fromLabel() + " to " + c.toLabel();
				case "priority" -> "Changed priority from " + c.fromLabel() + " to " + c.toLabel();
				case "assignee" -> c.to() == null
					? "Unassigned from " + c.fromLabel()
					: "Assigned to " + c.toLabel();
				case "title" -> "Updated title";
				case "description" -> "Updated description";
				case "acceptanceCriteria" -> "Updated acceptance criteria";
				case "linkedDocIds" -> "Updated linked documents";
				case "labels" -> "Updated labels";
				case "dueAt" -> c.to() == null ? "Cleared due date" : "Updated due date";
				default -> "Updated " + c.field();
			};
		}
		return "Updated " + changes.stream().map(TaskActivityChange::field).reduce((a, b) -> a + ", " + b).orElse("task");
	}

	private static TaskActivityActorType toActivityActorType(TaskActorType type) {
		return switch (type) {
			case USER -> TaskActivityActorType.USER;
			case AGENT -> TaskActivityActorType.AGENT;
			case SYSTEM -> TaskActivityActorType.SYSTEM;
		};
	}

	private static String formatStatus(TaskStatus status) {
		return switch (status) {
			case BACKLOG -> "Backlog";
			case TODO -> "Todo";
			case IN_PROGRESS -> "In Progress";
			case IN_REVIEW -> "In Review";
			case BLOCKED -> "Blocked";
			case DONE -> "Done";
			case CANCELLED -> "Cancelled";
		};
	}

	private static String formatPriority(TaskPriority priority) {
		return switch (priority) {
			case LOW -> "Low";
			case MEDIUM -> "Medium";
			case HIGH -> "High";
			case URGENT -> "Urgent";
		};
	}

	private static String formatRole(TaskParticipantRole role) {
		return switch (role) {
			case COLLABORATOR -> "Collaborator";
			case REVIEWER -> "Reviewer";
			case WATCHER -> "Watcher";
		};
	}

	private static String snippet(String value) {
		if (value == null || value.isBlank()) return "Empty";
		String trimmed = value.strip().replaceAll("\\s+", " ");
		return trimmed.length() <= 80 ? trimmed : trimmed.substring(0, 77) + "...";
	}

	private static boolean useReadySort(TaskFilter filter) {
		return filter.readyOnly() || "READY".equalsIgnoreCase(filter.sortMode());
	}

	private int validateAndComputeReparentDepth(UUID companyId, UUID taskId, UUID newParentId, int currentDepth) {
		if (newParentId == null) return 0;
		if (newParentId.equals(taskId)) {
			throw new HierarchyCycleException("A task cannot be its own parent");
		}
		var parentRow = db.fetchOptional(
			"select hierarchy_depth from shiftwork_work.tasks where company_id = ? and id = ?",
			companyId, newParentId).orElseThrow();
		int parentDepth = parentRow.get(0, int.class);
		boolean createsCycle = db.fetchOptional("""
			WITH RECURSIVE ancestors AS (
			    SELECT id, parent_task_id, 1 AS hops
			      FROM shiftwork_work.tasks
			     WHERE company_id = ? AND id = ?
			    UNION ALL
			    SELECT t.id, t.parent_task_id, a.hops + 1
			      FROM shiftwork_work.tasks t
			      JOIN ancestors a ON t.id = a.parent_task_id
			     WHERE t.company_id = ? AND a.hops < 32
			)
			SELECT 1 FROM ancestors WHERE id = ? LIMIT 1
			""", companyId, newParentId, companyId, taskId).isPresent();
		if (createsCycle) {
			throw new HierarchyCycleException("Reparenting would create a parent-child cycle");
		}
		int maxDescendantDepth = db.fetchOptional("""
			WITH RECURSIVE descendants AS (
			    SELECT id, hierarchy_depth
			      FROM shiftwork_work.tasks
			     WHERE company_id = ? AND id = ?
			    UNION ALL
			    SELECT t.id, t.hierarchy_depth
			      FROM shiftwork_work.tasks t
			      JOIN descendants d ON t.parent_task_id = d.id
			     WHERE t.company_id = ?
			)
			SELECT COALESCE(MAX(hierarchy_depth), ?) FROM descendants
			""", companyId, taskId, companyId, currentDepth).map(r -> r.get(0, int.class)).orElse(currentDepth);
		int subtreeSpan = Math.max(0, maxDescendantDepth - currentDepth);
		int nextDepth = parentDepth + 1;
		if (nextDepth + subtreeSpan > 10) {
			throw new HierarchyDepthException("Task subtask hierarchy cannot exceed maximum depth of 10");
		}
		return nextDepth;
	}

	private void updateDescendantDepths(UUID companyId, UUID rootTaskId, int rootDepth) {
		db.execute("""
			WITH RECURSIVE subtree AS (
			    SELECT id, ? AS computed_depth
			      FROM shiftwork_work.tasks
			     WHERE company_id = ? AND id = ?
			    UNION ALL
			    SELECT c.id, s.computed_depth + 1
			      FROM shiftwork_work.tasks c
			      JOIN subtree s ON c.parent_task_id = s.id
			     WHERE c.company_id = ?
			)
			UPDATE shiftwork_work.tasks t
			   SET hierarchy_depth = s.computed_depth
			  FROM subtree s
			 WHERE t.company_id = ? AND t.id = s.id AND t.id <> ?
			""", rootDepth, companyId, rootTaskId, companyId, companyId, rootTaskId);
	}

	@Override
	public void recordCustomActivity(UUID company, UUID taskId, TaskActivityActorType actorType,
		UUID actorUserId, UUID actorAgentId, UUID runId, String actionCode, TaskActivityCategory category,
		List<TaskActivityChange> changes, String summary, Map<String, Object> metadata) {
		TaskActivityActorType effective = actorType == null ? TaskActivityActorType.SYSTEM : actorType;
		TaskActorType contentType = effective == TaskActivityActorType.AGENT ? TaskActorType.AGENT
			: effective == TaskActivityActorType.USER ? TaskActorType.USER : TaskActorType.SYSTEM;
		String label = resolveActorLabel(company, contentType, actorUserId, actorAgentId);
		TaskActivitySql.record(db, json, company, taskId, effective, actorUserId, actorAgentId, label,
			runId, actionCode, category == null ? TaskActivityCategory.CHANGES : category,
			changes == null ? List.of() : changes, summary, metadata == null ? Map.of() : metadata);
	}

	@Override
	public Optional<ParentNode> findParentNode(UUID company, UUID taskId) {
		return db.fetchOptional("""
			select id, task_key, hierarchy_depth, parent_task_id
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			""", company, taskId).map(r -> new ParentNode(
			r.get(0, UUID.class), r.get(1, String.class), r.get(2, int.class), r.get(3, UUID.class)));
	}

	@Override
	public Optional<UUID> findParentTaskId(UUID company, UUID taskId) {
		return db.fetchOptional("""
			select parent_task_id from shiftwork_work.tasks where company_id = ? and id = ?
			""", company, taskId).map(r -> r.get(0, UUID.class));
	}

	@Override
	public Set<UUID> findOpenAncestorAssigneeAgentIds(UUID company, UUID parentTaskId) {
		if (parentTaskId == null) return Set.of();
		List<UUID> ids = db.fetch("""
			WITH RECURSIVE ancestors AS (
			    SELECT id, parent_task_id, assigned_agent_id, status, 1 AS hops
			      FROM shiftwork_work.tasks
			     WHERE company_id = ? AND id = ?
			    UNION ALL
			    SELECT t.id, t.parent_task_id, t.assigned_agent_id, t.status, a.hops + 1
			      FROM shiftwork_work.tasks t
			      JOIN ancestors a ON t.id = a.parent_task_id
			     WHERE t.company_id = ? AND a.hops < 32
			)
			SELECT DISTINCT assigned_agent_id
			  FROM ancestors
			 WHERE assigned_agent_id IS NOT NULL
			   AND status NOT IN ('DONE', 'CANCELLED')
			""", company, parentTaskId, company).map(r -> r.get(0, UUID.class));
		return new LinkedHashSet<>(ids);
	}

	@Override
	public Optional<TaskRef> findOpenDuplicateByTitle(UUID company, UUID parentTaskId, String normalizedTitle) {
		return db.fetchOptional("""
			select id, task_key, title, status, priority
			  from shiftwork_work.tasks
			 where company_id = ?
			   and coalesce(parent_task_id, '00000000-0000-0000-0000-000000000000'::uuid)
			       = coalesce(cast(? as uuid), '00000000-0000-0000-0000-000000000000'::uuid)
			   and lower(btrim(title)) = ?
			   and status not in ('DONE', 'CANCELLED')
			 order by created_at asc
			 limit 1
			""", company, parentTaskId, normalizedTitle).map(r -> new TaskRef(
			r.get(0, UUID.class), r.get(1, String.class), r.get(2, String.class),
			r.get(3, TaskStatus.class), r.get(4, TaskPriority.class)));
	}

	@Override
	public int countAgentTasksCreatedSince(UUID company, UUID agentId, Instant since) {
		return db.fetchSingle("""
			select count(*)
			  from shiftwork_work.tasks
			 where company_id = ? and created_by_type = 'AGENT' and created_by_agent_id = ?
			   and created_at >= cast(? as timestamptz)
			""", company, agentId, since).get(0, int.class);
	}

	@Override
	public int countRunTasksCreated(UUID company, UUID agentId, UUID runId) {
		if (runId == null) return 0;
		return db.fetchSingle("""
			select count(*)
			  from shiftwork_work.tasks
			 where company_id = ? and created_by_type = 'AGENT' and created_by_agent_id = ?
			   and created_by_run_id = ?
			""", company, agentId, runId).get(0, int.class);
	}

	@Override
	public Optional<IdempotencyRecord> findCreateIdempotency(UUID company, UUID agentId, String idempotencyKey) {
		return db.fetchOptional("""
			select company_id, actor_agent_id, idempotency_key, task_id, approval_id, request_sha256
			  from shiftwork_work.task_create_idempotency_keys
			 where company_id = ? and actor_agent_id = ? and idempotency_key = ?
			""", company, agentId, idempotencyKey).map(r -> new IdempotencyRecord(
			r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, String.class),
			r.get(3, UUID.class), r.get(4, UUID.class), r.get(5, String.class)));
	}

	@Override
	public void saveCreateIdempotency(UUID company, UUID agentId, String idempotencyKey, UUID taskId, UUID approvalId,
		String requestSha256) {
		db.execute("""
			insert into shiftwork_work.task_create_idempotency_keys(
			  company_id, actor_agent_id, idempotency_key, task_id, approval_id, request_sha256)
			values (?, ?, ?, cast(? as uuid), cast(? as uuid), ?)
			on conflict (company_id, actor_agent_id, idempotency_key) do nothing
			""", company, agentId, idempotencyKey, taskId, approvalId, requestSha256);
	}

	@Override
	public List<TaskRef> findUnresolvedBlockers(UUID company, UUID taskId) {
		return db.fetch("""
			select src.id, src.task_key, src.title, src.status, src.priority
			  from shiftwork_work.task_relations tr
			  join shiftwork_work.tasks src on src.company_id = tr.company_id and src.id = tr.source_task_id
			 where tr.company_id = ? and tr.target_task_id = ? and tr.relation_type = 'BLOCKS'
			   and src.status <> 'DONE'
			 order by src.task_key asc
			""", company, taskId).map(r -> new TaskRef(
			r.get(0, UUID.class), r.get(1, String.class), r.get(2, String.class),
			r.get(3, TaskStatus.class), r.get(4, TaskPriority.class)));
	}

	@Override
	public List<TaskRelation> listRelations(UUID company, UUID taskId) {
		return db.fetch("""
			select tr.id, tr.company_id,
			       tr.source_task_id, s.task_key as source_key, s.title as source_title, s.status as source_status,
			       tr.target_task_id, t.task_key as target_key, t.title as target_title, t.status as target_status,
			       tr.relation_type, tr.created_by_type, tr.created_by_user_id, tr.created_by_agent_id,
			       coalesce(ca.name, nullif(btrim(cu.display_name), ''), cu.email, 'System') as created_by_label,
			       tr.created_at
			  from shiftwork_work.task_relations tr
			  join shiftwork_work.tasks s on s.company_id = tr.company_id and s.id = tr.source_task_id
			  join shiftwork_work.tasks t on t.company_id = tr.company_id and t.id = tr.target_task_id
			  left join shiftwork_auth.users cu on cu.id = tr.created_by_user_id
			  left join shiftwork_agent.agents ca on ca.id = tr.created_by_agent_id and ca.company_id = tr.company_id
			 where tr.company_id = ? and (tr.source_task_id = ? or tr.target_task_id = ?)
			 order by tr.created_at asc, tr.id asc
			""", company, taskId, taskId).map(PostgresTaskRepository::mapRelation);
	}

	@Override
	public Optional<TaskRelation> findRelation(UUID company, UUID relationId) {
		return db.fetchOptional("""
			select tr.id, tr.company_id,
			       tr.source_task_id, s.task_key as source_key, s.title as source_title, s.status as source_status,
			       tr.target_task_id, t.task_key as target_key, t.title as target_title, t.status as target_status,
			       tr.relation_type, tr.created_by_type, tr.created_by_user_id, tr.created_by_agent_id,
			       coalesce(ca.name, nullif(btrim(cu.display_name), ''), cu.email, 'System') as created_by_label,
			       tr.created_at
			  from shiftwork_work.task_relations tr
			  join shiftwork_work.tasks s on s.company_id = tr.company_id and s.id = tr.source_task_id
			  join shiftwork_work.tasks t on t.company_id = tr.company_id and t.id = tr.target_task_id
			  left join shiftwork_auth.users cu on cu.id = tr.created_by_user_id
			  left join shiftwork_agent.agents ca on ca.id = tr.created_by_agent_id and ca.company_id = tr.company_id
			 where tr.company_id = ? and tr.id = ?
			""", company, relationId).map(PostgresTaskRepository::mapRelation);
	}

	@Override
	@Transactional
	public TaskRelation addRelation(UUID company, UUID sourceTaskId, UUID targetTaskId, TaskRelationType relationType,
		TaskActorType actorType, UUID actorUserId, UUID actorAgentId, UUID actorRunId) {
		if (sourceTaskId.equals(targetTaskId)) {
			throw new RelationCycleException("A task cannot reference itself");
		}
		List<UUID> locked = db.fetch("""
			select id from shiftwork_work.tasks
			 where company_id = ? and id in (?, ?)
			 order by id for update
			""", company, sourceTaskId, targetTaskId).map(r -> r.get(0, UUID.class));
		if (locked.size() != 2) {
			throw new IllegalArgumentException("RELATION_TASK_NOT_FOUND");
		}
		if (relationType == TaskRelationType.BLOCKS) {
			boolean reachable = db.fetchOptional("""
				WITH RECURSIVE reach AS (
				    SELECT target_task_id AS node_id, 1 AS depth
				      FROM shiftwork_work.task_relations
				     WHERE company_id = ? AND source_task_id = ? AND relation_type = 'BLOCKS'
				    UNION
				    SELECT tr.target_task_id AS node_id, r.depth + 1
				      FROM shiftwork_work.task_relations tr
				      JOIN reach r ON tr.source_task_id = r.node_id
				     WHERE tr.company_id = ? AND tr.relation_type = 'BLOCKS' AND r.depth < 64
				)
				SELECT 1 FROM reach WHERE node_id = ? LIMIT 1
				""", company, targetTaskId, company, sourceTaskId).isPresent();
			if (reachable) {
				throw new RelationCycleException("Adding BLOCKS relation would create a dependency cycle");
			}
		}
		UUID relId = UUID.randomUUID();
		TaskActorType resolvedType = actorType == null ? TaskActorType.USER : actorType;
		try {
			db.execute("""
				insert into shiftwork_work.task_relations(
				  id, company_id, source_task_id, target_task_id, relation_type,
				  created_by_type, created_by_user_id, created_by_agent_id)
				values (?, ?, ?, ?, ?, ?, ?, ?)
				""", relId, company, sourceTaskId, targetTaskId, relationType.name(),
				resolvedType.name(), actorUserId, actorAgentId);
		} catch (DataIntegrityViolationException ex) {
			throw new DuplicateRelationException("This task relation already exists");
		}
		TaskRelation created = findRelation(company, relId).orElseThrow();
		String actorLabel = resolveActorLabel(company, resolvedType, actorUserId, actorAgentId);
		TaskActivityActorType activityActor = toActivityActorType(resolvedType);
		TaskActivitySql.record(db, json, company, sourceTaskId, activityActor, actorUserId, actorAgentId, actorLabel, actorRunId,
			"task.relation_added", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("relations", null, created.targetTaskKey(), null,
				relationType.name() + " " + created.targetTaskKey())),
			"Linked " + relationType.name() + " " + created.targetTaskKey(),
			Map.of("relationId", relId.toString(), "relationType", relationType.name(),
				"sourceTaskKey", created.sourceTaskKey(), "targetTaskKey", created.targetTaskKey()));
		TaskActivitySql.record(db, json, company, targetTaskId, activityActor, actorUserId, actorAgentId, actorLabel, actorRunId,
			"task.relation_added", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("relations", null, created.sourceTaskKey(), null,
				created.sourceTaskKey() + " " + relationType.name() + " " + created.targetTaskKey())),
			"Linked from " + created.sourceTaskKey() + " (" + relationType.name() + ")",
			Map.of("relationId", relId.toString(), "relationType", relationType.name(),
				"sourceTaskKey", created.sourceTaskKey(), "targetTaskKey", created.targetTaskKey()));
		return created;
	}

	@Override
	@Transactional
	public Optional<TaskRelation> removeRelation(UUID company, UUID taskId, UUID relationId,
		TaskActorType actorType, UUID actorUserId, UUID actorAgentId, UUID actorRunId) {
		Optional<TaskRelation> existingOpt = findRelation(company, relationId);
		if (existingOpt.isEmpty()) return Optional.empty();
		TaskRelation rel = existingOpt.get();
		if (!rel.sourceTaskId().equals(taskId) && !rel.targetTaskId().equals(taskId)) {
			return Optional.empty();
		}
		int deleted = db.execute(
			"delete from shiftwork_work.task_relations where company_id = ? and id = ?",
			company, relationId);
		if (deleted == 0) return Optional.empty();
		TaskActorType resolvedType = actorType == null ? TaskActorType.USER : actorType;
		String actorLabel = resolveActorLabel(company, resolvedType, actorUserId, actorAgentId);
		TaskActivityActorType activityActor = toActivityActorType(resolvedType);
		TaskActivitySql.record(db, json, company, rel.sourceTaskId(), activityActor, actorUserId, actorAgentId, actorLabel, actorRunId,
			"task.relation_removed", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("relations", rel.targetTaskKey(), null, rel.relationType().name() + " " + rel.targetTaskKey(), null)),
			"Removed " + rel.relationType().name() + " link to " + rel.targetTaskKey(),
			Map.of("relationId", relationId.toString(), "relationType", rel.relationType().name()));
		TaskActivitySql.record(db, json, company, rel.targetTaskId(), activityActor, actorUserId, actorAgentId, actorLabel, actorRunId,
			"task.relation_removed", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("relations", rel.sourceTaskKey(), null, rel.sourceTaskKey() + " " + rel.relationType().name(), null)),
			"Removed " + rel.relationType().name() + " link from " + rel.sourceTaskKey(),
			Map.of("relationId", relationId.toString(), "relationType", rel.relationType().name()));
		return Optional.of(rel);
	}

	@Override
	public List<TaskSubtaskSummary> listSubtasks(UUID company, UUID parentTaskId) {
		return db.fetch("""
			select t.id, t.task_key, t.title, t.status, t.priority, t.hierarchy_depth,
			       t.assignee_type, t.assignee_user_id, t.assigned_agent_id,
			       coalesce(a.name, nullif(btrim(au.display_name), ''), au.email) as assignee_display_name,
			       active.status as active_run_status,
			       (select count(*) from shiftwork_work.task_relations tr
			          join shiftwork_work.tasks src on src.company_id = tr.company_id and src.id = tr.source_task_id
			         where tr.company_id = t.company_id and tr.target_task_id = t.id
			           and tr.relation_type = 'BLOCKS' and src.status <> 'DONE') as unresolved_blocker_count,
			       (select count(*) from shiftwork_work.task_clarifications tc
			         where tc.company_id = t.company_id and tc.task_id = t.id and tc.status = 'PENDING') as pending_clar_count,
			       t.blocked_reason, t.updated_at
			  from shiftwork_work.tasks t
			  left join shiftwork_agent.agents a on a.id = t.assigned_agent_id and a.company_id = t.company_id
			  left join shiftwork_auth.users au on au.id = t.assignee_user_id
			  left join shiftwork_work.task_runs active on active.id = t.active_run_id
			 where t.company_id = ? and t.parent_task_id = ?
			 order by
			   case t.priority when 'URGENT' then 4 when 'HIGH' then 3 when 'MEDIUM' then 2 else 1 end desc,
			   t.created_at asc, t.id asc
			""", company, parentTaskId).map(r -> {
			TaskStatus st = r.get("status", TaskStatus.class);
			int blockers = r.get("unresolved_blocker_count", int.class);
			int pendingClar = r.get("pending_clar_count", int.class);
			boolean ready = st == TaskStatus.TODO && r.get("blocked_reason", String.class) == null
				&& blockers == 0 && pendingClar == 0;
			return new TaskSubtaskSummary(
				r.get("id", UUID.class),
				r.get("task_key", String.class),
				r.get("title", String.class),
				st,
				r.get("priority", TaskPriority.class),
				r.get("hierarchy_depth", int.class),
				r.get("assignee_type", TaskAssigneeType.class),
				r.get("assignee_user_id", UUID.class),
				r.get("assigned_agent_id", UUID.class),
				r.get("assignee_display_name", String.class),
				r.get("active_run_status", RunStatus.class),
				blockers,
				ready,
				r.get("updated_at", Instant.class));
		});
	}

	@Override
	public List<DependentTaskInfo> findNewlyUnblockedDependents(UUID company, UUID completedTaskId) {
		return db.fetch("""
			select distinct target.id, target.task_key, target.title, target.status,
			       target.assignee_type, target.assignee_user_id, target.assigned_agent_id, target.responsible_user_id
			  from shiftwork_work.task_relations tr
			  join shiftwork_work.tasks target on target.company_id = tr.company_id and target.id = tr.target_task_id
			 where tr.company_id = ? and tr.source_task_id = ? and tr.relation_type = 'BLOCKS'
			   and target.status not in ('DONE', 'CANCELLED')
			   and not exists (
			       select 1 from shiftwork_work.task_relations other
			         join shiftwork_work.tasks prereq on prereq.company_id = other.company_id and prereq.id = other.source_task_id
			        where other.company_id = tr.company_id and other.target_task_id = target.id
			          and other.relation_type = 'BLOCKS' and prereq.status <> 'DONE'
			   )
			 order by target.task_key asc
			""", company, completedTaskId).map(r -> new DependentTaskInfo(
			r.get(0, UUID.class), r.get(1, String.class), r.get(2, String.class),
			r.get(3, TaskStatus.class), r.get(4, TaskAssigneeType.class),
			r.get(5, UUID.class), r.get(6, UUID.class), r.get(7, UUID.class)));
	}

	@Override
	public Optional<ParentCompletionInfo> findCompletedParentIfAllSubtasksTerminal(UUID company, UUID completedSubtaskId) {
		return db.fetchOptional("""
			select p.id, p.task_key, p.title, p.status, p.assignee_type, p.assignee_user_id,
			       p.assigned_agent_id, p.responsible_user_id,
			       count(s.id) as total_subtasks,
			       count(s.id) filter (where s.status = 'DONE') as done_subtasks,
			       count(s.id) filter (where s.status = 'CANCELLED') as cancelled_subtasks
			  from shiftwork_work.tasks child
			  join shiftwork_work.tasks p on p.company_id = child.company_id and p.id = child.parent_task_id
			  join shiftwork_work.tasks s on s.company_id = p.company_id and s.parent_task_id = p.id
			 where child.company_id = ? and child.id = ?
			   and p.status not in ('DONE', 'CANCELLED')
			 group by p.id, p.task_key, p.title, p.status, p.assignee_type, p.assignee_user_id,
			          p.assigned_agent_id, p.responsible_user_id
			having count(s.id) > 0
			   and count(s.id) filter (where s.status not in ('DONE', 'CANCELLED')) = 0
			""", company, completedSubtaskId).map(r -> new ParentCompletionInfo(
			r.get(0, UUID.class), r.get(1, String.class), r.get(2, String.class),
			r.get(3, TaskStatus.class), r.get(4, TaskAssigneeType.class),
			r.get(5, UUID.class), r.get(6, UUID.class), r.get(7, UUID.class),
			r.get(8, int.class), r.get(9, int.class), r.get(10, int.class)));
	}

	private static TaskRelation mapRelation(Record r) {
		return new TaskRelation(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("source_task_id", UUID.class),
			r.get("source_key", String.class),
			r.get("source_title", String.class),
			r.get("source_status", TaskStatus.class),
			r.get("target_task_id", UUID.class),
			r.get("target_key", String.class),
			r.get("target_title", String.class),
			r.get("target_status", TaskStatus.class),
			r.get("relation_type", TaskRelationType.class),
			r.get("created_by_type", TaskActorType.class),
			r.get("created_by_user_id", UUID.class),
			r.get("created_by_agent_id", UUID.class),
			r.get("created_by_label", String.class),
			r.get("created_at", Instant.class));
	}

	private static String escapeLike(String raw) {
		return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

	private Summary summary(Record row, UUID viewerUserId, List<TaskLabel> labels) {
		TaskActorType createdByType = row.get("created_by_type", TaskActorType.class);
		UUID createdByUserId = row.get("created_by_user_id", UUID.class);
		UUID createdByAgentId = row.get("created_by_agent_id", UUID.class);
		String createdUserLabel = firstNonBlank(
			row.get("created_user_display_name", String.class),
			row.get("created_user_email", String.class));
		TaskActorSummary createdBy = switch (createdByType) {
			case USER -> new TaskActorSummary(createdByUserId, TaskActorType.USER,
				createdUserLabel != null ? createdUserLabel : "Owner", "OWNER", null, null);
			case AGENT -> new TaskActorSummary(createdByAgentId, TaskActorType.AGENT,
				row.get("created_agent_name", String.class),
				row.get("created_agent_job_title", String.class),
				row.get("created_agent_avatar_char", String.class),
				row.get("created_agent_avatar_palette", String.class));
			case SYSTEM -> new TaskActorSummary(null, TaskActorType.SYSTEM, "System", null, null, null);
		};

		TaskAssigneeType assigneeType = row.get("assignee_type", TaskAssigneeType.class);
		UUID assigneeUserId = row.get("assignee_user_id", UUID.class);
		String assigneeUserName = firstNonBlank(
			row.get("assignee_user_display_name", String.class),
			row.get("assignee_user_email", String.class));
		UUID assignedAgentId = row.get("assigned_agent_id", UUID.class);
		String assignedAgentName = row.get("agent_name", String.class);
		TaskActorSummary assignee = switch (assigneeType) {
			case USER -> new TaskActorSummary(assigneeUserId, TaskActorType.USER,
				assigneeUserName != null ? assigneeUserName : "Member", "MEMBER", null, null);
			case AGENT -> new TaskActorSummary(assignedAgentId, TaskActorType.AGENT,
				assignedAgentName, row.get("agent_job_title", String.class),
				row.get("agent_avatar_char", String.class), row.get("agent_avatar_palette", String.class));
			case NONE -> null;
		};

		Instant updatedAt = row.get("updated_at", Instant.class);
		Instant createdAt = row.get("created_at", Instant.class);
		Instant lastReadAt = row.get("viewer_last_read_at", Instant.class);
		Instant archivedAt = row.get("viewer_archived_at", Instant.class);
		boolean hasUnread = computeHasUnread(viewerUserId, createdByType, createdByUserId, createdAt, updatedAt, lastReadAt, archivedAt);

		int contractVersion = row.get("contract_version", int.class);
		Integer latestRunContractVersion = row.get("latest_run_contract_version", Integer.class);
		boolean isContractStale = latestRunContractVersion != null && latestRunContractVersion < contractVersion;
		UnblockDescriptor blockedDescriptor = buildBlockedDescriptor(row);
		int pendingClarificationCount = row.get("pending_clarification_count", int.class);
		int unresolvedBlockerCount = row.get("unresolved_blocker_count", int.class);
		TaskStatus status = row.get("status", TaskStatus.class);
		boolean readyToWork = status == TaskStatus.TODO
			&& row.get("blocked_reason", String.class) == null
			&& pendingClarificationCount == 0
			&& unresolvedBlockerCount == 0;

		TaskWorkProductSummaryCounts wpCounts = new TaskWorkProductSummaryCounts(
			row.get("wp_total_count", int.class),
			row.get("wp_branch_count", int.class),
			row.get("wp_commit_count", int.class),
			row.get("wp_pr_count", int.class),
			row.get("wp_preview_count", int.class),
			row.get("wp_doc_count", int.class),
			row.get("wp_artifact_count", int.class));

		return new Summary(
			row.get("id", UUID.class),
			row.get("company_id", UUID.class),
			row.get("task_key", String.class),
			row.get("title", String.class),
			status,
			row.get("priority", TaskPriority.class),
			createdByType,
			createdBy,
			assigneeType,
			assigneeUserId,
			assigneeUserName,
			assignedAgentId,
			assignedAgentName,
			assignee == null ? (assignedAgentName != null ? assignedAgentName : assigneeUserName) : assignee.displayName(),
			assignee,
			row.get("active_run_id", UUID.class),
			row.get("active_status", RunStatus.class),
			hasUnread,
			contractVersion,
			isContractStale,
			row.get("version", int.class),
			labels,
			row.get("participant_count", int.class),
			updatedAt,
			blockedDescriptor,
			pendingClarificationCount,
			row.get("parent_task_id", UUID.class),
			row.get("parent_task_key", String.class),
			row.get("hierarchy_depth", int.class),
			row.get("subtask_count", int.class),
			row.get("completed_subtask_count", int.class),
			unresolvedBlockerCount,
			readyToWork,
			row.get("task_type_id", UUID.class),
			row.get("task_type_key", String.class),
			row.get("task_type_name", String.class),
			row.get("review_policy", TaskReviewPolicy.class),
			wpCounts);
	}

	private UnblockDescriptor buildBlockedDescriptor(Record row) {
		TaskStatus status = row.get("status", TaskStatus.class);
		if (status != TaskStatus.BLOCKED) return null;
		TaskWaitingOnType waitingOnType = row.get("waiting_on_type", TaskWaitingOnType.class);
		TaskBlockedReason reason = row.get("blocked_reason", TaskBlockedReason.class);
		JSONB descJson = row.get("unblock_descriptor", JSONB.class);
		Instant transitionAt = row.get("blocked_transition_at", Instant.class);
		Instant notifiedAt = row.get("blocked_owner_notified_at", Instant.class);
		if (waitingOnType == null && reason == null && descJson == null && transitionAt == null) {
			return null;
		}
		String nextAction = null;
		UUID clarificationId = null;
		if (descJson != null && descJson.data() != null) {
			try {
				var node = json.readTree(descJson.data());
				if (node.hasNonNull("nextAction")) nextAction = node.get("nextAction").asString();
				if (node.hasNonNull("clarificationId")) {
					clarificationId = UUID.fromString(node.get("clarificationId").asString());
				}
			} catch (RuntimeException ignored) {}
		}
		String waitingUserName = firstNonBlank(
			row.get("waiting_user_display_name", String.class),
			row.get("waiting_user_email", String.class));
		return new UnblockDescriptor(
			waitingOnType,
			row.get("waiting_on_user_id", UUID.class),
			waitingUserName,
			row.get("waiting_on_agent_id", UUID.class),
			row.get("waiting_agent_name", String.class),
			reason,
			nextAction,
			clarificationId,
			transitionAt,
			notifiedAt);
	}

	private static boolean computeHasUnread(UUID viewerUserId, TaskActorType createdByType, UUID createdByUserId,
		Instant createdAt, Instant updatedAt, Instant lastReadAt, Instant archivedAt) {
		if (viewerUserId == null || updatedAt == null) return false;
		if (lastReadAt != null) {
			if (archivedAt != null && !updatedAt.isAfter(archivedAt)) return false;
			return updatedAt.isAfter(lastReadAt);
		}
		return createdByType != TaskActorType.USER
			|| !viewerUserId.equals(createdByUserId)
			|| (createdAt != null && updatedAt.isAfter(createdAt));
	}

	private Detail detail(Record row, UUID viewerUserId, List<TaskLabel> labels, List<TaskParticipant> participants) {
		Summary sum = summary(row, viewerUserId, labels);
		String auth = row.get("report_auth", String.class);
		String source = auth == null ? null : auth.equals("MANUAL_HANDOFF") ? "MANUAL_HANDOFF" : "CONNECTED_RUN";
		UUID sourceThreadId = row.get("source_chat_thread_id", UUID.class);
		UUID sourceMessageId = row.get("source_chat_message_id", UUID.class);
		SourceChat sourceChat = sourceThreadId != null && sourceMessageId != null
			? new SourceChat(sourceThreadId, sourceMessageId) : null;
		String createdByLabel = sum.createdBy() != null ? sum.createdBy().displayName() : null;
		return new Detail(
			sum,
			row.get("description", String.class),
			row.get("goal_snapshot", String.class),
			List.of(row.get("linked_doc_ids", UUID[].class)),
			row.get("report_text", String.class),
			row.get("report_id", UUID.class),
			source,
			createdByLabel,
			row.get("created_at", Instant.class),
			row.get("override_connection_id", UUID.class),
			row.get("due_at", Instant.class),
			sourceChat,
			row.get("created_by_user_id", UUID.class),
			row.get("created_by_agent_id", UUID.class),
			row.get("created_by_run_id", UUID.class),
			row.get("responsible_user_id", UUID.class),
			row.get("started_at", Instant.class),
			row.get("completed_at", Instant.class),
			row.get("cancelled_at", Instant.class),
			row.get("acceptance_criteria", String.class),
			row.get("contract_hash", String.class),
			row.get("contract_updated_at", Instant.class),
			row.get("latest_run_id", UUID.class),
			row.get("latest_run_status", RunStatus.class),
			row.get("latest_run_contract_version", Integer.class),
			participants,
			row.get("viewer_last_read_at", Instant.class),
			row.get("viewer_archived_at", Instant.class),
			parseCustomFields(row.get("custom_fields_json", JSONB.class)));
	}

	private static TaskParticipant participant(Record r) {
		TaskParticipantType type = r.get("participant_type", TaskParticipantType.class);
		String displayName;
		String secondary;
		if (type == TaskParticipantType.USER) {
			displayName = firstNonBlank(r.get("user_name", String.class), r.get("user_email", String.class));
			secondary = r.get("user_email", String.class);
		} else {
			displayName = r.get("agent_name", String.class);
			secondary = r.get("agent_job_title", String.class);
		}
		return new TaskParticipant(
			r.get("id", UUID.class),
			type,
			r.get("user_id", UUID.class),
			r.get("agent_id", UUID.class),
			displayName,
			secondary,
			r.get("role", TaskParticipantRole.class),
			r.get("agent_avatar_char", String.class),
			r.get("agent_avatar_palette", String.class),
			r.get("agent_status", AgentStatus.class),
			r.get("added_by_type", TaskActorType.class),
			r.get("added_by_label", String.class),
			r.get("created_at", Instant.class));
	}

	private TaskActivityEntry activityEntry(Record r) {
		JSONB changesNode = r.get("changes_json", JSONB.class);
		List<TaskActivityChange> changes = changesNode == null
			? List.of()
			: json.readValue(changesNode.data(), CHANGES_TYPE);
		JSONB metaNode = r.get("metadata_json", JSONB.class);
		Object meta = metaNode == null ? Map.of() : json.readTree(metaNode.data());
		String actorLabel = r.get("actor_label", String.class);
		return new TaskActivityEntry(
			r.get("id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("seq", long.class),
			r.get("actor_type", TaskActivityActorType.class),
			r.get("actor_user_id", UUID.class),
			r.get("actor_agent_id", UUID.class),
			actorLabel,
			actorLabel,
			r.get("actor_avatar_char", String.class),
			r.get("actor_avatar_palette", String.class),
			r.get("run_id", UUID.class),
			r.get("action_code", String.class),
			r.get("category", TaskActivityCategory.class),
			changes,
			r.get("summary", String.class),
			meta,
			r.get("created_at", Instant.class));
	}

	private static TaskLabel label(Record r) {
		return new TaskLabel(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("name", String.class),
			r.get("slug", String.class),
			r.get("color", String.class),
			r.get("created_at", Instant.class));
	}

	private static String firstNonBlank(String a, String b) {
		if (a != null && !a.isBlank()) return a;
		return b;
	}
}
