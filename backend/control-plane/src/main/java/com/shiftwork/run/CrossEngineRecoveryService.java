package com.shiftwork.run;

import com.shiftwork.adapter.acp.AcpEngineRegistry;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.company.CompanyWorkspaceService;
import com.shiftwork.domain.ConnectionAuthKind;
import com.shiftwork.domain.Phase5HarnessModels.RunCheckpoint;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Coordinates cross-engine checkpoint recovery using neutral git write-tree snapshots
 * and serialized milestone/handoff state while respecting provider ToS boundaries.
 */
@Service
public class CrossEngineRecoveryService {

	private final RunCheckpointService checkpoints;

	@Autowired(required = false)
	private CompanyWorkspaceService workspaces;

	public record HandoffContext(
		RunCheckpoint checkpoint,
		String targetEngineId,
		String handoffPrompt
	) {}

	public CrossEngineRecoveryService(RunCheckpointService checkpoints) {
		this.checkpoints = checkpoints;
	}

	public Optional<String> selectFallbackEngine(
		String currentEngineId,
		ConnectionAuthKind authKind,
		String configuredFallbackEngineId,
		boolean serverExecution
	) {
		if (serverExecution && AcpEngineRegistry.isConsumerOAuthForbiddenOnServer(authKind)) {
			return Optional.empty();
		}
		if (!TextUtils.isBlank(configuredFallbackEngineId)
			&& !configuredFallbackEngineId.equals(currentEngineId)
			&& AcpEngineRegistry.find(configuredFallbackEngineId).isPresent()) {
			return Optional.of(configuredFallbackEngineId);
		}
		if (authKind == ConnectionAuthKind.SERVER_API_KEY) {
			String candidate = "codex-acp".equals(currentEngineId) ? "claude-agent-acp" : "codex-acp";
			return Optional.of(candidate);
		}
		return Optional.empty();
	}

	public HandoffContext prepareCheckpointHandoff(
		UUID companyId,
		UUID runId,
		String failedEngineId,
		String targetEngineId,
		String reason
	) {
		RunCheckpoint checkpoint = checkpoints.findLatestByRun(runId)
			.orElseGet(() -> checkpoints.captureCheckpoint(
				companyId, runId, 0, null, null, failedEngineId, reason, null, 0L, BigDecimal.ZERO
			));
		if (workspaces != null && !TextUtils.isBlank(checkpoint.treeSha())
			&& !"0000000000000000000000000000000000000000".equals(checkpoint.treeSha())) {
			try {
				workspaces.restoreWorktreeSnapshot(companyId, runId, checkpoint.treeSha());
			} catch (Exception ignored) {
				// Remote/runner worktrees restore from checkpoint treeSha on claim
			}
		}
		String prompt = checkpoints.buildCrossEngineHandoffPrompt(checkpoint, targetEngineId);
		return new HandoffContext(checkpoint, targetEngineId, prompt);
	}
}
