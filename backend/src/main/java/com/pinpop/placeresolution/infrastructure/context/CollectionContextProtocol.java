package com.pinpop.placeresolution.infrastructure.context;

import java.time.Duration;

/**
 * Identity and limits of the approved {@code gemini-place-collection-context-v1} profile.
 *
 * <p>Only what this feature owns lives here. Endpoint, base URI, request envelope and transport
 * failure classification belong to the model inference capability; what remains is the profile
 * this feature asks for and the deadline it is willing to wait for an answer.
 */
public final class CollectionContextProtocol {

	/** Named here because the profile identity is part of the emitted observation. */
	public static final String MODEL = "gemini-3.5-flash-lite";

	public static final String PROFILE_VERSION = "gemini-place-collection-context-v1";

	public static final String SYSTEM_RESOURCE =
			"place-resolution/context/gemini-place-collection-context-v1-system.txt";

	public static final String SCHEMA_RESOURCE =
			"place-resolution/context/gemini-place-collection-context-v1-schema.json";

	/** Ceiling this stage applies to its own provider phase, independent of the transport's. */
	public static final Duration DEADLINE = Duration.ofSeconds(15);

	/** Largest provider response this profile is willing to read, in bytes. */
	public static final int MAX_OUTPUT_BYTES = 128 * 1_024;

	private CollectionContextProtocol() {
	}
}
