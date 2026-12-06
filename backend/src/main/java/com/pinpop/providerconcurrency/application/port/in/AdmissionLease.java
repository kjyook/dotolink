package com.pinpop.providerconcurrency.application.port.in;

public interface AdmissionLease extends AutoCloseable {

	/** Process-local handle; never accepted from an HTTP request. */
	default java.util.UUID admissionId() { throw new IllegalStateException("admission handle unavailable"); }

	ProviderRoute route();

	boolean isActive();

	boolean isCancellationRequested();

	/** Absolute monotonic request deadline; test doubles may opt out with the default. */
	default long deadlineNanos() {
		return Long.MAX_VALUE;
	}

	@Override
	void close();
}
