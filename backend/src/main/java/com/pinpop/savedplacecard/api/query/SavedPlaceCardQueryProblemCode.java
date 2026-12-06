package com.pinpop.savedplacecard.api.query;

enum SavedPlaceCardQueryProblemCode {

	PLACE_CARD_QUERY_INVALID(400, false),
	PLACE_CARD_CURSOR_INVALID(400, false),
	PLACE_CARD_NOT_FOUND(404, false),
	PLACE_CARD_TEMPORARILY_UNAVAILABLE(503, true),
	PLACE_CARD_INTERNAL_ERROR(500, false);

	private final int status;
	private final boolean retryable;

	SavedPlaceCardQueryProblemCode(int status, boolean retryable) {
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
