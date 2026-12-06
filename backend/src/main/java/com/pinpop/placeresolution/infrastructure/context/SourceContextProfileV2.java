package com.pinpop.placeresolution.infrastructure.context;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Tracked prompt/schema materials and Backend-derived identity of the v2 profile. */
public final class SourceContextProfileV2 {

	private static final String CAPTION_PREFIX = "SOURCE_CAPTION_JSON:\n{\"caption\":";

	private static final String CAPTION_SUFFIX = "}";

	private final ObjectMapper captionMapper = JsonMapper.builder().build();

	private final String systemInstruction;

	private final String responseSchemaJson;

	private final SourceContextSnapshot.Extraction extraction;

	public SourceContextProfileV2() {
		this.systemInstruction = removeOneTerminalNewline(readResource(
				SourceContextProtocolV2.SYSTEM_RESOURCE));
		this.responseSchemaJson = readResource(SourceContextProtocolV2.SCHEMA_RESOURCE);
		if (this.systemInstruction.isEmpty() || this.responseSchemaJson.isBlank()) {
			throw new IllegalStateException("source context profile resources must be non-empty");
		}
		this.extraction = new SourceContextSnapshot.Extraction(
				SourceContextProtocolV2.MODEL,
				SourceContextProtocolV2.PROFILE_VERSION,
				SourceContextProtocolV2.POLICY_VERSION,
				sha256Hex(this.systemInstruction.getBytes(StandardCharsets.UTF_8)),
				sha256Hex(this.responseSchemaJson.getBytes(StandardCharsets.UTF_8)),
				SourceContextProtocolV2.MAPPER_CONTRACT_VERSION);
	}

	public String profileVersion() {
		return SourceContextProtocolV2.PROFILE_VERSION;
	}

	public String modelId() {
		return SourceContextProtocolV2.MODEL;
	}

	public int maxOutputBytes() {
		return SourceContextProtocolV2.MAX_OUTPUT_BYTES;
	}

	public String systemInstruction() {
		return this.systemInstruction;
	}

	public String responseSchemaJson() {
		return this.responseSchemaJson;
	}

	public SourceContextSnapshot.Extraction extraction() {
		return this.extraction;
	}

	public String frameCaption(String caption) {
		if (caption == null || caption.isEmpty()) {
			throw new IllegalArgumentException("caption must be present");
		}
		return CAPTION_PREFIX + this.captionMapper.writeValueAsString(caption) + CAPTION_SUFFIX;
	}

	private static String readResource(String path) {
		try (InputStream stream =
				SourceContextProfileV2.class.getClassLoader().getResourceAsStream(path)) {
			if (stream == null) {
				throw new IllegalStateException("missing source context resource: " + path);
			}
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new IllegalStateException("failed to read source context resource: " + path, exception);
		}
	}

	private static String removeOneTerminalNewline(String value) {
		if (value.endsWith("\r\n")) {
			return value.substring(0, value.length() - 2);
		}
		return value.endsWith("\n") ? value.substring(0, value.length() - 1) : value;
	}

	private static String sha256Hex(byte[] value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}
}
