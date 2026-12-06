package com.pinpop.placeenrichment.worker.outbox;

import java.util.Objects;

import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness.Reason;

/** Active V6, Rabbit feature/topology and publisher prerequisite probe. */
@FunctionalInterface
public interface PlaceEnrichmentRelayPrerequisites {

	Check check();

	record Check(boolean ready, Reason reason) {

		public Check {
			Objects.requireNonNull(reason, "reason");
			if (ready != (reason == Reason.NONE)) {
				throw new IllegalArgumentException("inconsistent relay prerequisite result");
			}
		}

		public static Check up() {
			return new Check(true, Reason.NONE);
		}

		public static Check down(Reason reason) {
			return new Check(false, reason);
		}
	}
}
