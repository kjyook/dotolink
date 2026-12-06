package com.pinpop.extraction.infrastructure.apify;

/**
 * The provider response exceeded the approved declared-length or streaming cap for its endpoint.
 */
public final class ResponseTooLargeException extends Exception {

	private static final long serialVersionUID = 1L;

	public ResponseTooLargeException() {
		super(null, null, false, false);
	}
}
