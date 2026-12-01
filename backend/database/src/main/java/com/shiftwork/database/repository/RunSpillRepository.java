package com.shiftwork.database.repository;

import com.shiftwork.domain.AcpModels.RunSpillSummary;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunSpillRepository extends ShiftworkRepository {

	record SpillRecord(
		UUID id,
		UUID companyId,
		UUID runId,
		String streamKind,
		String storageKey,
		long byteSize,
		int lineCount,
		String sha256,
		String previewText,
		String stepId,
		String toolName,
		Instant createdAt,
		Instant expiresAt
	) {
		public RunSpillSummary toSummary() {
			return new RunSpillSummary(
				id, runId, companyId, streamKind, byteSize, lineCount, sha256,
				previewText, stepId, toolName, createdAt, expiresAt
			);
		}
	}

	SpillRecord insert(
		UUID id,
		UUID companyId,
		UUID runId,
		String streamKind,
		String storageKey,
		long byteSize,
		int lineCount,
		String sha256,
		String previewText,
		String stepId,
		String toolName,
		Instant expiresAt
	);

	List<RunSpillSummary> listByRun(UUID companyId, UUID runId);

	Optional<SpillRecord> findById(UUID companyId, UUID runId, UUID spillId);
}
