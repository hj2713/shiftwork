package com.shiftwork.database.repository;

import com.shiftwork.domain.VerificationModels.CriterionEvaluationResult;
import com.shiftwork.domain.VerificationModels.EvaluationFinding;
import com.shiftwork.domain.VerificationModels.FrozenSprintContract;
import com.shiftwork.domain.VerificationModels.RunEvaluationRound;
import com.shiftwork.domain.VerificationModels.RunVerificationRecord;
import com.shiftwork.domain.VerificationModels.SprintCriterion;
import com.shiftwork.domain.VerificationModels.VerificationArtifactSummary;
import com.shiftwork.domain.VerificationModels.VerificationLifecycleStatus;
import com.shiftwork.domain.VerificationModels.ViewportCheckResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VerificationRepository extends ShiftworkRepository {

	record ArtifactRecord(
		UUID id,
		UUID companyId,
		UUID runId,
		UUID verificationId,
		String route,
		String viewport,
		String contentType,
		String storageKey,
		long byteSize,
		String sha256,
		Instant createdAt
	) {
		public VerificationArtifactSummary toSummary(String downloadUrl) {
			return new VerificationArtifactSummary(
				id, verificationId, runId, companyId, route, viewport,
				contentType, byteSize, sha256, downloadUrl, createdAt
			);
		}
	}

	FrozenSprintContract insertOrGetContract(
		UUID companyId,
		UUID taskId,
		UUID runId,
		int contractVersion,
		String contractHash,
		List<SprintCriterion> criteria
	);

	Optional<FrozenSprintContract> findContractByRun(UUID companyId, UUID runId);

	RunVerificationRecord insertVerification(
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
		Instant completedAt
	);

	ArtifactRecord insertArtifact(
		UUID artifactId,
		UUID companyId,
		UUID runId,
		UUID verificationId,
		String route,
		String viewport,
		String contentType,
		String storageKey,
		long byteSize,
		String sha256
	);

	Optional<RunVerificationRecord> findLatestVerification(UUID companyId, UUID runId);

	List<ArtifactRecord> listArtifactsByVerification(UUID companyId, UUID runId, UUID verificationId);

	Optional<ArtifactRecord> findArtifactById(UUID companyId, UUID runId, UUID artifactId);

	RunEvaluationRound upsertEvaluationRound(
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
		Instant completedAt
	);

	List<RunEvaluationRound> listEvaluationsByRun(UUID companyId, UUID runId);

	void updateRunVerificationStatus(UUID companyId, UUID runId, VerificationLifecycleStatus status);

	void updateRunEvaluationStatus(UUID companyId, UUID runId, VerificationLifecycleStatus status, int roundsCount);
}
