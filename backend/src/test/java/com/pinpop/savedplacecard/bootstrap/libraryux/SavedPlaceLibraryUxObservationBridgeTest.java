package com.pinpop.savedplacecard.bootstrap.libraryux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Operation;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Outcome;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Reason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryUxObservationBridgeTest {

	@Test
	void emitsOnlyClosedUppercaseTagsAndNumericReadMeasurements() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		SavedPlaceLibraryUxObservationBridge bridge =
				new SavedPlaceLibraryUxObservationBridge(registry);

		bridge.record(Operation.LIST, Outcome.SUCCESS, Reason.NONE,
				Duration.ofMillis(3), 2);

		assertThat(registry.get("pinpop.saved_place_library_ux.outcomes")
				.tags("operation", "LIST", "outcome", "SUCCESS", "reason", "NONE")
				.counter().count()).isEqualTo(1.0d);
		assertThat(registry.get("pinpop.saved_place_library_ux.latency")
				.tags("operation", "LIST", "outcome", "SUCCESS", "reason", "NONE")
				.timer().count()).isEqualTo(1L);
		assertThat(registry.get("pinpop.saved_place_library_ux.returned")
				.tags("operation", "LIST", "outcome", "SUCCESS", "reason", "NONE")
				.summary().totalAmount()).isEqualTo(2.0d);
		assertThat(registry.getMeters()).allSatisfy(meter ->
				assertThat(meter.getId().getTags())
						.extracting(tag -> tag.getKey() + "=" + tag.getValue())
						.containsExactlyInAnyOrder(
								"operation=LIST", "outcome=SUCCESS", "reason=NONE"));
	}

    @Test void recentVisitsRecordOnlyBoundedReturnedCount() {
        var registry = new SimpleMeterRegistry();
        var bridge = new SavedPlaceLibraryUxObservationBridge(registry);
        bridge.record(Operation.RECENT_VISITS, Outcome.SUCCESS, Reason.NONE, Duration.ofMillis(2), 10);
        assertThat(registry.get("pinpop.saved_place_library_ux.returned").tags("operation", "RECENT_VISITS")
                .summary().totalAmount()).isEqualTo(10);
        assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
                .extracting(tag -> tag.getKey()).containsExactlyInAnyOrder("operation", "outcome", "reason"));
        assertThatThrownBy(() -> bridge.record(Operation.RECENT_VISITS, Outcome.SUCCESS, Reason.NONE, Duration.ZERO, 11))
                .isInstanceOf(IllegalArgumentException.class);
    }

	@Test
	void failuresAndMutationsHaveNoReturnedMeasurementAndInvalidTuplesFail() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		SavedPlaceLibraryUxObservationBridge bridge =
				new SavedPlaceLibraryUxObservationBridge(registry);

		bridge.record(Operation.REMOVE, Outcome.FAILURE, Reason.NOT_FOUND,
				Duration.ZERO, null);
		bridge.record(Operation.FAVORITE_STATE, Outcome.SUCCESS, Reason.NONE,
				Duration.ZERO, null);

		assertThat(registry.find("pinpop.saved_place_library_ux.returned").meter()).isNull();
		assertThatThrownBy(() -> bridge.record(
				Operation.FAVORITE, Outcome.SUCCESS, Reason.NONE, Duration.ZERO, 1))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> bridge.record(
				Operation.LIST, Outcome.FAILURE, Reason.NONE, Duration.ZERO, null))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
