package com.shiftwork.governance;

import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.domain.Phase5HarnessModels.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies/{companyId}/memory")
public class TieredMemoryController {

	private final TieredMemoryService memory;
	private final DreamingConsolidationService dreaming;

	public TieredMemoryController(
		TieredMemoryService memory,
		DreamingConsolidationService dreaming
	) {
		this.memory = memory;
		this.dreaming = dreaming;
	}

	@GetMapping("/records")
	public List<MemoryRecord> listRecords(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false) MemoryTier tier,
		@RequestParam(required = false) MemoryScope scope,
		@RequestParam(required = false) UUID agentId,
		@RequestParam(required = false) String query,
		@RequestParam(defaultValue = "false") boolean includeArchived,
		@RequestParam(defaultValue = "50") int limit
	) {
		if (query != null && !query.isBlank()) {
			memory.listMemories(user, companyId, tier, scope, agentId, includeArchived, 1); // auth check
			return memory.searchMemories(companyId, agentId, query, limit);
		}
		return memory.listMemories(user, companyId, tier, scope, agentId, includeArchived, limit);
	}

	@PutMapping("/records")
	public MemoryRecord upsertRecord(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody UpsertMemoryInput input
	) {
		return memory.upsertMemory(
			user,
			companyId,
			input.agentId(),
			input.taskId(),
			input.tier(),
			input.scope(),
			input.memoryKey(),
			input.title(),
			input.content(),
			input.tags(),
			input.importance() == null ? 50 : input.importance(),
			input.confidence() == null ? 1.0 : input.confidence(),
			Boolean.TRUE.equals(input.pinned()),
			input.sourceRunId(),
			input.sourceCommitSha()
		);
	}

	@PatchMapping("/records/{memoryId}/pin")
	public MemoryRecord setPinned(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID memoryId,
		@RequestBody PinInput input
	) {
		return memory.setPinned(user, companyId, memoryId, input.pinned());
	}

	@PostMapping("/records/{memoryId}/archive")
	public void archive(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID memoryId
	) {
		memory.archiveMemory(user, companyId, memoryId, null);
	}

	@DeleteMapping("/records/{memoryId}")
	public void delete(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID memoryId
	) {
		memory.deleteMemory(user, companyId, memoryId);
	}

	@GetMapping("/skills")
	public List<LearnedSkill> listSkills(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(required = false) SkillStatus status,
		@RequestParam(defaultValue = "50") int limit
	) {
		return memory.listSkills(user, companyId, status, limit);
	}

	@PutMapping("/skills")
	public LearnedSkill upsertSkill(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@Valid @RequestBody UpsertSkillInput input
	) {
		return memory.saveLearnedSkill(
			user,
			companyId,
			input.agentId(),
			input.slug(),
			input.title(),
			input.summary(),
			input.skillMarkdown(),
			input.triggerKeywords(),
			input.confidence() == null ? 0.85 : input.confidence(),
			input.verifiedRunId(),
			input.status()
		);
	}

	@GetMapping("/dreaming")
	public List<DreamingRun> listDreamingRuns(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@RequestParam(defaultValue = "20") int limit
	) {
		return memory.listDreamingRuns(user, companyId, limit);
	}

	@PatchMapping("/skills/{skillId}/status")
	public LearnedSkill updateSkillStatus(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID skillId,
		@RequestBody SkillStatusInput input
	) {
		return memory.updateSkillStatus(user, companyId, skillId, input.status());
	}

	@DeleteMapping("/skills/{skillId}")
	public void deleteSkill(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID skillId
	) {
		memory.deleteSkill(user, companyId, skillId);
	}

	@GetMapping("/runs/{runId}/citations")
	public List<RunMemoryCitation> listRunCitations(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId,
		@PathVariable UUID runId
	) {
		return memory.listRunCitations(user, companyId, runId);
	}

	public record SkillStatusInput(SkillStatus status) {}

	@PostMapping("/dreaming/run")
	public DreamingRun triggerDreaming(
		@AuthenticationPrincipal AuthenticatedUser user,
		@PathVariable UUID companyId
	) {
		memory.listMemories(user, companyId, null, null, null, 1); // owner check
		return dreaming.consolidateCompany(companyId, DreamingTriggerKind.MANUAL);
	}

	public record UpsertMemoryInput(
		UUID agentId,
		UUID taskId,
		MemoryTier tier,
		MemoryScope scope,
		@NotBlank String memoryKey,
		String title,
		@NotBlank String content,
		List<String> tags,
		Integer importance,
		Double confidence,
		Boolean pinned,
		UUID sourceRunId,
		String sourceCommitSha
	) {}

	public record PinInput(boolean pinned) {}

	public record UpsertSkillInput(
		UUID agentId,
		@NotBlank String slug,
		String title,
		String summary,
		@NotBlank String skillMarkdown,
		List<String> triggerKeywords,
		Double confidence,
		UUID verifiedRunId,
		SkillStatus status
	) {}
}
