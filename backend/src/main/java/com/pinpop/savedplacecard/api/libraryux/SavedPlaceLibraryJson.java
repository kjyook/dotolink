package com.pinpop.savedplacecard.api.libraryux;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

final class SavedPlaceLibraryJson {
	private static final ObjectMapper MAPPER = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
			.build();

	private SavedPlaceLibraryJson() { }

	static ObjectMapper mapper() { return MAPPER; }
}
