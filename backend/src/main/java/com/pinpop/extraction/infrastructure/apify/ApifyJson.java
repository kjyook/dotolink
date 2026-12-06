package com.pinpop.extraction.infrastructure.apify;

import java.math.BigDecimal;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * JSON access helpers with two deliberately different strictness levels.
 *
 * <p>{@code require*}/{@code optional*} reject a malformed document outright. The {@code tolerant*}
 * family instead records the defect on a {@link ShapeGuard} and returns {@code null}, so a run
 * response can be parsed far enough to recover the storage identifiers that cleanup still needs.
 */
final class ApifyJson {

	/** Collects shape defects seen while tolerantly parsing one document. */
	static final class ShapeGuard {

		private boolean valid = true;

		void require(boolean condition) {
			this.valid &= condition;
		}

		void invalidate() {
			this.valid = false;
		}

		boolean isValid() {
			return this.valid;
		}
	}

	/** Parses exactly one JSON document; trailing content is a protocol violation. */
	static JsonNode parseSingle(ObjectMapper objectMapper, byte[] bytes)
			throws ApifyProtocolException {
		try (JsonParser parser = objectMapper.tokenStreamFactory().createParser(bytes)) {
			JsonToken first = parser.nextToken();
			if (first == null) {
				throw new ApifyProtocolException();
			}
			JsonNode root = objectMapper.readTree(parser);
			if (parser.nextToken() != null) {
				throw new ApifyProtocolException();
			}
			return root;
		}
		catch (JacksonException exception) {
			throw new ApifyProtocolException();
		}
	}

	static JsonNode requiredObject(JsonNode parent, String field) throws ApifyProtocolException {
		if (!parent.isObject()) {
			throw new ApifyProtocolException();
		}
		JsonNode node = parent.get(field);
		if (node == null || !node.isObject()) {
			throw new ApifyProtocolException();
		}
		return node;
	}

	static String optionalText(JsonNode parent, String field) throws ApifyProtocolException {
		if (isAbsentOrNull(parent, field)) {
			return null;
		}
		JsonNode node = parent.get(field);
		if (!node.isString()) {
			throw new ApifyProtocolException();
		}
		return node.stringValue();
	}

	static String tolerantText(JsonNode parent, String field, ShapeGuard guard) {
		if (isAbsentOrNull(parent, field)) {
			return null;
		}
		JsonNode node = parent.get(field);
		if (!node.isString()) {
			guard.invalidate();
			return null;
		}
		return node.stringValue();
	}

	static BigDecimal tolerantDecimal(JsonNode parent, String field, ShapeGuard guard) {
		if (!parent.isObject() || !parent.has(field)) {
			return null;
		}
		JsonNode node = parent.get(field);
		if (!node.isNumber() || !Double.isFinite(node.doubleValue())) {
			guard.invalidate();
			return null;
		}
		return node.decimalValue();
	}

	static Integer tolerantNonNegativeInteger(JsonNode parent, String field, ShapeGuard guard) {
		if (!parent.isObject() || !parent.has(field)) {
			return null;
		}
		JsonNode node = parent.get(field);
		if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0) {
			guard.invalidate();
			return null;
		}
		return node.intValue();
	}

	/** Returns the child object, or an unusable node when the child is present but not an object. */
	static JsonNode tolerantObject(JsonNode parent, String field, ShapeGuard guard) {
		JsonNode node = parent.path(field);
		if (!node.isMissingNode() && !node.isObject()) {
			guard.invalidate();
		}
		return node;
	}

	private static boolean isAbsentOrNull(JsonNode parent, String field) {
		return parent == null || !parent.isObject() || !parent.has(field)
				|| parent.get(field).isNull();
	}

	private ApifyJson() {
	}
}
