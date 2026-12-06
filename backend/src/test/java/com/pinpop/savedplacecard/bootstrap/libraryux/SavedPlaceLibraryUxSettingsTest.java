package com.pinpop.savedplacecard.bootstrap.libraryux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.mock.env.MockEnvironment;

class SavedPlaceLibraryUxSettingsTest {

	@Test
	void acceptsOnlyExactLowercaseTrueOrFalseAndDefaultsOff() {
		assertThat(SavedPlaceLibraryUxSettings.from(new MockEnvironment()).enabled()).isFalse();
		assertThat(SavedPlaceLibraryUxSettings.from(new MockEnvironment().withProperty(
				SavedPlaceLibraryUxSettings.PROPERTY, "true")).enabled()).isTrue();
		assertThat(SavedPlaceLibraryUxSettings.from(new MockEnvironment().withProperty(
				SavedPlaceLibraryUxSettings.PROPERTY, "false")).enabled()).isFalse();

		for (String invalid : new String[] { "TRUE", "False", " true", "true ", "1", "" }) {
			MockEnvironment environment = new MockEnvironment().withProperty(
					SavedPlaceLibraryUxSettings.PROPERTY, invalid);
			assertThatThrownBy(() -> SavedPlaceLibraryUxSettings.from(environment)).as(invalid)
					.isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void disabledGraphDoesNotTouchAnyRuntimeDependency() {
		SavedPlaceLibraryUxGraphActivator activator = new SavedPlaceLibraryUxGraphActivator(
				new SavedPlaceLibraryUxSettings(false), null, null, null, null, null,
				null, null, null, null);

		assertThatCode(activator::afterSingletonsInstantiated).doesNotThrowAnyException();
	}

	@Test
	void availabilityFailsClosedWhenDatabaseOrCatalogDriftsAfterStartup() {
		AuthRuntimeSettings auth = new AuthRuntimeSettings(
				true, true, false, false, false,
				"http://localhost:3000", "terms-v1", "privacy-v1", "");
		HealthIndicator database = mock(HealthIndicator.class);
		SavedPlaceLibraryV9CatalogReadiness catalog =
				mock(SavedPlaceLibraryV9CatalogReadiness.class);
		SavedPlaceLibraryUxRuntimeState state = new SavedPlaceLibraryUxRuntimeState(
				new SavedPlaceLibraryUxSettings(true), auth);

		assertThat(state.available()).isFalse();
		when(database.health()).thenReturn(Health.up().build());
		when(catalog.isReady()).thenReturn(true);
		state.activate(database, catalog);
		assertThat(state.available()).isTrue();

		when(database.health()).thenReturn(Health.down().build());
		assertThat(state.available()).isFalse();
		when(database.health()).thenThrow(new IllegalStateException("database unavailable"));
		assertThat(state.available()).isFalse();
	}
}
