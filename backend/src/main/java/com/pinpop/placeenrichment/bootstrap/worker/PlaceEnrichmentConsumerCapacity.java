package com.pinpop.placeenrichment.bootstrap.worker;

/** Process-wide delivery slots; provider permits and per-owner admission remain separate. */
final class PlaceEnrichmentConsumerCapacity {
    static int deliveries(org.springframework.core.env.Environment environment) {
        return com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity
                .parse(environment.getProperty("pinpop.enrichment-worker.capacity-profile"))
                .requireRole(environment.matchesProfiles("worker"), environment.matchesProfiles("api")).deliveries();
    }

    private PlaceEnrichmentConsumerCapacity() { }
}
