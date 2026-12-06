package com.pinpop.savedplacecard.api.visit;

/** Dynamic capability/readiness boundary checked only after static wire validation. */
public interface SavedPlaceVisitAvailability {

	boolean available();

	ReadinessReason reason();

	enum ReadinessReason {
		READY,
		DISABLED,
		AUTH_UNAVAILABLE,
		DATABASE_UNAVAILABLE,
		V3_SCHEMA_UNREADY,
		V7_SCHEMA_UNREADY,
		PRIVILEGE_UNREADY
	}
}
