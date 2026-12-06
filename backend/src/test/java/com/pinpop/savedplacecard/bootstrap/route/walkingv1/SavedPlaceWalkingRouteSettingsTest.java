package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SavedPlaceWalkingRouteSettingsTest {

	@Test
	void capabilityIsDefaultOffAndRequiresSafeKeyAttributionAndBounds() {
		assertThat(SavedPlaceWalkingRouteSettings.from(new MockEnvironment()).ready()).isFalse();

		MockEnvironment ready = readyEnvironment();
		SavedPlaceWalkingRouteSettings settings =
				SavedPlaceWalkingRouteSettings.from(ready, true);
		assertThat(settings.ready()).isTrue();
		assertThat(settings.requestBodyMaxBytes()).isEqualTo(512);
		assertThat(settings.geometryCoordinateMax()).isEqualTo(20_000);
		MockEnvironment onlyLegacyCredential = new MockEnvironment()
				.withProperty("pinpop.saved-place-walking-route.enabled", "true")
				.withProperty("pinpop.saved-place-walking-route.kakao.rest-api-key",
						UUID.randomUUID().toString())
				.withProperty("pinpop.saved-place-walking-route.attribution-display-text",
						"Kakao Map");
		assertThat(SavedPlaceWalkingRouteSettings.from(onlyLegacyCredential, true).ready())
				.isFalse();

		for (String[] invalid : new String[][] {
			{"pinpop.saved-place-walking-route.enabled", "TRUE"},
			{"pinpop.saved-place-walking-route.kakao-maps.rest-api-key", "unsafe\rkey"},
			{"pinpop.saved-place-walking-route.attribution-display-text", "bad\ntext"},
			{"pinpop.saved-place-walking-route.geometry-coordinate-max", "1"},
			{"pinpop.saved-place-walking-route.request-deadline", "0s"}
		}) {
			MockEnvironment environment = readyEnvironment();
			environment.setProperty(invalid[0], invalid[1]);
			assertThat(SavedPlaceWalkingRouteSettings.from(environment, true).ready())
					.as(invalid[0]).isFalse();
		}
	}

	@Test
	void readinessRequiresStartupDisabledConnectRetryAndSharedTrimParity() {
		assertThat(SavedPlaceWalkingRouteSettings.from(readyEnvironment(), false).ready())
				.isFalse();
		assertThat(SavedPlaceWalkingRouteSettings.from(readyEnvironment(), true, 2).ready())
				.isFalse();

		for (String attribution : new String[] {
			"\u00a0Kakao Map",
			"Kakao Map\u3000",
			"\ufeffKakao Map"
		}) {
			MockEnvironment environment = readyEnvironment();
			environment.setProperty(
					"pinpop.saved-place-walking-route.attribution-display-text",
					attribution);
			assertThat(SavedPlaceWalkingRouteSettings.from(environment, true).ready())
					.as(attribution).isFalse();
		}
	}

	private static MockEnvironment readyEnvironment() {
		return new MockEnvironment()
				.withProperty("pinpop.saved-place-walking-route.enabled", "true")
				.withProperty(
						"pinpop.saved-place-walking-route.kakao-maps.rest-api-key",
						UUID.randomUUID().toString())
				.withProperty(
						"pinpop.saved-place-walking-route.attribution-display-text",
						"Kakao Map");
	}
}
