package com.pinpop.placeresolution.infrastructure.kakao;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/** Bootstrap-owned single-thread deadline scheduler for bounded Kakao response bodies. */
public final class KakaoBodyDeadline implements AutoCloseable {

	private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(5);

	private final ScheduledThreadPoolExecutor scheduler;
	private final AtomicInteger active = new AtomicInteger();
	private final AtomicBoolean closed = new AtomicBoolean();
	private boolean closeComplete;

	public KakaoBodyDeadline() {
		this.scheduler = new ScheduledThreadPoolExecutor(1, daemonFactory());
		this.scheduler.setRemoveOnCancelPolicy(true);
		this.scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
	}

	Ticket schedule(long deadlineNanos, LongSupplier nanoTime, Runnable callback) {
		Objects.requireNonNull(nanoTime, "nanoTime");
		Objects.requireNonNull(callback, "callback");
		if (this.closed.get()) {
			throw new IllegalStateException("Kakao body deadline scheduler is closed");
		}
		long delay = Math.max(0L, deadlineNanos - nanoTime.getAsLong());
		this.active.incrementAndGet();
		Ticket ticket = new Ticket();
		try {
			ticket.future = this.scheduler.schedule(() -> {
				if (!ticket.finish()) {
					return;
				}
				callback.run();
			}, delay, TimeUnit.NANOSECONDS);
			return ticket;
		}
		catch (RuntimeException failure) {
			ticket.finish();
			throw failure;
		}
	}

	int activeTimers() {
		return this.active.get();
	}

	int queuedTimers() {
		return this.scheduler.getQueue().size();
	}

	@Override
	public synchronized void close() {
		if (this.closeComplete) {
			return;
		}
		if (this.closed.compareAndSet(false, true)) {
			this.scheduler.shutdownNow();
		}
		try {
			if (!this.scheduler.awaitTermination(
					SHUTDOWN_GRACE.toNanos(), TimeUnit.NANOSECONDS)) {
				throw new IllegalStateException("Kakao body deadline scheduler did not terminate");
			}
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(
					"interrupted while closing Kakao body deadline scheduler", exception);
		}
		if (this.active.get() != 0 || !this.scheduler.getQueue().isEmpty()) {
			throw new IllegalStateException("Kakao body deadline timers did not drain");
		}
		this.closeComplete = true;
	}

	final class Ticket {

		private final AtomicBoolean active = new AtomicBoolean(true);
		private volatile ScheduledFuture<?> future;

		void cancel() {
			if (!finish()) {
				return;
			}
			ScheduledFuture<?> scheduled = this.future;
			if (scheduled != null) {
				scheduled.cancel(false);
			}
		}

		private boolean finish() {
			if (!this.active.compareAndSet(true, false)) {
				return false;
			}
			KakaoBodyDeadline.this.active.decrementAndGet();
			return true;
		}
	}

	private static ThreadFactory daemonFactory() {
		return runnable -> {
			Thread thread = Thread.ofPlatform()
					.name("pinpop-kakao-body-deadline")
					.daemon(true)
					.unstarted(runnable);
			return thread;
		};
	}
}
