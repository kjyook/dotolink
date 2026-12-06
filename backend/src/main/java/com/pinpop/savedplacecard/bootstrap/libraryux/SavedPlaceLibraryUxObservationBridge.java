package com.pinpop.savedplacecard.bootstrap.libraryux;

import java.time.Duration;
import java.util.Objects;

import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/** Emits only closed operation/outcome/reason tags and numeric measurements. */
final class SavedPlaceLibraryUxObservationBridge implements SavedPlaceLibraryObservationSink {

	private static final String PREFIX = "pinpop.saved_place_library_ux";
	private final MeterRegistry registry;

	SavedPlaceLibraryUxObservationBridge(MeterRegistry registry) {
		this.registry = registry;
	}

	@Override
	public void record(Operation operation, Outcome outcome, Reason reason,
			Duration duration, Integer returnedCount) {
		Objects.requireNonNull(operation, "operation");
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(reason, "reason");
		Objects.requireNonNull(duration, "duration");
		boolean countOperation = operation == Operation.LIST || operation == Operation.KEYWORDS
				|| operation == Operation.RECENT_VISITS;
		int countLimit = operation == Operation.RECENT_VISITS ? 10 : 50;
		if (duration.isNegative() || (outcome == Outcome.SUCCESS) != (reason == Reason.NONE)
				|| (returnedCount != null && (!countOperation || outcome != Outcome.SUCCESS
						|| returnedCount < 0 || returnedCount > countLimit))) {
			throw new IllegalArgumentException("invalid library UX observation");
		}
		if (this.registry == null) return;
		Tags tags = Tags.of("operation", operation.name(), "outcome", outcome.name(),
				"reason", reason.name());
		Counter.builder(PREFIX + ".outcomes").tags(tags).register(this.registry).increment();
		Timer.builder(PREFIX + ".latency").tags(tags).register(this.registry).record(duration);
		if (returnedCount != null) {
			DistributionSummary.builder(PREFIX + ".returned").tags(tags)
					.register(this.registry).record(returnedCount);
		}
	}
}
