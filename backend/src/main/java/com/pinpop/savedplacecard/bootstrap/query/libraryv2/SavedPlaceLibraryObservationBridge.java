package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import java.time.Duration;
import java.util.Objects;

import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/** Closed, privacy-safe LIST_V2 observation sink. */
final class SavedPlaceLibraryObservationBridge
		implements SavedPlaceLibraryHttpObservationSink {

	private static final String PREFIX = "pinpop.saved_place_library_query";

	private final MeterRegistry registry;

	SavedPlaceLibraryObservationBridge(MeterRegistry registry) {
		this.registry = registry;
	}

	@Override
	public void record(
			Outcome outcome, Reason reason, Duration duration, Integer returnedItemCount) {
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(reason, "reason");
		Objects.requireNonNull(duration, "duration");
		if (duration.isNegative() || (outcome == Outcome.SUCCESS) != (reason == Reason.NONE)
				|| (outcome == Outcome.SUCCESS) != (returnedItemCount != null)
				|| returnedItemCount != null
						&& (returnedItemCount < 0 || returnedItemCount > 50)) {
			throw new IllegalArgumentException("invalid library terminal observation");
		}
		if (this.registry == null) {
			return;
		}
		Tags tags = Tags.of(
				"operation", "LIST_V2",
				"outcome", outcome.name(),
				"reason", reason.name());
		Counter.builder(PREFIX + ".outcomes").tags(tags)
				.register(this.registry).increment();
		Timer.builder(PREFIX + ".latency").tags(tags)
				.register(this.registry).record(duration);
		if (returnedItemCount != null) {
			DistributionSummary.builder(PREFIX + ".returned").tags(tags)
					.register(this.registry).record(returnedItemCount);
		}
	}
}
