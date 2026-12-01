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

	/** Immutable execution context captured when the owner starts the run. */
	public record RunPayload(UUID runId, UUID companyId, UUID agentId, UUID taskId, String taskKey,
		String title, String compiledInstructions, String promptBody, ProviderKind provider, ConnectionAuthKind authKind,
		String model, ThinkingEffort thinkingEffort, boolean webSearchEnabled, int timeoutSec, int graceSec) {}
}
