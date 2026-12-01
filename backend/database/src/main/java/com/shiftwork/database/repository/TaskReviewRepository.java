package com.shiftwork.database.repository;

import com.shiftwork.domain.TaskParticipantType;
import com.shiftwork.domain.TaskPhase4Models.TaskReviewDecision;
import com.shiftwork.domain.TaskReviewOutcome;
import java.util.List;
import java.util.UUID;

public interface TaskReviewRepository extends ShiftworkRepository {

	List<TaskReviewDecision> listByTask(UUID companyId, UUID taskId, int currentContractVersion);

	TaskReviewDecision recordDecision(
		UUID companyId,
		UUID taskId,
		UUID runId,
		UUID workProductId,
		int contractVersion,
		TaskParticipantType reviewerType,
		UUID reviewerUserId,
		UUID reviewerAgentId,
		String reviewerLabel,
		TaskReviewOutcome outcome,
		String note
	);
}
