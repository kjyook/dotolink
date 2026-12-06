package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryAvailability;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2CatalogReadiness;

import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

/** Fail-closed dynamic view of the activated graph and existing database authority. */
final class SavedPlaceLibraryRuntimeState implements SavedPlaceLibraryAvailability {

	private final SavedPlaceLibrarySettings settings;
	private final AuthRuntimeSettings auth;

	private volatile HealthIndicator database;
	private volatile SavedPlaceLibraryV2CatalogReadiness catalog;

	SavedPlaceLibraryRuntimeState(
			SavedPlaceLibrarySettings settings, AuthRuntimeSettings auth) {
		this.settings = settings;
		this.auth = auth;
	}

	void activate(HealthIndicator database, SavedPlaceLibraryV2CatalogReadiness catalog) {
		this.database = database;
		this.catalog = catalog;
	}

	@Override
	public boolean available() {
		if (!this.settings.enabled() || !this.auth.enabled()
				|| this.database == null || this.catalog == null) {
			return false;
		}
		try {
			return Status.UP.equals(this.database.health().getStatus()) && this.catalog.isReady();
		}
		catch (RuntimeException unavailable) {
			return false;
		}
	}
}
