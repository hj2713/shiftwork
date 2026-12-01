package com.shiftwork.database.repository;

import com.shiftwork.domain.TaskActorType;
import com.shiftwork.domain.TaskPhase4Models.ExternalObjectRef;
import com.shiftwork.domain.TaskPhase4Models.TaskDiffStat;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProduct;
import com.shiftwork.domain.TaskPhase4Models.TaskWorkProductSummaryCounts;
import com.shiftwork.domain.TaskWorkProductProvider;
import com.shiftwork.domain.TaskWorkProductStatus;
import com.shiftwork.domain.TaskWorkProductType;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface TaskWorkProductRepository extends ShiftworkRepository {

	record UpsertWorkProduct(
		UUID companyId,
		UUID taskId,
		UUID runId,
		UUID externalObjectId,
		TaskWorkProductType productType,
		TaskWorkProductProvider provider,
		String externalId,
		String title,
		String url,
		String branchName,
		String commitSha,
		String baseCommitSha,
		TaskDiffStat diffStat,
		TaskWorkProductStatus status,
		boolean isPrimary,
		Map<String, Object> metadata,
		TaskActorType createdByType,
		UUID createdByUserId,
		UUID createdByAgentId
	) {}

	List<TaskWorkProduct> listByTask(UUID companyId, UUID taskId);

	Optional<TaskWorkProduct> findById(UUID companyId, UUID taskId, UUID workProductId);

	TaskWorkProductSummaryCounts summarizeByTask(UUID companyId, UUID taskId);

	ExternalObjectRef upsertExternalObject(
		UUID companyId,
		String provider,
		String objectType,
		String externalId,
		String url,
		String title,
		String state,
		String reviewState,
		Map<String, Object> rawSummary
	);

	TaskWorkProduct upsert(UpsertWorkProduct input);

	Optional<TaskWorkProduct> update(
		UUID companyId,
		UUID taskId,
		UUID workProductId,
		String title,
		String url,
		TaskWorkProductStatus status,
		Boolean isPrimary,
		TaskDiffStat diffStat,
		Map<String, Object> metadata
	);

	int updateStatusForRun(UUID companyId, UUID taskId, UUID runId, TaskWorkProductStatus status);

	boolean delete(UUID companyId, UUID taskId, UUID workProductId);
}
