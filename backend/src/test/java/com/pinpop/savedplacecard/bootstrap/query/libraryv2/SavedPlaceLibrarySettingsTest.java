package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2CatalogReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.mock.env.MockEnvironment;

class SavedPlaceLibrarySettingsTest {

	@Test
	void acceptsOnlyExactLowercaseTrueOrFalseAndDefaultsOff() {
		assertThat(SavedPlaceLibrarySettings.from(new MockEnvironment()).enabled()).isFalse();
		assertThat(SavedPlaceLibrarySettings.from(new MockEnvironment().withProperty(
				SavedPlaceLibrarySettings.PROPERTY, "true")).enabled()).isTrue();
		assertThat(SavedPlaceLibrarySettings.from(new MockEnvironment().withProperty(
				SavedPlaceLibrarySettings.PROPERTY, "false")).enabled()).isFalse();

		for (String invalid : new String[] { "TRUE", "False", " true", "true ", "1", "" }) {
			MockEnvironment environment = new MockEnvironment().withProperty(
					SavedPlaceLibrarySettings.PROPERTY, invalid);
			assertThatThrownBy(() -> SavedPlaceLibrarySettings.from(environment)).as(invalid)
					.isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void disabledGraphDoesNotParseCursorOrTouchAnyRuntimeDependency() {
		SavedPlaceLibraryGraphActivator activator = new SavedPlaceLibraryGraphActivator(
				new SavedPlaceLibrarySettings(false), null, null, null, null, null,
				null, null, null, null);

		assertThatCode(activator::afterSingletonsInstantiated).doesNotThrowAnyException();
	}

	@Test
	void availabilityFailsClosedWhenDatabaseOrCatalogDriftsAfterStartup() {
		AuthRuntimeSettings auth = new AuthRuntimeSettings(
				true, true, false, false, false,
				"http://localhost:3000", "terms-v1", "privacy-v1", "");
		HealthIndicator database = mock(HealthIndicator.class);
		SavedPlaceLibraryV2CatalogReadiness catalog =
				mock(SavedPlaceLibraryV2CatalogReadiness.class);
		SavedPlaceLibraryRuntimeState state = new SavedPlaceLibraryRuntimeState(
				new SavedPlaceLibrarySettings(true), auth);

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
