package com.pinpop.savedplacecard.api.libraryux;

/** Dynamic feature/readiness boundary evaluated after authentication and static parsing. */
@FunctionalInterface
public interface SavedPlaceLibraryAvailability {
	boolean available();
	default boolean recentVisitsAvailable() { return false; }
}
