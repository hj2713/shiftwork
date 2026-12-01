package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.AgentMemoryRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

@Repository
class PostgresAgentMemoryRepository implements AgentMemoryRepository {

	private final DSLContext db;

	PostgresAgentMemoryRepository(DSLContext db) {
		this.db = db;
	}

	@Override
	public List<MemoryEntry> list(UUID companyId, UUID agentId) {
		return db.fetch("""
			select id, agent_id, memory_key, content, updated_at
			  from shiftwork_agent.agent_memories
			 where company_id = ? and agent_id = ?
			 order by memory_key
			""", companyId, agentId).map(r -> new MemoryEntry(
			r.get(0, UUID.class), r.get(1, UUID.class), r.get(2, String.class),
			r.get(3, String.class), r.get(4, Instant.class)));
	}

	@Override
	public MemoryEntry upsert(UUID companyId, UUID agentId, String memoryKey, String content, UUID updatedByUserId) {
		var row = db.fetchSingle("""
			insert into shiftwork_agent.agent_memories(company_id, agent_id, memory_key, content, updated_by_user_id)
			values (?, ?, ?, ?, ?)
			on conflict (agent_id, memory_key)
			do update set content = excluded.content,
			              updated_by_user_id = excluded.updated_by_user_id,
			              updated_at = clock_timestamp()
			returning id, agent_id, memory_key, content, updated_at
			""", companyId, agentId, memoryKey, content, updatedByUserId);
		return new MemoryEntry(row.get(0, UUID.class), row.get(1, UUID.class), row.get(2, String.class),
			row.get(3, String.class), row.get(4, Instant.class));
	}

	@Override
	public boolean delete(UUID companyId, UUID agentId, String memoryKey) {
		return db.execute("""
			delete from shiftwork_agent.agent_memories
			 where company_id = ? and agent_id = ? and memory_key = ?
			""", companyId, agentId, memoryKey) == 1;
	}

	@Override
	public boolean deleteById(UUID companyId, UUID agentId, UUID entryId) {
		return db.execute("""
			delete from shiftwork_agent.agent_memories
			 where company_id = ? and agent_id = ? and id = ?
			""", companyId, agentId, entryId) == 1;
	}
}
