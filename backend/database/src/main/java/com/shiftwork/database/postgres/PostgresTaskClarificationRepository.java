package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.TaskClarificationRepository;
import com.shiftwork.domain.*;
import com.shiftwork.domain.TaskModels.TaskActivityChange;
import com.shiftwork.domain.TaskPhase2Models.*;
import java.time.Instant;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresTaskClarificationRepository implements TaskClarificationRepository {

	private static final String SELECT = """
		select tc.*,
		       au.display_name as addressee_user_display_name, au.email as addressee_user_email,
		       aa.name as addressee_agent_name,
		       ea.name as escalated_from_agent_name,
		       ld.delivery_mode as latest_delivery_mode,
		       ld.run_id as latest_delivery_run_id
		  from shiftwork_work.task_clarifications tc
		  left join shiftwork_auth.users au on au.id = tc.addressee_user_id
		  left join shiftwork_agent.agents aa on aa.id = tc.addressee_agent_id and aa.company_id = tc.company_id
		  left join shiftwork_agent.agents ea on ea.id = tc.escalated_from_agent_id and ea.company_id = tc.company_id
		  left join lateral (
		       select d.delivery_mode, d.run_id
		         from shiftwork_work.task_clarification_deliveries d
		        where d.company_id = tc.company_id and d.clarification_id = tc.id
		        order by d.delivered_at desc, d.id desc
		        limit 1
		  ) ld on true
		""";

	private final DSLContext db;
	private final JsonMapper json;

	PostgresTaskClarificationRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public List<TaskClarification> listByTask(UUID companyId, UUID taskId, TaskClarificationStatus status) {
		String statusName = status == null ? null : status.name();
		return db.fetch(SELECT + """
			 where tc.company_id = ? and tc.task_id = ?
			   and (cast(? as text) is null or tc.status = ?)
			 order by tc.created_at asc, tc.id asc
			""", companyId, taskId, statusName, statusName).map(this::mapClarification);
	}

	@Override
	public Optional<TaskClarification> find(UUID companyId, UUID clarificationId, boolean lock) {
		return db.fetchOptional(SELECT + " where tc.company_id = ? and tc.id = ?" + (lock ? " for update of tc" : ""),
			companyId, clarificationId).map(this::mapClarification);
	}

	@Override
	@Transactional
	public TaskClarification create(CreateClarification input) {
		var taskRow = db.fetchSingle("""
			select status, active_run_id
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			 for update
			""", input.companyId(), input.taskId());
		TaskStatus oldStatus = taskRow.get(0, TaskStatus.class);
		UUID activeRunId = taskRow.get(1, UUID.class);

		UUID id = UUID.randomUUID();
		String questionJson = json.writeValueAsString(input.question());
		db.execute("""
			insert into shiftwork_work.task_clarifications(
			  id, company_id, task_id, chat_message_id,
			  requested_by_type, requested_by_user_id, requested_by_agent_id, requested_by_run_id, requested_by_label,
			  addressee_type, addressee_user_id, addressee_agent_id, resolver_policy,
			  question_payload, status, expires_at, created_at, updated_at)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), 'PENDING', cast(? as timestamptz), clock_timestamp(), clock_timestamp())
			""",
			id, input.companyId(), input.taskId(), input.chatMessageId(),
			input.requestedByType().name(), input.requestedByUserId(), input.requestedByAgentId(),
			input.requestedByRunId(), input.requestedByLabel(),
			input.addresseeType().name(), input.addresseeUserId(), input.addresseeAgentId(),
			input.resolverPolicy().name(), questionJson, input.expiresAt());

		// Pause active run cleanly if requested so the task isn't locked by task_runs_one_active_per_task
		if (input.pauseActiveRun() && activeRunId != null
			&& (input.requestedByRunId() == null || input.requestedByRunId().equals(activeRunId))) {
			int paused = db.execute("""
				update shiftwork_work.task_runs
				   set status = 'SUCCEEDED',
				       summary = coalesce(nullif(summary, ''), 'Paused awaiting clarification'),
				       finished_at = clock_timestamp(),
				       lease_expires_at = null,
				       server_claim_id = null
				 where company_id = ? and id = ?
				   and status in ('RUNNING', 'AWAITING_MANUAL', 'QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_APPROVAL')
				""", input.companyId(), activeRunId);
			if (paused == 1) {
				db.execute("""
					update shiftwork_work.tasks
					   set active_run_id = null
					 where company_id = ? and id = ? and active_run_id = ?
					""", input.companyId(), input.taskId(), activeRunId);
			}
		}

		// Transition task to BLOCKED with typed unblock_descriptor
		TaskWaitingOnType waitingOnType = switch (input.addresseeType()) {
			case AGENT -> TaskWaitingOnType.AGENT;
			case USER -> TaskWaitingOnType.USER;
			case ANY_HUMAN -> resolveOwnerUserId(input.companyId(), input.taskId()) != null
				? TaskWaitingOnType.USER : TaskWaitingOnType.EXTERNAL;
		};
		UUID waitingUserId = switch (input.addresseeType()) {
			case USER -> input.addresseeUserId();
			case ANY_HUMAN -> resolveOwnerUserId(input.companyId(), input.taskId());
			case AGENT -> null;
		};
		UUID waitingAgentId = input.addresseeType() == TaskClarificationAddresseeType.AGENT
			? input.addresseeAgentId() : null;

		String nextAction = (input.nextAction() != null && !input.nextAction().isBlank())
			? input.nextAction().strip()
			: input.question().question();
		Map<String, Object> descMap = new LinkedHashMap<>();
		descMap.put("waitingOnType", waitingOnType.name());
		descMap.put("reasonCode", TaskBlockedReason.NEEDS_CLARIFICATION.name());
		descMap.put("clarificationId", id.toString());
		descMap.put("nextAction", nextAction);
		String descJson = json.writeValueAsString(descMap);

		db.execute("""
			update shiftwork_work.tasks
			   set status = 'BLOCKED',
			       waiting_on_type = ?,
			       waiting_on_user_id = ?,
			       waiting_on_agent_id = ?,
			       blocked_reason = 'NEEDS_CLARIFICATION',
			       unblock_descriptor = cast(? as jsonb),
			       blocked_transition_at = coalesce(blocked_transition_at, clock_timestamp()),
			       completed_at = null,
			       cancelled_at = null,
			       version = version + 1,
			       updated_at = clock_timestamp()
			 where company_id = ? and id = ?
			""",
			waitingOnType.name(), waitingUserId, waitingAgentId, descJson,
			input.companyId(), input.taskId());

		TaskActivityActorType actType = switch (input.requestedByType()) {
			case USER -> TaskActivityActorType.USER;
			case AGENT -> TaskActivityActorType.AGENT;
			case SYSTEM -> TaskActivityActorType.SYSTEM;
		};
		TaskActivitySql.record(db, json, input.companyId(), input.taskId(),
			actType, input.requestedByUserId(), input.requestedByAgentId(), input.requestedByLabel(),
			input.requestedByRunId(), "task.clarification_requested", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("clarification", null, id.toString(), null, input.question().question())),
			"Requested clarification: " + truncate(input.question().question(), 120),
			Map.of("clarificationId", id.toString(), "resolverPolicy", input.resolverPolicy().name()));

		if (oldStatus != TaskStatus.BLOCKED) {
			TaskActivitySql.record(db, json, input.companyId(), input.taskId(),
				actType, input.requestedByUserId(), input.requestedByAgentId(), input.requestedByLabel(),
				input.requestedByRunId(), "task.status_changed", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("status", oldStatus.name(), "BLOCKED", oldStatus.name(), "Blocked")),
				"Blocked awaiting clarification",
				Map.of("clarificationId", id.toString()));
		}

		return find(input.companyId(), id, false).orElseThrow();
	}

	@Override
	@Transactional
	public TaskClarification answer(UUID companyId, UUID clarificationId, ClarificationAnswer answer,
		TaskActorType resolvedByType, UUID resolvedByUserId, UUID resolvedByAgentId, String resolvedByLabel) {
		String answerJson = json.writeValueAsString(answer);
		db.execute("""
			update shiftwork_work.task_clarifications
			   set status = 'ANSWERED',
			       answer_payload = cast(? as jsonb),
			       resolved_by_type = ?,
			       resolved_by_user_id = ?,
			       resolved_by_agent_id = ?,
			       resolved_by_label = ?,
			       resolved_at = clock_timestamp(),
			       updated_at = clock_timestamp()
			 where company_id = ? and id = ? and status = 'PENDING'
			""",
			answerJson, resolvedByType.name(), resolvedByUserId, resolvedByAgentId, resolvedByLabel,
			companyId, clarificationId);

		TaskClarification updated = find(companyId, clarificationId, false).orElseThrow();
		TaskActivityActorType actType = switch (resolvedByType) {
			case USER -> TaskActivityActorType.USER;
			case AGENT -> TaskActivityActorType.AGENT;
			case SYSTEM -> TaskActivityActorType.SYSTEM;
		};
		String answerPreview = answer.selectedOption() != null && !answer.selectedOption().isBlank()
			? answer.selectedOption()
			: answer.answerText();
		TaskActivitySql.record(db, json, companyId, updated.taskId(),
			actType, resolvedByUserId, resolvedByAgentId, resolvedByLabel,
			null, "task.clarification_answered", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("clarification", "PENDING", "ANSWERED", "Pending", truncate(answerPreview, 100))),
			"Answered clarification: " + truncate(answerPreview, 120),
			Map.of("clarificationId", clarificationId.toString()));

		maybeUnblockTask(companyId, updated.taskId(), actType, resolvedByUserId, resolvedByAgentId, resolvedByLabel);
		return find(companyId, clarificationId, false).orElseThrow();
	}

	@Override
	@Transactional
	public Optional<TaskClarification> dismiss(UUID companyId, UUID clarificationId,
		TaskActorType resolvedByType, UUID resolvedByUserId, UUID resolvedByAgentId, String resolvedByLabel) {
		int changed = db.execute("""
			update shiftwork_work.task_clarifications
			   set status = 'CANCELLED',
			       resolved_by_type = ?,
			       resolved_by_user_id = ?,
			       resolved_by_agent_id = ?,
			       resolved_by_label = ?,
			       resolved_at = clock_timestamp(),
			       updated_at = clock_timestamp()
			 where company_id = ? and id = ? and status = 'PENDING'
			""",
			resolvedByType.name(), resolvedByUserId, resolvedByAgentId, resolvedByLabel,
			companyId, clarificationId);
		if (changed != 1) return Optional.empty();
		TaskClarification updated = find(companyId, clarificationId, false).orElseThrow();
		TaskActivityActorType actType = switch (resolvedByType) {
			case USER -> TaskActivityActorType.USER;
			case AGENT -> TaskActivityActorType.AGENT;
			case SYSTEM -> TaskActivityActorType.SYSTEM;
		};
		TaskActivitySql.record(db, json, companyId, updated.taskId(),
			actType, resolvedByUserId, resolvedByAgentId, resolvedByLabel,
			null, "task.clarification_dismissed", TaskActivityCategory.CHANGES,
			List.of(new TaskActivityChange("clarification", "PENDING", "CANCELLED", "Pending", "Dismissed")),
			"Dismissed clarification",
			Map.of("clarificationId", clarificationId.toString()));
		maybeUnblockTask(companyId, updated.taskId(), actType, resolvedByUserId, resolvedByAgentId, resolvedByLabel);
		return find(companyId, clarificationId, false);
	}

	private void maybeUnblockTask(UUID companyId, UUID taskId, TaskActivityActorType actType,
		UUID actorUserId, UUID actorAgentId, String actorLabel) {
		int remaining = countPendingForTask(companyId, taskId);
		if (remaining > 0) return;
		var rowOpt = db.fetchOptional("""
			select status, blocked_reason
			  from shiftwork_work.tasks
			 where company_id = ? and id = ?
			 for update
			""", companyId, taskId);
		if (rowOpt.isEmpty()) return;
		TaskStatus status = rowOpt.get().get(0, TaskStatus.class);
		TaskBlockedReason reason = rowOpt.get().get(1, TaskBlockedReason.class);
		if (status == TaskStatus.BLOCKED && (reason == null || reason == TaskBlockedReason.NEEDS_CLARIFICATION)) {
			db.execute("""
				update shiftwork_work.tasks
				   set status = 'TODO',
				       waiting_on_type = null,
				       waiting_on_user_id = null,
				       waiting_on_agent_id = null,
				       blocked_reason = null,
				       unblock_descriptor = null,
				       blocked_transition_at = null,
				       blocked_owner_notified_at = null,
				       version = version + 1,
				       updated_at = clock_timestamp()
				 where company_id = ? and id = ?
				""", companyId, taskId);
			TaskActivitySql.record(db, json, companyId, taskId,
				actType, actorUserId, actorAgentId, actorLabel,
				null, "task.status_changed", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("status", "BLOCKED", "TODO", "Blocked", "Todo")),
				"Unblocked task after clarification resolution",
				Map.of());
		}
	}

	@Override
	@Transactional
	public Optional<TaskClarificationDelivery> recordDelivery(UUID companyId, UUID clarificationId, UUID runId,
		TaskClarificationDeliveryMode mode, String payloadSha256) {
		UUID id = UUID.randomUUID();
		int inserted = db.execute("""
			insert into shiftwork_work.task_clarification_deliveries(
			  id, company_id, clarification_id, run_id, delivery_mode, payload_sha256, delivered_at)
			values (?, ?, ?, ?, ?, ?, clock_timestamp())
			on conflict (clarification_id, payload_sha256) do nothing
			""", id, companyId, clarificationId, runId, mode.name(), payloadSha256);
		if (inserted == 0) {
			return db.fetchOptional("""
				select id, clarification_id, run_id, delivery_mode, payload_sha256, delivered_at
				  from shiftwork_work.task_clarification_deliveries
				 where clarification_id = ? and payload_sha256 = ?
				""", clarificationId, payloadSha256).map(PostgresTaskClarificationRepository::mapDelivery);
		}
		return db.fetchOptional("""
			select id, clarification_id, run_id, delivery_mode, payload_sha256, delivered_at
			  from shiftwork_work.task_clarification_deliveries
			 where id = ?
			""", id).map(PostgresTaskClarificationRepository::mapDelivery);
	}

	@Override
	public List<TaskClarificationDelivery> listDeliveries(UUID clarificationId) {
		return db.fetch("""
			select id, clarification_id, run_id, delivery_mode, payload_sha256, delivered_at
			  from shiftwork_work.task_clarification_deliveries
			 where clarification_id = ?
			 order by delivered_at desc
			""", clarificationId).map(PostgresTaskClarificationRepository::mapDelivery);
	}

	@Override
	@Transactional
	public List<EscalatedClarification> escalateAgentClarifications(UUID companyId, UUID unavailableAgentId, String reason) {
		var pendingRows = db.fetch(SELECT + """
			 where tc.company_id = ? and tc.status = 'PENDING'
			   and tc.addressee_type = 'AGENT' and tc.addressee_agent_id = ?
			 order by tc.created_at asc
			 for update of tc
			""", companyId, unavailableAgentId);
		if (pendingRows.isEmpty()) return List.of();

		UUID activeManagerId = findNearestActiveManager(companyId, unavailableAgentId);
		String activeManagerName = activeManagerId == null ? null : db.fetchOptional(
			"select name from shiftwork_agent.agents where company_id = ? and id = ?", companyId, activeManagerId)
			.map(r -> r.get(0, String.class)).orElse(null);

		List<EscalatedClarification> escalated = new ArrayList<>();
		for (Record r : pendingRows) {
			UUID clarId = r.get("id", UUID.class);
			UUID taskId = r.get("task_id", UUID.class);
			TaskClarificationAddresseeType targetType;
			UUID targetUserId = null;
			UUID targetAgentId = null;
			String targetLabel;

			if (activeManagerId != null) {
				targetType = TaskClarificationAddresseeType.AGENT;
				targetAgentId = activeManagerId;
				targetLabel = activeManagerName != null ? activeManagerName : "Manager";
				db.execute("""
					update shiftwork_work.task_clarifications
					   set addressee_agent_id = ?,
					       escalated_at = clock_timestamp(),
					       escalated_from_agent_id = ?,
					       escalation_reason = ?,
					       updated_at = clock_timestamp()
					 where id = ?
					""", activeManagerId, unavailableAgentId, truncate(reason, 300), clarId);
				db.execute("""
					update shiftwork_work.tasks
					   set waiting_on_agent_id = ?,
					       version = version + 1,
					       updated_at = clock_timestamp()
					 where company_id = ? and id = ? and status = 'BLOCKED'
					   and waiting_on_type = 'AGENT' and waiting_on_agent_id = ?
					""", activeManagerId, companyId, taskId, unavailableAgentId);
			} else {
				targetType = TaskClarificationAddresseeType.USER;
				targetUserId = resolveOwnerUserId(companyId, taskId);
				targetLabel = targetUserId == null ? "Owner" : db.fetchOptional(
					"select coalesce(nullif(btrim(display_name), ''), email) from shiftwork_auth.users where id = ?",
					targetUserId).map(u -> u.get(0, String.class)).orElse("Owner");
				db.execute("""
					update shiftwork_work.task_clarifications
					   set addressee_type = 'USER',
					       addressee_user_id = ?,
					       addressee_agent_id = null,
					       resolver_policy = 'HUMAN_ONLY',
					       escalated_at = clock_timestamp(),
					       escalated_from_agent_id = ?,
					       escalation_reason = ?,
					       updated_at = clock_timestamp()
					 where id = ?
					""", targetUserId, unavailableAgentId, truncate(reason, 300), clarId);
				db.execute("""
					update shiftwork_work.tasks
					   set waiting_on_type = case when cast(? as uuid) is not null then 'USER' else 'EXTERNAL' end,
					       waiting_on_user_id = ?,
					       waiting_on_agent_id = null,
					       blocked_owner_notified_at = clock_timestamp(),
					       version = version + 1,
					       updated_at = clock_timestamp()
					 where company_id = ? and id = ? and status = 'BLOCKED'
					   and waiting_on_type = 'AGENT' and waiting_on_agent_id = ?
					""", targetUserId, targetUserId, companyId, taskId, unavailableAgentId);
			}

			TaskActivitySql.record(db, json, companyId, taskId,
				TaskActivityActorType.SYSTEM, null, null, "System",
				null, "task.clarification_escalated", TaskActivityCategory.CHANGES,
				List.of(new TaskActivityChange("clarificationAddressee", unavailableAgentId.toString(),
					targetAgentId != null ? targetAgentId.toString() : (targetUserId != null ? targetUserId.toString() : "OWNER"),
					"Unavailable agent", targetLabel)),
				"Escalated clarification to " + targetLabel + ": " + truncate(reason, 200),
				Map.of("clarificationId", clarId.toString(), "escalatedFromAgentId", unavailableAgentId.toString()));

			TaskClarification updated = find(companyId, clarId, false).orElseThrow();
			escalated.add(new EscalatedClarification(updated, targetType, targetUserId, targetAgentId, targetLabel));
		}
		return List.copyOf(escalated);
	}

	@Override
	public List<UUID> findUnavailableAgentsWithPendingClarifications(int limit) {
		return db.fetch("""
			select distinct tc.addressee_agent_id
			  from shiftwork_work.task_clarifications tc
			  join shiftwork_agent.agents a on a.id = tc.addressee_agent_id and a.company_id = tc.company_id
			 where tc.status = 'PENDING' and tc.addressee_type = 'AGENT'
			   and a.status in ('PAUSED', 'ARCHIVED')
			 limit ?
			""", limit).map(r -> r.get(0, UUID.class));
	}

	@Override
	public int countPendingForTask(UUID companyId, UUID taskId) {
		return db.fetchOne("""
			select count(*) from shiftwork_work.task_clarifications
			 where company_id = ? and task_id = ? and status = 'PENDING'
			""", companyId, taskId).get(0, int.class);
	}

	private UUID findNearestActiveManager(UUID companyId, UUID agentId) {
		Set<UUID> visited = new HashSet<>();
		visited.add(agentId);
		UUID cursor = agentId;
		for (int depth = 0; depth < 32; depth++) {
			var rowOpt = db.fetchOptional("""
				select m.id, m.status
				  from shiftwork_agent.agents cur
				  join shiftwork_agent.agents m on m.id = cur.reports_to_agent_id and m.company_id = cur.company_id
				 where cur.company_id = ? and cur.id = ?
				""", companyId, cursor);
			if (rowOpt.isEmpty()) return null;
			UUID managerId = rowOpt.get().get(0, UUID.class);
			AgentStatus status = rowOpt.get().get(1, AgentStatus.class);
			if (!visited.add(managerId)) return null;
			if (status == AgentStatus.ACTIVE) return managerId;
			cursor = managerId;
		}
		return null;
	}

	private UUID resolveOwnerUserId(UUID companyId, UUID taskId) {
		return db.fetchOptional("""
			select coalesce(
			    (select responsible_user_id from shiftwork_work.tasks where company_id = ? and id = ?),
			    (select user_id from shiftwork_company.company_memberships where company_id = ? and role = 'OWNER' order by user_id limit 1)
			)
			""", companyId, taskId, companyId).map(r -> r.get(0, UUID.class)).orElse(null);
	}

	private TaskClarification mapClarification(Record r) {
		JSONB qJson = r.get("question_payload", JSONB.class);
		ClarificationQuestion question = qJson == null || qJson.data() == null
			? new ClarificationQuestion("", List.of(), true)
			: json.readValue(qJson.data(), ClarificationQuestion.class);
		JSONB aJson = r.get("answer_payload", JSONB.class);
		ClarificationAnswer answer = aJson == null || aJson.data() == null
			? null
			: json.readValue(aJson.data(), ClarificationAnswer.class);
		String addresseeUserName = firstNonBlank(
			r.get("addressee_user_display_name", String.class),
			r.get("addressee_user_email", String.class));
		return new TaskClarification(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("chat_message_id", UUID.class),
			r.get("requested_by_type", TaskActorType.class),
			r.get("requested_by_user_id", UUID.class),
			r.get("requested_by_agent_id", UUID.class),
			r.get("requested_by_run_id", UUID.class),
			r.get("requested_by_label", String.class),
			r.get("addressee_type", TaskClarificationAddresseeType.class),
			r.get("addressee_user_id", UUID.class),
			addresseeUserName,
			r.get("addressee_agent_id", UUID.class),
			r.get("addressee_agent_name", String.class),
			r.get("resolver_policy", TaskClarificationResolverPolicy.class),
			question,
			r.get("status", TaskClarificationStatus.class),
			answer,
			r.get("resolved_by_type", TaskActorType.class),
			r.get("resolved_by_user_id", UUID.class),
			r.get("resolved_by_agent_id", UUID.class),
			r.get("resolved_by_label", String.class),
			r.get("resolved_at", Instant.class),
			r.get("escalated_at", Instant.class),
			r.get("escalated_from_agent_id", UUID.class),
			r.get("escalated_from_agent_name", String.class),
			r.get("escalation_reason", String.class),
			r.get("expires_at", Instant.class),
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class),
			r.get("latest_delivery_mode", TaskClarificationDeliveryMode.class),
			r.get("latest_delivery_run_id", UUID.class)
		);
	}

	private static TaskClarificationDelivery mapDelivery(Record r) {
		return new TaskClarificationDelivery(
			r.get("id", UUID.class),
			r.get("clarification_id", UUID.class),
			r.get("run_id", UUID.class),
			r.get("delivery_mode", TaskClarificationDeliveryMode.class),
			r.get("payload_sha256", String.class),
			r.get("delivered_at", Instant.class));
	}

	private static String firstNonBlank(String a, String b) {
		if (a != null && !a.isBlank()) return a;
		return b;
	}

	private static String truncate(String s, int max) {
		if (s == null) return "";
		String single = s.strip().replaceAll("\\s+", " ");
		return single.length() <= max ? single : single.substring(0, max - 3) + "...";
	}
}
