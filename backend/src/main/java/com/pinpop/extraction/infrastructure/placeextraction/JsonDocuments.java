package com.pinpop.extraction.infrastructure.placeextraction;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Strictly parses one JSON document and rejects trailing tokens. */
final class JsonDocuments {

	private JsonDocuments() {
	}

	static JsonNode parseSingle(ObjectMapper objectMapper, byte[] bytes) {
		try (JsonParser parser = objectMapper.tokenStreamFactory().createParser(bytes)) {
			JsonToken first = parser.nextToken();
			if (first == null) {
				throw new IllegalArgumentException("empty model JSON");
			}
			JsonNode root = objectMapper.readTree(parser);
			if (parser.nextToken() != null) {
				throw new IllegalArgumentException("trailing model JSON");
			}
			return root;
		}
		catch (JacksonException exception) {
			throw new IllegalArgumentException("invalid model JSON", exception);
		}
	}
}
