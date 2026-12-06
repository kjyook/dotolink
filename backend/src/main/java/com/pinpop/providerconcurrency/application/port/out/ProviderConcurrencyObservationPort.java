package com.pinpop.providerconcurrency.application.port.out;

@FunctionalInterface
public interface ProviderConcurrencyObservationPort {

	void observe(ProviderConcurrencyObservation observation);

	static ProviderConcurrencyObservationPort noOp() {
		return observation -> { };
	}
}
