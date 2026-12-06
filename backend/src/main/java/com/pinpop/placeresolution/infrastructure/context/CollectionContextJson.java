package com.pinpop.placeresolution.infrastructure.context;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/**
 * Strict mapper for collection-context model output.
 *
 * <p>The capability already enforces the response schema, so nothing this mapper rejects should
 * reach it. It stays strict anyway because the two checks answer different questions: the schema
 * says the document is shaped correctly, this says the document read into these values without
 * anything being quietly converted along the way. A count that arrived as {@code "8"} or
 * {@code 8.0} is a different answer from one that arrived as {@code 8}.
 */
final class CollectionContextJson {

	private CollectionContextJson() {
	}

	static ObjectMapper canonicalMapper() {
		return JsonMapper.builder(JsonFactory.builder()
					.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
					.build())
				.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
				.withCoercionConfig(LogicalType.Textual,
						config -> config
							.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
							.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
							.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
				.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
				.enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
				.enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
				.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
				.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
				.build();
	}
}
