package com.pinpop.extraction.api;

import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

/**
 * Canonical JSON mapper for the preview contract. Strict on structure so that Java and
 * TypeScript accept and reject exactly the same documents: unknown keys fail, a missing key is
 * different from an explicit null, primitives reject null, trailing tokens fail, scalars never
 * coerce across JSON types, integer fields validate the same IEEE-754 number value produced by
 * JavaScript {@code JSON.parse}, and explicit nulls are serialized for every property.
 */
public final class PreviewJson {

	private PreviewJson() {
	}

	public static ObjectMapper canonicalMapper() {
		return JsonMapper.builder()
				.addModule(sharedNumberIntegerModule())
				.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
				.withCoercionConfig(LogicalType.Enum,
						config -> config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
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

	private static SimpleModule sharedNumberIntegerModule() {
		SharedNumberIntegerDeserializer deserializer = new SharedNumberIntegerDeserializer();
		return new SimpleModule("preview-contract-shared-number-integers")
				.addDeserializer(Integer.TYPE, deserializer)
				.addDeserializer(Integer.class, deserializer);
	}

	private static final class SharedNumberIntegerDeserializer extends StdDeserializer<Integer> {

		private SharedNumberIntegerDeserializer() {
			super(Integer.class);
		}

		@Override
		public Integer deserialize(JsonParser parser, DeserializationContext context) throws JacksonException {
			if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)
					&& !parser.hasToken(JsonToken.VALUE_NUMBER_FLOAT)) {
				return (Integer) context.handleUnexpectedToken(Integer.class, parser);
			}
			double value = parser.getDoubleValue();
			if (!Double.isFinite(value)
					|| value < Integer.MIN_VALUE
					|| value > Integer.MAX_VALUE
					|| value != Math.rint(value)) {
				return context.reportInputMismatch(
						Integer.class,
						"must round to a finite IEEE-754 integer in the signed 32-bit range");
			}
			return (int) value;
		}
	}

	/**
	 * Request-only reader that preserves the semantic {@code URL_REQUIRED} mapping for a missing
	 * {@code url}. Every other structural rule remains strict; response and problem parsing must
	 * continue to use {@link #canonicalMapper()} so absent required keys cannot look like explicit
	 * nulls.
	 */
	public static ObjectReader requestReader() {
		return canonicalMapper()
				.readerFor(ExtractionPreviewRequest.class)
				.without(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
	}
}
