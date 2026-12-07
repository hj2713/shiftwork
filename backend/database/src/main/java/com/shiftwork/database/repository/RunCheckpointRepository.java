package com.shiftwork.database.repository;

import com.shiftwork.domain.Phase5HarnessModels.RunCheckpoint;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface RunCheckpointRepository {

	RunCheckpoint insertCheckpoint(
		UUID companyId,
		UUID runId,
		int turnNumber,
		String treeSha,
		String baseCommitSha,
		String engineId,
		List<Map<String, Object>> featureMilestones,
		String handoffSummary,
		String workspaceBundleKey,
		long tokensUsed,
		BigDecimal costCents
	);

	Optional<RunCheckpoint> findLatestByRun(UUID runId);

	Optional<RunCheckpoint> findById(UUID checkpointId);

	List<RunCheckpoint> listByRun(UUID runId, int limit);

	void updateRunCheckpointAndTokens(UUID runId, UUID latestCheckpointId, long midRunTokensUsed, String fallbackEngineId);
}
