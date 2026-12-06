package com.pinpop.savedplacecard.application.port.out.query;

public interface SavedPlaceCardQueryObservationPort {

	void record(SavedPlaceCardQueryObservation observation);

	static SavedPlaceCardQueryObservationPort noop() {
		return observation -> { };
	}
}
