package com.pinpop.placeresolution.infrastructure.context;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds collection-context model responses for tests.
 *
 * <p>Responses are assembled as maps and serialized, so a test states the values it cares about
 * and never has to escape JSON by hand — which is exactly where a caption test would go wrong.
 */
final class ContextModelResponses {

	private static final ObjectMapper MAPPER = JsonMapper.builder().build();

	private ContextModelResponses() {
	}

	static String response(Map<String, Object> collectionContext, List<Map<String, Object>> places) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("collectionContext", collectionContext);
		root.put("places", places);
		return MAPPER.writeValueAsString(root);
	}

	static Map<String, Object> emptyContext() {
		return context(null, null, null, null);
	}

	static Map<String, Object> countContext(Integer value, String evidenceQuote) {
		return context(null, null, value, evidenceQuote);
	}

	static Map<String, Object> context(
			String regionValue, String regionQuote, Integer countValue, String countQuote) {
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("collectionRegionText", field(regionValue, regionQuote));
		context.put("declaredPlaceCount", field(countValue, countQuote));
		return context;
	}

	/** A place whose name is the only field the model filled in. */
	static Map<String, Object> place(String value, String evidenceQuote) {
		Map<String, Object> place = new LinkedHashMap<>();
		place.put("placeName", field(value, evidenceQuote));
		place.put("branchHint", field(null, null));
		place.put("regionHint", field(null, null));
		place.put("addressHint", field(null, null));
		place.put("contextHint", field(null, null));
		return place;
	}

	/** Returns a copy of {@code place} carrying one more hint. */
	static Map<String, Object> with(
			Map<String, Object> place, String hint, String value, String evidenceQuote) {
		Map<String, Object> copy = new LinkedHashMap<>(place);
		copy.put(hint, field(value, evidenceQuote));
		return copy;
	}

	static Map<String, Object> field(Object value, String evidenceQuote) {
		Map<String, Object> field = new LinkedHashMap<>();
		field.put("value", value);
		field.put("evidenceQuote", evidenceQuote);
		return field;
	}
}
