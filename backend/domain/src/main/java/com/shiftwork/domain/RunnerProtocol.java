package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class RunnerProtocol {
	private RunnerProtocol() {}

	public record Principal(UUID runnerId, UUID ownerUserId, UUID companyId) {}

	public record Device(String name, String hostname, String osLabel, String cliVersion,
		List<ProviderKind> detectedProviders, List<ConnectionAuthKind> supportedAuthKinds) {}

	public record Runner(UUID id, UUID companyId, UUID ownerUserId, String name, String hostname, String osLabel,
		String cliVersion, String tokenPrefix, String status, List<ProviderKind> detectedProviders,
		List<ConnectionAuthKind> supportedAuthKinds, Instant lastHeartbeatAt, Instant createdAt) {}

	public record PairingStatus(UUID pairingCodeId, String status, UUID runnerId, Instant expiresAt) {}

	public record WorkspaceContext(String mode, String baseBranch, String baseCommitSha, String runBranch,
		String workspaceId) {}

	public record AcpExecutionContext(String engineId, String resumeSessionId, String mcpBridgeToken,
		int maxSpillInlineBytes, boolean allowWorkspaceWrite) {
		public AcpExecutionContext(String engineId, String resumeSessionId, String mcpBridgeToken,
			int maxSpillInlineBytes) {
			this(engineId, resumeSessionId, mcpBridgeToken, maxSpillInlineBytes, true);
		}
	}

	/** Immutable execution context captured when the owner starts the run. */
	public record RunPayload(UUID runId, UUID companyId, UUID agentId, UUID taskId, String taskKey,
		String title, String compiledInstructions, String promptBody, ProviderKind provider, ConnectionAuthKind authKind,
		String model, ThinkingEffort thinkingEffort, boolean webSearchEnabled, int timeoutSec, int graceSec,
		WorkspaceContext workspace, AcpExecutionContext acp) {
		public RunPayload(UUID runId, UUID companyId, UUID agentId, UUID taskId, String taskKey,
			String title, String compiledInstructions, String promptBody, ProviderKind provider, ConnectionAuthKind authKind,
			String model, ThinkingEffort thinkingEffort, boolean webSearchEnabled, int timeoutSec, int graceSec,
			WorkspaceContext workspace) {
			this(runId, companyId, agentId, taskId, taskKey, title, compiledInstructions, promptBody, provider, authKind,
				model, thinkingEffort, webSearchEnabled, timeoutSec, graceSec, workspace, null);
		}

		public RunPayload(UUID runId, UUID companyId, UUID agentId, UUID taskId, String taskKey,
			String title, String compiledInstructions, String promptBody, ProviderKind provider, ConnectionAuthKind authKind,
			String model, ThinkingEffort thinkingEffort, boolean webSearchEnabled, int timeoutSec, int graceSec) {
			this(runId, companyId, agentId, taskId, taskKey, title, compiledInstructions, promptBody, provider, authKind,
				model, thinkingEffort, webSearchEnabled, timeoutSec, graceSec, null, null);
		}

		public RunPayload withWorkspace(WorkspaceContext workspaceContext) {
			return new RunPayload(runId, companyId, agentId, taskId, taskKey, title, compiledInstructions, promptBody,
				provider, authKind, model, thinkingEffort, webSearchEnabled, timeoutSec, graceSec, workspaceContext, acp);
		}

		public RunPayload withAcp(AcpExecutionContext acpContext) {
			return new RunPayload(runId, companyId, agentId, taskId, taskKey, title, compiledInstructions, promptBody,
				provider, authKind, model, thinkingEffort, webSearchEnabled, timeoutSec, graceSec, workspace, acpContext);
		}
	}
}
