package com.pinpop.extractionjob.application.port.out;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Confirm-bound identifier-only extraction Job publication. */
@FunctionalInterface
public interface ExtractionJobMessagePublisher {
	boolean publish(UUID jobId, BooleanSupplier finalEligibility);

    default boolean publish(UUID jobId, BooleanSupplier finalEligibility, String originTraceparent) {
        return publish(jobId, finalEligibility);
    }
}
