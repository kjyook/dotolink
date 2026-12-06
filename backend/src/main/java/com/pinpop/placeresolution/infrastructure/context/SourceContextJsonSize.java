package com.pinpop.placeresolution.infrastructure.context;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;

import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PostgreSQL jsonb::text byte counting, independent of canonical digest serialization. */
public final class SourceContextJsonSize {
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private SourceContextJsonSize() { }

	public static void validate(JsonNode snapshot) {
		String version = snapshot.path("schemaVersion").stringValue();
		int cap = SourceContextSnapshot.QUALITY_SCHEMA_VERSION.equals(version) ? 131072 : 8192;
		require(snapshot.get("contextExtraction"), cap);
		for (String name : java.util.List.of("collectionContext", "sourcePresentation", "sharedPlaceClaims")) require(snapshot.get(name), 8192);
		for (JsonNode place : snapshot.path("placeContexts")) {
			require(place.get("identityContext"), 8192);
			require(place.get("placeContext"), 8192);
		}
	}

	public static void require(JsonNode node, int maximum) {
		if (node == null || bytes(node) > maximum) throw new IllegalArgumentException("source context JSON exceeds persistence bound");
	}

	public static long bytes(JsonNode node) {
		if (node.isObject()) {
			long bytes = 2;
			int index = 0;
			for (var property : node.properties()) {
				if (index++ > 0) bytes += 2; // comma and space
				bytes += utf8(JSON.writeValueAsString(property.getKey())) + 2 + bytes(property.getValue());
			}
			return bytes;
		}
		if (node.isArray()) {
			long bytes = 2; int index = 0;
			for (JsonNode value : node) { if (index++ > 0) bytes += 2; bytes += bytes(value); }
			return bytes;
		}
		if (node.isNumber()) return utf8(node.decimalValue().toPlainString());
		return utf8(JSON.writeValueAsString(node));
	}
	private static int utf8(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
}
