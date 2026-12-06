package com.pinpop.modelinference.infrastructure.gemini;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Strictly parses one JSON document and rejects an empty or trailing-token payload. */
final class GeminiJsonDocuments {

	private GeminiJsonDocuments() {
	}

	/** Returns {@code null} when the bytes are not exactly one well-formed JSON document. */
	static JsonNode parseSingle(ObjectMapper objectMapper, byte[] bytes) {
		try (JsonParser parser = objectMapper.tokenStreamFactory().createParser(bytes)) {
			if (parser.nextToken() == null) {
				return null;
			}
			JsonNode root = objectMapper.readTree(parser);
			return parser.nextToken() == null ? root : null;
		}
		catch (JacksonException exception) {
			return null;
		}
	}
}
