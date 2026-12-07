package com.shiftwork.database.postgres;

import com.shiftwork.database.repository.Phase5MemoryRepository;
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
class PostgresPhase5MemoryRepository implements Phase5MemoryRepository {

	private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
	private static final UUID ZERO_UUID = UUID.fromString("00000000-0000-0000-0000-000000000000");

	private final DSLContext db;
	private final JsonMapper json;

	PostgresPhase5MemoryRepository(DSLContext db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Override
	public MemoryRecord upsertMemory(
		UUID companyId,
		UUID agentId,
		UUID taskId,
		MemoryTier tier,
		MemoryScope scope,
		String memoryKey,
		String title,
		String content,
		int byteSize,
		List<String> tags,
		int importance,
		double confidence,
		boolean pinned,
		UUID sourceRunId,
		String sourceCommitSha
	) {
		UUID id = UUID.randomUUID();
		String tagsJson = json.writeValueAsString(tags == null ? List.of() : tags);
		Record row = db.fetchOne("""
			insert into shiftwork_agent.memory_records (
			  id, company_id, agent_id, task_id, tier, scope, memory_key, title,
			  content, byte_size, tags_json, importance, confidence, pinned,
			  source_run_id, source_commit_sha
			) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?)
			on conflict (company_id, coalesce(agent_id, ?), tier, scope, memory_key)
			where archived_at is null
			do update set
			  task_id = coalesce(excluded.task_id, shiftwork_agent.memory_records.task_id),
			  title = excluded.title,
			  content = excluded.content,
			  byte_size = excluded.byte_size,
			  tags_json = excluded.tags_json,
			  importance = excluded.importance,
			  confidence = excluded.confidence,
			  pinned = excluded.pinned,
			  source_run_id = coalesce(excluded.source_run_id, shiftwork_agent.memory_records.source_run_id),
			  source_commit_sha = coalesce(excluded.source_commit_sha, shiftwork_agent.memory_records.source_commit_sha),
			  updated_at = current_timestamp
			returning *
			""", id, companyId, agentId, taskId, tier.name(), scope.name(), memoryKey,
			title == null ? "" : title, content, byteSize, tagsJson, importance, confidence,
			pinned, sourceRunId, sourceCommitSha, ZERO_UUID);
		return toMemoryRecord(row);
	}

	@Override
	public Optional<MemoryRecord> findMemoryById(UUID companyId, UUID memoryId) {
		Record row = db.fetchOne("""
			select * from shiftwork_agent.memory_records
			where company_id = ? and id = ?
			""", companyId, memoryId);
		return Optional.ofNullable(row).map(this::toMemoryRecord);
	}

	@Override
	public List<MemoryRecord> listActiveMemories(UUID companyId, MemoryTier tier, MemoryScope scope, UUID agentId, int limit) {
		return listMemories(companyId, tier, scope, agentId, false, limit);
	}

	@Override
	public List<MemoryRecord> listMemories(UUID companyId, MemoryTier tier, MemoryScope scope, UUID agentId, boolean includeArchived, int limit) {
		StringBuilder sql = new StringBuilder("""
			select * from shiftwork_agent.memory_records
			where company_id = ?
			""");
		if (!includeArchived) {
			sql.append(" and archived_at is null");
		}
		List<Object> args = new ArrayList<>();
		args.add(companyId);
		if (tier != null) {
			sql.append(" and tier = ?");
			args.add(tier.name());
		}
		if (scope != null) {
			sql.append(" and scope = ?");
			args.add(scope.name());
		}
		if (agentId != null) {
			sql.append(" and (agent_id = ? or scope = 'COMPANY')");
			args.add(agentId);
		}
		sql.append(" order by pinned desc, importance desc, updated_at desc limit ?");
		args.add(Math.max(1, limit));
		return db.fetch(sql.toString(), args.toArray()).map(this::toMemoryRecord);
	}

	@Override
	public List<MemoryRecord> searchMemories(UUID companyId, UUID agentId, String query, int limit) {
		String pattern = "%" + (query == null ? "" : query.trim().toLowerCase(Locale.ROOT)) + "%";
		if (agentId == null) {
			return db.fetch("""
				select * from shiftwork_agent.memory_records
				where company_id = ? and archived_at is null
				  and (lower(memory_key) like ? or lower(title) like ? or lower(content) like ? or lower(tags_json::text) like ?)
				order by pinned desc, importance desc, access_count desc, updated_at desc
				limit ?
				""", companyId, pattern, pattern, pattern, pattern, Math.max(1, limit))
				.map(this::toMemoryRecord);
		}
		return db.fetch("""
			select * from shiftwork_agent.memory_records
			where company_id = ? and archived_at is null
			  and (agent_id = ? or scope = 'COMPANY')
			  and (lower(memory_key) like ? or lower(title) like ? or lower(content) like ? or lower(tags_json::text) like ?)
			order by pinned desc, importance desc, access_count desc, updated_at desc
			limit ?
			""", companyId, agentId, pattern, pattern, pattern, pattern, Math.max(1, limit))
			.map(this::toMemoryRecord);
	}

	@Override
	public void recordMemoryAccess(UUID memoryId) {
		db.execute("""
			update shiftwork_agent.memory_records
			set access_count = access_count + 1,
			    last_accessed_at = current_timestamp
			where id = ?
			""", memoryId);
	}

	@Override
	public Optional<MemoryRecord> setMemoryPinned(UUID companyId, UUID memoryId, boolean pinned) {
		Record row = db.fetchOne("""
			update shiftwork_agent.memory_records
			set pinned = ?, updated_at = current_timestamp
			where company_id = ? and id = ? and archived_at is null
			returning *
			""", pinned, companyId, memoryId);
		return Optional.ofNullable(row).map(this::toMemoryRecord);
	}

	@Override
	public void archiveMemory(UUID companyId, UUID memoryId, UUID supersededById) {
		db.execute("""
			update shiftwork_agent.memory_records
			set archived_at = current_timestamp,
			    superseded_by_id = ?,
			    updated_at = current_timestamp
			where company_id = ? and id = ? and archived_at is null
			""", supersededById, companyId, memoryId);
	}

	@Override
	public boolean deleteMemory(UUID companyId, UUID memoryId) {
		return db.execute("""
			delete from shiftwork_agent.memory_records
			where company_id = ? and id = ?
			""", companyId, memoryId) > 0;
	}

	@Override
	public long sumCoreMemoryBytes(UUID companyId, UUID agentId) {
		Record row = db.fetchOne("""
			select coalesce(sum(byte_size), 0)::bigint as total
			from shiftwork_agent.memory_records
			where company_id = ? and tier = 'CORE' and archived_at is null
			  and (?::uuid is null or agent_id = ? or scope = 'COMPANY')
			""", companyId, agentId, agentId);
		Long total = row == null ? null : row.get(0, Long.class);
		return total == null ? 0L : total;
	}

	@Override
	public boolean markRunInjection(UUID runId, String itemKind, UUID itemId) {
		int inserted = db.execute("""
			insert into shiftwork_work.run_memory_injections (run_id, item_kind, item_id)
			values (?, ?, ?)
			on conflict (run_id, item_kind, item_id) do nothing
			""", runId, itemKind, itemId);
		return inserted > 0;
	}

	@Override
	public List<RunMemoryCitation> listRunCitations(UUID companyId, UUID runId) {
		return db.fetch("""
			select rmi.run_id,
			       rmi.item_kind,
			       rmi.item_id,
			       coalesce(m.title, s.title, '') as title,
			       coalesce(m.memory_key, s.slug, '') as key_or_slug,
			       coalesce(m.tier, 'SKILL') as tier,
			       rmi.created_at
			from shiftwork_work.run_memory_injections rmi
			join shiftwork_work.task_runs r on r.id = rmi.run_id and r.company_id = ?
			left join shiftwork_agent.memory_records m on rmi.item_kind = 'MEMORY' and m.id = rmi.item_id
			left join shiftwork_agent.learned_skills s on rmi.item_kind = 'SKILL' and s.id = rmi.item_id
			where rmi.run_id = ?
			order by rmi.created_at asc
			""", companyId, runId)
			.map(r -> new RunMemoryCitation(
				r.get("run_id", UUID.class),
				r.get("item_kind", String.class),
				r.get("item_id", UUID.class),
				r.get("title", String.class),
				r.get("key_or_slug", String.class),
				r.get("tier", String.class),
				toInstant(r.get("created_at", OffsetDateTime.class))
			));
	}

	@Override
	public LearnedSkill upsertSkill(
		UUID companyId,
		UUID agentId,
		String slug,
		String title,
		String summary,
		String skillMarkdown,
		List<String> triggerKeywords,
		double confidence,
		UUID verifiedRunId,
		SkillStatus status
	) {
		UUID id = UUID.randomUUID();
		String keywordsJson = json.writeValueAsString(triggerKeywords == null ? List.of() : triggerKeywords);
		Record row = db.fetchOne("""
			insert into shiftwork_agent.learned_skills (
			  id, company_id, agent_id, slug, title, summary, skill_markdown,
			  trigger_keywords, confidence, verified_run_id, status
			) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?)
			on conflict (company_id, slug) do update set
			  agent_id = coalesce(excluded.agent_id, shiftwork_agent.learned_skills.agent_id),
			  title = excluded.title,
			  summary = excluded.summary,
			  skill_markdown = excluded.skill_markdown,
			  trigger_keywords = excluded.trigger_keywords,
			  confidence = greatest(shiftwork_agent.learned_skills.confidence, excluded.confidence),
			  verified_run_id = coalesce(excluded.verified_run_id, shiftwork_agent.learned_skills.verified_run_id),
			  status = excluded.status,
			  updated_at = current_timestamp
			returning *
			""", id, companyId, agentId, slug, title, summary == null ? "" : summary, skillMarkdown,
			keywordsJson, confidence, verifiedRunId, (status == null ? SkillStatus.ACTIVE : status).name());
		return toSkill(row);
	}

	@Override
	public Optional<LearnedSkill> findSkillById(UUID companyId, UUID skillId) {
		Record row = db.fetchOne("""
			select * from shiftwork_agent.learned_skills
			where company_id = ? and id = ?
			""", companyId, skillId);
		return Optional.ofNullable(row).map(this::toSkill);
	}

	@Override
	public Optional<LearnedSkill> findSkillBySlug(UUID companyId, String slug) {
		Record row = db.fetchOne("""
			select * from shiftwork_agent.learned_skills
			where company_id = ? and slug = ?
			""", companyId, slug);
		return Optional.ofNullable(row).map(this::toSkill);
	}

	@Override
	public List<LearnedSkill> listSkills(UUID companyId, SkillStatus status, int limit) {
		if (status == null) {
			return db.fetch("""
				select * from shiftwork_agent.learned_skills
				where company_id = ?
				order by usage_count desc, updated_at desc
				limit ?
				""", companyId, Math.max(1, limit)).map(this::toSkill);
		}
		return db.fetch("""
			select * from shiftwork_agent.learned_skills
			where company_id = ? and status = ?
			order by usage_count desc, updated_at desc
			limit ?
			""", companyId, status.name(), Math.max(1, limit)).map(this::toSkill);
	}

	@Override
	public List<LearnedSkill> searchActiveSkills(UUID companyId, String query, int limit) {
		String pattern = "%" + (query == null ? "" : query.trim().toLowerCase(Locale.ROOT)) + "%";
		return db.fetch("""
			select * from shiftwork_agent.learned_skills
			where company_id = ? and status = 'ACTIVE'
			  and (lower(slug) like ? or lower(title) like ? or lower(summary) like ? or lower(trigger_keywords::text) like ?)
			order by usage_count desc, confidence desc, updated_at desc
			limit ?
			""", companyId, pattern, pattern, pattern, pattern, Math.max(1, limit)).map(this::toSkill);
	}

	@Override
	public void incrementSkillUsage(UUID skillId) {
		db.execute("""
			update shiftwork_agent.learned_skills
			set usage_count = usage_count + 1, updated_at = current_timestamp
			where id = ?
			""", skillId);
	}

	@Override
	public Optional<LearnedSkill> updateSkillStatus(UUID companyId, UUID skillId, SkillStatus status) {
		Record row = db.fetchOne("""
			update shiftwork_agent.learned_skills
			set status = ?, updated_at = current_timestamp
			where company_id = ? and id = ?
			returning *
			""", status.name(), companyId, skillId);
		return Optional.ofNullable(row).map(this::toSkill);
	}

	@Override
	public boolean deleteSkill(UUID companyId, UUID skillId) {
		return db.execute("""
			delete from shiftwork_agent.learned_skills
			where company_id = ? and id = ?
			""", companyId, skillId) > 0;
	}

	@Override
	public DreamingRun recordDreamingRun(
		UUID companyId,
		DreamingTriggerKind triggerKind,
		int memoriesScanned,
		int duplicatesMerged,
		int memoriesArchived,
		int skillsProposed,
		List<String> docProposals,
		String summary
	) {
		UUID id = UUID.randomUUID();
		String proposalsJson = json.writeValueAsString(docProposals == null ? List.of() : docProposals);
		Record row = db.fetchOne("""
			insert into shiftwork_agent.dreaming_runs (
			  id, company_id, trigger_kind, memories_scanned, duplicates_merged,
			  memories_archived, skills_proposed, doc_proposals_json, summary
			) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?)
			returning *
			""", id, companyId, triggerKind.name(), memoriesScanned, duplicatesMerged,
			memoriesArchived, skillsProposed, proposalsJson, summary == null ? "" : summary);
		return toDreamingRun(row);
	}

	@Override
	public List<DreamingRun> listDreamingRuns(UUID companyId, int limit) {
		return db.fetch("""
			select * from shiftwork_agent.dreaming_runs
			where company_id = ?
			order by created_at desc
			limit ?
			""", companyId, Math.max(1, limit)).map(this::toDreamingRun);
	}

	@Override
	public List<UUID> listCompanyIdsWithActiveMemories(Instant updatedBeforeOrAny) {
		return db.fetch("""
			select distinct company_id
			from shiftwork_agent.memory_records
			where archived_at is null
			""")
			.getValues(0, UUID.class);
	}

	private MemoryRecord toMemoryRecord(Record r) {
		return new MemoryRecord(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("agent_id", UUID.class),
			r.get("task_id", UUID.class),
			MemoryTier.valueOf(r.get("tier", String.class)),
			MemoryScope.valueOf(r.get("scope", String.class)),
			r.get("memory_key", String.class),
			r.get("title", String.class),
			r.get("content", String.class),
			r.get("byte_size", Integer.class),
			readStringList(r.get("tags_json")),
			r.get("importance", Integer.class),
			r.get("confidence", Double.class),
			Boolean.TRUE.equals(r.get("pinned", Boolean.class)),
			r.get("access_count", Integer.class),
			toInstant(r.get("last_accessed_at", OffsetDateTime.class)),
			r.get("source_run_id", UUID.class),
			r.get("source_commit_sha", String.class),
			r.get("superseded_by_id", UUID.class),
			toInstant(r.get("archived_at", OffsetDateTime.class)),
			toInstant(r.get("created_at", OffsetDateTime.class)),
			toInstant(r.get("updated_at", OffsetDateTime.class))
		);
	}

	private LearnedSkill toSkill(Record r) {
		return new LearnedSkill(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			r.get("agent_id", UUID.class),
			r.get("slug", String.class),
			r.get("title", String.class),
			r.get("summary", String.class),
			r.get("skill_markdown", String.class),
			readStringList(r.get("trigger_keywords")),
			r.get("confidence", Double.class),
			r.get("verified_run_id", UUID.class),
			r.get("usage_count", Integer.class),
			SkillStatus.valueOf(r.get("status", String.class)),
			toInstant(r.get("created_at", OffsetDateTime.class)),
			toInstant(r.get("updated_at", OffsetDateTime.class))
		);
	}

	private DreamingRun toDreamingRun(Record r) {
		return new DreamingRun(
			r.get("id", UUID.class),
			r.get("company_id", UUID.class),
			DreamingTriggerKind.valueOf(r.get("trigger_kind", String.class)),
			r.get("memories_scanned", Integer.class),
			r.get("duplicates_merged", Integer.class),
			r.get("memories_archived", Integer.class),
			r.get("skills_proposed", Integer.class),
			readStringList(r.get("doc_proposals_json")),
			r.get("summary", String.class),
			toInstant(r.get("created_at", OffsetDateTime.class))
		);
	}

	private List<String> readStringList(Object raw) {
		if (raw == null) return List.of();
		String text = raw instanceof JSONB j ? j.data() : raw.toString();
		if (text == null || text.isBlank()) return List.of();
		try {
			return json.readValue(text, STRING_LIST);
		} catch (Exception ignored) {
			return List.of();
		}
	}

	private static Instant toInstant(OffsetDateTime odt) {
		return odt == null ? null : odt.toInstant();
	}
}
