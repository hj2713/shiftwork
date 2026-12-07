package com.shiftwork.governance;

import com.shiftwork.audit.core.AuditService;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.Phase5HarnessModels.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Offline "Dreaming" consolidation + doc-gardening job:
 * deduplicates overlapping memories, archives stale low-signal entries,
 * proposes skill/doc updates, and records an auditable DreamingRun digest.
 */
@Service
public class DreamingConsolidationService {

	private final TieredMemoryService memory;
	private final AuditService audit;

	public DreamingConsolidationService(TieredMemoryService memory, AuditService audit) {
		this.memory = memory;
		this.audit = audit;
	}

	@Scheduled(fixedDelayString = "${shiftwork.dreaming.interval-ms:1800000}")
	public void scheduledConsolidation() {
		for (UUID companyId : memory.listCompanyIdsWithActiveMemories(Instant.now())) {
			try {
				consolidateCompany(companyId, DreamingTriggerKind.SCHEDULED);
			} catch (Exception ignored) {
				// Keep scheduled sweep resilient across companies
			}
		}
	}

	public DreamingRun consolidateCompany(UUID companyId, DreamingTriggerKind triggerKind) {
		List<MemoryRecord> episodic = memory.listCompanyActiveMemoriesInternal(companyId, MemoryTier.EPISODIC, 200);
		List<MemoryRecord> core = memory.listCompanyActiveMemoriesInternal(companyId, MemoryTier.CORE, 100);
		List<MemoryRecord> all = new ArrayList<>(episodic.size() + core.size());
		all.addAll(core);
		all.addAll(episodic);

		int duplicatesMerged = 0;
		int archived = 0;
		int skillsProposed = 0;
		List<String> docProposals = new ArrayList<>();

		// 1. Deduplicate identical normalized content (keeping highest priority / pinned entry)
		Map<String, MemoryRecord> seenByNormalized = new LinkedHashMap<>();
		for (MemoryRecord rec : all) {
			String norm = normalizeContent(rec.content());
			MemoryRecord survivor = seenByNormalized.get(norm);
			if (survivor == null) {
				seenByNormalized.put(norm, rec);
			} else if (!rec.pinned()) {
				memory.archiveMemory(null, companyId, rec.id(), survivor.id());
				duplicatesMerged++;
				archived++;
			}
		}

		// 2. Decay stale unpinned episodic memories (>30 days old, low importance, zero accesses)
		Instant cutoff = Instant.now().minus(30, ChronoUnit.DAYS);
		for (MemoryRecord rec : episodic) {
			if (rec.pinned() || rec.archivedAt() != null) continue;
			if (rec.importance() < 25 && rec.accessCount() == 0 && rec.updatedAt() != null && rec.updatedAt().isBefore(cutoff)) {
				memory.archiveMemory(null, companyId, rec.id(), null);
				archived++;
			}
		}

		// 3. Propose candidate skills when >=2 episodic memories share a non-trivial tag
		Map<String, List<MemoryRecord>> byTag = new LinkedHashMap<>();
		for (MemoryRecord rec : seenByNormalized.values()) {
			if (rec.tier() != MemoryTier.EPISODIC || rec.tags() == null) continue;
			for (String tag : rec.tags()) {
				if (tag == null || tag.isBlank()) continue;
				byTag.computeIfAbsent(tag.toLowerCase(Locale.ROOT), ignored -> new ArrayList<>()).add(rec);
			}
		}
		for (var entry : byTag.entrySet()) {
			if (entry.getValue().size() >= 2 && skillsProposed < 3) {
				String tag = entry.getKey();
				String slug = "dreamed-" + tag.replaceAll("[^a-z0-9-]+", "-");
				StringBuilder md = new StringBuilder("# Playbook: ").append(tag).append("\n\n");
				for (MemoryRecord item : entry.getValue()) {
					md.append("- **").append(item.title()).append("**: ")
						.append(TextUtils.truncate(item.content(), 240)).append("\n");
				}
				memory.saveLearnedSkill(null, companyId, null, slug,
					"Consolidated playbook: " + tag,
					"Synthesized from " + entry.getValue().size() + " episodic memories",
					md.toString(), List.of(tag), 0.72, null, SkillStatus.CANDIDATE);
				skillsProposed++;
				docProposals.add("Review candidate skill `" + slug + "` for AGENTS.md / .agents/skills/ promotion");
			}
		}

		String summary = String.format(
			"Scanned %d memories: merged %d duplicates, archived %d stale entries, proposed %d candidate skills.",
			all.size(), duplicatesMerged, archived, skillsProposed
		);
		DreamingRun run = memory.recordDreamingRun(
			companyId, triggerKind, all.size(), duplicatesMerged, archived, skillsProposed, docProposals, summary
		);
		audit.record(companyId, null, null, null,
			"memory.dreaming.completed", "DREAMING_RUN", run.id(), summary);
		return run;
	}

	private static String normalizeContent(String raw) {
		return (raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "));
	}
}
