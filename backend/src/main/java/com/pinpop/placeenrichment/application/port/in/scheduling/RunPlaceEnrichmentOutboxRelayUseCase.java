package com.pinpop.placeenrichment.application.port.in.scheduling;

/** Executes one bounded outbox poll. Trigger cadence and overlap belong to the Worker inbound. */
@FunctionalInterface
public interface RunPlaceEnrichmentOutboxRelayUseCase {

	RelayResult runOnce();

	record RelayResult(int claimed, int published, int skipped, int unconfirmed) {

		public RelayResult {
			if (claimed < 0 || published < 0 || skipped < 0 || unconfirmed < 0
					|| published + skipped + unconfirmed != claimed) {
				throw new IllegalArgumentException("inconsistent relay result counts");
			}
		}
	}
}
