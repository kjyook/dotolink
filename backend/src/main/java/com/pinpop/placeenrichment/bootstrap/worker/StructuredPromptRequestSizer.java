package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import tools.jackson.databind.ObjectMapper;

/**
 * Caller-owned wire size preflight only; dispatch remains the public model capability.
 * The fixed envelope is parity-tested against that capability's actual Gemini wire.
 */
public final class StructuredPromptRequestSizer {
	private StructuredPromptRequestSizer() { }
	public static int bytes(StructuredPromptProfile profile, StructuredPromptInput input, ObjectMapper json) {
		Map<String, Object> config = member("maxOutputTokens", 8192,
				"thinkingConfig", member("thinkingLevel", "MINIMAL"), "responseMimeType", "application/json",
				"responseJsonSchema", json.readTree(profile.responseSchemaJson()));
		return json.writeValueAsBytes(member("store", false,
				"systemInstruction", member("parts", List.of(member("text", profile.systemInstruction()))),
				"contents", List.of(member("role", "user", "parts", List.of(member("text", input.text())))),
				"generationConfig", config)).length;
	}
	private static Map<String, Object> member(Object... entries) {
		Map<String, Object> result = new LinkedHashMap<>();
		for (int i = 0; i < entries.length; i += 2) result.put((String) entries[i], entries[i + 1]);
		return result;
	}
}
