package com.pinpop.extraction.application.port.out;

import java.util.Optional;

/** Provider-neutral concurrency lease spanning acquisition, cleanup and extraction. */
public interface ProviderPhaseGate {

	Optional<Lease> tryAcquire();

	ProviderPreflightResult.Rejected busyResult();

	interface Lease extends AutoCloseable {

		@Override
		void close();
	}
}
