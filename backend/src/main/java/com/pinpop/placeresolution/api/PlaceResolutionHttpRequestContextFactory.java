package com.pinpop.placeresolution.api;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

/** Starts the shared deadline context before one place-resolution request body is read. */
public final class PlaceResolutionHttpRequestContextFactory {

	private final Duration requestBudget;
	private final LongSupplier nanoTime;

	public PlaceResolutionHttpRequestContextFactory() {
		this(PlaceResolutionContract.OVERALL_DEADLINE);
	}

	public PlaceResolutionHttpRequestContextFactory(Duration requestBudget) {
		this(requestBudget, System::nanoTime);
	}

	PlaceResolutionHttpRequestContextFactory(Duration requestBudget, LongSupplier nanoTime) {
		if (requestBudget == null || requestBudget.isZero() || requestBudget.isNegative()) {
			throw new IllegalArgumentException("positive HTTP request budget is required");
		}
		this.requestBudget = requestBudget;
		this.nanoTime = Objects.requireNonNull(nanoTime, "monotonic clock is required");
	}

	PlaceResolutionHttpRequestContext start() {
		return PlaceResolutionHttpRequestContext.start(
				this.requestBudget, PlaceResolutionHttpContract.ASYNC_COMPLETION_GRACE, this.nanoTime);
	}
}
