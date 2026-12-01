package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.TaskWakeupRepository;
import com.shiftwork.domain.RunStatus;
import com.shiftwork.domain.RunTrigger;
import com.shiftwork.domain.TaskPhase2Models.TaskWakeupRequest;
import com.shiftwork.domain.TaskWakeupReason;
import com.shiftwork.domain.TaskWakeupStatus;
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
class PostgresTaskWakeupRepository implements TaskWakeupRepository {

	private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
	private static final String SELECT = """
		select w.*, a.name as agent_name
		  from shiftwork_work.task_wakeup_requests w
		  join shiftwork_agent.agents a on a.id = w.agent_id and a.company_id = w.company_id
		""";

	private final DSLContext db;
	private final JsonMapper json;

	PostgresTaskWakeupRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public WakeState getWakeState(UUID companyId, UUID taskId, UUID agentId) {
		return db.fetchOptional("""
			select no_progress_streak, throttled_until, last_progress_at, last_evaluated_run_id
			  from shiftwork_work.task_agent_wake_state
			 where company_id = ? and task_id = ? and agent_id = ?
			""", companyId, taskId, agentId).map(r -> new WakeState(
			r.get(0, int.class),
			r.get(1, Instant.class),
			r.get(2, Instant.class),
			r.get(3, UUID.class)
		)).orElseGet(WakeState::empty);
	}

	@Override
	@Transactional
	public void resetWakeState(UUID companyId, UUID taskId, UUID agentId) {
		db.execute("""
			insert into shiftwork_work.task_agent_wake_state(
			  company_id, task_id, agent_id, no_progress_streak, throttled_until, last_progress_at, updated_at)
			values (?, ?, ?, 0, null, clock_timestamp(), clock_timestamp())
			on conflict (task_id, agent_id) do update
			   set no_progress_streak = 0,
			       throttled_until = null,
			       last_progress_at = clock_timestamp(),
			       updated_at = clock_timestamp()
			""", companyId, taskId, agentId);
		db.execute("""
			update shiftwork_work.task_wakeup_requests
			   set status = 'CANCELLED',
			       suppression_reason = 'RESET_BY_PROGRESS_OR_HUMAN',
			       updated_at = clock_timestamp()
			 where company_id = ?
			   and task_id = ?
			   and agent_id = ?
			   and status = 'THROTTLED'
			""", companyId, taskId, agentId);
	}

	@Override
	@Transactional
	public int evaluateRunProgressAndUpdateStreak(UUID companyId, UUID taskId, UUID agentId, UUID runId, RunStatus terminalStatus) {
		var existing = getWakeState(companyId, taskId, agentId);
		if (runId != null && runId.equals(existing.lastEvaluatedRunId())) {
			return existing.noProgressStreak();
		}
		var runRowOpt = db.fetchOptional("""
			select created_at, trigger_kind, base_commit_sha, workspace_head_sha, output_text
			  from shiftwork_work.task_runs
			 where company_id = ? and id = ?
			""", companyId, runId);
		if (runRowOpt.isEmpty()) return existing.noProgressStreak();
		Record runRow = runRowOpt.get();
		Instant runCreatedAt = runRow.get("created_at", Instant.class);
		RunTrigger trigger = runRow.get("trigger_kind", RunTrigger.class);
		String baseSha = runRow.get("base_commit_sha", String.class);
		String headSha = runRow.get("workspace_head_sha", String.class);
		String outputText = runRow.get("output_text", String.class);

		boolean hasActivityChange = Boolean.TRUE.equals(db.fetchOptional("""
			select exists(
			  select 1 from shiftwork_work.task_activity ta
			   where ta.company_id = ? and ta.task_id = ?
			     and ta.category = 'CHANGES'
			     and ta.action_code not in ('task.mentioned')
			     and ta.created_at >= cast(? as timestamptz)
			     and (ta.run_id = ? or ta.actor_agent_id = ?)
			)
			""", companyId, taskId, runCreatedAt, runId, agentId).map(r -> r.get(0, Boolean.class)).orElse(false));

		boolean hasDocChange = Boolean.TRUE.equals(db.fetchOptional("""
			select exists(
			  select 1 from shiftwork_work.company_documents d
			   where d.company_id = ? and d.source_run_id = ?
			)
			""", companyId, runId).map(r -> r.get(0, Boolean.class)).orElse(false));

		boolean hasClarification = Boolean.TRUE.equals(db.fetchOptional("""
			select exists(
			  select 1 from shiftwork_work.task_clarifications tc
			   where tc.company_id = ? and tc.task_id = ? and tc.requested_by_run_id = ?
			)
			""", companyId, taskId, runId).map(r -> r.get(0, Boolean.class)).orElse(false));

		boolean hasWorkspaceCommit = headSha != null && !headSha.isBlank() && !Objects.equals(headSha, baseSha);

		boolean hasDirectTaskDeliverable = terminalStatus == RunStatus.SUCCEEDED
			&& (trigger == RunTrigger.ON_DEMAND || trigger == RunTrigger.SCHEDULED
				|| trigger == RunTrigger.HANDOFF || trigger == RunTrigger.CLARIFICATION_ANSWERED)
			&& outputText != null && !outputText.isBlank();

		boolean progressed = hasActivityChange || hasDocChange || hasClarification
			|| hasWorkspaceCommit || hasDirectTaskDeliverable;

		if (progressed) {
			db.execute("""
				insert into shiftwork_work.task_agent_wake_state(
				  company_id, task_id, agent_id, no_progress_streak, throttled_until, last_progress_at, last_evaluated_run_id, updated_at)
				values (?, ?, ?, 0, null, clock_timestamp(), ?, clock_timestamp())
				on conflict (task_id, agent_id) do update
				   set no_progress_streak = 0,
				       throttled_until = null,
				       last_progress_at = clock_timestamp(),
				       last_evaluated_run_id = excluded.last_evaluated_run_id,
				       updated_at = clock_timestamp()
				""", companyId, taskId, agentId, runId);
			return 0;
		} else {
			return db.fetchSingle("""
				insert into shiftwork_work.task_agent_wake_state(
				  company_id, task_id, agent_id, no_progress_streak, last_evaluated_run_id, updated_at)
				values (?, ?, ?, 1, ?, clock_timestamp())
				on conflict (task_id, agent_id) do update
				   set no_progress_streak = task_agent_wake_state.no_progress_streak + 1,
				       last_evaluated_run_id = excluded.last_evaluated_run_id,
				       updated_at = clock_timestamp()
				returning no_progress_streak
				""", companyId, taskId, agentId, runId).get(0, int.class);
		}
	}

