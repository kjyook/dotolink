package com.pinpop.savedplacecard.api.libraryux;

enum SavedPlaceLibraryProblemCode {
	PLACE_CONTRACT_REQUIRED(409,false),PLACE_DATA_EPOCH_EXPIRED(410,false),PLACE_CAPABILITY_UNAVAILABLE(503,false),
	SAVED_PLACE_LIBRARY_REQUEST_INVALID(400, false),
	SAVED_PLACE_LIBRARY_REQUEST_TOO_LARGE(413, false),
	SAVED_PLACE_LIBRARY_UNSUPPORTED_MEDIA_TYPE(415, false),
	SAVED_PLACE_LIBRARY_CURSOR_INVALID(400, false),
	SAVED_PLACE_LIBRARY_NOT_FOUND(404, false),
	SAVED_PLACE_LIBRARY_PRECONDITION_REQUIRED(428, false),
	SAVED_PLACE_LIBRARY_REVISION_CONFLICT(409, false),
	SAVED_PLACE_LIBRARY_IDEMPOTENCY_CONFLICT(409, false),
	SAVED_PLACE_LIBRARY_LIMIT_EXHAUSTED(409, false),
	SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE(503, true),
	SAVED_PLACE_LIBRARY_INTERNAL_ERROR(500, false);

	private final int status;
	private final boolean retryable;

	SavedPlaceLibraryProblemCode(int status, boolean retryable) {
		this.status = status;
		this.retryable = retryable;
	}

	int status() { return this.status; }
	boolean retryable() { return this.retryable; }
}
