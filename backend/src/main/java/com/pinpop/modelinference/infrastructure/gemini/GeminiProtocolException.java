package com.pinpop.modelinference.infrastructure.gemini;

/** Gemini response framing could not be safely interpreted. */
public final class GeminiProtocolException extends Exception {

	private static final long serialVersionUID = 1L;

	public GeminiProtocolException() {
		super(null, null, false, false);
	}
}
