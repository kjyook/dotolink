package com.pinpop.savedplacecard.api.query.libraryv2;

/** Dynamic graph/readiness boundary evaluated after static request validation. */
public interface SavedPlaceLibraryAvailability {

	boolean available();
}
