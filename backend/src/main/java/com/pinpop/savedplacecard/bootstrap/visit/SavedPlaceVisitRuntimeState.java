package com.pinpop.savedplacecard.bootstrap.visit;

import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitAvailability;

import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

/** Fail-closed dynamic view of the activated graph and existing PostgreSQL authority. */
final class SavedPlaceVisitRuntimeState implements SavedPlaceVisitAvailability {

	private final SavedPlaceVisitSettings settings;

	private final AuthRuntimeSettings auth;

	private volatile HealthIndicator database;

	SavedPlaceVisitRuntimeState(
			SavedPlaceVisitSettings settings, AuthRuntimeSettings auth) {
		this.settings = settings;
		this.auth = auth;
	}

	void activate(HealthIndicator database) {
		this.database = database;
	}

	@Override
	public boolean available() {
		return reason() == ReadinessReason.READY;
	}

	@Override
	public ReadinessReason reason() {
		if (!this.settings.enabled()) {
			return ReadinessReason.DISABLED;
		}
		if (!this.auth.enabled()) {
			return ReadinessReason.AUTH_UNAVAILABLE;
		}
		HealthIndicator current = this.database;
		if (current == null) {
			return ReadinessReason.DATABASE_UNAVAILABLE;
		}
		try {
			return Status.UP.equals(current.health().getStatus())
					? ReadinessReason.READY : ReadinessReason.DATABASE_UNAVAILABLE;
		}
		catch (RuntimeException unavailable) {
			return ReadinessReason.DATABASE_UNAVAILABLE;
		}
	}
}
