package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.AgentSecretRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

@Repository
class PostgresAgentSecretRepository implements AgentSecretRepository {

	private final DSLContext db;

	PostgresAgentSecretRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public List<SecretSummary> list(UUID companyId, UUID agentId) {
		return db.fetch("""
			select id, agent_id, alias, value_last4, created_at, updated_at
			  from shiftwork_agent.agent_secrets
			 where company_id = ? and agent_id = ?
			 order by alias
			""", companyId, agentId).map(r -> new SecretSummary(
			r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, String.class),
			"…" + r.get(3, String.class), r.get(4, Instant.class), r.get(5, Instant.class)));
	}

	@Override
	public SecretSummary upsert(UUID companyId, UUID agentId, UUID ownerUserId, String alias,
		byte[] encryptedValue, byte[] valueIv, String last4) {
		var r = db.fetchSingle("""
			insert into shiftwork_agent.agent_secrets(
			  company_id, agent_id, owner_user_id, alias, encrypted_value, value_iv, value_last4)
			values (?, ?, ?, ?, ?, ?, ?)
			on conflict (agent_id, alias)
			do update set encrypted_value = excluded.encrypted_value,
			              value_iv = excluded.value_iv,
			              value_last4 = excluded.value_last4,
			              updated_at = clock_timestamp()
			returning id, agent_id, alias, value_last4, created_at, updated_at
			""", companyId, agentId, ownerUserId, alias, encryptedValue, valueIv, last4);
		return new SecretSummary(r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, String.class),
			"…" + r.get(3, String.class), r.get(4, Instant.class), r.get(5, Instant.class));
	}

	@Override
	public boolean delete(UUID companyId, UUID agentId, UUID secretId) {
		return db.execute("""
			delete from shiftwork_agent.agent_secrets
			 where company_id = ? and agent_id = ? and id = ?
			""", companyId, agentId, secretId) == 1;
	}
}