	@Override
	public Optional<TaskWakeupRequest> findById(UUID companyId, UUID wakeupId) {
		if (companyId == null || wakeupId == null) return Optional.empty();
		return db.fetchOptional(SELECT + " where w.company_id = ? and w.id = ?", companyId, wakeupId).map(this::mapRow);
	}

	@Override
	public Optional<TaskWakeupRequest> findByIdempotencyKey(UUID companyId, String idempotencyKey) {
		if (idempotencyKey == null || idempotencyKey.isBlank()) return Optional.empty();
		Optional<TaskWakeupRequest> tracked = db.fetchOptional(SELECT + """
			 where w.company_id = ?
			   and (
			     (w.idempotency_key = ? and w.status in ('PENDING', 'DISPATCHED', 'THROTTLED', 'COALESCED'))
			     or exists (
			       select 1 from shiftwork_work.task_wakeup_idempotency_keys ik
			        where ik.company_id = w.company_id
			          and ik.wakeup_id = w.id
			          and ik.idempotency_key = ?
			     )
			   )
			 order by w.created_at desc
			 limit 1
			""", companyId, idempotencyKey, idempotencyKey).map(this::mapRow);
		return tracked;
	}

	@Override
	public Optional<TaskWakeupRequest> findPending(UUID companyId, UUID taskId, UUID agentId) {
		return db.fetchOptional(SELECT + """
			 where w.company_id = ? and w.task_id = ? and w.agent_id = ? and w.status = 'PENDING'
			 limit 1
			""", companyId, taskId, agentId).map(this::mapRow);
	}

	@Override
	public Optional<TaskWakeupRequest> latestForTask(UUID companyId, UUID taskId, UUID agentId) {
		return db.fetchOptional(SELECT + """
			 where w.company_id = ? and w.task_id = ?
			   and (cast(? as uuid) is null or w.agent_id = ?)
			 order by case when w.status = 'PENDING' then 0 when w.status = 'THROTTLED' then 1 else 2 end,
			          w.updated_at desc, w.id desc
			 limit 1
			""", companyId, taskId, agentId, agentId).map(this::mapRow);
	}

	@Override
	@Transactional
	public EnqueueResult enqueueOrCoalescePending(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, UUID traceId, UUID parentRunId,
		int hopDepth, String clarificationPayloadSha256, int streak, String note, Instant eligibleAt) {
		return enqueueOrCoalesceByStatus(companyId, taskId, agentId, TaskWakeupStatus.PENDING, reason,
			idempotencyKey, sourceMessageId, sourceClarificationId, traceId, parentRunId, hopDepth,
			clarificationPayloadSha256, streak, null, note, eligibleAt);
	}

