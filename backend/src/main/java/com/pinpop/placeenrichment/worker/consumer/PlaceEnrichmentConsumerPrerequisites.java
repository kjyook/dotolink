package com.pinpop.placeenrichment.worker.consumer;

import java.util.Objects;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;

/** Exact DB/Rabbit/topology/publisher/Tavily readiness union for one consumer. */
@FunctionalInterface
public interface PlaceEnrichmentConsumerPrerequisites {

	Check check();
    default Check check(String profile) {return check();}
    /** Health may require maintenance that starts after the consumer bootstrap. */
    default Check healthCheck() {return check();}

	record Check(boolean ready, HoldReason reason) {

		public Check {
			Objects.requireNonNull(reason, "reason");
			if (ready != (reason == HoldReason.NONE)) {
				throw new IllegalArgumentException("inconsistent consumer prerequisite result");
			}
		}

		public static Check up() {
			return new Check(true, HoldReason.NONE);
		}

		public static Check down(HoldReason reason) {
			return new Check(false, reason);
		}
	}
}
