package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProviderConnectionResolver {

	EffectiveConnectionResolution inspect(ResolutionContext context);

	Optional<ResolvedCredential> resolveForExecution(ResolutionContext context);

	record ResolutionContext(
		UUID companyId,
		UUID agentId,
		UUID responsibleUserId,
		UUID departmentId,             // Nullable (Phase 3+)
		UUID agentOverrideConnectionId,// Nullable
		UUID runOverrideConnectionId,  // Nullable
		ProviderKind preferredProvider,
		boolean allowManualFallback
	) {}

	enum ResolutionTier {
		TASK_OVERRIDE,
		AGENT_OVERRIDE,
		DEPARTMENT_POOL,
		RESPONSIBLE_USER_DEFAULT,
		COMPANY_SHARED_POOL,
		MANUAL_FALLBACK
	}

	record ConnectionResolutionStep(
		ResolutionTier tier,
		boolean matched,
		UUID connectionId,       // Nullable
		String connectionLabel,  // Nullable; never contains secret material
		String reason            // e.g. "MATCHED", "NOT_SET", "USER_BOUNDARY_BLOCKED", "RATE_LIMITED", "RUNNER_OFFLINE"
	) {}

	record EffectiveConnectionResolution(
		ConnectionSummary resolvedConnection, // Nullable for MANUAL_FALLBACK or blocked; zero secret material
		ResolutionTier winningTier,
		String credentialOwnerLabel,
		BillingModel billingModel,
		String blockedReason,                 // Nullable when executionReady
		List<ConnectionResolutionStep> trace
	) {}

	record ConnectionSummary(
		UUID id,
		UUID companyId,
		UUID ownerUserId,
		String ownerDisplayName,
		String label,
		ProviderKind provider,
		ConnectionAuthKind authKind,
		ConnectionScope scope,
		ConnectionHealth health,
		String maskedKeyLast4,
		String baseUrl,
		UUID runnerId,
		String runnerName,
		Instant rateLimitResetAt,
		Instant lastVerifiedAt,
		RunFailureKind lastErrorKind,
		String lastErrorMessage,
		RuntimeCapabilities capabilities,
		Instant createdAt,
		Instant updatedAt
	) {}

	/** Internal backend-only credential payload; NEVER serialize to HTTP responses or logs. */
	record ResolvedCredential(
		UUID connectionId,
		ResolutionTier tier,
		ProviderKind provider,
		ConnectionAuthKind authKind,
		ConnectionScope scope,
		BillingModel billingModel,
		UUID ownerUserId,
		UUID boundRunnerId,
		String modelOverride,
		String decryptedSecret,       // Nullable (null for LOCAL_CHATGPT_SUBSCRIPTION & MANUAL_HANDOFF)
		String baseUrlOverride,       // Nullable (Phase 4 custom endpoints)
		RuntimeCapabilities capabilities
	) {
		@Override
		public String toString() {
			return "ResolvedCredential[connectionId=" + connectionId + "]";
		}
	}
}