	@Override
	@Transactional
	public EnqueueResult enqueueOrCoalesceThrottled(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, UUID traceId, UUID parentRunId,
		int hopDepth, String clarificationPayloadSha256, int streak, String suppressionReason, String note, Instant eligibleAt) {
		return enqueueOrCoalesceByStatus(companyId, taskId, agentId, TaskWakeupStatus.THROTTLED, reason,
			idempotencyKey, sourceMessageId, sourceClarificationId, traceId, parentRunId, hopDepth,
			clarificationPayloadSha256, streak, suppressionReason, note, eligibleAt);
	}

	private EnqueueResult enqueueOrCoalesceByStatus(UUID companyId, UUID taskId, UUID agentId, TaskWakeupStatus targetStatus,
		TaskWakeupReason reason, String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId,
		UUID traceId, UUID parentRunId, int hopDepth, String clarificationPayloadSha256,
		int streak, String suppressionReason, String note, Instant eligibleAt) {
		String cleanKey = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.strip();
		if (cleanKey != null) {
			var byKey = findByIdempotencyKey(companyId, cleanKey);
			if (byKey.isPresent()) {
				return new EnqueueResult(byKey.get(), false, true);
			}
		}
		var existingOpt = findForUpdateByStatus(companyId, taskId, agentId, targetStatus);
		if (existingOpt.isPresent()) {
			TaskWakeupRequest coalesced = coalesceInto(
				existingOpt.get(), companyId, reason, sourceClarificationId, traceId, parentRunId,
				hopDepth, clarificationPayloadSha256, streak, suppressionReason, note, eligibleAt, cleanKey);
			return new EnqueueResult(coalesced, true, false);
		}
		UUID id = UUID.randomUUID();
		List<String> notes = (note == null || note.isBlank()) ? List.of() : List.of(note.strip());
		String storedKey = targetStatus == TaskWakeupStatus.THROTTLED ? null : cleanKey;
		try {
			db.execute("""
				insert into shiftwork_work.task_wakeup_requests(
				  id, company_id, task_id, agent_id, wake_reason, idempotency_key,
				  source_message_id, source_clarification_id, trace_id, parent_run_id, hop_depth,
				  clarification_payload_sha256, status, coalesced_count, no_progress_streak,
				  suppression_reason, context_notes, eligible_at, created_at, updated_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, cast(? as jsonb), cast(? as timestamptz), clock_timestamp(), clock_timestamp())
				""",
				id, companyId, taskId, agentId, reason.name(), storedKey,
				sourceMessageId, sourceClarificationId, traceId, parentRunId, Math.max(0, hopDepth),
				clarificationPayloadSha256, targetStatus.name(), Math.max(0, streak), suppressionReason,
				json.writeValueAsString(notes), eligibleAt != null ? eligibleAt : Instant.now());
			recordIdempotencyKey(companyId, cleanKey, id);
			return new EnqueueResult(findById(id).orElseThrow(), false, false);
		} catch (DataIntegrityViolationException ex) {
			if (cleanKey != null) {
				var byKey = findByIdempotencyKey(companyId, cleanKey);
				if (byKey.isPresent()) {
					return new EnqueueResult(byKey.get(), false, true);
				}
			}
			var existing = findForUpdateByStatus(companyId, taskId, agentId, targetStatus);
			if (existing.isPresent()) {
				TaskWakeupRequest coalesced = coalesceInto(
					existing.get(), companyId, reason, sourceClarificationId, traceId, parentRunId,
					hopDepth, clarificationPayloadSha256, streak, suppressionReason, note, eligibleAt, cleanKey);
				return new EnqueueResult(coalesced, true, false);
			}
			throw ex;
		}
	}

