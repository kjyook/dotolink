package com.pinpop.placeenrichment.worker.consumer;

/** Side-effect-free provider configuration readiness seam; it never performs a live provider call. */
@FunctionalInterface
public interface PlaceEnrichmentProviderReadiness {

	boolean ready();
}
