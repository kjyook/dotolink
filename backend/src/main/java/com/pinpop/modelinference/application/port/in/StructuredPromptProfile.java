package com.pinpop.modelinference.application.port.in;

/**
 * Consumer-owned prompt profile. Resource loading, terminal-newline canonicalization and raw
 * schema byte preservation stay with the consuming feature; this type only fixes the shape the
 * capability accepts. {@code responseSchemaJson} must be a Draft 2020-12 JSON Schema document;
 * the capability validates it against the bundled meta-schema before any provider call.
 */
public record StructuredPromptProfile(
		String profileId,
		String profileVersion,
		String modelId,
		String systemInstruction,
		String responseSchemaJson,
		int maxOutputBytes,
		String acceptanceSchemaJson) {

	/** Existing consumers validate exactly the schema sent to the provider. */
	public StructuredPromptProfile(String profileId, String profileVersion, String modelId,
			String systemInstruction, String responseSchemaJson, int maxOutputBytes) {
		this(profileId, profileVersion, modelId, systemInstruction, responseSchemaJson,
				maxOutputBytes, responseSchemaJson);
	}

	public static final int MAX_OUTPUT_BYTES_LIMIT = 131072;

	public StructuredPromptProfile {
		requireNonBlank(profileId, "profileId");
		requireNonBlank(profileVersion, "profileVersion");
		requireNonBlank(modelId, "modelId");
		requireNonBlank(systemInstruction, "systemInstruction");
		requireNonBlank(responseSchemaJson, "responseSchemaJson");
		requireNonBlank(acceptanceSchemaJson, "acceptanceSchemaJson");
		if (maxOutputBytes < 1 || maxOutputBytes > MAX_OUTPUT_BYTES_LIMIT) {
			throw new IllegalArgumentException(
					"maxOutputBytes must be in [1, " + MAX_OUTPUT_BYTES_LIMIT + "]");
		}
	}

	private static void requireNonBlank(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " must not be blank");
		}
	}

	@Override
	public String toString() {
		return "StructuredPromptProfile[profileId=" + this.profileId
				+ ", profileVersion=" + this.profileVersion
				+ ", modelId=" + this.modelId
				+ ", systemInstruction=<redacted>, responseSchemaJson=<redacted>, acceptanceSchemaJson=<redacted>"
				+ ", maxOutputBytes=" + this.maxOutputBytes + "]";
	}
}
