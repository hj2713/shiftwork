package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.*;
import com.shiftwork.domain.AgentProfile.Instruction;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
class PostgresAgentRepository implements AgentRepository {
	private static final String SELECT = """
		select a.*, coalesce(u.display_name,u.email) as owner_label, mgr.name as reports_to_agent_name,
		       s.enabled,s.interval_sec,s.cooldown_sec,s.wake_on_demand,s.max_concurrent_runs,
		       s.skip_when_no_actionable_work,s.timezone,s.shift_start_local,s.shift_end_local
		  from shiftwork_agent.agents a join shiftwork_auth.users u on u.id=a.responsible_user_id
		  join shiftwork_agent.agent_schedules s on s.agent_id=a.id
		  left join shiftwork_agent.agents mgr on mgr.id=a.reports_to_agent_id and mgr.company_id=a.company_id
		 where a.company_id=?
		""";
	private static final String FILES = """
		select f.*, coalesce(u.display_name,u.email) as author_label from shiftwork_agent.agent_instruction_files f
		 left join shiftwork_auth.users u on u.id=f.updated_by_user_id where f.agent_id=?
		""";
	private final DSLContext db;
	private final JsonMapper json;
	PostgresAgentRepository(DSLContext db, JsonMapper json) { this.db = db; this.json = json; }

	@Override
	public List<AgentProfile> list(UUID company, AgentStatus status) {
		return db.fetch(SELECT + " and (cast(? as text) is null or a.status=?) order by a.created_at desc, a.id",
			company, status == null ? null : status.name(), status == null ? null : status.name()).map(this::profile);
	}

	@Override
	public Optional<AgentProfile> find(UUID company, UUID id, boolean lock) {
		return db.fetchOptional(SELECT + " and a.id=?" + (lock ? " for update of a" : ""), company,id).map(this::profile);
	}

	@Override
	@Transactional
	public AgentProfile create(UUID owner, UUID company, AgentSettings s, String root) {
		UUID id = UUID.randomUUID();
		db.execute("""
			insert into shiftwork_agent.agents(id,company_id,responsible_user_id,name,job_title,slug)
			 values(?,?,?,?,?,?)
			""", id, company, owner, s.name(), s.jobTitle(), id.toString());
		db.execute("insert into shiftwork_agent.agent_schedules(agent_id) values(?)", id);
		saveFile(id,null,owner,"AGENTS.md",root,true);
		return update(company,id,s);
	}

	@Override
	public AgentProfile update(UUID company, UUID id, AgentSettings s) {
		return update(company, id, s, null, false);
	}

	@Override
	public AgentProfile update(UUID company, UUID id, AgentSettings s, UUID reportsToAgentId, boolean updateManager) {
		db.execute("""
			update shiftwork_agent.agents set name=?,job_title=?,role_type=?,bio=?,status=?,is_lead=?,
			 avatar_character_version=?,avatar_palette_id=?,preferred_provider=?,preferred_auth_kind=?,
			 override_connection_id=?,use_responsible_user_default=?,runner_id=?,model_id=?,thinking_effort=?,
			 timeout_sec=?,grace_sec=?,permissions_json=cast(? as jsonb),web_search_enabled=?,engine_id=?,
			 reports_to_agent_id=case when ? then cast(? as uuid) else reports_to_agent_id end,updated_at=now()
			 where id=? and company_id=?
			""", s.name(),s.jobTitle(),s.roleType().name(),s.description(),s.status().name(),s.roleType()==AgentSettings.Role.LEAD,
			s.characterVersion(),s.paletteId(),s.provider().name(),s.preferredAuthKind()==null ? null : s.preferredAuthKind().name(),
			s.connectionOverrideId(),s.useResponsibleUserDefault(),s.runnerId(),s.modelId(),s.thinkingEffort().name(),
			s.timeoutSec(),s.graceSec(),json.writeValueAsString(s.permissions()),s.permissions().canWebSearch(),s.engineId(),
			updateManager,reportsToAgentId,id,company);
		var h = s.heartbeat();
		db.execute("""
			update shiftwork_agent.agent_schedules set enabled=?,interval_sec=?,cooldown_sec=?,wake_on_demand=?,
			 max_concurrent_runs=?,skip_when_no_actionable_work=?,timezone=?,shift_start_local=?,shift_end_local=?,
			 next_run_at=case when ? then coalesce(next_run_at,now())
			 else null end,updated_at=now() where agent_id=?
			""", h.enabled(),h.intervalSec(),h.cooldownSec(),h.wakeOnDemand(),h.maxConcurrentRuns(),h.skipWhenNoActionableWork(),
			h.timezone(),h.shiftStartLocal(),h.shiftEndLocal(),h.enabled(),id);
		return find(company,id,false).orElseThrow();
	}

