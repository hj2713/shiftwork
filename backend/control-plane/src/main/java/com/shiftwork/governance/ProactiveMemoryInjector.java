package com.shiftwork.governance;

import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.Phase4HarnessModels.SteeringCommandKind;
import com.shiftwork.domain.Phase5HarnessModels.LearnedSkill;
import com.shiftwork.domain.Phase5HarnessModels.MemoryRecord;
import com.shiftwork.run.Phase4HarnessService;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Proactive mid-stream memory injector: watches run events for unfamiliar modules,
 * recurring errors, or domain shifts and appends matched memories/skills at the tail
 * via steering without mutating earlier prompt prefixes.
 */
@Service
public class ProactiveMemoryInjector {

	private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_.-]{4,}");
	private static final int MAX_INJECTIONS_PER_BURST = 2;

	private final TieredMemoryService memory;
	private final Phase4HarnessService phase4Harness;

	public ProactiveMemoryInjector(TieredMemoryService memory, Phase4HarnessService phase4Harness) {
		this.memory = memory;
		this.phase4Harness = phase4Harness;
	}

	public int inspectAndInject(UUID companyId, UUID runId, UUID agentId, List<String> eventTexts) {
		if (companyId == null || runId == null || eventTexts == null || eventTexts.isEmpty()) {
			return 0;
		}
		List<String> keywords = extractKeywords(eventTexts);
		if (keywords.isEmpty()) {
			return 0;
		}
		List<String> snippets = new ArrayList<>();
		for (String kw : keywords) {
			if (snippets.size() >= MAX_INJECTIONS_PER_BURST) break;
			for (LearnedSkill skill : memory.searchActiveSkills(companyId, kw, 2)) {
				if (snippets.size() >= MAX_INJECTIONS_PER_BURST) break;
				if (memory.markRunInjection(runId, "SKILL", skill.id())) {
					memory.incrementSkillUsage(skill.id());
					snippets.add("[Learned Skill `" + skill.slug() + "`]: " + TextUtils.truncate(skill.summary(), 220)
						+ " (see `.agents/skills/" + skill.slug() + "/SKILL.md`)");
				}
			}
			for (MemoryRecord rec : memory.searchMemories(companyId, agentId, kw, 2)) {
				if (snippets.size() >= MAX_INJECTIONS_PER_BURST) break;
				if (memory.markRunInjection(runId, "MEMORY", rec.id())) {
					memory.recordMemoryAccess(rec.id());
					snippets.add("[Proactive Memory `" + rec.memoryKey() + "` (" + rec.tier().name() + ")]: "
						+ TextUtils.truncate(rec.content(), 240));
				}
			}
		}
		if (snippets.isEmpty()) {
			return 0;
		}
		String tailHint = "Proactive context recalled mid-stream (tail hint):\n" + String.join("\n", snippets);
		phase4Harness.enqueueSteering(companyId, runId, SteeringCommandKind.STEER, tailHint, null, true);
		return snippets.size();
	}

	private static List<String> extractKeywords(List<String> texts) {
		LinkedHashSet<String> terms = new LinkedHashSet<>();
		for (String text : texts) {
			if (text == null || text.isBlank()) continue;
			String lower = text.toLowerCase(Locale.ROOT);
			boolean interesting = lower.contains("error") || lower.contains("failed") || lower.contains("exception")
				|| lower.contains("timeout") || lower.contains("src/") || lower.contains("migration")
				|| lower.contains("skill") || lower.contains(".java") || lower.contains(".ts") || lower.contains(".mjs");
			if (!interesting) continue;
			Matcher m = TOKEN_PATTERN.matcher(lower);
			while (m.find() && terms.size() < 6) {
				String tok = m.group();
				if (!STOP_WORDS.contains(tok)) {
					terms.add(tok);
				}
			}
		}
		return new ArrayList<>(terms);
	}

	private static final Set<String> STOP_WORDS = Set.of(
		"error", "failed", "exception", "timeout", "with", "from", "that", "this", "null", "true", "false"
	);
}
