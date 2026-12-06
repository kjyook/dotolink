package com.pinpop.extraction.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Locale;

import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ComparisonResult;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.LatencyBucket;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.Outcome;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.PricingCategory;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.RestartZeroCheck;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.Stage;
import org.junit.jupiter.api.Test;

class ProviderObservationTest {

	@Test
	void observationShapeHasNoSensitiveContentOrProviderIdentifierField() {
		String componentNames = Arrays.stream(ProviderObservation.class.getRecordComponents())
			.map(RecordComponent::getName)
			.map(name -> name.toLowerCase(Locale.ROOT))
			.reduce("", (left, right) -> left + " " + right);

		assertThat(componentNames)
			.doesNotContain("url", "shortcode", "caption", "evidence", "prompt", "body",
					"token", "secret", "apikey", "runid", "storageid", "place");
	}

	@Test
	void reasonAndRequestIdentifiersRemainStrictSanitizedCodes() {
		assertThatThrownBy(() -> new ProviderObservation(
				"request\ncaption",
				InputRouteKind.POST,
				Stage.ACQUISITION,
				Outcome.FAILED,
				"provider said secret=abc",
				1,
				LatencyBucket.LT_1_S,
				"1.2.3",
				null,
				ComparisonResult.NOT_EVALUATED,
				PricingCategory.NOT_EVALUATED,
				RestartZeroCheck.NOT_EVALUATED,
				null,
				null,
				false))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
