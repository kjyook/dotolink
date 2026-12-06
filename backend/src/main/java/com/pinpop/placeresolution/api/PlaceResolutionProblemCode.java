package com.pinpop.placeresolution.api;

/** Closed problem-code mapping for failures that happen before a typed HTTP-200 result exists. */
enum PlaceResolutionProblemCode {
	URL_REQUIRED(400),
	INVALID_URL(400),
	URL_TOO_LONG(400),
	UNSUPPORTED_HOST(400),
	UNSUPPORTED_URL_FORMAT(400),
	INVALID_REQUEST(400),
	REQUEST_TOO_LARGE(413),
	UNSUPPORTED_REQUEST_MEDIA_TYPE(415),
	INTERNAL_ERROR(500),
	PLACE_RESOLUTION_RESPONSE_TOO_LARGE(500);

	private final int httpStatus;

	PlaceResolutionProblemCode(int httpStatus) {
		this.httpStatus = httpStatus;
	}

	int httpStatus() {
		return this.httpStatus;
	}
}
