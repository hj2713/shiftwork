package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.*;
import com.shiftwork.domain.RunnerProtocol.*;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresRunnerRepository implements RunnerRepository {
	private final DSLContext db;
	PostgresRunnerRepository(DSLContext db) { this.db = db; }

	@Override
	public void saveCode(UUID id, UUID owner, UUID company, String label, String hash, Instant expiresAt) {
		db.execute("""
			insert into shiftwork_runtime.runner_pairing_codes (id,user_id,company_id,runner_label,code_hash,expires_at)
			values (?,?,?,?,?,cast(? as timestamptz))
			""", id, owner, company, label, hash, expiresAt);
	}

	@Override
	public Optional<PairingStatus> status(UUID id, UUID owner) {
		return db.fetchOptional("""
			select id, case when consumed_at is not null then 'PAIRED' when expires_at <= now() then 'EXPIRED'
			       else 'PENDING' end as status, paired_runner_id, expires_at
			  from shiftwork_runtime.runner_pairing_codes where id = ? and user_id = ?
			""", id, owner).map(r -> new PairingStatus(id, r.get("status", String.class),
			r.get("paired_runner_id", UUID.class), r.get("expires_at", Instant.class)));
	}

	@Override
	@Transactional
	public Optional<Principal> pair(String codeHash, String tokenHash, String prefix, Instant tokenExpires, Device device) {
		var code = db.fetchOptional("""
			update shiftwork_runtime.runner_pairing_codes set consumed_at = clock_timestamp()
			 where code_hash = ? and consumed_at is null and expires_at > clock_timestamp()
			 returning id, user_id, company_id
			""", codeHash);
		if (code.isEmpty()) return Optional.empty();
		Record row = code.get();
		var identity = new Principal(UUID.randomUUID(), row.get("user_id", UUID.class), row.get("company_id", UUID.class));
		db.execute("""
			insert into shiftwork_runtime.local_runners (id, owner_user_id, company_id, name, hostname,
			 device_os, runner_version, token_hash, token_prefix, expires_at, supported_providers, capabilities_json,
			 status, last_heartbeat_at)
			values (?,?,?,?,?,?,?,?,?,cast(? as timestamptz),to_jsonb(cast(? as text[])),
			 jsonb_build_object('supportedAuthKinds',cast(? as text[])),'ONLINE',now())
			""", identity.runnerId(), identity.ownerUserId(), identity.companyId(), device.name(), device.hostname(),
			device.osLabel(), device.cliVersion(), tokenHash, prefix, tokenExpires, names(device.detectedProviders()),
			names(device.supportedAuthKinds()));
		db.execute("update shiftwork_runtime.runner_pairing_codes set paired_runner_id = ? where id = ?",
			identity.runnerId(), row.get("id", UUID.class));
		return Optional.of(identity);
	}

	@Override
	public Optional<Principal> authenticate(String hash) {
		return db.fetchOptional("""
			select id,owner_user_id,company_id from shiftwork_runtime.local_runners
			 where token_hash = ? and revoked_at is null and expires_at > now()
			""", hash).map(r -> new Principal(r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, UUID.class)));
	}

	@Override
	public List<Runner> list(UUID owner, UUID company) {
		return devices(owner, company, null);
	}

	@Override
	public Optional<Runner> pairedDevice(UUID owner, UUID id) {
		return devices(owner, null, id).stream().findFirst();
	}

	private List<Runner> devices(UUID owner, UUID company, UUID id) {
		return db.fetch("""
			select id, company_id, owner_user_id, name, hostname, device_os, runner_version, token_prefix,
			       case when revoked_at is not null or expires_at <= now() then 'OFFLINE'
			            when status='ONLINE' and last_heartbeat_at <= now()-interval '45 seconds' then 'STALE'
			            else status end as visible_status,
			       array(select jsonb_array_elements_text(supported_providers)) as providers,
			       array(select jsonb_array_elements_text(capabilities_json->'supportedAuthKinds')) as kinds,
			       last_heartbeat_at, created_at
			  from shiftwork_runtime.local_runners where owner_user_id = ?
			   and ((cast(? as uuid) is null and revoked_at is null) or id=?)
			   and (cast(? as uuid) is null or company_id is null or company_id = ?)
			 order by created_at desc, id
			""", owner, id, id, company, company).map(r -> new Runner(r.get("id", UUID.class), r.get("company_id", UUID.class),
			owner, r.get("name", String.class), r.get("hostname", String.class), r.get("device_os", String.class),
			r.get("runner_version", String.class), r.get("token_prefix", String.class), r.get("visible_status", String.class),
			Arrays.stream(r.get("providers", String[].class)).map(ProviderKind::valueOf).toList(),
			Arrays.stream(r.get("kinds", String[].class)).map(ConnectionAuthKind::valueOf).toList(),
			r.get("last_heartbeat_at", Instant.class), r.get("created_at", Instant.class)));
	}

	@Override
	@Transactional
	public Optional<List<UUID>> heartbeat(UUID id, String version, List<ProviderKind> providers, List<ConnectionAuthKind> kinds) {
		int changed = db.execute("""
			update shiftwork_runtime.local_runners set status='ONLINE',last_heartbeat_at=now(),
			 runner_version=coalesce(?, runner_version), supported_providers=coalesce(to_jsonb(cast(? as text[])),supported_providers),
			 capabilities_json=case when cast(? as text[]) is null then capabilities_json
			  else jsonb_build_object('supportedAuthKinds',cast(? as text[])) end
			 where id=? and revoked_at is null and expires_at > now()
			""", version, names(providers), names(kinds), names(kinds), id);
		if (changed == 0) return Optional.empty();
		return Optional.of(db.fetch("""
			select id from shiftwork_work.task_runs where runner_id=? and status='RUNNING' and cancel_requested
			""", id).getValues(0, UUID.class));
	}

	@Override
	@Transactional
	public boolean revoke(UUID id, UUID owner) {
		int changed = db.execute("""
			update shiftwork_runtime.local_runners set status='REVOKED',revoked_at=now()
			 where id=? and owner_user_id=? and revoked_at is null
			""", id, owner);
		if (changed == 1) failRuns(id, "runner.revoked");
		return changed == 1;
	}

	@Override
	@Transactional
	public void reapStale() {
		List<UUID> stale = db.fetch("""
			update shiftwork_runtime.local_runners set status='OFFLINE' where status='ONLINE'
			 and (last_heartbeat_at <= now()-interval '45 seconds' or expires_at <= now()) returning id
			""").getValues(0, UUID.class);

		for (UUID runner : stale) finishInterruptedRuns(runner, false);
		var timedOutRunners = db.fetch("""
			select d.id from shiftwork_runtime.local_runners d
			 where exists (select 1 from shiftwork_work.task_runs r where r.runner_id = d.id
			    and r.status = 'RUNNING' and r.lease_expires_at <= now())
			 order by d.id limit 50 for no key update of d skip locked
			""").getValues(0, UUID.class);
		for (UUID runner : timedOutRunners) finishInterruptedRuns(runner, true);
	}

	private void failRuns(UUID runner, String event) {
		finishInterruptedRuns(runner, false, event);
	}

	private void finishInterruptedRuns(UUID runner, boolean expired) {
		finishInterruptedRuns(runner, expired, expired ? "run.lease_expired" : "runner.heartbeat_timed_out");
	}

	private void finishInterruptedRuns(UUID runner, boolean expired, String event) {
		// Human cancellation and runner completion also lock the task before updating its run.
		db.fetch("""
			select t.id from shiftwork_work.tasks t
			  join shiftwork_work.task_runs r on r.id = t.active_run_id
			 where r.runner_id = ? and r.status = 'RUNNING' and (not ? or r.lease_expires_at <= now())
			 order by t.id for update of t
			""", runner, expired);
		db.execute("""
			with failed as (
			 update shiftwork_work.task_runs set status = ?, failure_kind = ?,
			                                   workspace_state = case when workspace_state is not null or run_branch is not null then 'FAILED' else null end,
			                                   finished_at = now(), lease_expires_at = null
			 where runner_id = ? and status = 'RUNNING' and (not ? or lease_expires_at <= now())
			 returning id, company_id, agent_id, task_id
			), released as (
			 update shiftwork_work.tasks t set active_run_id = null, updated_at = now() from failed f
			 where t.id = f.task_id and t.active_run_id = f.id
			)
			insert into shiftwork_work.audit_events(company_id,agent_id,run_id,actor_type,action_code,entity_type,entity_id,summary)
			select company_id,agent_id,id,'SYSTEM',?,'RUNNER',?,? from failed
			""", expired ? "TIMED_OUT" : "FAILED", expired ? "RETRYABLE_TRANSIENT" : "RUNNER_OFFLINE", runner, expired,
			event, runner, expired ? "Local execution lease expired" : "Local runner disconnected");
	}

	private static String[] names(List<? extends Enum<?>> values) {
		return values == null ? null : values.stream().map(Enum::name).toArray(String[]::new);
	}
}
