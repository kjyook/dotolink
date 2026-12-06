package com.pinpop.savedplacecard.application.port.out.query.libraryv2;

public interface SavedPlaceLibraryQueryObservationPort {

	void record(SavedPlaceLibraryQueryObservation observation);

	static SavedPlaceLibraryQueryObservationPort noop() {
		return observation -> { };
	}
}
