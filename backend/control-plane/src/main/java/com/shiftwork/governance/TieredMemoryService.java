package com.shiftwork.governance;

import com.shiftwork.api.ApiException;
import com.shiftwork.audit.core.AuditService;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyService;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.database.repository.Phase5MemoryRepository;
import com.shiftwork.domain.Phase4HarnessModels.EntityActorType;
import com.shiftwork.domain.Phase4HarnessModels.EntityLinkType;
import com.shiftwork.domain.Phase5HarnessModels.*;
import com.shiftwork.run.Phase4HarnessService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class TieredMemoryService {

	public static final int CORE_MEMORY_BYTE_BUDGET = 4096;
	public static final int MAX_ENTRY_CONTENT_BYTES = 65536;

	private final Phase5MemoryRepository repo;
	private final CompanyService companies;
	private final CompanyWorkspaceService workspaces;
	private final Phase4HarnessService phase4Harness;
	private final AuditService audit;

	public TieredMemoryService(
		Phase5MemoryRepository repo,
		CompanyService companies,
		CompanyWorkspaceService workspaces,
		Phase4HarnessService phase4Harness,
		AuditService audit
	) {
		this.repo = repo;
		this.companies = companies;
		this.workspaces = workspaces;
		this.phase4Harness = phase4Harness;
		this.audit = audit;
	}

	public MemoryRecord upsertMemory(
		AuthenticatedUser user,
		UUID companyId,
		UUID agentId,
		UUID taskId,
		MemoryTier tier,
		MemoryScope scope,
		String memoryKey,
		String title,
		String content,
		List<String> tags,
		int importance,
		double confidence,
		boolean pinned,
		UUID sourceRunId,
		String sourceCommitSha
	) {
		UUID actorId = user == null ? null : companies.requireOwner(user, companyId);
		MemoryTier effectiveTier = tier == null ? MemoryTier.EPISODIC : tier;
		MemoryScope effectiveScope = scope == null ? (agentId == null ? MemoryScope.COMPANY : MemoryScope.AGENT) : scope;
		String cleanKey = validateKey(memoryKey);
		String cleanContent = content == null ? "" : content.strip();
		int byteSize = cleanContent.getBytes(StandardCharsets.UTF_8).length;
		if (byteSize == 0 || byteSize > MAX_ENTRY_CONTENT_BYTES) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MEMORY_CONTENT",
				"Memory content must be between 1 and " + MAX_ENTRY_CONTENT_BYTES + " bytes");
		}
		if (effectiveTier == MemoryTier.CORE) {
			long currentCoreBytes = repo.sumCoreMemoryBytes(companyId, agentId);
			Optional<MemoryRecord> existing = repo.listActiveMemories(companyId, MemoryTier.CORE, effectiveScope, agentId, 100)
				.stream()
				.filter(m -> cleanKey.equals(m.memoryKey()))
				.findFirst();
			long existingBytes = existing.map(MemoryRecord::byteSize).orElse(0);
			if (currentCoreBytes - existingBytes + byteSize > CORE_MEMORY_BYTE_BUDGET) {
				throw new ApiException(HttpStatus.BAD_REQUEST, "CORE_MEMORY_BUDGET_EXCEEDED",
					"Core working memory exceeds strict " + CORE_MEMORY_BYTE_BUDGET + " byte budget");
			}
		}
		int clampedImportance = Math.max(0, Math.min(100, importance));
		double clampedConfidence = Math.max(0.0, Math.min(1.0, confidence <= 0 ? 1.0 : confidence));
		MemoryRecord saved = repo.upsertMemory(
			companyId, agentId, taskId, effectiveTier, effectiveScope, cleanKey,
			TextUtils.defaultIfBlank(title, cleanKey), cleanContent, byteSize,
			tags == null ? List.of() : tags, clampedImportance, clampedConfidence, pinned,
			sourceRunId, sourceCommitSha
		);
		if (sourceRunId != null) {
			phase4Harness.linkEntities(companyId, EntityLinkType.RUN, sourceRunId.toString(),
				EntityLinkType.MEMORY, saved.id().toString(), "RECORDED_MEMORY",
				Map.of("tier", effectiveTier.name(), "key", cleanKey),
				actorId != null ? EntityActorType.USER : EntityActorType.SYSTEM,
				actorId);
		}
		if (actorId != null) {
			audit.record(companyId, agentId, sourceRunId, actorId,
				"memory.record.upserted", "MEMORY_RECORD", saved.id(),
				"Upserted " + effectiveTier.name() + " memory " + cleanKey);
		}
		return saved;
	}

	public List<MemoryRecord> listMemories(AuthenticatedUser user, UUID companyId, MemoryTier tier, MemoryScope scope, UUID agentId, int limit) {
		return listMemories(user, companyId, tier, scope, agentId, false, limit);
	}

	public List<MemoryRecord> listMemories(AuthenticatedUser user, UUID companyId, MemoryTier tier, MemoryScope scope, UUID agentId, boolean includeArchived, int limit) {
		companies.requireOwner(user, companyId);
		return repo.listMemories(companyId, tier, scope, agentId, includeArchived, limit);
	}

	public List<MemoryRecord> searchMemories(UUID companyId, UUID agentId, String query, int limit) {
		return repo.searchMemories(companyId, agentId, query, limit);
	}

	public MemoryRecord setPinned(AuthenticatedUser user, UUID companyId, UUID memoryId, boolean pinned) {
		companies.requireOwner(user, companyId);
		return repo.setMemoryPinned(companyId, memoryId, pinned)
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMORY_NOT_FOUND", "Memory record not found"));
	}

	public void archiveMemory(AuthenticatedUser user, UUID companyId, UUID memoryId, UUID supersededById) {
		if (user != null) {
			companies.requireOwner(user, companyId);
		}
		repo.archiveMemory(companyId, memoryId, supersededById);
	}

	public void deleteMemory(AuthenticatedUser user, UUID companyId, UUID memoryId) {
		companies.requireOwner(user, companyId);
		if (!repo.deleteMemory(companyId, memoryId)) {
			throw new ApiException(HttpStatus.NOT_FOUND, "MEMORY_NOT_FOUND", "Memory record not found");
		}
	}

	public LearnedSkill saveLearnedSkill(
		AuthenticatedUser user,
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
		UUID actorId = user == null ? null : companies.requireOwner(user, companyId);
		String cleanSlug = normalizeSlug(slug);
		String cleanTitle = TextUtils.defaultIfBlank(title, cleanSlug);
		String cleanMd = TextUtils.defaultIfBlank(skillMarkdown, "# " + cleanTitle + "\n\n" + TextUtils.defaultIfBlank(summary, ""));
		LearnedSkill saved = repo.upsertSkill(
			companyId, agentId, cleanSlug, cleanTitle, summary, cleanMd,
			triggerKeywords == null ? List.of() : triggerKeywords,
			Math.max(0.0, Math.min(1.0, confidence <= 0 ? 0.8 : confidence)),
			verifiedRunId, status == null ? SkillStatus.ACTIVE : status
		);
		if (saved.status() == SkillStatus.ACTIVE) {
			String skillPath = ".agents/skills/" + cleanSlug + "/SKILL.md";
			workspaces.writeCompanyFile(companyId, skillPath, cleanMd, "Synthesize skill: " + cleanSlug);
		}
		if (verifiedRunId != null) {
			phase4Harness.linkEntities(companyId, EntityLinkType.RUN, verifiedRunId.toString(),
				EntityLinkType.SKILL, saved.id().toString(), "SYNTHESIZED_SKILL",
				Map.of("slug", cleanSlug, "status", saved.status().name()),
				actorId != null ? EntityActorType.USER : EntityActorType.SYSTEM,
				actorId);
		}
		return saved;
	}

	public List<LearnedSkill> listSkills(AuthenticatedUser user, UUID companyId, SkillStatus status, int limit) {
		companies.requireOwner(user, companyId);
		return repo.listSkills(companyId, status, limit);
	}

	public LearnedSkill updateSkillStatus(AuthenticatedUser user, UUID companyId, UUID skillId, SkillStatus status) {
		companies.requireOwner(user, companyId);
		return repo.updateSkillStatus(companyId, skillId, status)
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SKILL_NOT_FOUND", "Learned skill not found"));
	}

	public void deleteSkill(AuthenticatedUser user, UUID companyId, UUID skillId) {
		companies.requireOwner(user, companyId);
		if (!repo.deleteSkill(companyId, skillId)) {
			throw new ApiException(HttpStatus.NOT_FOUND, "SKILL_NOT_FOUND", "Learned skill not found");
		}
	}

	public List<RunMemoryCitation> listRunCitations(AuthenticatedUser user, UUID companyId, UUID runId) {
		companies.requireOwner(user, companyId);
		return repo.listRunCitations(companyId, runId);
	}

	public List<LearnedSkill> searchActiveSkills(UUID companyId, String query, int limit) {
		return repo.searchActiveSkills(companyId, query, limit);
	}

	public boolean markRunInjection(UUID runId, String itemKind, UUID itemId) {
		return repo.markRunInjection(runId, itemKind, itemId);
	}

	public void recordMemoryAccess(UUID memoryId) {
		repo.recordMemoryAccess(memoryId);
	}

	public void incrementSkillUsage(UUID skillId) {
		repo.incrementSkillUsage(skillId);
	}

	public List<MemoryRecord> listCompanyActiveMemoriesInternal(UUID companyId, MemoryTier tier, int limit) {
		return repo.listActiveMemories(companyId, tier, null, null, limit);
	}

	public List<UUID> listCompanyIdsWithActiveMemories(Instant any) {
		return repo.listCompanyIdsWithActiveMemories(any);
	}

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
		return repo.recordDreamingRun(companyId, triggerKind, memoriesScanned, duplicatesMerged,
			memoriesArchived, skillsProposed, docProposals, summary);
	}

	public List<DreamingRun> listDreamingRuns(AuthenticatedUser user, UUID companyId, int limit) {
		companies.requireOwner(user, companyId);
		return repo.listDreamingRuns(companyId, limit);
	}

	/**
	 * Builds a strictly bounded prompt block using Core Working Memory + top active skills.
	 */
	public String buildBudgetedMemoryBlock(UUID companyId, UUID agentId, int maxBytes) {
		int budget = Math.max(512, Math.min(maxBytes, CORE_MEMORY_BYTE_BUDGET + 2048));
		List<MemoryRecord> core = repo.listActiveMemories(companyId, MemoryTier.CORE, null, agentId, 20);
		List<LearnedSkill> skills = repo.listSkills(companyId, SkillStatus.ACTIVE, 5);
		if (core.isEmpty() && skills.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		if (!core.isEmpty()) {
			sb.append("## Core Working Memory\n");
			for (MemoryRecord m : core) {
				String line = "- [" + m.scope().name() + "] " + m.memoryKey() + ": " + m.content() + "\n";
				if (sb.toString().getBytes(StandardCharsets.UTF_8).length + line.getBytes(StandardCharsets.UTF_8).length > budget) {
					break;
				}
				sb.append(line);
			}
		}
		if (!skills.isEmpty()) {
			sb.append("\n## Available Learned Skills (.agents/skills/)\n");
			for (LearnedSkill s : skills) {
				String line = "- `" + s.slug() + "`: " + s.title() + " — " + TextUtils.truncate(s.summary(), 120) + "\n";
				if (sb.toString().getBytes(StandardCharsets.UTF_8).length + line.getBytes(StandardCharsets.UTF_8).length > budget) {
					break;
				}
				sb.append(line);
			}
		}
		return sb.toString().strip();
	}

	private static String validateKey(String raw) {
		String clean = raw == null ? "" : raw.strip();
		if (clean.isEmpty() || clean.length() > 160) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MEMORY_KEY",
				"memoryKey must be 1..160 characters");
		}
		return clean;
	}

	private static String normalizeSlug(String raw) {
		String clean = (raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT))
			.replaceAll("[^a-z0-9-]+", "-")
			.replaceAll("^-+|-+$", "");
		if (clean.isEmpty() || clean.length() > 120) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SKILL_SLUG",
				"Skill slug must be 1..120 lowercase alphanumeric/hyphen characters");
		}
		return clean;
	}
}
