package com.pinpop.modelinference.infrastructure.gemini;

/** Declared or streamed Gemini response exceeded the effective cap for its endpoint. */
public final class GeminiResponseTooLargeException extends Exception {

	private static final long serialVersionUID = 1L;

	public GeminiResponseTooLargeException() {
		super(null, null, false, false);
	}
}
