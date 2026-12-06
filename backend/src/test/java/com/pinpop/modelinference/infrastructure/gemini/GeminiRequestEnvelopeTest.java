package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class GeminiRequestEnvelopeTest {

	private final ObjectMapper objectMapper = JsonMapper.builder().build();

	@Test
	void mapFirstPreflightCountsTheActualEscapedUtf8Envelope() {
		String system = "한글 \"따옴표\"\n\\역슬래시", schema = "{\"type\":\"object\"}", input = "가\n\"나\"\\다";
		var profile = new com.pinpop.modelinference.application.port.in.StructuredPromptProfile(
				"test", "v1", "gemini-3.5-flash-lite", system, schema, 1024);
		assertThat(com.pinpop.placeenrichment.bootstrap.worker.StructuredPromptRequestSizer.bytes(profile,
				new com.pinpop.modelinference.application.port.in.StructuredPromptInput(input), this.objectMapper))
				.isEqualTo(GeminiRequestEnvelope.requestBody(request(system, schema, input), this.objectMapper).length);
	}

	@Test
	void writesTheApprovedWireShapeWithItsExactMemberOrder() {
		String body = bodyOf(request("system instruction", "{\"type\":\"object\"}", "input text"));

		assertThat(body).isEqualTo("""
				{"store":false,"systemInstruction":{"parts":[{"text":"system instruction"}]},\
				"contents":[{"role":"user","parts":[{"text":"input text"}]}],\
				"generationConfig":{"maxOutputTokens":8192,\
				"thinkingConfig":{"thinkingLevel":"MINIMAL"},\
				"responseMimeType":"application/json","responseJsonSchema":{"type":"object"}}}""");
	}

	@Test
	void carriesTheInputTextVerbatimWithoutFramingOrInterpretingIt() {
		String framedByTheCaller = "SOURCE_CAPTION_JSON:\n{\"caption\":\"line\\nbreak \\\"quoted\\\"\"}";

		String body = bodyOf(request("s", "{\"type\":\"object\"}", framedByTheCaller));

		assertThat(this.objectMapper.readTree(body.getBytes(StandardCharsets.UTF_8))
			.path("contents").get(0).path("parts").get(0).path("text").stringValue())
			.isEqualTo(framedByTheCaller);
	}

	@Test
	void placesTheSuppliedSchemaOnTheWireWithItsOwnMemberOrderPreserved() {
		String schema = """
				{"type":"object","required":["b","a"],\
				"properties":{"b":{"type":"string"},"a":{"type":"integer"}}}""";

		assertThat(bodyOf(request("s", schema, "i")))
			.contains("\"responseJsonSchema\":" + schema);
	}

	@Test
	void refusesToBuildABodyForASchemaThatIsNotOneJsonDocument() {
		assertThat(GeminiRequestEnvelope.requestBody(
				request("s", "{\"type\":", "i"), this.objectMapper)).isNull();
		assertThat(GeminiRequestEnvelope.requestBody(
				request("s", "{} {}", "i"), this.objectMapper)).isNull();
	}

	private String bodyOf(ModelTransportRequest request) {
		return new String(
				GeminiRequestEnvelope.requestBody(request, this.objectMapper), StandardCharsets.UTF_8);
	}

	private static ModelTransportRequest request(
			String systemInstruction, String responseSchemaJson, String inputText) {
		return new ModelTransportRequest(
				new ModelProviderSnapshot(
						"test-credential", URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(5)),
				"gemini-3.5-flash-lite",
				systemInstruction,
				responseSchemaJson,
				inputText,
				1_024,
				Duration.ofSeconds(5),
				() -> false);
	}
}
