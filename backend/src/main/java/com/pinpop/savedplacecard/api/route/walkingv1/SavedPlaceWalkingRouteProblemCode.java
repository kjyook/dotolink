package com.pinpop.savedplacecard.api.route.walkingv1;

enum SavedPlaceWalkingRouteProblemCode {

	WALKING_ROUTE_REQUEST_INVALID(400, false),
    PLACE_CONTRACT_REQUIRED(409,false),
    PLACE_DATA_EPOCH_EXPIRED(410,false),
    PLACE_CAPABILITY_UNAVAILABLE(503,false),
	WALKING_ROUTE_NOT_FOUND(404, false),
	WALKING_ROUTE_NO_PATH(422, false),
	WALKING_ROUTE_RATE_LIMITED(429, true),
	WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED(429, false),
	WALKING_ROUTE_NOT_ENABLED(503, false),
	WALKING_ROUTE_TEMPORARILY_UNAVAILABLE(503, true),
	WALKING_ROUTE_INTERNAL_ERROR(500, false);

	private final int status;
	private final boolean retryable;

	SavedPlaceWalkingRouteProblemCode(int status, boolean retryable) {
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
