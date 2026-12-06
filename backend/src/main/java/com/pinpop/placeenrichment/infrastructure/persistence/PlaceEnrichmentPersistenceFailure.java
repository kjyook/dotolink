package com.pinpop.placeenrichment.infrastructure.persistence;

/** Sanitized integrity failure; no provider or private input is retained in the exception. */
public final class PlaceEnrichmentPersistenceFailure extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public PlaceEnrichmentPersistenceFailure() {
		super("place enrichment persistence invariant failed", null, false, false);
	}
}
