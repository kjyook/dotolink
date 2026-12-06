package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink.Outcome;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink.Reason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryObservationBridgeTest {

	@Test
	void emitsOnlyTheExactClosedUppercaseTagsAndSuccessMeasurement() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		SavedPlaceLibraryObservationBridge bridge =
				new SavedPlaceLibraryObservationBridge(registry);

		bridge.record(Outcome.SUCCESS, Reason.NONE, Duration.ofMillis(3), 2);

		assertThat(registry.get("pinpop.saved_place_library_query.outcomes")
				.tags("operation", "LIST_V2", "outcome", "SUCCESS", "reason", "NONE")
				.counter().count()).isEqualTo(1.0d);
		assertThat(registry.get("pinpop.saved_place_library_query.latency")
				.tags("operation", "LIST_V2", "outcome", "SUCCESS", "reason", "NONE")
				.timer().count()).isEqualTo(1L);
		assertThat(registry.get("pinpop.saved_place_library_query.returned")
				.tags("operation", "LIST_V2", "outcome", "SUCCESS", "reason", "NONE")
				.summary().count()).isEqualTo(1L);
		assertThat(registry.getMeters()).allSatisfy(meter ->
				assertThat(meter.getId().getTags())
						.extracting(tag -> tag.getKey() + "=" + tag.getValue())
						.containsExactlyInAnyOrder(
								"operation=LIST_V2", "outcome=SUCCESS", "reason=NONE"));
	}

	@Test
	void failureHasNoReturnedMeasurementAndRejectsOpenSchemas() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		SavedPlaceLibraryObservationBridge bridge =
				new SavedPlaceLibraryObservationBridge(registry);

		bridge.record(Outcome.FAILURE, Reason.PLACE_CARD_INTERNAL_ERROR,
				Duration.ZERO, null);

		assertThat(registry.find("pinpop.saved_place_library_query.returned").meter())
				.isNull();
		assertThatThrownBy(() -> bridge.record(
				Outcome.FAILURE, Reason.NONE, Duration.ZERO, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> bridge.record(
				Outcome.SUCCESS, Reason.NONE, Duration.ZERO, null))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
