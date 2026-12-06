package com.pinpop.placeresolution.application.port.out.lookup;

/**
 * Downstream region decision injected into the provider-neutral document pipeline.
 *
 * <p>The pipeline calls this only after malformed, duplicate and unsafe-URL checks. Returning a
 * rejection does not reserve the provider ID, so a later document with that ID can still survive.
 */
@FunctionalInterface
public interface ObservationRetentionPolicy {

	Decision decide(PlaceObservation observation);

	enum Decision {
		RETAIN,
		REGION_ADDRESS_CONFLICT,
		REGION_MISMATCH,
		REGION_UNVERIFIABLE
	}
}
