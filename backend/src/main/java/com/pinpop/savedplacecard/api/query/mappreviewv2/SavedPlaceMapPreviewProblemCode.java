package com.pinpop.savedplacecard.api.query.mappreviewv2;

enum SavedPlaceMapPreviewProblemCode {

	PLACE_CARD_MAP_PREVIEW_QUERY_INVALID(400, false),
    PLACE_CONTRACT_REQUIRED(409,false),
    PLACE_DATA_EPOCH_EXPIRED(410,false),
    PLACE_CAPABILITY_UNAVAILABLE(503,false),
	PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID(400, false),
	PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE(503, true),
	PLACE_CARD_MAP_PREVIEW_INTERNAL_ERROR(500, false);

	private final int status;
	private final boolean retryable;

	SavedPlaceMapPreviewProblemCode(int status, boolean retryable) {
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
