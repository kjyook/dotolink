package com.pinpop.placeresolution.application.port.out.context;

/**
 * Every reason code the context-extraction stage may publish.
 *
 * <p>The codes keep their provider-flavoured spelling because the public contract fixes them for
 * consumer parity, not because this port knows which provider produced them: a failure arrives
 * here already classified into {@link ContextExtractionFailure.Reason} and only carries its
 * sanitized code along.
 */
public final class ContextReasonCodes {

	/** Placeresolution's own verdict: the caption does not support what the model returned. */
	public static final String EVIDENCE_MISMATCH = "EVIDENCE_MISMATCH";

	/** Placeresolution's own verdict: the model named no place this caption supports. */
	public static final String NO_SUPPORTED_PLACE = "NO_SUPPORTED_PLACE";

	/** Placeresolution's own verdict: two places carried the same identifying tuple. */
	public static final String DUPLICATE_PLACE_CONTEXT = "DUPLICATE_PLACE_CONTEXT";

	/** The caption declares fewer places than were extracted. */
	public static final String DECLARED_COUNT_CONFLICT = "DECLARED_COUNT_CONFLICT";

	/** The caption declares more places than were extracted. */
	public static final String DECLARED_COUNT_SHORTFALL = "DECLARED_COUNT_SHORTFALL";

	public static final String GEMINI_DISABLED = "GEMINI_DISABLED";

	public static final String GEMINI_CONFIGURATION_INVALID = "GEMINI_CONFIGURATION_INVALID";

	public static final String GEMINI_SAFETY_BLOCKED = "GEMINI_SAFETY_BLOCKED";

	public static final String GEMINI_OUTPUT_LIMIT = "GEMINI_OUTPUT_LIMIT";

	public static final String GEMINI_INVALID_JSON = "GEMINI_INVALID_JSON";

	public static final String GEMINI_SCHEMA_MISMATCH = "GEMINI_SCHEMA_MISMATCH";

	public static final String GEMINI_UNEXPECTED_RESPONSE = "GEMINI_UNEXPECTED_RESPONSE";

	public static final String GEMINI_TIMED_OUT = "GEMINI_TIMED_OUT";

	public static final String GEMINI_RATE_LIMITED = "GEMINI_RATE_LIMITED";

	public static final String PROVIDER_RESPONSE_TOO_LARGE = "PROVIDER_RESPONSE_TOO_LARGE";

	/** The one {@code FAILED} reason a caller may retry. */
	public static final String UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE";

	private ContextReasonCodes() {
	}
}
