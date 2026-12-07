package com.shiftwork.database.repository;

import com.shiftwork.domain.Phase5HarnessModels.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface WatchdogInterventionRepository {

	WatchdogIntervention recordIntervention(
		UUID companyId,
		UUID runId,
		WatchdogTriggerKind triggerKind,
		WatchdogAction actionTaken,
		Map<String, Object> details,
		UUID checkpointId
	);

	List<WatchdogIntervention> listByRun(UUID runId);

	List<WatchdogIntervention> listByCompany(UUID companyId, int limit);

	int countByRunAndAction(UUID runId, WatchdogAction action);

	List<ActiveRunWatchdogSnapshot> listActiveRunsForWatchdog();

	List<String> listRecentToolErrorsForRun(UUID runId, int limit);

	long sumRecentCostCentsForRun(UUID runId);

	record ActiveRunWatchdogSnapshot(
		UUID runId,
		UUID companyId,
		UUID agentId,
		UUID taskId,
		String taskTitle,
		String executionTarget,
		String fallbackEngineId,
		long midRunTokensUsed,
		java.time.Instant startedAt
	) {}
}
