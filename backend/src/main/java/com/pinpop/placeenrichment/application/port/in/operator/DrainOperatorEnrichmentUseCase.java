package com.pinpop.placeenrichment.application.port.in.operator;

/** Worker entry point for one bounded pass over due operator requests. */
@FunctionalInterface
public interface DrainOperatorEnrichmentUseCase {
    int drain();
}
