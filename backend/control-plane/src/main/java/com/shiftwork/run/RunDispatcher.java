package com.shiftwork.run;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

	RunDispatcher(RunService runs, ServerRunExecutor serverRuns) {
		this.runs = runs;
		this.serverRuns = serverRuns;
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
			serverRuns.dispatchAvailable();
		} catch (RuntimeException exception) {
			LOG.warn("Server runs could not be dispatched ({})", exception.getClass().getSimpleName());
		}
	}
}
