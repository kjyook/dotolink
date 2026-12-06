package com.pinpop.extraction.application.port.in;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Owns the monotonic deadline and cancellation state shared by the HTTP and provider phases of one
 * preview request.
 */
public final class ExtractionRequestContext {

	public static final Duration APPROVED_DEADLINE = Duration.ofSeconds(90);
	public static final Duration APPROVED_MINIMUM_PROVIDER_START_BUDGET =
			Duration.ofSeconds(85);

	private final long deadlineNanos;
	private final Duration minimumProviderStartBudget;
	private final LongSupplier nanoTime;
	private final AtomicBoolean canceled = new AtomicBoolean();
	private final AtomicReference<Future<?>> providerTask = new AtomicReference<>();

	private ExtractionRequestContext(
			long requestStartedNanos,
			Duration requestBudget,
			Duration minimumProviderStartBudget,
			LongSupplier nanoTime) {
		if (requestBudget == null || requestBudget.isZero() || requestBudget.isNegative()
				|| minimumProviderStartBudget == null
				|| minimumProviderStartBudget.isNegative()
				|| minimumProviderStartBudget.compareTo(requestBudget) > 0
				|| nanoTime == null) {
			throw new IllegalArgumentException(
					"request and provider budgets plus a monotonic clock are required");
		}
		this.deadlineNanos = Math.addExact(requestStartedNanos, requestBudget.toNanos());
		this.minimumProviderStartBudget = minimumProviderStartBudget;
		this.nanoTime = nanoTime;
	}

	public static ExtractionRequestContext startDefault() {
		return start(
				APPROVED_DEADLINE,
				APPROVED_MINIMUM_PROVIDER_START_BUDGET,
				System::nanoTime);
	}

	/**
	 * Explicit factory used by deterministic tests and bounded async lifecycle tests.
	 */
	public static ExtractionRequestContext start(
			Duration requestBudget,
			LongSupplier nanoTime) {
		return start(
				requestBudget,
				APPROVED_MINIMUM_PROVIDER_START_BUDGET,
				nanoTime);
	}

	/**
	 * Explicit policy seam for deterministic tests. Production wiring always uses the approved
	 * 90-second request and 85-second provider-start budgets.
	 */
	public static ExtractionRequestContext start(
			Duration requestBudget,
			Duration minimumProviderStartBudget,
			LongSupplier nanoTime) {
		if (nanoTime == null) {
			throw new IllegalArgumentException("monotonic clock is required");
		}
		return new ExtractionRequestContext(
				nanoTime.getAsLong(),
				requestBudget,
				minimumProviderStartBudget,
				nanoTime);
	}

	public Duration remainingBudget() {
		long remainingNanos = remainingNanos();
		return remainingNanos <= 0 ? Duration.ZERO : Duration.ofNanos(remainingNanos);
	}

	public long timeoutMillis() {
		long remainingNanos = remainingNanos();
		if (remainingNanos <= 0) {
			return 1;
		}
		long wholeMillis = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
		return Math.max(
				1,
				wholeMillis + (remainingNanos % TimeUnit.MILLISECONDS.toNanos(1) == 0 ? 0 : 1));
	}

	public void cancel() {
		this.canceled.set(true);
		Future<?> current = this.providerTask.get();
		if (current != null) {
			current.cancel(true);
		}
	}

	/** Framework-independent cancellation view passed to shared application workflows. */
	public boolean isCancelled() {
		return this.canceled.get() || Thread.currentThread().isInterrupted();
	}

	public void requireActive() {
		if (isCancelled()) {
			throw new CancellationException();
		}
		if (remainingNanos() <= 0) {
			throw new RequestDeadlineExceededException();
		}
	}

	public void requireProviderStartBudget() {
		requireActive();
		if (remainingNanos() < this.minimumProviderStartBudget.toNanos()) {
			throw new RequestDeadlineExceededException();
		}
	}

	public boolean register(Future<?> candidate) {
		if (candidate == null) {
			throw new IllegalArgumentException("provider task must be present");
		}
		if (!this.providerTask.compareAndSet(null, candidate)) {
			throw new IllegalStateException("request already has a provider task");
		}
		if (this.canceled.get()) {
			candidate.cancel(true);
			this.providerTask.compareAndSet(candidate, null);
			return false;
		}
		return true;
	}

	public void unregister(Future<?> candidate) {
		this.providerTask.compareAndSet(candidate, null);
	}

	public <T> T await(Future<T> task) {
		long remainingNanos = remainingNanos();
		if (remainingNanos <= 0) {
			task.cancel(true);
			throw new RequestDeadlineExceededException();
		}
		try {
			return task.get(remainingNanos, TimeUnit.NANOSECONDS);
		}
		catch (TimeoutException exception) {
			task.cancel(true);
			throw new RequestDeadlineExceededException();
		}
		catch (InterruptedException exception) {
			task.cancel(true);
			Thread.currentThread().interrupt();
			throw new CancellationException();
		}
		catch (ExecutionException exception) {
			Throwable cause = exception.getCause();
			if (cause instanceof RuntimeException runtimeException) {
				throw runtimeException;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			throw new IllegalStateException("provider phase failed without a runtime cause");
		}
	}

	private long remainingNanos() {
		return this.deadlineNanos - this.nanoTime.getAsLong();
	}

	private static final class RequestDeadlineExceededException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private RequestDeadlineExceededException() {
			super(null, null, false, false);
		}
	}
}
