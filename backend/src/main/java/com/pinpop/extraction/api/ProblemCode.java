package com.pinpop.extraction.api;

/**
 * Known problem codes with their fixed HTTP status. New codes may only be added as additive
 * diagnostics that keep status and client action unchanged; clients render unknown codes with a
 * generic safe message.
 */
public enum ProblemCode {
	URL_REQUIRED(400),
	INVALID_URL(400),
	URL_TOO_LONG(400),
	UNSUPPORTED_HOST(400),
	UNSUPPORTED_URL_FORMAT(400),
	INVALID_REQUEST(400),
	REQUEST_TOO_LARGE(413),
	UNSUPPORTED_REQUEST_MEDIA_TYPE(415),
	INTERNAL_ERROR(500);

	private final int httpStatus;

	ProblemCode(int httpStatus) {
		this.httpStatus = httpStatus;
	}

	public int httpStatus() {
		return httpStatus;
	}
}
