package com.shiftwork.run;

import com.shiftwork.audit.core.AuditService;
import com.shiftwork.database.repository.WatchdogInterventionRepository;
import com.shiftwork.database.repository.WatchdogInterventionRepository.ActiveRunWatchdogSnapshot;
import com.shiftwork.domain.Phase4HarnessModels.SteeringCommandKind;
import com.shiftwork.domain.Phase5HarnessModels.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Independent Progress Watchdog: inspects active runs for no-progress error loops
 * and runaway token/cost burn, applying a structured intervention ladder
 * (STEER_HINT -> ESCALATE_PAUSE -> HALT_SNAPSHOT).
 */
@Service
public class RunWatchdogService {

	public static final int IDENTICAL_ERROR_LOOP_THRESHOLD = 3;
	public static final long DEFAULT_MAX_RUN_TOKENS = 500_000L;
	public static final long DEFAULT_MAX_RUN_COST_CENTS = 500L;

	private final WatchdogInterventionRepository repo;
	private final AuditService audit;

	@Autowired(required = false)
	private Phase4HarnessService phase4Harness;

	@Autowired(required = false)
	private RunCheckpointService checkpoints;

	@Autowired(required = false)
	@org.springframework.context.annotation.Lazy
	private RunService runService;

	public RunWatchdogService(WatchdogInterventionRepository repo, AuditService audit) {
		this.repo = repo;
		this.audit = audit;
	}

	@Scheduled(fixedDelayString = "${shiftwork.watchdog.interval-ms:15000}")
	public void sweepActiveRuns() {
		for (ActiveRunWatchdogSnapshot run : repo.listActiveRunsForWatchdog()) {
			try {
				evaluateSnapshot(run);
			} catch (Exception ignored) {
				// Keep watchdog sweep resilient
			}
		}
	}

	public Optional<WatchdogIntervention> evaluateRunNow(UUID runId) {
		return repo.listActiveRunsForWatchdog().stream()
			.filter(r -> runId.equals(r.runId()))
			.findFirst()
			.flatMap(this::evaluateSnapshot);
	}

	public List<WatchdogIntervention> listByRun(UUID runId) {
		return repo.listByRun(runId);
	}

	public List<WatchdogIntervention> listByCompany(UUID companyId, int limit) {
		return repo.listByCompany(companyId, limit);
	}

	Optional<WatchdogIntervention> evaluateSnapshot(ActiveRunWatchdogSnapshot run) {
		Optional<WatchdogTriggerKind> trigger = detectTrigger(run);
		if (trigger.isEmpty()) {
			return Optional.empty();
		}
		int steerCount = repo.countByRunAndAction(run.runId(), WatchdogAction.STEER_HINT);
		int pauseCount = repo.countByRunAndAction(run.runId(), WatchdogAction.ESCALATE_PAUSE);
		int haltCount = repo.countByRunAndAction(run.runId(), WatchdogAction.HALT_SNAPSHOT);
		if (haltCount > 0) {
			return Optional.empty();
		}

		WatchdogTriggerKind kind = trigger.get();
		if (steerCount == 0 && kind != WatchdogTriggerKind.BUDGET_BURN) {
			if (phase4Harness != null) {
				phase4Harness.enqueueSteering(
					run.companyId(), run.runId(), SteeringCommandKind.STEER,
					"[Watchdog] Detected " + kind.name() + ". Stop repeating the same failing command; inspect the root cause or switch approach.",
					null, true
				);
			}
			return Optional.of(recordAndAudit(run, kind, WatchdogAction.STEER_HINT,
				Map.of("reason", "Repeated identical errors detected"), null));
		}

		if (pauseCount == 0) {
			UUID checkpointId = captureWatchdogCheckpoint(run, "Watchdog escalated pause due to " + kind.name());
			if (runService != null) {
				runService.pauseRunForWatchdog(run.companyId(), run.runId(),
					"Watchdog paused run after " + kind.name());
			}
			return Optional.of(recordAndAudit(run, kind, WatchdogAction.ESCALATE_PAUSE,
				Map.of("reason", "Paused for human guidance"), checkpointId));
		}

		UUID checkpointId = captureWatchdogCheckpoint(run, "Watchdog halted run before runaway spend: " + kind.name());
		if (phase4Harness != null) {
			phase4Harness.enqueueSteering(
				run.companyId(), run.runId(), SteeringCommandKind.STOP,
				"Watchdog halted run after repeated " + kind.name(),
				null, true
			);
		}
		if (runService != null) {
			runService.haltRunForWatchdog(run.companyId(), run.runId(),
				"Watchdog halted run cleanly with checkpoint after " + kind.name());
		}
		return Optional.of(recordAndAudit(run, kind, WatchdogAction.HALT_SNAPSHOT,
			Map.of("reason", "Halted with neutral checkpoint"), checkpointId));
	}

	private Optional<WatchdogTriggerKind> detectTrigger(ActiveRunWatchdogSnapshot run) {
		long costCents = repo.sumRecentCostCentsForRun(run.runId());
		if (run.midRunTokensUsed() >= DEFAULT_MAX_RUN_TOKENS || costCents >= DEFAULT_MAX_RUN_COST_CENTS) {
			return Optional.of(WatchdogTriggerKind.BUDGET_BURN);
		}
		List<String> recentErrors = repo.listRecentToolErrorsForRun(run.runId(), 10);
		if (recentErrors.size() >= IDENTICAL_ERROR_LOOP_THRESHOLD) {
			Map<String, Integer> counts = new HashMap<>();
			for (String err : recentErrors) {
				String norm = normalizeError(err);
				if (norm.isEmpty()) continue;
				int next = counts.getOrDefault(norm, 0) + 1;
				counts.put(norm, next);
				if (next >= IDENTICAL_ERROR_LOOP_THRESHOLD) {
					return Optional.of(WatchdogTriggerKind.NO_PROGRESS_LOOP);
				}
			}
		}
		return Optional.empty();
	}

	private UUID captureWatchdogCheckpoint(ActiveRunWatchdogSnapshot run, String summary) {
		if (checkpoints == null) return null;
		try {
			return checkpoints.captureCheckpoint(
				run.companyId(), run.runId(), 0, null, null, "", summary, null,
				run.midRunTokensUsed(), BigDecimal.ZERO
			).id();
		} catch (Exception ignored) {
			return null;
		}
	}

	private WatchdogIntervention recordAndAudit(
		ActiveRunWatchdogSnapshot run,
		WatchdogTriggerKind trigger,
		WatchdogAction action,
		Map<String, Object> details,
		UUID checkpointId
	) {
		WatchdogIntervention saved = repo.recordIntervention(
			run.companyId(), run.runId(), trigger, action, details, checkpointId
		);
		audit.record(run.companyId(), run.agentId(), run.runId(), null,
			"run.watchdog." + action.name().toLowerCase(Locale.ROOT),
			"TASK_RUN", run.runId(),
			"Watchdog " + action.name() + " triggered by " + trigger.name());
		return saved;
	}

	private static String normalizeError(String raw) {
		if (raw == null) return "";
		return raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
	}
}
