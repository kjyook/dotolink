package com.pinpop.placeresolution.infrastructure.context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

final class SourceContextV2Responses {

	private static final ObjectMapper MAPPER = JsonMapper.builder().build();

	private SourceContextV2Responses() {
	}

	static Map<String, Object> root(List<Map<String, Object>> places) {
		Map<String, Object> root = linked();
		root.put("collectionContext", collection(null, null, null, null));
		root.put("sourcePresentation", presentation("NOT_STATED", null, List.of(), List.of()));
		root.put("sharedPlaceClaims", new ArrayList<>());
		root.put("places", new ArrayList<>(places));
		return root;
	}

	static Map<String, Object> collection(
			String region, String regionQuote, Integer count, String countQuote) {
		Map<String, Object> value = linked();
		value.put("collectionRegionText", field(region, regionQuote));
		value.put("declaredPlaceCount", field(count, countQuote));
		return value;
	}

	static Map<String, Object> presentation(
			String status,
			String title,
			List<String> titleQuotes,
			List<Map<String, Object>> tags) {
		Map<String, Object> value = linked();
		value.put("status", status);
		Map<String, Object> titleValue = linked();
		titleValue.put("value", title);
		titleValue.put("evidenceQuotes", titleQuotes);
		value.put("title", titleValue);
		value.put("tags", new ArrayList<>(tags));
		return value;
	}

	static Map<String, Object> tag(String type, String text, String quote) {
		Map<String, Object> value = linked();
		value.put("type", type);
		value.put("text", text);
		value.put("evidenceQuote", quote);
		return value;
	}

	static Map<String, Object> claim(String type, String text, String quote) {
		Map<String, Object> value = linked();
		value.put("attributeType", type);
		value.put("text", text);
		value.put("evidenceQuote", quote);
		return value;
	}

	static Map<String, Object> place(String name, String nameQuote) {
		Map<String, Object> value = linked();
		value.put("placeName", field(name, nameQuote));
		value.put("branchHint", field(null, null));
		value.put("regionHint", field(null, null));
		value.put("addressHint", field(null, null));
		value.put("contextHint", field(null, null));
		value.put("attribution", attribution("NOT_STATED_FOR_PLACE", List.of()));
		value.put("summary", summary(null, List.of()));
		value.put("keywords", new ArrayList<>());
		value.put("mentionedItems", new ArrayList<>());
		value.put("businessHours", new ArrayList<>());
		return value;
	}

	static Map<String, Object> attribution(String status, List<String> ambiguityQuotes) {
		Map<String, Object> value = linked();
		value.put("status", status);
		value.put("ambiguousEvidenceQuotes", ambiguityQuotes);
		return value;
	}

	static Map<String, Object> summary(String value, List<String> quotes) {
		Map<String, Object> result = linked();
		result.put("value", value);
		result.put("evidenceQuotes", quotes);
		return result;
	}

	static Map<String, Object> textItem(String text, String quote) {
		Map<String, Object> value = linked();
		value.put("text", text);
		value.put("evidenceQuote", quote);
		return value;
	}

	static Map<String, Object> mentionedItem(
			String type, String text, String quote) {
		Map<String, Object> value = linked();
		value.put("type", type);
		value.put("text", text);
		value.put("evidenceQuote", quote);
		return value;
	}

	static Map<String, Object> field(Object value, String quote) {
		Map<String, Object> result = linked();
		result.put("value", value);
		result.put("evidenceQuote", quote);
		return result;
	}

	static String json(Map<String, Object> value) {
		return MAPPER.writeValueAsString(value);
	}

	@SuppressWarnings("unchecked")
	static <T> T value(Map<String, Object> object, String key) {
		return (T) object.get(key);
	}

	private static Map<String, Object> linked() {
		return new LinkedHashMap<>();
	}
}
