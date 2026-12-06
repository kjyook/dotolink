package com.pinpop.placeenrichment.application.service.outbox;

/** Signals a persisted relation that is unsafe to publish and must pause the relay. */
public final class PlaceEnrichmentOutboxInvariantException extends RuntimeException {

	public PlaceEnrichmentOutboxInvariantException() {
		super("place enrichment outbox invariant failed");
	}
}
