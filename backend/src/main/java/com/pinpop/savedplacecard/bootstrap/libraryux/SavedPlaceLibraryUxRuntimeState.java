package com.pinpop.savedplacecard.bootstrap.libraryux;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryAvailability;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;

import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

final class SavedPlaceLibraryUxRuntimeState implements SavedPlaceLibraryAvailability {
	private final SavedPlaceLibraryUxSettings settings;
	private final AuthRuntimeSettings auth;
	private volatile HealthIndicator database;
	private volatile SavedPlaceLibraryV9CatalogReadiness catalog;

	SavedPlaceLibraryUxRuntimeState(
			SavedPlaceLibraryUxSettings settings, AuthRuntimeSettings auth) {
		this.settings = settings;
		this.auth = auth;
	}

	void activate(HealthIndicator database, SavedPlaceLibraryV9CatalogReadiness catalog) {
		this.database = database;
		this.catalog = catalog;
	}

    @Override public boolean recentVisitsAvailable() {
        if (!available()) return false;
        return this.catalog.supportsRecentVisits();
    }

	@Override
	public boolean available() {
		if (!this.settings.enabled() || !this.auth.enabled()
				|| this.database == null || this.catalog == null) return false;
		try {
			return Status.UP.equals(this.database.health().getStatus()) && this.catalog.isReady();
		}
		catch (RuntimeException unavailable) { return false; }
	}
}
