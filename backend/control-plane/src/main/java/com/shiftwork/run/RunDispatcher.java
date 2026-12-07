package com.shiftwork.run;

import com.shiftwork.task.TaskClarificationService;
import com.shiftwork.task.TaskWakeupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "shiftwork.dispatch.enabled", matchIfMissing = true)
class RunDispatcher {
	private static final Logger LOG = LoggerFactory.getLogger(RunDispatcher.class);
	private static final int BATCH_SIZE = 32;

	private final RunService runs;
	private final ServerRunExecutor serverRuns;
	private final ObjectProvider<TaskWakeupService> wakeupsProvider;
	private final ObjectProvider<TaskClarificationService> clarificationsProvider;

	@Autowired
	RunDispatcher(RunService runs, ServerRunExecutor serverRuns,
		ObjectProvider<TaskWakeupService> wakeupsProvider,
		ObjectProvider<TaskClarificationService> clarificationsProvider,
		ObjectProvider<RunDispatchWakeupBus> wakeupBusProvider) {
		this.runs = runs;
		this.serverRuns = serverRuns;
		this.wakeupsProvider = wakeupsProvider;
		this.clarificationsProvider = clarificationsProvider;
		RunDispatchWakeupBus bus = wakeupBusProvider == null ? null : wakeupBusProvider.getIfAvailable();
		if (bus != null) {
			bus.registerListener(() -> {
				try {
					serverRuns.dispatchAvailable();
				} catch (RuntimeException exception) {
					LOG.warn("Immediate server run dispatch failed ({})", exception.getClass().getSimpleName());
				}
			});
		}
	}

	RunDispatcher(RunService runs, ServerRunExecutor serverRuns,
		ObjectProvider<TaskWakeupService> wakeupsProvider,
		ObjectProvider<TaskClarificationService> clarificationsProvider) {
		this(runs, serverRuns, wakeupsProvider, clarificationsProvider, null);
	}

	RunDispatcher(RunService runs, ServerRunExecutor serverRuns) {
		this(runs, serverRuns, null, null);
	}

	@Scheduled(fixedDelayString = "${shiftwork.dispatch.interval-ms:4000}")
	void dispatch() {
		for (var task : runs.dueTasks(BATCH_SIZE)) {
			try {
				runs.schedule(task);
			} catch (RuntimeException exception) {
				LOG.warn("Task {} could not be scheduled ({})", task.taskId(), exception.getClass().getSimpleName());
			}
		}
		for (var run : runs.pendingDispatches(BATCH_SIZE)) {
			try {
				runs.redispatch(run);
			} catch (RuntimeException exception) {
				LOG.warn("Run {} could not be dispatched ({})", run.runId(), exception.getClass().getSimpleName());
			}
		}
		try {
			TaskClarificationService clarService = clarificationsProvider == null ? null : clarificationsProvider.getIfAvailable();
			if (clarService != null) {
				clarService.escalatePendingUnavailableAgents(BATCH_SIZE);
			}
		} catch (RuntimeException exception) {
			LOG.warn("Pending clarification escalation sweep failed ({})", exception.getClass().getSimpleName());
		}
		try {
			TaskWakeupService wakeupService = wakeupsProvider == null ? null : wakeupsProvider.getIfAvailable();
			if (wakeupService != null) {
				wakeupService.dispatchDueWakeups(BATCH_SIZE);
			}
		} catch (RuntimeException exception) {
			LOG.warn("Task wakeups could not be dispatched ({})", exception.getClass().getSimpleName());
		}
		try {
			serverRuns.dispatchAvailable();
		} catch (RuntimeException exception) {
			LOG.warn("Server runs could not be dispatched ({})", exception.getClass().getSimpleName());
		}
	}
}
