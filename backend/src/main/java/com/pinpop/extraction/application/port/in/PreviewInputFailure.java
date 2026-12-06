package com.pinpop.extraction.application.port.in;

/** Transport-neutral validation failures for a submitted preview URL. */
public enum PreviewInputFailure {
	URL_REQUIRED,
	INVALID_URL,
	URL_TOO_LONG,
	UNSUPPORTED_HOST,
	UNSUPPORTED_URL_FORMAT
}
