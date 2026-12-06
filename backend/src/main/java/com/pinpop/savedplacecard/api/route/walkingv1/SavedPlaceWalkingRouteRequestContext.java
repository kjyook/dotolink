package com.pinpop.savedplacecard.api.route.walkingv1;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.savedplacecard.application.port.in.route.walkingv1.WalkingRouteCancellationSignal;

public final class SavedPlaceWalkingRouteRequestContext
		implements WalkingRouteCancellationSignal {

	private final long deadlineNanos;
	private final AtomicBoolean cancelled = new AtomicBoolean();

	public SavedPlaceWalkingRouteRequestContext(Duration deadline) {
		if (deadline == null || deadline.isZero() || deadline.isNegative()) {
			throw new IllegalArgumentException("walking route deadline must be positive");
		}
		long now = System.nanoTime();
		long nanos;
		try {
			nanos = deadline.toNanos();
			this.deadlineNanos = Math.addExact(now, nanos);
		}
		catch (ArithmeticException overflow) {
			throw new IllegalArgumentException("walking route deadline is too large", overflow);
		}
	}

	public long deadlineNanos() {
		return this.deadlineNanos;
	}

	public long timeoutMillis() {
		long remainingNanos = Math.max(0L, remainingNanos());
		long wholeMillis = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
		return Math.max(1L, wholeMillis
				+ (remainingNanos % TimeUnit.MILLISECONDS.toNanos(1) == 0 ? 0 : 1));
	}

	Duration remainingBudget() {
		long remainingNanos = remainingNanos();
		return remainingNanos <= 0L ? Duration.ZERO : Duration.ofNanos(remainingNanos);
	}

	@Override
	public boolean isCancelled() {
		return this.cancelled.get() || Thread.currentThread().isInterrupted()
				|| remainingNanos() <= 0;
	}

	public void cancel() {
		this.cancelled.set(true);
	}

	private long remainingNanos() {
		return this.deadlineNanos - System.nanoTime();
	}
}
