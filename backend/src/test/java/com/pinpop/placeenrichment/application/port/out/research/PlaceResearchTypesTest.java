package com.pinpop.placeenrichment.application.port.out.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

class PlaceResearchTypesTest {

	@Test
	void requestContainsOnlyOwnerFreeKakaoIdentityFields() {
		assertThat(Arrays.stream(PlaceResearchTypes.Request.class.getRecordComponents())
				.map(java.lang.reflect.RecordComponent::getName))
			.containsExactly("providerPlaceId", "name", "roadAddress", "lotAddress",
					"category", "observedAt")
			.doesNotContain("userId", "cardId", "sourceId", "sourceUrl", "caption",
					"proof", "context");
	}

	@Test
	void requiresCanonicalProviderIdAddressAndUtcSecondObservation() {
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceResearchTypes.Request(
				"abc", "카페 온", "서울 마포구 길 12", null, null,
				Instant.parse("2026-09-02T01:02:03Z")));
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceResearchTypes.Request(
				"123", "카페 온", null, null, null,
				Instant.parse("2026-09-02T01:02:03Z")));
		assertThatIllegalArgumentException().isThrownBy(() -> new PlaceResearchTypes.Request(
				"123", "카페 온", "서울 마포구 길 12", null, null,
				Instant.parse("2026-09-02T01:02:03.001Z")));
	}
}