	@Override
	@Transactional
	public TaskWakeupRequest recordOutcome(UUID companyId, UUID taskId, UUID agentId, TaskWakeupReason reason,
		String idempotencyKey, UUID sourceMessageId, UUID sourceClarificationId, UUID traceId, UUID parentRunId,
		int hopDepth, String clarificationPayloadSha256, TaskWakeupStatus status, int noProgressStreak,
		String suppressionReason, UUID runId, String note, Instant eligibleAt) {
		UUID id = UUID.randomUUID();
		String cleanKey = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.strip();
		List<String> notes = (note == null || note.isBlank()) ? List.of() : List.of(note.strip());
		db.execute("""
			insert into shiftwork_work.task_wakeup_requests(
			  id, company_id, task_id, agent_id, wake_reason, idempotency_key,
			  source_message_id, source_clarification_id, trace_id, parent_run_id, hop_depth,
			  clarification_payload_sha256, status, coalesced_count, no_progress_streak,
			  suppression_reason, run_id, context_notes, eligible_at,
			  dispatched_at, created_at, updated_at)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, cast(? as jsonb), cast(? as timestamptz),
			        case when ? = 'DISPATCHED' then clock_timestamp() else null end,
			        clock_timestamp(), clock_timestamp())
			""",
			id, companyId, taskId, agentId, reason.name(), cleanKey,
			sourceMessageId, sourceClarificationId, traceId, parentRunId, Math.max(0, hopDepth),
			clarificationPayloadSha256, status.name(), Math.max(0, noProgressStreak),
			suppressionReason, runId, json.writeValueAsString(notes),
			eligibleAt != null ? eligibleAt : Instant.now(), status.name());
		recordIdempotencyKey(companyId, cleanKey, id);
		return findById(id).orElseThrow();
	}

	@Override
	@Transactional
	public void markDispatched(UUID wakeupId, UUID runId) {
		db.execute("""
			update shiftwork_work.task_wakeup_requests
			   set status = 'DISPATCHED',
			       run_id = ?,
			       dispatched_at = clock_timestamp(),
			       updated_at = clock_timestamp()
			 where id = ?
			""", runId, wakeupId);
	}

	@Override
	@Transactional
	public void markCancelled(UUID wakeupId, String reason) {
		db.execute("""
			update shiftwork_work.task_wakeup_requests
			   set status = 'CANCELLED',
			       suppression_reason = coalesce(?, suppression_reason),
			       updated_at = clock_timestamp()
			 where id = ?
			""", reason, wakeupId);
	}

	@Override
	@Transactional
	public boolean deferRetry(UUID wakeupId, Instant nextEligibleAt, String reason, int maxRetries) {
		int updated = db.execute("""
			update shiftwork_work.task_wakeup_requests
			   set retry_count = retry_count + 1,
			       status = case when retry_count + 1 >= ? then 'CANCELLED' else status end,
			       suppression_reason = coalesce(?, suppression_reason),
			       eligible_at = case when retry_count + 1 >= ? then eligible_at else cast(? as timestamptz) end,
			       updated_at = clock_timestamp()
			 where id = ?
			""", Math.max(1, maxRetries), reason, Math.max(1, maxRetries), nextEligibleAt, wakeupId);
		return updated == 1;
	}

	@Override
	@Transactional
	public void updateThrottleWindow(UUID companyId, UUID taskId, UUID agentId, Instant throttledUntil, int streak) {
		db.execute("""
			insert into shiftwork_work.task_agent_wake_state(
			  company_id, task_id, agent_id, no_progress_streak, throttled_until, updated_at)
			values (?, ?, ?, ?, cast(? as timestamptz), clock_timestamp())
			on conflict (task_id, agent_id) do update
			   set no_progress_streak = excluded.no_progress_streak,
			       throttled_until = excluded.throttled_until,
			       updated_at = clock_timestamp()
			""", companyId, taskId, agentId, streak, throttledUntil);
	}

	@Override
	public List<TaskWakeupRequest> dueWakeups(int limit) {
		return db.fetch(SELECT + """
			 where w.status in ('PENDING', 'THROTTLED')
			   and w.eligible_at <= clock_timestamp()
			 order by w.eligible_at asc, w.created_at asc
			 limit ?
			""", limit).map(this::mapRow);
	}

	@Override
	public List<UUID> findTraceAncestorAgents(UUID companyId, UUID traceId, UUID parentRunId) {
		if (traceId == null && parentRunId == null) return List.of();
		if (parentRunId == null) {
			return db.fetch("""
				select distinct agent_id
				  from shiftwork_work.task_runs
				 where company_id = ? and trace_id = ?
				   and status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL')
				""", companyId, traceId).map(r -> r.get(0, UUID.class));
		}
		return db.fetch("""
			with recursive chain as (
			    select id, parent_run_id, agent_id
			      from shiftwork_work.task_runs
			     where company_id = ? and id = ?
			    union all
			    select p.id, p.parent_run_id, p.agent_id
			      from shiftwork_work.task_runs p
			      join chain c on p.id = c.parent_run_id
			     where p.company_id = ?
			)
			select distinct agent_id from chain
			""", companyId, parentRunId, companyId).map(r -> r.get(0, UUID.class));
	}

	private Optional<TaskWakeupRequest> findById(UUID id) {
		return db.fetchOptional(SELECT + " where w.id = ?", id).map(this::mapRow);
	}

