package com.pinpop.savedplacecard.api.query;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

final class SavedPlaceCardQueryJson {

	private static final ObjectMapper MAPPER = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.build();

	private SavedPlaceCardQueryJson() {
	}

	static ObjectMapper mapper() {
		return MAPPER;
	}
}
