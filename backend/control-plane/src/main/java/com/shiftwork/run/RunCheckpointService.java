package com.shiftwork.run;

import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.database.repository.RunCheckpointRepository;
import com.shiftwork.domain.Phase4HarnessModels.FeatureMilestone;
import com.shiftwork.domain.Phase5HarnessModels.RunCheckpoint;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class RunCheckpointService {

	private static final String EMPTY_TREE_SHA = "0000000000000000000000000000000000000000";

	private final RunCheckpointRepository repo;

	@Autowired(required = false)
	private CompanyWorkspaceService workspaces;

	@Autowired(required = false)
	private Phase4HarnessService phase4Harness;

	public RunCheckpointService(RunCheckpointRepository repo) {
		this.repo = repo;
	}

	public RunCheckpoint captureCheckpoint(
		UUID companyId,
		UUID runId,
		int turnNumber,
		String treeSha,
		String baseCommitSha,
		String engineId,
		String handoffSummary,
		String workspaceBundleKey,
		long tokensUsed,
		BigDecimal costCents
	) {
		String resolvedTree = TextUtils.defaultIfBlank(treeSha, null);
		if (resolvedTree == null && workspaces != null) {
			try {
				resolvedTree = workspaces.writeWorktreeSnapshot(companyId, runId);
			} catch (Exception ignored) {
				// Non-worktree or API-only runs fall back to sentinel tree SHA
			}
		}
		if (TextUtils.isBlank(resolvedTree)) {
			resolvedTree = EMPTY_TREE_SHA;
		}
		List<Map<String, Object>> milestoneSnapshot = List.of();
		if (phase4Harness != null) {
			var progress = phase4Harness.getRunMilestones(companyId, runId);
			milestoneSnapshot = progress.items().stream()
				.map(RunCheckpointService::toMilestoneMap)
				.toList();
		}
		return repo.insertCheckpoint(
			companyId, runId, Math.max(0, turnNumber), resolvedTree, baseCommitSha,
			engineId, milestoneSnapshot, handoffSummary, workspaceBundleKey, tokensUsed, costCents
		);
	}

	public Optional<RunCheckpoint> findLatestByRun(UUID runId) {
		return repo.findLatestByRun(runId);
	}

	public Optional<RunCheckpoint> findById(UUID checkpointId) {
		return repo.findById(checkpointId);
	}

	public List<RunCheckpoint> listByRun(UUID runId, int limit) {
		return repo.listByRun(runId, limit);
	}

	public void recordMidRunTokens(UUID runId, long tokensUsed, String fallbackEngineId) {
		repo.updateRunCheckpointAndTokens(runId, null, tokensUsed, fallbackEngineId);
	}

	public String buildCrossEngineHandoffPrompt(RunCheckpoint checkpoint, String targetEngineId) {
		StringBuilder sb = new StringBuilder();
		sb.append("## Cross-Engine Checkpoint Recovery\n");
		sb.append("- Previous engine: `").append(TextUtils.defaultIfBlank(checkpoint.engineId(), "unknown")).append("`\n");
		sb.append("- Resuming engine: `").append(TextUtils.defaultIfBlank(targetEngineId, "default")).append("`\n");
		sb.append("- Neutral git tree SHA: `").append(checkpoint.treeSha()).append("`\n");
		if (!TextUtils.isBlank(checkpoint.handoffSummary())) {
			sb.append("- Handoff summary: ").append(checkpoint.handoffSummary()).append("\n");
		}
		if (checkpoint.featureMilestones() != null && !checkpoint.featureMilestones().isEmpty()) {
			sb.append("\n### Milestone State\n");
			for (Map<String, Object> m : checkpoint.featureMilestones()) {
				boolean passes = Boolean.TRUE.equals(m.get("passes"));
				sb.append("- [").append(passes ? "PASS" : "TODO").append("] ")
					.append(m.getOrDefault("featureKey", "")).append(": ")
					.append(m.getOrDefault("description", "")).append("\n");
			}
		}
		return sb.toString().strip();
	}

	private static Map<String, Object> toMilestoneMap(FeatureMilestone m) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("featureKey", m.featureKey());
		map.put("category", m.category());
		map.put("description", m.description());
		map.put("passes", m.passes());
		if (m.verifiedCommitSha() != null) {
			map.put("verifiedCommitSha", m.verifiedCommitSha());
		}
		return map;
	}
}
