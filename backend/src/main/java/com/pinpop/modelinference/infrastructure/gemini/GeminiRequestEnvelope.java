package com.pinpop.modelinference.infrastructure.gemini;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Builds the Gemini {@code generateContent} request body from opaque prompt material.
 *
 * <p>The caller's system instruction, input text and response schema are placed on the wire
 * exactly as supplied: this class frames nothing, knows no field of the caller's domain and
 * never inspects the input text. Member order is fixed because the body is compared byte for
 * byte against the approved request shape.
 */
final class GeminiRequestEnvelope {

	private GeminiRequestEnvelope() {
	}

	/**
	 * Returns the request body, or {@code null} when the supplied response schema is not one
	 * well-formed JSON document and therefore cannot be placed on the wire.
	 */
	static byte[] requestBody(ModelTransportRequest request, ObjectMapper objectMapper) {
		JsonNode responseJsonSchema = GeminiJsonDocuments.parseSingle(
				objectMapper, request.responseSchemaJson().getBytes(StandardCharsets.UTF_8));
		if (responseJsonSchema == null) {
			return null;
		}

		Map<String, Object> generationConfig = new LinkedHashMap<>();
		generationConfig.put("maxOutputTokens", GeminiProtocol.MAX_OUTPUT_TOKENS);
		generationConfig.put("thinkingConfig", member("thinkingLevel", "MINIMAL"));
		generationConfig.put("responseMimeType", "application/json");
		generationConfig.put("responseJsonSchema", responseJsonSchema);

		Map<String, Object> body = new LinkedHashMap<>();
		/* Project logging stays off for every request; see GeminiProviderPolicy for what that
		 * does and does not mean. */
		body.put("store", false);
		body.put("systemInstruction", member(
				"parts", List.of(member("text", request.systemInstruction()))));
		body.put("contents", List.of(member(
				"role", "user",
				"parts", List.of(member("text", request.inputText())))));
		body.put("generationConfig", generationConfig);
		return objectMapper.writeValueAsBytes(body);
	}

	private static Map<String, Object> member(Object... keyValues) {
		Map<String, Object> result = new LinkedHashMap<>();
		for (int index = 0; index < keyValues.length; index += 2) {
			result.put((String) keyValues[index], keyValues[index + 1]);
		}
		return result;
	}
}
