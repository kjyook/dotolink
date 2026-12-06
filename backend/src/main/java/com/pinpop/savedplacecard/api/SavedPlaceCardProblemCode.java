package com.pinpop.savedplacecard.api;

/** Exact public failure matrix for the saved-place batch boundary. */
enum SavedPlaceCardProblemCode {

	SAVED_PLACE_CARD_REQUEST_INVALID(400, false),
	SAVED_PLACE_CARD_REQUEST_TOO_LARGE(413, false),
	SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE(415, false),
	SAVED_PLACE_CARD_PROOF_INVALID(422, false),
	SAVED_PLACE_CARD_DUPLICATE_PROVIDER_SELECTION(422, false),
	SAVED_PLACE_CARD_IDEMPOTENCY_CONFLICT(409, false),
    SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE(409, false),
    SAVED_PLACE_CARD_DRAFT_CONFLICT(409, false),
    SAVED_PLACE_CARD_RATE_LIMITED(429, true),
	SAVED_PLACE_CARD_UNAVAILABLE(503, true),
	SAVED_PLACE_CARD_INTERNAL_RETRYABLE(503, true);

	private final int status;

	private final boolean retryable;

	SavedPlaceCardProblemCode(int status, boolean retryable) {
		this.status = status;
		this.retryable = retryable;
	}

	int status() {
		return this.status;
	}

	boolean retryable() {
		return this.retryable;
	}
}
