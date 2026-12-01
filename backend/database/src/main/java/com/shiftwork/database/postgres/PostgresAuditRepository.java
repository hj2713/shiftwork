package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.*;

import com.shiftwork.domain.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

@Repository
class PostgresAuditRepository implements AuditRepository {
	private final DSLContext db;
	PostgresAuditRepository(DSLContext db) { this.db = db; }

	@Override
	public void record(UUID company, UUID agent, UUID run, UUID actor, String action, String type, UUID entity, String summary) {
		db.execute("""
			insert into shiftwork_work.audit_events(company_id,agent_id,run_id,actor_type,actor_user_id,
			 action_code,entity_type,entity_id,summary) values(?,?,?,?,?,?,?,?,?)
			""",company,agent,run,actor==null?"SYSTEM":"USER",actor,action,type,entity,summary);
	}

	@Override
	public List<AuditEvent> activity(UUID company, UUID agent, String action, String type, Instant from, Instant to, UUID user) {
		return db.fetch("""
			select e.*, coalesce(u.display_name,u.email,e.actor_type) as actor_label,
			       case when e.entity_type='TASK' then e.entity_id else r.task_id end as task_id
			from shiftwork_work.audit_events e left join shiftwork_auth.users u on u.id=e.actor_user_id
			left join shiftwork_work.task_runs r on r.id=e.run_id
			where e.company_id=? and e.agent_id=? and (cast(? as text) is null or e.action_code=?)
			  and (cast(? as text) is null or e.entity_type=?) and (cast(? as timestamptz) is null or e.created_at>=cast(? as timestamptz))
			  and (cast(? as timestamptz) is null or e.created_at<=cast(? as timestamptz)) and (cast(? as uuid) is null or e.actor_user_id=?)
			order by e.created_at desc,e.id
			""",company,agent,action,action,type,type,from,from,to,to,user,user).map(r ->
			new AuditEvent(r.get("id",UUID.class),company,agent,r.get("run_id",UUID.class),r.get("task_id",UUID.class),
				r.get("action_code",String.class),r.get("summary",String.class),r.get("actor_user_id",UUID.class),
				r.get("actor_label",String.class),r.get("entity_type",String.class),r.get("entity_id",UUID.class),r.get("created_at",Instant.class)));
	}
}
