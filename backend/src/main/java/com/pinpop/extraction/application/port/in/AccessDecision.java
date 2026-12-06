package com.pinpop.extraction.application.port.in;

/**
 * Technical processing-boundary decision for the requested public URL. This value never asserts
 * legal ownership by the submitter. {@link #BLOCKED} is a reserved value: the current
 * {@code apify-instagram-caption-v1} profile has no official closed access discriminator and
 * therefore never emits it.
 */
public enum AccessDecision {
	NOT_EVALUATED,
	PUBLIC_URL_TRANSIENT_PREVIEW,
	BLOCKED
}
