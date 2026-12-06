package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation.Operation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation.Outcome;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class MicrometerSavedPlaceCardQueryObservationAdapterTest {

	@Test
	void emitsOnlyClosedOperationOutcomeAndNumericMeasurements() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		MicrometerSavedPlaceCardQueryObservationAdapter adapter =
				new MicrometerSavedPlaceCardQueryObservationAdapter(registry);

		adapter.record(new SavedPlaceCardQueryObservation(
				Operation.LIST, Outcome.SUCCESS, Duration.ofMillis(12), 20, 1));

		assertThat(registry.getMeters()).hasSize(4)
				.allSatisfy(meter -> {
					assertThat(meter.getId().getTags())
							.extracting(tag -> tag.getKey() + "=" + tag.getValue())
							.containsExactly("operation=list", "outcome=success");
					assertThat(meter.getId().getTag("userId")).isNull();
					assertThat(meter.getId().getTag("cardId")).isNull();
					assertThat(meter.getId().getTag("cursor")).isNull();
					assertThat(meter.getId().getTag("kid")).isNull();
				});
		assertThat(registry.get("pinpop.saved_place_card_query.returned")
				.summary().totalAmount()).isEqualTo(20);
		assertThat(registry.get("pinpop.saved_place_card_query.truncated")
				.summary().totalAmount()).isEqualTo(1);
	}
}