	private Optional<TaskWakeupRequest> findForUpdateByStatus(UUID companyId, UUID taskId, UUID agentId, TaskWakeupStatus status) {
		return db.fetchOptional(SELECT + """
			 where w.company_id = ? and w.task_id = ? and w.agent_id = ? and w.status = ?
			 for update of w
			""", companyId, taskId, agentId, status.name()).map(this::mapRow);
	}

	private TaskWakeupRequest coalesceInto(TaskWakeupRequest existing, UUID companyId, TaskWakeupReason reason,
		UUID sourceClarificationId, UUID traceId, UUID parentRunId, int hopDepth, String clarificationPayloadSha256,
		int streak, String suppressionReason, String note, Instant eligibleAt, String cleanKey) {
		List<String> updatedNotes = new ArrayList<>(existing.contextNotes());
		if (note != null && !note.isBlank() && updatedNotes.size() < 20) {
			updatedNotes.add(note.strip());
		}
		TaskWakeupReason effectiveReason = reason == TaskWakeupReason.CLARIFICATION_ANSWERED
			? TaskWakeupReason.CLARIFICATION_ANSWERED : existing.wakeReason();
		UUID nextClarId = sourceClarificationId != null ? sourceClarificationId : existing.sourceClarificationId();
		String nextSha = clarificationPayloadSha256 != null ? clarificationPayloadSha256 : existing.clarificationPayloadSha256();
		UUID nextTraceId = existing.traceId() != null ? existing.traceId() : traceId;
		UUID nextParentRunId = existing.parentRunId() != null ? existing.parentRunId() : parentRunId;
		int nextHopDepth = Math.max(existing.hopDepth(), Math.max(0, hopDepth));
		int nextStreak = Math.max(existing.noProgressStreak(), Math.max(0, streak));
		String nextSuppression = suppressionReason != null ? suppressionReason : existing.suppressionReason();
		Instant nextEligibleAt = existing.status() == TaskWakeupStatus.THROTTLED && eligibleAt != null
			? eligibleAt : existing.eligibleAt();
		db.execute("""
			update shiftwork_work.task_wakeup_requests
			   set wake_reason = ?,
			       coalesced_count = coalesced_count + 1,
			       no_progress_streak = ?,
			       suppression_reason = ?,
			       source_clarification_id = ?,
			       clarification_payload_sha256 = ?,
			       trace_id = ?,
			       parent_run_id = ?,
			       hop_depth = ?,
			       context_notes = cast(? as jsonb),
			       eligible_at = cast(? as timestamptz),
			       updated_at = clock_timestamp()
			 where id = ?
			""", effectiveReason.name(), nextStreak, nextSuppression, nextClarId, nextSha,
			nextTraceId, nextParentRunId, nextHopDepth,
			json.writeValueAsString(updatedNotes), nextEligibleAt, existing.id());
		recordIdempotencyKey(companyId, cleanKey, existing.id());
		return findById(existing.id()).orElseThrow();
	}

	private void recordIdempotencyKey(UUID companyId, String cleanKey, UUID wakeupId) {
		if (cleanKey == null || cleanKey.isBlank()) return;
		db.execute("""
			insert into shiftwork_work.task_wakeup_idempotency_keys(company_id, idempotency_key, wakeup_id)
			values (?, ?, ?)
			on conflict (company_id, idempotency_key) do nothing
			""", companyId, cleanKey, wakeupId);
	}

	private TaskWakeupRequest mapRow(Record r) {
		JSONB notesJson = r.get("context_notes", JSONB.class);
		List<String> notes = notesJson == null || notesJson.data() == null
			? List.of() : json.readValue(notesJson.data(), STRING_LIST);
		return new TaskWakeupRequest(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("task_id", UUID.class),
			r.get("agent_id", UUID.class),
			r.get("agent_name", String.class),
			r.get("wake_reason", TaskWakeupReason.class),
			r.get("idempotency_key", String.class),
			r.get("source_message_id", UUID.class),
			r.get("source_clarification_id", UUID.class),
			r.get("status", TaskWakeupStatus.class),
			r.get("coalesced_count", int.class),
			r.get("no_progress_streak", int.class),
			r.get("suppression_reason", String.class),
			r.get("run_id", UUID.class),
			notes,
			r.get("eligible_at", Instant.class),
			r.get("dispatched_at", Instant.class),
			r.get("created_at", Instant.class),
			r.get("updated_at", Instant.class),
			r.get("trace_id", UUID.class),
			r.get("parent_run_id", UUID.class),
			r.get("hop_depth", int.class),
			r.get("clarification_payload_sha256", String.class)
		);
	}
}
