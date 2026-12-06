package com.pinpop.extraction.infrastructure.observability;

@FunctionalInterface
public interface ProviderObservationSink {

	void record(ProviderObservation observation);

	default void recordCreateDetail(ProviderExecutionDetail.Create detail) { }
	default void recordCleanupDetail(ProviderExecutionDetail.Cleanup detail) { }

	static ProviderObservationSink noOp() {
		return observation -> {
		};
	}
}
