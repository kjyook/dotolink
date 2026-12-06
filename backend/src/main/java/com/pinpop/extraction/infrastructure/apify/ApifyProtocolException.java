package com.pinpop.extraction.infrastructure.apify;

/**
 * The provider response was not a well-formed single JSON document of the documented shape.
 *
 * <p>Carries no message or cause: provider free text must never reach a log or a public reason.
 */
public final class ApifyProtocolException extends Exception {

	private static final long serialVersionUID = 1L;

	public ApifyProtocolException() {
		super(null, null, false, false);
	}
}
