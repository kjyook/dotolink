package com.pinpop.savedplacecard.api.visit;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Duplicate-safe parser for the two exact request object shapes. */
final class SavedPlaceVisitJson {

	private static final ObjectMapper MAPPER = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
		.build();

	private SavedPlaceVisitJson() {
	}

	static ObjectMapper mapper() {
		return MAPPER;
	}
}
