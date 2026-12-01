package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresTaskRunRepository implements TaskRunRepository {
	private static final String SELECT = """
		select r.*, t.task_key, a.name as agent_name, c.label as connection_label,
		       coalesce(u.display_name, u.email) as credential_label, runner.name as runner_name
		  from shiftwork_work.task_runs r
		  join shiftwork_agent.agents a on a.id = r.agent_id and a.company_id = r.company_id
		  left join shiftwork_work.tasks t on t.id = r.task_id
		  left join shiftwork_runtime.ai_connections c on c.id = r.connection_id
		  left join shiftwork_auth.users u on u.id = c.owner_user_id
		  left join shiftwork_runtime.local_runners runner on runner.id = r.runner_id
		 where r.company_id = ?
		""";

	private final DSLContext db;
	private final JsonMapper json;

	PostgresTaskRunRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public List<DispatchCandidate> pendingDispatches(int limit) {
		return db.fetch("""
			select r.company_id, r.id, r.task_id, r.agent_id
			  from shiftwork_work.task_runs r join shiftwork_agent.agents a on a.id = r.agent_id
			 where r.status = 'QUEUED_NO_CONNECTION' and r.packet_payload is not null
			   and a.status = 'ACTIVE'
			   and (r.task_id is null or exists (
			       select 1 from shiftwork_work.tasks t where t.id = r.task_id and t.active_run_id = r.id
			         and t.status not in ('DONE', 'CANCELLED')))
			   and (r.dispatch_checked_at is null or r.dispatch_checked_at <= now() - interval '4 seconds')
			 order by r.dispatch_checked_at nulls first, r.created_at, r.id limit ?
			""", limit).map(row -> new DispatchCandidate(row.get(0, UUID.class), row.get(1, UUID.class),
			row.get(2, UUID.class), row.get(3, UUID.class)));
	}

	@Override
	public Optional<PendingDispatch> lockPendingDispatch(UUID run) {
		return db.fetchOptional("""
			update shiftwork_work.task_runs set dispatch_checked_at = clock_timestamp()
			 where id = ? and status = 'QUEUED_NO_CONNECTION' and packet_payload is not null
			   and (dispatch_checked_at is null or dispatch_checked_at <= now() - interval '4 seconds')
			 returning target_user_id, requested_connection_id, packet_payload
			""", run).map(row -> new PendingDispatch(row.get(0, UUID.class), row.get(1, UUID.class),
			json.readValue(row.get(2, JSONB.class).data(), RunnerProtocol.RunPayload.class)));
	}

	@Override
	public void activateDispatch(UUID run, UUID connection, UUID runner, RunStatus status, BillingModel billingModel,
		RunnerProtocol.RunPayload payload) {
		db.execute("""
			update shiftwork_work.task_runs set status = ?, provider = ?, auth_kind = ?,
			       billing_model = ?, failure_kind = null, connection_id = ?, runner_id = ?,
			       packet_payload = cast(? as jsonb)
			 where id = ? and status = 'QUEUED_NO_CONNECTION'
			""", status.name(), payload.provider().name(), payload.authKind().name(), billingModel.name(),
			connection, runner, json.writeValueAsString(payload), run);
	}

	private static final String WITHIN_WORKING_HOURS_SQL = """
		(s.shift_start_local is null or s.shift_end_local is null or s.shift_start_local = s.shift_end_local or (
		  case when s.shift_start_local < s.shift_end_local then
		    (clock_timestamp() at time zone coalesce(nullif(s.timezone, ''), 'UTC'))::time >= cast(s.shift_start_local as time)
		    and (clock_timestamp() at time zone coalesce(nullif(s.timezone, ''), 'UTC'))::time < cast(s.shift_end_local as time)
		  else
		    (clock_timestamp() at time zone coalesce(nullif(s.timezone, ''), 'UTC'))::time >= cast(s.shift_start_local as time)
		    or (clock_timestamp() at time zone coalesce(nullif(s.timezone, ''), 'UTC'))::time < cast(s.shift_end_local as time)
		  end
		))
		""";

	@Override
	public List<ScheduledTask> dueTasks(int limit) {
		return db.fetch("""
			select candidate.company_id, candidate.id
			  from shiftwork_agent.agent_schedules s
			  join shiftwork_agent.agents a on a.id = s.agent_id and a.status = 'ACTIVE'
			  join shiftwork_company.companies comp on comp.id = a.company_id and comp.emergency_paused_at is null
			  cross join lateral (
			    select t.company_id, t.id, t.due_at
			      from shiftwork_work.tasks t
			     where t.company_id = a.company_id and t.assigned_agent_id = a.id
			       and t.due_at <= now() and t.active_run_id is null and t.status in ('TODO', 'IN_PROGRESS')
			       and not exists (select 1 from shiftwork_work.task_runs r
			            where r.task_id = t.id and r.trigger_kind = 'SCHEDULED' and r.scheduled_for = t.due_at)
			     order by t.due_at, t.id limit 1
			  ) candidate
			 where s.enabled and s.next_run_at <= now()
			   and """ + WITHIN_WORKING_HOURS_SQL + """
			   and (select count(*) from shiftwork_work.task_runs r
			          where r.agent_id = a.id and r.status in
			            ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'RUNNING', 'AWAITING_APPROVAL'))
			       < s.max_concurrent_runs
			 order by s.next_run_at, candidate.due_at, candidate.id limit ?
			""", limit).map(row -> new ScheduledTask(row.get(0, UUID.class), row.get(1, UUID.class)));
	}

	@Override
	public Optional<Schedule> lockDueSchedule(UUID company, UUID agent, UUID task, Instant dueAt) {
		return db.fetchOptional("""
			select s.interval_sec, s.cooldown_sec, s.max_concurrent_runs
			  from shiftwork_agent.agent_schedules s
			  join shiftwork_agent.agents a on a.id = s.agent_id
			  join shiftwork_company.companies comp on comp.id = a.company_id and comp.emergency_paused_at is null
			 where a.id = ? and a.company_id = ? and a.status = 'ACTIVE' and s.enabled and s.next_run_at <= now()
			   and """ + WITHIN_WORKING_HOURS_SQL + """
			   and cast(? as timestamptz) <= now()
			   and not exists (select 1 from shiftwork_work.task_runs r
			        where r.task_id = ? and r.trigger_kind = 'SCHEDULED' and r.scheduled_for = cast(? as timestamptz))
			   and (select count(*) from shiftwork_work.task_runs r
			          where r.agent_id = a.id and r.status in
			            ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'RUNNING', 'AWAITING_APPROVAL'))
			       < s.max_concurrent_runs
			 for update of s
			""", agent, company, dueAt, task, dueAt).map(row ->
			new Schedule(row.get(0, int.class), row.get(1, int.class), row.get(2, int.class)));
	}

	@Override
	public void advanceSchedule(UUID agent, Schedule schedule) {
		db.execute("""
			update shiftwork_agent.agent_schedules set last_dispatched_at = now(),
			       next_run_at = now() + cast(? as integer) * interval '1 second', updated_at = now()
			 where agent_id = ?
			""", Math.max(schedule.intervalSec(), schedule.cooldownSec()), agent);
	}

	@Override
	public Optional<TaskInput> lockTask(UUID company, UUID task) {
		return db.fetchOptional("""
			select t.assigned_agent_id, t.override_connection_id, t.active_run_id, t.task_key, t.title, t.description, t.goal_snapshot, t.due_at, t.status
			  from shiftwork_work.tasks t
			 where t.company_id = ? and t.id = ? for update of t
			""", company, task).map(r -> new TaskInput(task, r.get(0, UUID.class), r.get(1, UUID.class),
			r.get(2, UUID.class), r.get(3, String.class), r.get(4, String.class), r.get(5, String.class), r.get(6, String.class),
			r.get(7, Instant.class), r.get(8, TaskStatus.class)));
	}

	@Override
	public AgentStatus lockAgent(UUID company, UUID agent) {
		return db.fetchOptional("select status from shiftwork_agent.agents where company_id = ? and id = ? for update",
			company, agent).map(r -> r.get(0, AgentStatus.class)).orElse(null);
	}

	@Override
	public UUID companyForAgent(UUID agent) {
		return db.fetchOptional("select company_id from shiftwork_agent.agents where id = ?", agent)
			.map(r -> r.get(0, UUID.class)).orElse(null);
	}

	@Override
	public UUID companyForRun(UUID run) {
		return db.fetchOptional("select company_id from shiftwork_work.task_runs where id = ?", run)
			.map(r -> r.get(0, UUID.class)).orElse(null);
	}

	@Override
	public Optional<UUID> activeSmokeRun(UUID company, UUID agent) {
		return db.fetchOptional("""
			select id from shiftwork_work.task_runs
			 where company_id = ? and agent_id = ? and trigger_kind = 'TEST'
			   and status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL')
			""", company, agent).map(row -> row.get(0, UUID.class));
	}

	@Override
	public Optional<TaskRun> find(UUID company, UUID run) {
		return db.fetchOptional(SELECT + " and r.id = ?", company, run).map(this::row);
	}

	@Override
	public List<TaskRun> list(UUID company, UUID agent, RunStatus status, int limit, UUID cursor) {
		String filter = status == null ? null : status.name();
		return db.fetch(SELECT + """
			 and r.agent_id = ? and (cast(? as text) is null or r.status = ?)
			 and (cast(? as uuid) is null or (r.created_at, r.id) < (
			     select created_at, id from shiftwork_work.task_runs where company_id = ? and agent_id = ? and id = ?))
			 order by r.created_at desc, r.id desc limit ?
			""", company, agent, filter, filter, cursor, company, agent, cursor, limit).map(this::row);
	}

	@Override
	public List<AgentProfile.Instruction> instructions(UUID agent) {
		return db.fetch("""
			select id, file_name, is_root, content, version, updated_at from shiftwork_agent.agent_instruction_files
			 where agent_id = ? order by is_root desc, file_name
			""", agent).map(r -> new AgentProfile.Instruction(r.get(0, UUID.class), agent, r.get(1, String.class),
			r.get(2, boolean.class), r.get(3, String.class), "SHIFTWORK_CLOUD", r.get(4, int.class),
			r.get(5, Instant.class), null));
	}

	@Override
	public List<LinkedDocument> linkedDocuments(UUID company, UUID task) {
		return db.fetch("""
			select d.title, left(d.content, 8000) as excerpt, char_length(d.content) > 8000 as truncated
			  from shiftwork_work.task_documents link
			  join shiftwork_work.company_documents d on d.company_id = link.company_id and d.id = link.document_id
			 where link.company_id = ? and link.task_id = ? order by link.position
			""", company, task).map(row -> new LinkedDocument(row.get(0, String.class), row.get(1, String.class),
			row.get(2, boolean.class)));
	}

	@Override
	public Overview overview(UUID company, UUID agent) {
		return db.fetchSingle("""
			select (select count(*) from shiftwork_work.audit_events
			          where company_id = ? and agent_id = ? and created_at >= now() - interval '7 days'),
			       count(*), count(*) filter (where status in ('FAILED', 'TIMED_OUT'))
			  from shiftwork_work.task_runs
			 where company_id = ? and agent_id = ? and created_at >= now() - interval '7 days'
			""", company, agent, company, agent).map(row ->
			new Overview(row.get(0, int.class), row.get(1, int.class), row.get(2, int.class)));
	}

	@Override
	public boolean lockRunner(RunnerProtocol.Principal runner) {
		return db.fetchOptional("""
			select id from shiftwork_runtime.local_runners
			 where id = ? and owner_user_id = ? and company_id is not distinct from cast(? as uuid)
			   and revoked_at is null and expires_at > clock_timestamp()
			 for no key update
			""", runner.runnerId(), runner.ownerUserId(), runner.companyId()).isPresent();
	}

	@Override
	public List<RunnerProtocol.RunPayload> claim(UUID runnerId, int limit, List<ProviderKind> providers) {
		var claimed = new java.util.ArrayList<RunnerProtocol.RunPayload>(limit);
		for (int i = 0; i < limit; i++) {
			var next = claimOne(runnerId, providers);
			if (next.isEmpty()) break;
			claimed.add(next.get());
		}
		return List.copyOf(claimed);
	}

	private Optional<RunnerProtocol.RunPayload> claimOne(UUID runnerId, List<ProviderKind> providers) {
		String[] detected = providers == null ? null : providers.stream().map(Enum::name).toArray(String[]::new);
		return db.fetchOptional("""
			with eligible as (
			 select r.id, r.created_at
			 from shiftwork_work.task_runs r
			 join shiftwork_runtime.local_runners runner on runner.id = ?
			 join shiftwork_runtime.ai_connections c on c.id = r.connection_id
			 join shiftwork_agent.agents a on a.id = r.agent_id and a.company_id = r.company_id
			 join shiftwork_company.companies comp on comp.id = r.company_id and comp.emergency_paused_at is null
			 join shiftwork_agent.agent_schedules schedule on schedule.agent_id = a.id
			 where r.target_user_id = runner.owner_user_id
			   and (runner.company_id is null or runner.company_id = r.company_id)
			   and (r.runner_id is null or r.runner_id = runner.id)
			   and runner.status = 'ONLINE' and runner.last_heartbeat_at > clock_timestamp() - interval '45 seconds'
			   and r.status in ('QUEUED', 'AWAITING_LOCAL_RUNNER') and not r.cancel_requested
			   and r.auth_kind in ('LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_API_KEY')
			   and c.scope = 'USER_PERSONAL' and c.owner_user_id = runner.owner_user_id
			   and c.provider = r.provider and c.auth_kind = r.auth_kind
			   and (c.bound_runner_id is null or c.bound_runner_id = runner.id)
			   and c.health not in ('NEEDS_REAUTH', 'DISABLED')
			   and (c.health <> 'RATE_LIMITED' or c.rate_limit_reset_at <= clock_timestamp())
			   and a.status = 'ACTIVE' and a.responsible_user_id = runner.owner_user_id
			   and (select count(*) from shiftwork_work.task_runs active
			          where active.agent_id = a.id and active.status = 'RUNNING') < schedule.max_concurrent_runs
			   and (a.runner_id is null or a.runner_id = runner.id)
			   and runner.supported_providers @> jsonb_build_array(r.provider)
			   and runner.capabilities_json->'supportedAuthKinds' @> jsonb_build_array(r.auth_kind)
			   and (cast(? as text[]) is null or r.provider = any(cast(? as text[])))
			   and r.packet_payload is not null
			   and ((r.trigger_kind = 'TEST' and r.task_id is null)
			     or (r.trigger_kind in ('CHAT', 'HANDOFF') and r.task_id is null and r.chat_thread_id is not null)
			     or exists (
			       select 1 from shiftwork_work.tasks t
			        where t.id = r.task_id and t.company_id = r.company_id and t.active_run_id = r.id
			          and t.status not in ('DONE', 'CANCELLED')))
			 order by r.created_at, r.id
			 limit 1 for update of a, r, c skip locked
			), claimed as (
			 update shiftwork_work.task_runs r
			    set status = 'RUNNING', runner_id = ?, claimed_at = clock_timestamp(),
			        started_at = clock_timestamp(), failure_kind = null,
			        lease_expires_at = clock_timestamp() + (
			           coalesce(nullif((r.packet_payload->>'timeoutSec')::integer, 0), 300)
			           + coalesce((r.packet_payload->>'graceSec')::integer, 15) + 45
			        ) * interval '1 second'
			   from eligible e where r.id = e.id
			 returning r.id, r.created_at, r.packet_payload
			)
			select packet_payload from claimed order by created_at, id
			""", runnerId, detected, detected, runnerId)
			.map(row -> json.readValue(row.get(0, JSONB.class).data(), RunnerProtocol.RunPayload.class));
	}

	@Override
	public List<ServerRunClaim> claimServerRuns(int limit, boolean localCodex, boolean cloudSiwc, boolean serverApiKey) {
		if (!localCodex && !cloudSiwc && !serverApiKey) return List.of();
		var claimed = new java.util.ArrayList<ServerRunClaim>(limit);
		for (int i = 0; i < limit; i++) {
			var next = claimOneServerRun(localCodex, cloudSiwc, serverApiKey);
			if (next.isEmpty()) break;
			claimed.add(next.get());
		}
		return List.copyOf(claimed);
	}

	private Optional<ServerRunClaim> claimOneServerRun(boolean localCodex, boolean cloudSiwc, boolean serverApiKey) {
		return db.fetchOptional("""
			with eligible as (
			 select r.id, r.created_at
			 from shiftwork_work.task_runs r
			 join shiftwork_runtime.ai_connections c on c.id = r.connection_id
			 join shiftwork_agent.agents a on a.id = r.agent_id and a.company_id = r.company_id
			 join shiftwork_company.companies comp on comp.id = r.company_id and comp.emergency_paused_at is null
			 join shiftwork_agent.agent_schedules schedule on schedule.agent_id = a.id
			 where r.status = 'QUEUED' and not r.cancel_requested
			   and ((? and r.auth_kind in ('LOCAL_CHATGPT_SUBSCRIPTION', 'LOCAL_CLAUDE_SUBSCRIPTION', 'LOCAL_ANTIGRAVITY_SUBSCRIPTION') and r.runner_id is null and c.bound_runner_id is null)
			     or (? and r.auth_kind = 'CLOUD_SIWC_OAUTH')
			     or (? and r.auth_kind = 'SERVER_API_KEY'))
			   and ((c.scope = 'USER_PERSONAL' and c.owner_user_id = r.target_user_id)
			     or (c.scope = 'COMPANY_SHARED_ORG_API' and c.company_id = r.company_id))
			   and c.provider = r.provider and c.auth_kind = r.auth_kind
			   and c.health not in ('NEEDS_REAUTH', 'DISABLED')
			   and (c.health <> 'RATE_LIMITED' or c.rate_limit_reset_at <= clock_timestamp())
			   and a.status = 'ACTIVE' and a.responsible_user_id = r.target_user_id
			   and (select count(*) from shiftwork_work.task_runs active
			          where active.agent_id = a.id and active.status = 'RUNNING') < schedule.max_concurrent_runs
			   and r.packet_payload is not null
			   and ((r.trigger_kind = 'TEST' and r.task_id is null)
			     or (r.trigger_kind in ('CHAT', 'HANDOFF') and r.task_id is null and r.chat_thread_id is not null)
			     or exists (
			       select 1 from shiftwork_work.tasks t
			        where t.id = r.task_id and t.company_id = r.company_id and t.active_run_id = r.id
			          and t.status not in ('DONE', 'CANCELLED')))
			 order by r.created_at, r.id
			 limit 1 for update of a, r, c skip locked
			), claimed as (
			 update shiftwork_work.task_runs r
			    set status = 'RUNNING', started_at = clock_timestamp(), failure_kind = null,
			        server_claim_id = gen_random_uuid(),
			        lease_expires_at = clock_timestamp() + interval '60 seconds'
			   from eligible e where r.id = e.id
			 returning r.id, r.company_id, r.task_id, r.connection_id, r.target_user_id, r.packet_payload, r.server_claim_id
			)
			select id, company_id, task_id, connection_id, target_user_id, packet_payload, server_claim_id from claimed
			""", localCodex, cloudSiwc, serverApiKey).map(row -> new ServerRunClaim(
			row.get(0, UUID.class), row.get(1, UUID.class), row.get(2, UUID.class),
			row.get(3, UUID.class), row.get(4, UUID.class),
			json.readValue(row.get(5, JSONB.class).data(), RunnerProtocol.RunPayload.class),
			row.get(6, UUID.class)));
	}

	@Override
	public int renewServerRunLeases(java.util.Map<UUID, UUID> activeRunClaims, int leaseSeconds) {
		if (activeRunClaims == null || activeRunClaims.isEmpty()) return 0;
		int bounded = Math.max(15, Math.min(leaseSeconds, 3600));
		int renewed = 0;
		for (var entry : activeRunClaims.entrySet()) {
			if (entry.getKey() == null || entry.getValue() == null) continue;
			renewed += db.execute("""
				update shiftwork_work.task_runs
				   set lease_expires_at = clock_timestamp() + cast(? as integer) * interval '1 second'
				 where id = ? and status = 'RUNNING' and runner_id is null and server_claim_id = ?
				""", bounded, entry.getKey(), entry.getValue());
		}
		return renewed;
	}

	@Override
	public List<ReapedServerRun> reapExpiredServerRuns(int limit) {
		int batch = Math.max(1, Math.min(limit, 100));
		db.fetch("""
			select t.id
			  from shiftwork_work.tasks t
			 where t.active_run_id is not null
			   and exists (
			     select 1
			       from shiftwork_work.task_runs r
			      where r.id = t.active_run_id
			        and r.runner_id is null
			        and r.status = 'RUNNING'
			        and r.lease_expires_at <= clock_timestamp()
			   )
			 order by t.id
			 for update of t
			""");
		var reaped = db.fetch("""
			with expired as (
			  select r.id
			    from shiftwork_work.task_runs r
			   where r.runner_id is null and r.status = 'RUNNING' and r.lease_expires_at <= clock_timestamp()
			   order by r.lease_expires_at, r.id
			   limit ?
			   for update of r skip locked
			), failed as (
			  update shiftwork_work.task_runs r
			     set status = 'TIMED_OUT',
			         failure_kind = 'RETRYABLE_TRANSIENT',
			         failure_message = coalesce(nullif(r.failure_message, ''), 'Server execution lease expired'),
			         finished_at = clock_timestamp(),
			         lease_expires_at = null,
			         server_claim_id = null
			    from expired e
			   where r.id = e.id
			  returning r.id, r.company_id, r.agent_id, r.task_id, r.failure_message
			), released as (
			  update shiftwork_work.tasks t
			     set active_run_id = null, updated_at = now()
			    from failed f
			   where t.id = f.task_id and t.company_id = f.company_id and t.active_run_id = f.id
			), logged as (
			  insert into shiftwork_work.audit_events(company_id, agent_id, run_id, actor_type, action_code, entity_type, entity_id, summary)
			  select company_id, agent_id, id, 'SYSTEM', 'run.server_lease_expired', 'RUN', id, 'Server execution lease expired'
			    from failed
			)
			select id, company_id, agent_id, task_id, failure_message from failed
			""", batch);
		return reaped.map(row -> new ReapedServerRun(
			row.get(0, UUID.class), row.get(1, UUID.class), row.get(2, UUID.class),
			row.get(3, UUID.class), row.get(4, String.class)));
	}

	@Override
	public boolean isCancelRequested(UUID companyId, UUID runId) {
		return db.fetchOptional("select cancel_requested from shiftwork_work.task_runs where company_id = ? and id = ?",
			companyId, runId).map(row -> Boolean.TRUE.equals(row.get(0, Boolean.class))).orElse(true);
	}

	@Override
	public RunStatus completeServerRun(UUID runId, UUID companyId, UUID taskId, BillingModel billingModel, Result result) {
		return finishRun(runId, companyId, taskId, null, billingModel, result).orElse(result.status());
	}

	@Override
	public Optional<RunStatus> completeServerRunIfClaimed(UUID runId, UUID companyId, UUID taskId,
		UUID expectedClaimId, BillingModel billingModel, Result result) {
		return finishRun(runId, companyId, taskId, expectedClaimId, billingModel, result);
	}

	@Override
	public Optional<RunStatus> streamStatus(UUID company, UUID run) {
		return db.fetchOptional("select status from shiftwork_work.task_runs where company_id = ? and id = ?",
			company, run).map(row -> row.get(0, RunStatus.class));
	}

	@Override
	public List<StreamEvent> streamEvents(UUID company, UUID run, long after, int limit) {
		return db.fetch("""
			select e.id, e.sequence, e.event_type, e.payload
			  from shiftwork_work.run_events e join shiftwork_work.task_runs r on r.id = e.run_id
			 where r.company_id = ? and e.run_id = ? and e.id > ?
			 order by e.id limit ?
			""", company, run, after, limit).map(row -> new StreamEvent(row.get(0, long.class),
			row.get(1, int.class), row.get(2, String.class), row.get(3, JSONB.class).data()));
	}

	@Override
	public Optional<Lease> lockLease(UUID runner, UUID run) {
		var scope = db.fetchOptional("""
			select company_id, task_id from shiftwork_work.task_runs where runner_id = ? and id = ?
			""", runner, run);
		if (scope.isEmpty()) return Optional.empty();
		UUID company = scope.get().get(0, UUID.class);
		UUID task = scope.get().get(1, UUID.class);
		if (task != null) lockTask(company, task);
		return db.fetchOptional("""
			select status, cancel_requested from shiftwork_work.task_runs
			 where runner_id = ? and id = ? for update
			""", runner, run).map(row -> new Lease(company, task, row.get(0, RunStatus.class), row.get(1, boolean.class)));
	}

	@Override
	public void saveEvents(UUID run, List<Event> events) {
		for (Event event : events) {
			db.execute("""
				insert into shiftwork_work.run_events(run_id, sequence, event_type, payload, created_at)
				values (?, ?, ?, cast(? as jsonb), cast(? as timestamptz))
				on conflict (run_id, sequence) do nothing
				""", run, event.sequence(), event.eventType(), event.payloadJson(), event.occurredAt());
		}
	}

	@Override
	public RunStatus complete(UUID run, Lease lease, Result result) {
		return finishRun(run, lease.companyId(), lease.taskId(), null, null, result).orElse(result.status());
	}

	private Optional<RunStatus> finishRun(UUID run, UUID companyId, UUID taskId, UUID expectedServerClaimId,
		BillingModel billingModel, Result result) {
		if (taskId != null) {
			lockTask(companyId, taskId);
		}
		String requestedStatus = result.status().name();
		String requestedFailure = result.failureKind() == null ? null : result.failureKind().name();
		var updated = db.fetchOptional("""
			update shiftwork_work.task_runs
			   set status = case when cancel_requested and ? = 'SUCCEEDED' then 'CANCELLED' else ? end,
			       failure_kind = case when cancel_requested and ? = 'SUCCEEDED' then 'CANCELLED' else ? end,
			       summary = case
			           when cancel_requested and ? = 'SUCCEEDED' then coalesce(summary, 'Run cancelled')
			           else ?
			       end,
			       output_text = case
			           when cancel_requested and ? = 'SUCCEEDED' then null
			           else ?
			       end,
			       failure_message = case
			           when (cancel_requested and ? = 'SUCCEEDED') or ? = 'CANCELLED'
			               then coalesce(nullif(?, ''), failure_message, 'Stopped by owner.')
			           else ?
			       end,
			       input_tokens = ?, cached_input_tokens = ?, output_tokens = ?,
			       billing_model = coalesce(?, billing_model), estimated_cost_usd = null,
			       finished_at = clock_timestamp(), lease_expires_at = null, server_claim_id = null
			 where id = ? and status = 'RUNNING'
			   and (cast(? as uuid) is null or (runner_id is null and server_claim_id = cast(? as uuid)))
			 returning status, agent_id, billing_model, provider, model_id
			""",
			requestedStatus, requestedStatus,
			requestedStatus, requestedFailure,
			requestedStatus, result.summary(),
			requestedStatus, result.output(),
			requestedStatus, requestedStatus, result.message(), result.message(),
			result.inputTokens(), result.cachedInputTokens(), result.outputTokens(),
			billingModel == null ? null : billingModel.name(), run,
			expectedServerClaimId, expectedServerClaimId);
		if (updated.isEmpty()) {
			return Optional.empty();
		}
		Record updatedRow = updated.get();
		RunStatus effectiveStatus = updatedRow.get(0, RunStatus.class);
		UUID runAgentId = updatedRow.get(1, UUID.class);
		BillingModel effectiveBilling = updatedRow.get(2, BillingModel.class);
		ProviderKind effectiveProvider = updatedRow.get(3, ProviderKind.class);
		String effectiveModel = updatedRow.get(4, String.class);
		java.math.BigDecimal estimatedCost = MeteredCostCalculator.estimateUsd(
			effectiveBilling, effectiveProvider, effectiveModel,
			result.inputTokens(), result.cachedInputTokens(), result.outputTokens());
		if (estimatedCost != null) {
			db.execute("update shiftwork_work.task_runs set estimated_cost_usd = ? where id = ?", estimatedCost, run);
		}
		db.execute("""
			insert into shiftwork_work.ledger_events(
			  company_id, agent_id, run_id, sequence, ledger_event_key, billing_model,
			  provider, model_id, input_tokens, cached_input_tokens, output_tokens, estimated_cost_usd)
			values (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?)
			on conflict (run_id, sequence) do nothing
			""", companyId, runAgentId, run, run + ":1", effectiveBilling.name(),
			effectiveProvider.name(), effectiveModel,
			result.inputTokens(), result.cachedInputTokens(), result.outputTokens(), estimatedCost);
		if (taskId != null) db.execute("""
			update shiftwork_work.tasks set active_run_id = null, updated_at = now()
			 where id = ? and company_id = ? and active_run_id = ?
			""", taskId, companyId, run);
		if (effectiveStatus != RunStatus.CANCELLED && result.failureKind() == RunFailureKind.AUTH_EXPIRED) {
			db.execute("""
				update shiftwork_runtime.ai_connections c
				   set health = 'NEEDS_REAUTH', last_error_kind = 'AUTH_EXPIRED', updated_at = clock_timestamp()
				  from shiftwork_work.task_runs r where r.id = ? and c.id = r.connection_id
				   and c.health <> 'DISABLED'
				""", run);
		}

		if (effectiveStatus != RunStatus.CANCELLED && result.failureKind() == RunFailureKind.RATE_LIMITED_WINDOW
			&& result.retryAfterSec() != null) {
			db.execute("""
				update shiftwork_runtime.ai_connections c
				   set health = 'RATE_LIMITED', rate_limit_reset_at = greatest(c.rate_limit_reset_at,
				       clock_timestamp() + cast(? as bigint) * interval '1 second'),
				       last_error_kind = 'RATE_LIMITED_WINDOW', updated_at = now()
				  from shiftwork_work.task_runs r where r.id = ? and c.id = r.connection_id
				   and c.health not in ('DISABLED', 'NEEDS_REAUTH')
				""", result.retryAfterSec(), run);
		}
		return Optional.of(effectiveStatus);
	}

	@Override
	public TaskRun insert(Start s) {
		db.execute("""
			insert into shiftwork_work.task_runs(id, company_id, task_id, agent_id, requested_by_user_id, target_user_id,
			 connection_id, runner_id, provider, auth_kind, billing_model, status, failure_kind, trigger_kind, model_id,
			 packet_payload, created_at, requested_connection_id, scheduled_for,
			 chat_thread_id, chat_message_id, parent_run_id, trace_id, hop_depth)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as timestamptz), ?, cast(? as timestamptz),
			 ?, ?, ?, ?, ?)
			""", s.id(), s.companyId(), s.taskId(), s.agentId(), s.userId(), s.targetUserId(), s.connectionId(),
			s.runnerId(), s.provider().name(), s.authKind().name(), s.billingModel().name(), s.status().name(),
			s.failureKind() == null ? null : s.failureKind().name(), s.trigger().name(), s.modelId(),
			s.manualPacket() != null ? json.writeValueAsString(s.manualPacket()) :
				s.localPayload() == null ? null : json.writeValueAsString(s.localPayload()), s.createdAt(), s.requestedConnectionId(), s.scheduledFor(),
			s.chatThreadId(), s.chatMessageId(), s.parentRunId(), s.traceId(), s.hopDepth());
		if (s.taskId() == null) return find(s.companyId(), s.id()).orElseThrow();
		int claimed = db.execute("""
			update shiftwork_work.tasks set active_run_id = ?, updated_at = now()
			 where company_id = ? and id = ? and active_run_id is null
			""", s.id(), s.companyId(), s.taskId());
		if (claimed != 1) throw new IllegalStateException("Locked task could not be claimed");
		return find(s.companyId(), s.id()).orElseThrow();
	}

	@Override
	public boolean submit(UUID company, UUID run, UUID task, String output, String summary, boolean done) {
		int changed = db.execute("""
			update shiftwork_work.task_runs set output_text = ?, summary = ?, status = 'SUCCEEDED', finished_at = now()
			 where company_id = ? and id = ? and status = 'AWAITING_MANUAL'
			""", output, summary, company, run);
		if (changed == 0) return false;
		db.execute("""
			update shiftwork_work.tasks set active_run_id = null, status = ?, updated_at = now()
			 where company_id = ? and id = ? and active_run_id = ?
			""", done ? "DONE" : "IN_REVIEW", company, task, run);
		return true;
	}

	@Override
	public void cancel(UUID company, UUID run) {
		cancelRun(company, run, "Stopped by owner.");
	}

	@Override
	public Optional<CancelOutcome> cancelRun(UUID company, UUID run, String reason) {
		var rowOpt = db.fetchOptional("""
			select id, task_id, agent_id, chat_thread_id, status, cancel_requested, failure_message
			  from shiftwork_work.task_runs
			 where company_id = ? and id = ?
			 for update
			""", company, run);
		if (rowOpt.isEmpty()) return Optional.empty();
		return Optional.of(applyCancelRow(company, rowOpt.get(), reason));
	}

	@Override
	public ThreadCancelBatchResult cancelChatThreadRuns(UUID companyId, UUID threadId, List<UUID> runIds,
		boolean cancelQueued, String reason) {
		var rows = db.fetch("""
			select id, task_id, agent_id, chat_thread_id, status, cancel_requested, failure_message
			  from shiftwork_work.task_runs
			 where company_id = ? and chat_thread_id = ?
			   and status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL')
			 order by created_at asc, id asc
			 for update
			""", companyId, threadId);
		java.util.Set<UUID> explicitIds = (runIds == null || runIds.isEmpty()) ? null : new java.util.HashSet<>(runIds);
		java.util.List<CancelOutcome> outcomes = new java.util.ArrayList<>();
		java.util.List<UUID> remainingQueued = new java.util.ArrayList<>();
		for (Record r : rows) {
			UUID runId = r.get("id", UUID.class);
			RunStatus status = r.get("status", RunStatus.class);
			boolean targeted = explicitIds != null
				? explicitIds.contains(runId)
				: (status == RunStatus.RUNNING || cancelQueued);
			if (targeted) {
				outcomes.add(applyCancelRow(companyId, r, reason));
			} else if (status != RunStatus.RUNNING) {
				remainingQueued.add(runId);
			}
		}
		return new ThreadCancelBatchResult(List.copyOf(outcomes), List.copyOf(remainingQueued));
	}

	@Override
	public List<CancelOutcome> cancelCompanyRuns(UUID companyId, String reason) {
		db.fetch("""
			select t.id
			  from shiftwork_work.tasks t
			 where t.company_id = ?
			   and t.active_run_id is not null
			   and exists (
			     select 1
			       from shiftwork_work.task_runs r
			      where r.id = t.active_run_id
			        and r.company_id = ?
			        and r.status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL')
			   )
			 order by t.id
			 for update of t
			""", companyId, companyId);
		var rows = db.fetch("""
			select id, task_id, agent_id, chat_thread_id, status, cancel_requested, failure_message
			  from shiftwork_work.task_runs
			 where company_id = ?
			   and status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'RUNNING', 'AWAITING_APPROVAL')
			 order by task_id nulls last, created_at asc, id asc
			 for update
			""", companyId);
		java.util.List<CancelOutcome> outcomes = new java.util.ArrayList<>();
		for (Record r : rows) {
			outcomes.add(applyCancelRow(companyId, r, reason));
		}
		return List.copyOf(outcomes);
	}

	private CancelOutcome applyCancelRow(UUID company, Record r, String reason) {
		UUID runId = r.get("id", UUID.class);
		UUID taskId = r.get("task_id", UUID.class);
		UUID agentId = r.get("agent_id", UUID.class);
		UUID chatThreadId = r.get("chat_thread_id", UUID.class);
		RunStatus status = r.get("status", RunStatus.class);
		boolean alreadyRequested = Boolean.TRUE.equals(r.get("cancel_requested", Boolean.class));
		String existingFailure = r.get("failure_message", String.class);
		String effectiveReason = (existingFailure != null && !existingFailure.isBlank()) ? existingFailure : reason;

		if (status == RunStatus.SUCCEEDED || status == RunStatus.FAILED
			|| status == RunStatus.CANCELLED || status == RunStatus.TIMED_OUT) {
			return new CancelOutcome(runId, company, taskId, agentId, chatThreadId, status, false, false, existingFailure);
		}
		if (status == RunStatus.RUNNING) {
			if (alreadyRequested) {
				return new CancelOutcome(runId, company, taskId, agentId, chatThreadId, RunStatus.RUNNING, false, false, effectiveReason);
			}
			db.execute("""
				update shiftwork_work.task_runs
				   set cancel_requested = true,
				       failure_message = coalesce(nullif(failure_message, ''), ?)
				 where company_id = ? and id = ? and status = 'RUNNING'
				""", effectiveReason, company, runId);
			return new CancelOutcome(runId, company, taskId, agentId, chatThreadId, RunStatus.RUNNING, false, true, effectiveReason);
		}
		db.execute("""
			update shiftwork_work.task_runs
			   set cancel_requested = true, status = 'CANCELLED', failure_kind = 'CANCELLED',
			       failure_message = coalesce(nullif(failure_message, ''), ?),
			       finished_at = clock_timestamp(), lease_expires_at = null
			 where company_id = ? and id = ?
			   and status in ('QUEUED', 'QUEUED_NO_CONNECTION', 'AWAITING_LOCAL_RUNNER', 'AWAITING_MANUAL', 'AWAITING_APPROVAL')
			""", effectiveReason, company, runId);
		if (taskId != null) {
			db.execute("""
				update shiftwork_work.tasks set active_run_id = null, updated_at = now()
				 where id = ? and company_id = ? and active_run_id = ?
				""", taskId, company, runId);
		}
		return new CancelOutcome(runId, company, taskId, agentId, chatThreadId, RunStatus.CANCELLED, true, false, effectiveReason);
	}

	private TaskRun row(Record r) {
		UUID id = r.get("id", UUID.class);
		var started = r.get("started_at", Instant.class);
		var finished = r.get("finished_at", Instant.class);
		var packet = r.get("packet_payload", JSONB.class);
		var auth = r.get("auth_kind", ConnectionAuthKind.class);
		var status = r.get("status", RunStatus.class);
		boolean cancelRequested = Boolean.TRUE.equals(r.get("cancel_requested", Boolean.class));
		UsageRecord usage = finished == null ? null : new UsageRecord(id, 1, id + ":1",
			r.get("billing_model", BillingModel.class), r.get("provider", ProviderKind.class), r.get("model_id", String.class),
			r.get("input_tokens", Long.class), r.get("cached_input_tokens", Long.class), r.get("output_tokens", Long.class),
			r.get("estimated_cost_usd", java.math.BigDecimal.class));
		return new TaskRun(id, id.toString().substring(0, 8), r.get("company_id", UUID.class), r.get("task_id", UUID.class),
			r.get("task_key", String.class), r.get("agent_id", UUID.class), r.get("agent_name", String.class),
			r.get("trigger_kind", RunTrigger.class), status, cancelRequested, r.get("failure_kind", RunFailureKind.class),
			r.get("failure_message", String.class), r.get("connection_label", String.class), r.get("credential_label", String.class),
			r.get("runner_name", String.class), started == null || finished == null ? null : Duration.between(started, finished).toMillis(),
			usage, r.get("output_text", String.class), packet == null || auth != ConnectionAuthKind.MANUAL_HANDOFF ? null :
				json.readValue(packet.data(), TaskRun.ManualPacket.class), started, finished, r.get("created_at", Instant.class));
	}
}
