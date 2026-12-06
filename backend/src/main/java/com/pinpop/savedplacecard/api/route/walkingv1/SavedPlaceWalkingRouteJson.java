package com.pinpop.savedplacecard.api.route.walkingv1;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

final class SavedPlaceWalkingRouteJson {

	private static final ObjectMapper MAPPER = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
			.build();

	private SavedPlaceWalkingRouteJson() {
	}

	static ObjectMapper mapper() {
		return MAPPER;
	}
}
