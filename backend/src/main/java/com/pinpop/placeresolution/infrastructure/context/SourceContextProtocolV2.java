package com.pinpop.placeresolution.infrastructure.context;

import java.time.Duration;

/** Identity and bounds of the dormant Gemini source-context v2 profile. */
public final class SourceContextProtocolV2 {

	public static final String MODEL = "gemini-3.5-flash-lite";

	public static final String PROFILE_VERSION = "gemini-place-collection-context-v2";

	public static final String POLICY_VERSION =
			"caption-source-presentation-and-place-context-v2";

	public static final String MAPPER_CONTRACT_VERSION = "place-context-mapper-v3-owned-value-spans";

	public static final String SYSTEM_RESOURCE =
			"place-resolution/context/gemini-place-collection-context-v2-system.txt";

	public static final String SCHEMA_RESOURCE =
			"place-resolution/context/gemini-place-collection-context-v2-schema.json";

	public static final Duration DEADLINE = Duration.ofSeconds(15);

	public static final int MAX_OUTPUT_BYTES = 128 * 1_024;

	private SourceContextProtocolV2() {
	}
}
