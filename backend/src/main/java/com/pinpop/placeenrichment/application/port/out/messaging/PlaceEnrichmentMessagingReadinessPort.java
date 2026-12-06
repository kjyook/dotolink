package com.pinpop.placeenrichment.application.port.out.messaging;

import java.util.Objects;

/** Readiness result consumed by later relay and consumer composition. */
public interface PlaceEnrichmentMessagingReadinessPort {

	Readiness check();

	enum Reason {
		NONE,
		RABBIT_NOT_READY,
		TOPOLOGY_NOT_READY
	}

	record Readiness(boolean ready, Reason reason) {

		public Readiness {
			Objects.requireNonNull(reason, "reason");
			if (ready != (reason == Reason.NONE)) {
				throw new IllegalArgumentException("inconsistent messaging readiness");
			}
		}

		public static Readiness up() {
			return new Readiness(true, Reason.NONE);
		}

		public static Readiness down(Reason reason) {
			return new Readiness(false, reason);
		}
	}
}
