package com.pinpop.placeresolution.infrastructure.context;

import java.time.Duration;

/** Identity and bounds of the dormant Gemini source-context v2 profile. */
public final class SourceContextProtocolV3 {

	public static final String MODEL = "gemini-3.5-flash-lite";

	public static final String PROFILE_VERSION = "gemini-place-collection-context-v3";

	static final String V8_QUOTE_BOUNDARIES =
			"caption-source-entry-and-place-context-v8-quote-boundaries";

	public static final String POLICY_VERSION =
			"caption-source-entry-and-place-context-v9-complete-roles-and-streets";

	static boolean usesQuoteBoundaries(String policyVersion) {
		return V8_QUOTE_BOUNDARIES.equals(policyVersion) || POLICY_VERSION.equals(policyVersion);
	}

	public static final String MAPPER_CONTRACT_VERSION = "place-context-mapper-v4-source-entries";

	public static final String SYSTEM_RESOURCE =
			"place-resolution/context/gemini-place-collection-context-v3-system.txt";

	public static final String SCHEMA_RESOURCE =
			"place-resolution/context/gemini-place-collection-context-v3-schema.json";

	public static final Duration DEADLINE = Duration.ofSeconds(45);

	public static final int MAX_OUTPUT_BYTES = 128 * 1_024;

	private SourceContextProtocolV3() {
	}
}
