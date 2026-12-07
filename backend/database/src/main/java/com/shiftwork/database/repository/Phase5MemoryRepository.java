package com.shiftwork.database.repository;

import com.shiftwork.domain.Phase5HarnessModels.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Phase5MemoryRepository {

	MemoryRecord upsertMemory(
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
	);

	Optional<MemoryRecord> findMemoryById(UUID companyId, UUID memoryId);

	List<MemoryRecord> listActiveMemories(UUID companyId, MemoryTier tier, MemoryScope scope, UUID agentId, int limit);

	List<MemoryRecord> listMemories(UUID companyId, MemoryTier tier, MemoryScope scope, UUID agentId, boolean includeArchived, int limit);

	List<MemoryRecord> searchMemories(UUID companyId, UUID agentId, String query, int limit);

	void recordMemoryAccess(UUID memoryId);

	Optional<MemoryRecord> setMemoryPinned(UUID companyId, UUID memoryId, boolean pinned);

	void archiveMemory(UUID companyId, UUID memoryId, UUID supersededById);

	boolean deleteMemory(UUID companyId, UUID memoryId);

	long sumCoreMemoryBytes(UUID companyId, UUID agentId);

	boolean markRunInjection(UUID runId, String itemKind, UUID itemId);

	List<RunMemoryCitation> listRunCitations(UUID companyId, UUID runId);

	LearnedSkill upsertSkill(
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
	);

	Optional<LearnedSkill> findSkillById(UUID companyId, UUID skillId);

	Optional<LearnedSkill> findSkillBySlug(UUID companyId, String slug);

	List<LearnedSkill> listSkills(UUID companyId, SkillStatus status, int limit);

	List<LearnedSkill> searchActiveSkills(UUID companyId, String query, int limit);

	void incrementSkillUsage(UUID skillId);

	Optional<LearnedSkill> updateSkillStatus(UUID companyId, UUID skillId, SkillStatus status);

	boolean deleteSkill(UUID companyId, UUID skillId);

	DreamingRun recordDreamingRun(
		UUID companyId,
		DreamingTriggerKind triggerKind,
		int memoriesScanned,
		int duplicatesMerged,
		int memoriesArchived,
		int skillsProposed,
		List<String> docProposals,
		String summary
	);

	List<DreamingRun> listDreamingRuns(UUID companyId, int limit);

	List<UUID> listCompanyIdsWithActiveMemories(Instant updatedBeforeOrAny);
}