	@Override
	public void lockCompanyHierarchy(UUID companyId) {
		db.fetch("select id from shiftwork_company.companies where id = ? for update", companyId);
	}

	@Override
	public Optional<UUID> findManagerId(UUID companyId, UUID agentId) {
		return db.fetchOptional(
			"select reports_to_agent_id from shiftwork_agent.agents where company_id = ? and id = ?",
			companyId, agentId).map(r -> r.get(0, UUID.class));
	}

	@Override
	public boolean existsInCompany(UUID companyId, UUID agentId) {
		return db.fetchOptional(
			"select 1 from shiftwork_agent.agents where company_id = ? and id = ?",
			companyId, agentId).isPresent();
	}

	@Override
	public UUID companyForAgent(UUID agentId) {
		return db.fetchOptional("select company_id from shiftwork_agent.agents where id = ?", agentId)
			.map(r -> r.get(0, UUID.class)).orElse(null);
	}

	@Override
	public List<Instruction> instructions(UUID agent) {
		return db.fetch(FILES + " order by f.is_root desc, f.file_name", agent).map(this::file);
	}
	@Override
	public Optional<Instruction> instruction(UUID agent, UUID id) {
		return db.fetchOptional(FILES + " and f.id=?", agent,id).map(this::file);
	}
	@Override
	public Optional<Instruction> byName(UUID agent, String name) {
		return db.fetchOptional(FILES + " and f.file_name=?", agent,name).map(this::file);
	}
	@Override
	public void clearRoot(UUID agent, UUID owner) {
		db.execute("""
			update shiftwork_agent.agent_instruction_files set is_root=false,version=version+1,updated_at=now(),
			 updated_by_user_id=? where agent_id=? and is_root
			""",owner,agent);
	}
	@Override
	public Instruction saveFile(UUID agent, UUID id, UUID owner, String name, String content, boolean root) {
		if (id == null) {
			id = UUID.randomUUID();
			db.execute("""
				insert into shiftwork_agent.agent_instruction_files(id,agent_id,file_name,content,is_root,updated_by_user_id)
				 values(?,?,?,?,?,?)
				""",id,agent,name,content,root,owner);
		} else {
			db.execute("""
				update shiftwork_agent.agent_instruction_files set file_name=?,content=?,is_root=?,updated_by_user_id=?,
				 updated_at=now(),version=version+1 where id=? and agent_id=?
				""",name,content,root,owner,id,agent);
		}
		Instruction saved = instruction(agent, id).orElseThrow();
		OffsetDateTime createdAt = saved.updatedAt() == null ? null : OffsetDateTime.ofInstant(saved.updatedAt(), ZoneOffset.UTC);
		db.execute("""
			insert into shiftwork_agent.agent_instruction_revisions(
			  file_id, agent_id, version, file_name, content, author_user_id, author_label, created_at)
			values (?, ?, ?, ?, ?, ?, ?, coalesce(cast(? as timestamptz), clock_timestamp()))
			on conflict (file_id, version) do nothing
			""", saved.id(), saved.agentId(), saved.version(), saved.filename(), saved.content(),
			owner, saved.updatedByLabel(), createdAt);
		return saved;
	}
	@Override
	public void deleteFile(UUID agent, UUID id) {
		db.execute("delete from shiftwork_agent.agent_instruction_files where agent_id=? and id=? and not is_root",agent,id);
	}

