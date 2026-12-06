package com.pinpop.savedplacecard.api;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** One strict JSON codec for duplicate-safe request parsing and canonical response bytes. */
final class SavedPlaceCardJson {

	private static final ObjectMapper MAPPER = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.build();

	private SavedPlaceCardJson() {
	}

	static ObjectMapper mapper() {
		return MAPPER;
	}
}
