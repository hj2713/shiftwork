package com.shiftwork.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Domain models for Phase 3 headless web verification, frozen sprint contracts,
 * fresh-context independent evaluation rounds, and sandboxed HTML preview sessions.
 */
public final class VerificationModels {

	private VerificationModels() {}

	public enum VerificationLifecycleStatus {
		NONE,
		PENDING,
		RUNNING,
		PASSED,
		FAILED
	}

	public record SprintCriterion(
		String id,
		String title,
		String description,
		String category,
		boolean required
	) {}

	public record FrozenSprintContract(
		UUID contractId,
		UUID companyId,
		UUID taskId,
		UUID runId,
		int contractVersion,
		String contractHash,
		List<SprintCriterion> criteria,
		Instant frozenAt
	) {
		public FrozenSprintContract {
			criteria = criteria == null ? List.of() : List.copyOf(criteria);
		}
	}

	public record ViewportCheckResult(
		String route,
		String viewport,
		int width,
		int height,
		int httpStatus,
		boolean passed,
		int consoleErrorCount,
		int pageErrorCount,
		int failedAssetCount,
		int brokenImageCount,
		boolean horizontalOverflow,
		int scrollWidth,
		int innerWidth,
		List<String> consoleErrors,
		List<String> pageErrors,
		List<String> failedAssets,
		UUID screenshotArtifactId,
		String screenshotUrl
	) {
		public ViewportCheckResult {
			consoleErrors = consoleErrors == null ? List.of() : List.copyOf(consoleErrors);
			pageErrors = pageErrors == null ? List.of() : List.copyOf(pageErrors);
			failedAssets = failedAssets == null ? List.of() : List.copyOf(failedAssets);
		}
	}

	public record VerificationArtifactSummary(
		UUID artifactId,
		UUID verificationId,
		UUID runId,
		UUID companyId,
		String route,
		String viewport,
		String contentType,
		long byteSize,
		String sha256,
		String downloadUrl,
		Instant createdAt
	) {}

	public record RunVerificationRecord(
		UUID verificationId,
		UUID companyId,
		UUID runId,
		UUID taskId,
		String toolName,
		VerificationLifecycleStatus status,
		String entryPath,
		List<String> routes,
		List<ViewportCheckResult> checks,
		int consoleErrorCount,
		int pageErrorCount,
		int failedAssetCount,
		int brokenImageCount,
		int overflowCount,
		String summary,
		List<VerificationArtifactSummary> artifacts,
		Instant createdAt,
		Instant completedAt
	) {
		public RunVerificationRecord {
			routes = routes == null ? List.of() : List.copyOf(routes);
			checks = checks == null ? List.of() : List.copyOf(checks);
			artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
		}
	}

	public record CriterionEvaluationResult(
		String criterionId,
		String status,
		String evidence,
		String notes
	) {}

	public record EvaluationFinding(
		String severity,
		String route,
		String viewport,
		String title,
		String reproductionSteps
	) {}

	public record RunEvaluationRound(
		UUID evaluationId,
		UUID companyId,
		UUID runId,
		UUID taskId,
		UUID contractId,
		int roundNumber,
		VerificationLifecycleStatus status,
		String evaluatorSessionId,
		String evaluatorEngineId,
		List<CriterionEvaluationResult> criteriaResults,
		List<EvaluationFinding> findings,
		String summary,
		Instant createdAt,
		Instant completedAt
	) {
		public RunEvaluationRound {
			criteriaResults = criteriaResults == null ? List.of() : List.copyOf(criteriaResults);
			findings = findings == null ? List.of() : List.copyOf(findings);
		}
	}

	public record RunVerificationSummary(
		UUID companyId,
		UUID runId,
		UUID taskId,
		VerificationLifecycleStatus verificationStatus,
		VerificationLifecycleStatus evaluationStatus,
		int evaluationRoundsCount,
		boolean verifiedInBrowser,
		RunVerificationRecord latestVerification,
		FrozenSprintContract frozenContract,
		List<RunEvaluationRound> evaluationRounds
	) {
		public RunVerificationSummary {
			evaluationRounds = evaluationRounds == null ? List.of() : List.copyOf(evaluationRounds);
		}
	}

	public record PreviewSessionInfo(
		UUID companyId,
		UUID runId,
		String previewToken,
		Instant expiresAt,
		String entryUrl,
		String baseUrl,
		String branchName,
		String commitSha,
		String entryPath,
		String status
	) {}
}
