package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.WatchdogInterventionRepository;
import com.shiftwork.domain.Phase5HarnessModels.*;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresWatchdogInterventionRepository implements WatchdogInterventionRepository {

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

	private final DSLContext db;
	private final JsonMapper json;

	PostgresWatchdogInterventionRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public WatchdogIntervention recordIntervention(
		UUID companyId,
		UUID runId,
		WatchdogTriggerKind triggerKind,
		WatchdogAction actionTaken,
		Map<String, Object> details,
		UUID checkpointId
	) {
		UUID id = UUID.randomUUID();
		String detailsJson = json.writeValueAsString(details == null ? Map.of() : details);
		Record row = db.fetchOne("""
			insert into shiftwork_work.watchdog_interventions (
			  id, company_id, run_id, trigger_kind, action_taken, details_json, checkpoint_id
			) values (?, ?, ?, ?, ?, cast(? as jsonb), ?)
			returning *
			""", id, companyId, runId, triggerKind.name(), actionTaken.name(), detailsJson, checkpointId);
		return toIntervention(row);
	}

	@Override
	public List<WatchdogIntervention> listByRun(UUID runId) {
		return db.fetch("""
			select * from shiftwork_work.watchdog_interventions
			where run_id = ?
			order by created_at desc
			""", runId).map(this::toIntervention);
	}

	@Override
	public List<WatchdogIntervention> listByCompany(UUID companyId, int limit) {
		return db.fetch("""
			select * from shiftwork_work.watchdog_interventions
			where company_id = ?
			order by created_at desc
			limit ?
			""", companyId, Math.max(1, limit)).map(this::toIntervention);
	}

	@Override
	public int countByRunAndAction(UUID runId, WatchdogAction action) {
		Record row = db.fetchOne("""
			select count(*)::int from shiftwork_work.watchdog_interventions
			where run_id = ? and action_taken = ?
			""", runId, action.name());
		Integer count = row == null ? null : row.get(0, Integer.class);
		return count == null ? 0 : count;
	}

	@Override
	public List<ActiveRunWatchdogSnapshot> listActiveRunsForWatchdog() {
		return db.fetch("""
			select r.id as run_id,
			       r.company_id,
			       r.agent_id,
			       r.task_id,
			       coalesce(t.title, '') as task_title,
			       r.execution_target,
			       coalesce(r.fallback_engine_id, a.fallback_engine_id) as fallback_engine_id,
			       r.mid_run_tokens_used,
			       r.started_at
			from shiftwork_work.task_runs r
			left join shiftwork_work.tasks t on t.id = r.task_id
			left join shiftwork_agent.agents a on a.id = r.agent_id
			where r.status = 'RUNNING'
			order by r.started_at asc nulls last
			""")
			.map(r -> new ActiveRunWatchdogSnapshot(
				r.get("run_id", UUID.class),
				r.get("company_id", UUID.class),
				r.get("agent_id", UUID.class),
				r.get("task_id", UUID.class),
				r.get("task_title", String.class),
				r.get("execution_target", String.class),
				r.get("fallback_engine_id", String.class),
				r.get("mid_run_tokens_used", Long.class),
				toInstant(r.get("started_at", OffsetDateTime.class))
			));
	}

	@Override
	public List<String> listRecentToolErrorsForRun(UUID runId, int limit) {
		return db.fetch("""
			select coalesce(payload::text, '') as msg
			from shiftwork_work.run_events
			where run_id = ?
			  and (event_type in ('error', 'tool_error') or lower(coalesce(payload::text, '')) like '%error%' or lower(coalesce(payload::text, '')) like '%failed%')
			order by sequence desc
			limit ?
			""", runId, Math.max(1, limit))
			.getValues(0, String.class);
	}

	@Override
	public long sumRecentCostCentsForRun(UUID runId) {
		Record row = db.fetchOne("""
			select coalesce(sum(cost_cents), 0)::bigint
			from shiftwork_work.run_checkpoints
			where run_id = ?
			""", runId);
		Long cents = row == null ? null : row.get(0, Long.class);
		return cents == null ? 0L : cents;
	}

	private WatchdogIntervention toIntervention(Record r) {
		return new WatchdogIntervention(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("run_id", UUID.class),
			WatchdogTriggerKind.valueOf(r.get("trigger_kind", String.class)),
			WatchdogAction.valueOf(r.get("action_taken", String.class)),
			readMap(r.get("details_json")),
			r.get("checkpoint_id", UUID.class),
			toInstant(r.get("created_at", OffsetDateTime.class))
		);
	}

	private Map<String, Object> readMap(Object raw) {
		if (raw == null) return Map.of();
		String text = raw instanceof JSONB j ? j.data() : raw.toString();
		if (text == null || text.isBlank()) return Map.of();
		try {
			return json.readValue(text, MAP_TYPE);
		} catch (Exception ignored) {
			return Map.of();
		}
	}

	private static Instant toInstant(OffsetDateTime odt) {
		return odt == null ? null : odt.toInstant();
	}
}
