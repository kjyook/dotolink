package com.pinpop.placeresolution.api;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

/** Shares one monotonic request deadline across HTTP body decoding and application processing. */
final class PlaceResolutionHttpRequestContext {

	private final long deadlineNanos;

	private final Duration completionGrace;

	private final LongSupplier nanoTime;

	private final AtomicBoolean cancelled = new AtomicBoolean();

	private PlaceResolutionHttpRequestContext(
			long requestStartedNanos,
			Duration requestBudget,
			Duration completionGrace,
			LongSupplier nanoTime) {
		if (requestBudget == null || requestBudget.isZero() || requestBudget.isNegative()
				|| completionGrace == null || completionGrace.isNegative()
				|| nanoTime == null) {
			throw new IllegalArgumentException(
					"positive request budget, nonnegative grace and monotonic clock are required");
		}
		this.deadlineNanos = requestStartedNanos + requestBudget.toNanos();
		this.completionGrace = completionGrace;
		this.nanoTime = nanoTime;
	}

	static PlaceResolutionHttpRequestContext startDefault() {
		return start(
				PlaceResolutionContract.OVERALL_DEADLINE,
				PlaceResolutionHttpContract.ASYNC_COMPLETION_GRACE,
				System::nanoTime);
	}

	static PlaceResolutionHttpRequestContext start(
			Duration requestBudget,
			Duration completionGrace,
			LongSupplier nanoTime) {
		if (nanoTime == null) {
			throw new IllegalArgumentException("monotonic clock is required");
		}
		return new PlaceResolutionHttpRequestContext(
				nanoTime.getAsLong(), requestBudget, completionGrace, nanoTime);
	}

	Duration remainingBudget() {
		long remainingNanos = remainingNanos();
		return remainingNanos <= 0 ? Duration.ZERO : Duration.ofNanos(remainingNanos);
	}

	long asyncTimeoutMillis() {
		long remainingNanos = Math.max(0, remainingNanos());
		long timeoutNanos = remainingNanos + this.completionGrace.toNanos();
		long wholeMillis = TimeUnit.NANOSECONDS.toMillis(timeoutNanos);
		return Math.max(
				1,
				wholeMillis + (timeoutNanos % TimeUnit.MILLISECONDS.toNanos(1) == 0 ? 0 : 1));
	}

	boolean isCancelled() {
		return this.cancelled.get()
				|| Thread.currentThread().isInterrupted()
				|| remainingNanos() <= 0;
	}

	void cancel() {
		this.cancelled.set(true);
	}

	private long remainingNanos() {
		return this.deadlineNanos - this.nanoTime.getAsLong();
	}
}
