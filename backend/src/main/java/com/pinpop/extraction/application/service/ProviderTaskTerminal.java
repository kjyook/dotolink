package com.pinpop.extraction.application.service;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tracks a submitted provider task independently of {@code Future} publication. A task cancelled
 * while it is still queued never invokes its callable, so its terminal signal must be completed by
 * the cancelling thread. Once the callable has started, only its {@code finally} block may drain
 * the signal.
 */
final class ProviderTaskTerminal {

	private static final int QUEUED = 0;
	private static final int RUNNING = 1;
	private static final int TERMINAL = 2;

	private final AtomicInteger state = new AtomicInteger(QUEUED);
	private final CountDownLatch drained = new CountDownLatch(1);

	boolean start() {
		return this.state.compareAndSet(QUEUED, RUNNING);
	}

	void finish() {
		if (this.state.compareAndSet(RUNNING, TERMINAL)) {
			this.drained.countDown();
		}
	}

	void cancelBeforeStart() {
		if (this.state.compareAndSet(QUEUED, TERMINAL)) {
			this.drained.countDown();
		}
	}

	void await(Duration bound, String timeoutMessage) {
		boolean interrupted = false;
		long deadline = saturatedAdd(System.nanoTime(), bound.toNanos());
		while (this.drained.getCount() != 0) {
			long remaining = deadline - System.nanoTime();
			if (remaining <= 0) {
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
				throw new IllegalStateException(timeoutMessage);
			}
			try {
				if (this.drained.await(remaining, TimeUnit.NANOSECONDS)) {
					break;
				}
			}
			catch (InterruptedException exception) {
				interrupted = true;
			}
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException ignored) {
			return Long.MAX_VALUE;
		}
	}
}
