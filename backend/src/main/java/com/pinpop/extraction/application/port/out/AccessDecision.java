package com.pinpop.extraction.application.port.out;

/**
 * Technical processing-boundary decision for the requested public URL. This value never asserts
 * legal ownership by the submitter. Adapter-specific profiles decide which of these generic
 * decisions they can prove and emit.
 */
public enum AccessDecision {
	NOT_EVALUATED,
	PUBLIC_URL_TRANSIENT_PREVIEW,
	BLOCKED
}
