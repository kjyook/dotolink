package com.pinpop.savedplacecard.bootstrap.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitAvailability.ReadinessReason;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.mock.env.MockEnvironment;

class SavedPlaceVisitRuntimeStateTest {

	@Test
	void flagIsExactLowercaseAndDefaultsOff() {
		assertThat(SavedPlaceVisitSettings.from(new MockEnvironment()).enabled()).isFalse();
		assertThat(SavedPlaceVisitSettings.from(new MockEnvironment()
				.withProperty("pinpop.saved-place-visit.enabled", "true")).enabled()).isTrue();
		assertThatThrownBy(() -> SavedPlaceVisitSettings.from(new MockEnvironment()
				.withProperty("pinpop.saved-place-visit.enabled", "TRUE")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void runtimeStaysClosedUntilActivationAndTracksExistingDatabaseHealth() {
		SavedPlaceVisitRuntimeState state = new SavedPlaceVisitRuntimeState(
				new SavedPlaceVisitSettings(true), auth(true));
		assertThat(state.reason()).isEqualTo(ReadinessReason.DATABASE_UNAVAILABLE);

		state.activate(() -> Health.up().build());
		assertThat(state.available()).isTrue();
		assertThat(state.reason()).isEqualTo(ReadinessReason.READY);

		state.activate(() -> Health.down().build());
		assertThat(state.available()).isFalse();
		assertThat(state.reason()).isEqualTo(ReadinessReason.DATABASE_UNAVAILABLE);
	}

	@Test
	void featureAndAuthOffReasonsAreClosedBeforeDatabaseHealth() {
		SavedPlaceVisitRuntimeState disabled = new SavedPlaceVisitRuntimeState(
				new SavedPlaceVisitSettings(false), auth(true));
		disabled.activate(() -> {
			throw new AssertionError("health must not run");
		});
		assertThat(disabled.reason()).isEqualTo(ReadinessReason.DISABLED);

		SavedPlaceVisitRuntimeState authUnavailable = new SavedPlaceVisitRuntimeState(
				new SavedPlaceVisitSettings(true), auth(false));
		assertThat(authUnavailable.reason()).isEqualTo(ReadinessReason.AUTH_UNAVAILABLE);
	}

	private static AuthRuntimeSettings auth(boolean enabled) {
		return new AuthRuntimeSettings(enabled, enabled, false, false, false,
				enabled ? "http://localhost:3000" : "",
				enabled ? "terms-v1" : "", enabled ? "privacy-v1" : "", "");
	}
}
