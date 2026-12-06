package com.pinpop.extraction.infrastructure.placeextraction;

import java.time.Duration;

/**
 * Identity and limits of the approved {@code gemini-place-v1} extraction profile.
 *
 * <p>Only what this feature still owns lives here. Endpoint, base URI and response body caps moved
 * to the model inference capability along with the transport that enforces them; what remains is
 * the profile this feature asks for and the deadline it is willing to wait.
 */
public final class PlaceExtractionProtocol {

	/** Named here because the profile identity is part of the emitted observation. */
	public static final String MODEL = "gemini-3.5-flash-lite";

	public static final String PROFILE_VERSION = "gemini-place-v1";

	public static final String SYSTEM_RESOURCE =
			"extraction/gemini/gemini-place-v1-system.txt";

	public static final String SCHEMA_RESOURCE =
			"extraction/gemini/gemini-place-v1-schema.json";

	/** Ceiling this feature applies to its own provider phase, independent of the transport's. */
	public static final Duration DEADLINE = Duration.ofSeconds(15);

	/** Largest provider response this profile is willing to read, in bytes. */
	public static final int MAX_OUTPUT_BYTES = 128 * 1_024;

	private PlaceExtractionProtocol() {
	}
}
