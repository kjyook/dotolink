package com.pinpop.savedplacecard.api.libraryux;

import java.time.Duration;

/** Closed, privacy-safe terminal observation boundary for Library operations. */
public interface SavedPlaceLibraryObservationSink {

	void record(
			Operation operation, Outcome outcome, Reason reason,
			Duration duration, Integer returnedCount);

	enum Operation { LIST, KEYWORDS, FAVORITE_STATE, FAVORITE, REMOVE, RECENT_VISITS }
	enum Outcome { SUCCESS, FAILURE }
	enum Reason {
		NONE,
		REQUEST_INVALID,
		REQUEST_TOO_LARGE,
		UNSUPPORTED_MEDIA_TYPE,
		CURSOR_INVALID,
		NOT_FOUND,
		PRECONDITION_REQUIRED,
		REVISION_CONFLICT,
		IDEMPOTENCY_CONFLICT,
		LIMIT_EXHAUSTED,
		TEMPORARILY_UNAVAILABLE,
		INTERNAL_ERROR
	}
}