	@Override
	public List<AgentProfile.InstructionRevision> instructionRevisions(UUID agentId, UUID fileId) {
		return db.fetch("""
			select id, file_id, version, file_name, content, author_label, created_at
			  from shiftwork_agent.agent_instruction_revisions
			 where agent_id = ? and file_id = ?
			 order by version desc
			""", agentId, fileId).map(r -> new AgentProfile.InstructionRevision(
			r.get("id", UUID.class), r.get("file_id", UUID.class), r.get("version", int.class),
			r.get("file_name", String.class), r.get("content", String.class),
			r.get("author_label", String.class), r.get("created_at", Instant.class)));
	}

	@Override
	@Transactional
	public Optional<Instruction> restoreInstructionRevision(UUID agentId, UUID fileId, UUID revisionId, UUID owner) {
		var rev = db.fetchOptional("""
			select f.file_name, f.is_root, r.content
			  from shiftwork_agent.agent_instruction_revisions r
			  join shiftwork_agent.agent_instruction_files f on f.id = r.file_id and f.agent_id = r.agent_id
			 where r.agent_id = ? and r.file_id = ? and r.id = ?
			""", agentId, fileId, revisionId);
		if (rev.isEmpty()) return Optional.empty();
		return Optional.of(saveFile(agentId, fileId, owner, rev.get().get(0, String.class),
			rev.get().get(2, String.class), rev.get().get(1, boolean.class)));
	}

	private Instruction file(Record r) {
		return new Instruction(r.get("id",UUID.class),r.get("agent_id",UUID.class),r.get("file_name",String.class),
			r.get("is_root",boolean.class),r.get("content",String.class),"SHIFTWORK_CLOUD",r.get("version",int.class),
			r.get("updated_at",Instant.class),r.get("author_label",String.class));
	}
	private AgentProfile profile(Record r) {
		var h = new AgentSettings.Heartbeat(r.get("enabled",boolean.class),r.get("interval_sec",int.class),
			r.get("cooldown_sec",int.class),r.get("wake_on_demand",boolean.class),r.get("max_concurrent_runs",int.class),
			r.get("skip_when_no_actionable_work",boolean.class),
			r.get("timezone",String.class),r.get("shift_start_local",String.class),r.get("shift_end_local",String.class));
		var s = new AgentSettings(r.get("name",String.class),r.get("job_title",String.class),r.get("role_type",AgentSettings.Role.class),
			r.get("bio",String.class),r.get("status",AgentStatus.class),r.get("avatar_character_version",String.class),
			r.get("avatar_palette_id",String.class),r.get("preferred_provider",ProviderKind.class),r.get("preferred_auth_kind",ConnectionAuthKind.class),
			r.get("override_connection_id",UUID.class),r.get("use_responsible_user_default",boolean.class),r.get("runner_id",UUID.class),
			r.get("model_id",String.class),r.get("thinking_effort",ThinkingEffort.class),r.get("timeout_sec",int.class),r.get("grace_sec",int.class),
			json.readValue(r.get("permissions_json",org.jooq.JSONB.class).data(),AgentSettings.Permissions.class),h,
			r.get("engine_id",String.class));
		return new AgentProfile(r.get("id",UUID.class),r.get("company_id",UUID.class),r.get("responsible_user_id",UUID.class),
			r.get("owner_label",String.class),r.get("reports_to_agent_id",UUID.class),r.get("reports_to_agent_name",String.class),
			s,r.get("created_at",Instant.class),r.get("updated_at",Instant.class));
	}
}
