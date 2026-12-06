package com.pinpop.savedplacecard.api.query.libraryv2;

import java.time.Duration;

/** Static-decode and unavailable terminal observation boundary. */
public interface SavedPlaceLibraryHttpObservationSink {

	void record(Outcome outcome, Reason reason, Duration duration, Integer returnedItemCount);

	enum Outcome {
		SUCCESS,
		FAILURE
	}

	enum Reason {
		NONE,
		PLACE_CARD_QUERY_INVALID,
		PLACE_CARD_CURSOR_INVALID,
		PLACE_CARD_TEMPORARILY_UNAVAILABLE,
		PLACE_CARD_INTERNAL_ERROR
	}
}
