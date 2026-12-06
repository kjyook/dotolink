package com.pinpop.placeresolution.infrastructure.context;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The materials of the approved collection-context profile, read once from tracked resources.
 *
 * <p>This class deliberately stops short of building a prompt profile object: ADR 0005 allows a
 * cross-feature import only from {@code application.service} and {@code bootstrap}, so the
 * composition root assembles these materials into whatever the model inference capability accepts.
 * Keeping the bytes here is what makes the wire content reviewable in this feature.
 *
 * <p>The system instruction is the resource's bytes minus exactly one terminal newline, which is
 * an artefact of storing text in a file rather than part of the instruction, and the response
 * schema keeps the resource's raw bytes so the schema the capability enforces is the tracked one.
 */
public final class CollectionContextProfile {

	private static final String CAPTION_PREFIX = "SOURCE_CAPTION_JSON:\n{\"caption\":";

	private static final String CAPTION_SUFFIX = "}";

	private final ObjectMapper captionMapper = JsonMapper.builder().build();

	private final String systemInstruction;

	private final String responseSchemaJson;

	public CollectionContextProfile() {
		this.systemInstruction = removeOneTerminalNewline(
				readResource(CollectionContextProtocol.SYSTEM_RESOURCE));
		this.responseSchemaJson = readResource(CollectionContextProtocol.SCHEMA_RESOURCE);
		if (this.systemInstruction.isEmpty() || this.responseSchemaJson.isBlank()) {
			throw new IllegalStateException("collection context profile resources must be non-empty");
		}
	}

	public String profileVersion() {
		return CollectionContextProtocol.PROFILE_VERSION;
	}

	public String modelId() {
		return CollectionContextProtocol.MODEL;
	}

	public int maxOutputBytes() {
		return CollectionContextProtocol.MAX_OUTPUT_BYTES;
	}

	public String systemInstruction() {
		return this.systemInstruction;
	}

	public String responseSchemaJson() {
		return this.responseSchemaJson;
	}

	/**
	 * Wraps the caption in the one approved user template. The caption is JSON-encoded rather
	 * than pasted, so a caption that itself looks like the template cannot end the field early
	 * and have the rest read as something other than data.
	 */
	public String frameCaption(String boundedCaption) {
		if (boundedCaption == null || boundedCaption.isEmpty()) {
			throw new IllegalArgumentException("bounded caption must be present");
		}
		return CAPTION_PREFIX + this.captionMapper.writeValueAsString(boundedCaption) + CAPTION_SUFFIX;
	}

	private static String readResource(String path) {
		try (InputStream stream =
				CollectionContextProfile.class.getClassLoader().getResourceAsStream(path)) {
			if (stream == null) {
				throw new IllegalStateException("missing place resolution resource: " + path);
			}
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new IllegalStateException("failed to read place resolution resource: " + path, exception);
		}
	}

	private static String removeOneTerminalNewline(String value) {
		if (value.endsWith("\r\n")) {
			return value.substring(0, value.length() - 2);
		}
		if (value.endsWith("\n")) {
			return value.substring(0, value.length() - 1);
		}
		return value;
	}
}
