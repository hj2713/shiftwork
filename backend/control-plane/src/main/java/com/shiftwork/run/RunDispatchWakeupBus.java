package com.shiftwork.run;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Coalesced event-driven dispatch wakeup bus so interactive chat runs, thread-subscription
 * wakeups, and steering resumes dispatch immediately on commit instead of waiting for the
 * periodic 4s {@link RunDispatcher} sweep.
 */
@Component
public class RunDispatchWakeupBus {

	private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
	private final AtomicBoolean pending = new AtomicBoolean(false);
	private final AtomicLong wakeCount = new AtomicLong(0);
	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

	public void registerListener(Runnable listener) {
		if (listener != null) {
			listeners.add(listener);
		}
	}

	public void requestWakeupAfterCommit() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					triggerImmediate();
				}
			});
			return;
		}
		triggerImmediate();
	}

	public void triggerImmediate() {
		wakeCount.incrementAndGet();
		if (!pending.compareAndSet(false, true)) {
			return;
		}
		executor.execute(() -> {
			try {
				while (pending.getAndSet(false)) {
					for (Runnable listener : listeners) {
						try {
							listener.run();
						} catch (RuntimeException ignored) {}
					}
				}
			} finally {
				pending.set(false);
			}
		});
	}

	public long wakeCount() {
		return wakeCount.get();
	}
}
