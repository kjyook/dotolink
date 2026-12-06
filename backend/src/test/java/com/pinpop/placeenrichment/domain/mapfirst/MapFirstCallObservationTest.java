package com.pinpop.placeenrichment.domain.mapfirst;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class MapFirstCallObservationTest {
	@Test
	void missingUsageRemainsUnknownAndNativeUnitsAreSeparate() {
		var unknown = new MapFirstCallObservation(MapFirstCallObservation.Stage.TAVILY_MAP,
				MapFirstCallObservation.Outcome.UNKNOWN, 0, null,
				null, null, null, null, null);
		assertThat(unknown.actualCallCount()).isNull();
		assertThat(unknown.tavilyCredits()).isNull();
		var reported = new MapFirstCallObservation(MapFirstCallObservation.Stage.TAVILY_MAP,
				MapFirstCallObservation.Outcome.SUCCEEDED, 59786, 1,
				new BigDecimal("2"), null, null, null, null);
		assertThat(reported.tavilyCredits()).isEqualByComparingTo("2");
		assertThat(reported.promptTokens()).isNull();
	}

	@Test
	void rejectsCrossProviderAndUnconfirmedNativeUsage() {
		assertThatThrownBy(() -> new MapFirstCallObservation(
				MapFirstCallObservation.Stage.MODEL_MAP, MapFirstCallObservation.Outcome.SUCCEEDED,
				10, 1, BigDecimal.ONE, null, null, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new MapFirstCallObservation(
				MapFirstCallObservation.Stage.TAVILY_MAP, MapFirstCallObservation.Outcome.SUCCEEDED,
				10, 1, null, 1L, null, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new MapFirstCallObservation(
				MapFirstCallObservation.Stage.MODEL_WEB, MapFirstCallObservation.Outcome.UNKNOWN,
				10, null, null, 1L, null, null, null))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
