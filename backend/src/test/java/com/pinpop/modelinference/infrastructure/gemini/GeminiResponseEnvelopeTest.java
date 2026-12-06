package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Arrays;

import com.pinpop.modelinference.infrastructure.gemini.GeminiResponseEnvelope.DiagnosticCategory;

import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class GeminiResponseEnvelopeTest {

	private static final String USAGE = """
			"usageMetadata":{"promptTokenCount":11,"candidatesTokenCount":7,\
			"totalTokenCount":21,"thoughtsTokenCount":3}""";

	private final ObjectMapper objectMapper = JsonMapper.builder().build();

	@Test
	void returnsTheModelTextExactlyAsWrittenWithoutParsingIt() {
		ModelTransportResult result = parse(envelope("STOP", "{\"any\":\"shape\"}"));

		assertThat(result).isInstanceOfSatisfying(ModelTransportResult.Succeeded.class, succeeded -> {
			assertThat(succeeded.modelJson()).isEqualTo("{\"any\":\"shape\"}");
			assertThat(succeeded.tokenUsage()).isEqualTo(new ModelTokenUsage(11L, 7L, 21L, 3L));
		});
	}

	@Test
	void mapsEveryEnvelopeFaultToItsApprovedReasonAndDiagnosticCode() {
		assertFails("not json", ModelTransportFailureReason.INVALID_OUTPUT, "GEMINI_INVALID_JSON");
		assertFails("[]", ModelTransportFailureReason.INVALID_OUTPUT, "GEMINI_INVALID_JSON");
		assertFails("{} {}", ModelTransportFailureReason.INVALID_OUTPUT, "GEMINI_INVALID_JSON");
		assertFails("{}", ModelTransportFailureReason.INVALID_OUTPUT, "GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				"{\"candidates\":{}}",
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				"{\"candidates\":[{\"finishReason\":\"STOP\"},{\"finishReason\":\"STOP\"}]}",
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				"{\"candidates\":[\"text\"]}",
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				envelope("MAX_TOKENS", "{\"partial\":true}"),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_OUTPUT_LIMIT");
	}

	@Test
	void separatesACompletionItCannotInterpretFromAnEnvelopeOfTheWrongShape() {
		assertFails(
				"{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{}\"}]}}]}",
				ModelTransportFailureReason.TRANSPORT_FAILED,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				"{\"candidates\":[{\"finishReason\":7}]}",
				ModelTransportFailureReason.TRANSPORT_FAILED,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				envelope("OTHER", "{\"any\":1}"),
				ModelTransportFailureReason.TRANSPORT_FAILED,
				"GEMINI_UNEXPECTED_RESPONSE");
	}

	@Test
	void reportsEverySafetyBlockWithTheSameCodeWhereverTheProviderStatesIt() {
		for (String reason : new String[] { "SAFETY", "PROHIBITED_CONTENT", "RECITATION" }) {
			assertFails(
					envelope(reason, "{\"any\":1}"),
					ModelTransportFailureReason.SAFETY_BLOCKED,
					"GEMINI_SAFETY_BLOCKED");
			assertFails(
					"{\"promptFeedback\":{\"blockReason\":\"" + reason + "\"}}",
					ModelTransportFailureReason.SAFETY_BLOCKED,
					"GEMINI_SAFETY_BLOCKED");
			assertFails(
					"{\"candidates\":[],\"promptFeedback\":{\"blockReason\":\"" + reason + "\"}}",
					ModelTransportFailureReason.SAFETY_BLOCKED,
					"GEMINI_SAFETY_BLOCKED");
		}
	}

	@Test
	void refusesATextPartThatCarriesAnythingBeyondTheAllowedThoughtMetadata() {
		String signature = Base64.getEncoder().encodeToString("thought".getBytes(StandardCharsets.UTF_8));

		assertThat(parse(part("\"text\":\"{}\",\"thoughtSignature\":\"" + signature + "\",\"thought\":false")))
			.isInstanceOf(ModelTransportResult.Succeeded.class);

		assertFails(
				part("\"text\":\"{}\",\"unknown\":1"),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				part("\"text\":\"{}\",\"thought\":true"),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				part("\"text\":\"{}\",\"thoughtSignature\":\"not base64 $$\""),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
		assertFails(
				part("\"text\":7"),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_UNEXPECTED_RESPONSE");
	}

	@Test
	void treatsAWellShapedEnvelopeCarryingNoModelTextAsAnUnusableDocument() {
		assertFails(
				envelope("STOP", ""),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_INVALID_JSON");
		assertFails(
				envelope("STOP", "   "),
				ModelTransportFailureReason.INVALID_OUTPUT,
				"GEMINI_INVALID_JSON");
	}

	@Test
	void reportsTheTokensTheProviderStatedAndDropsEveryUnusableCount() {
		assertThat(usageOf(parse("""
				{"usageMetadata":{"promptTokenCount":-1,"candidatesTokenCount":"7",\
				"totalTokenCount":2.5},"candidates":[]}""")))
			.isEqualTo(ModelTokenUsage.absent());
		assertThat(usageOf(parse("{\"usageMetadata\":[],\"candidates\":[]}")))
			.isEqualTo(ModelTokenUsage.absent());
		assertThat(usageOf(parse("{\"candidates\":[]}"))).isEqualTo(ModelTokenUsage.absent());
		assertThat(usageOf(parse("{" + USAGE + ",\"candidates\":[]}")))
			.isEqualTo(new ModelTokenUsage(11L, 7L, 21L, 3L));
	}

	@Test
	void everyR7DiagnosticHasAnExplicitFixtureAndKeepsItsPublicFailureTuple() {
		assertThat(diagnosticCases().stream().map(EnvelopeCase::category).distinct())
				.containsExactlyInAnyOrderElementsOf(Arrays.asList(DiagnosticCategory.values()));
		for (EnvelopeCase fixture : diagnosticCases()) {
			var diagnosed = GeminiResponseEnvelope.diagnose(
					fixture.body().getBytes(StandardCharsets.UTF_8), this.objectMapper);
			assertThat(diagnosed.category()).as(fixture.body()).isEqualTo(fixture.category());
			assertThat(diagnosed.result()).isEqualTo(parse(fixture.body()));
			fixture.assertPublicResult(diagnosed.result());
		}
	}

	static List<EnvelopeCase> diagnosticCases() {
		return List.of(
				new EnvelopeCase(envelope("STOP", "{\"sku\":\"a-1\"}"), DiagnosticCategory.NONE, null, null),
				fault("not json R7_FORBIDDEN_PROVIDER_BODY", DiagnosticCategory.ENVELOPE_INVALID_JSON,
						"GEMINI_INVALID_JSON"),
				fault("{\"candidates\":[", DiagnosticCategory.ENVELOPE_INVALID_JSON, "GEMINI_INVALID_JSON"),
				fault("[]", DiagnosticCategory.ENVELOPE_INVALID_JSON, "GEMINI_INVALID_JSON"),
				fault("{}", DiagnosticCategory.CANDIDATES_MISSING_OR_WRONG_TYPE),
				fault("{\"candidates\":{}}", DiagnosticCategory.CANDIDATES_MISSING_OR_WRONG_TYPE),
				fault("{\"candidates\":[]}", DiagnosticCategory.CANDIDATE_COUNT_INVALID),
				fault("{\"candidates\":[{},{}]}", DiagnosticCategory.CANDIDATE_COUNT_INVALID),
				fault("{\"candidates\":[7]}", DiagnosticCategory.CANDIDATE_SHAPE_INVALID),
				new EnvelopeCase("{\"candidates\":[{}]}", DiagnosticCategory.FINISH_REASON_MISSING_OR_WRONG_TYPE,
						ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE"),
				new EnvelopeCase("{\"candidates\":[{\"finishReason\":7}]}",
						DiagnosticCategory.FINISH_REASON_MISSING_OR_WRONG_TYPE,
						ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE"),
				new EnvelopeCase(envelope("SAFETY", "{}"), DiagnosticCategory.FINISH_SAFETY,
						ModelTransportFailureReason.SAFETY_BLOCKED, "GEMINI_SAFETY_BLOCKED"),
				new EnvelopeCase("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}",
						DiagnosticCategory.FINISH_SAFETY,
						ModelTransportFailureReason.SAFETY_BLOCKED, "GEMINI_SAFETY_BLOCKED"),
				new EnvelopeCase(envelope("BLOCKLIST", "{}"), DiagnosticCategory.FINISH_BLOCKLIST,
						ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE"),
				new EnvelopeCase(envelope("SPII", "{}"), DiagnosticCategory.FINISH_SPII,
						ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE"),
				fault(envelope("MAX_TOKENS", "{}"), DiagnosticCategory.FINISH_OUTPUT_LIMIT, "GEMINI_OUTPUT_LIMIT"),
				new EnvelopeCase(envelope("R7_FORBIDDEN_REASON", "{}"), DiagnosticCategory.FINISH_OTHER,
						ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE"),
				fault("{\"candidates\":[{\"finishReason\":\"STOP\"}]}", DiagnosticCategory.PART_COUNT_OR_SHAPE_INVALID),
				fault(parts("[{},{}]"), DiagnosticCategory.PART_COUNT_OR_SHAPE_INVALID),
				fault(parts("[7]"), DiagnosticCategory.PART_COUNT_OR_SHAPE_INVALID),
				fault(part("\"thought\":false"), DiagnosticCategory.TEXT_MISSING_OR_WRONG_TYPE),
				fault(part("\"text\":7"), DiagnosticCategory.TEXT_MISSING_OR_WRONG_TYPE),
				fault(part("\"text\":\"{}\",\"R7_FORBIDDEN_FIELD\":\"R7_FORBIDDEN_PROVIDER_MESSAGE\""),
						DiagnosticCategory.PART_UNKNOWN_FIELD),
				fault(part("\"text\":\"{}\",\"thought\":true"), DiagnosticCategory.THOUGHT_FLAG_INVALID),
				fault(part("\"text\":\"{}\",\"thought\":7"), DiagnosticCategory.THOUGHT_FLAG_INVALID),
				fault(part("\"text\":\"{}\",\"thoughtSignature\":\"not base64 $$\""),
						DiagnosticCategory.THOUGHT_SIGNATURE_INVALID),
				fault(part("\"text\":\"{}\",\"thoughtSignature\":null"), DiagnosticCategory.THOUGHT_SIGNATURE_INVALID),
				fault(envelope("STOP", "   "), DiagnosticCategory.TEXT_BLANK, "GEMINI_INVALID_JSON"));
	}

	private static String parts(String value) {
		return "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":" + value + "}}]}";
	}

	private static EnvelopeCase fault(String body, DiagnosticCategory category) {
		return fault(body, category, "GEMINI_UNEXPECTED_RESPONSE");
	}

	private static EnvelopeCase fault(String body, DiagnosticCategory category, String code) {
		return new EnvelopeCase(body, category, ModelTransportFailureReason.INVALID_OUTPUT, code);
	}

	record EnvelopeCase(String body, DiagnosticCategory category,
			ModelTransportFailureReason failure, String code) {
		void assertPublicResult(ModelTransportResult result) {
			if (failure == null) {
				assertThat(result).isInstanceOf(ModelTransportResult.Succeeded.class);
			}
			else {
				assertThat(result).isInstanceOfSatisfying(ModelTransportResult.Failed.class, failed -> {
					assertThat(failed.reason()).isEqualTo(failure);
					assertThat(failed.providerReasonCode()).isEqualTo(code);
					assertThat(failed.retryable()).isFalse();
				});
			}
		}
	}

	private static String envelope(String finishReason, String modelText) {
		return "{" + USAGE + ",\"candidates\":[{\"finishReason\":\"" + finishReason
				+ "\",\"content\":{\"parts\":[{\"text\":\"" + modelText.replace("\"", "\\\"")
				+ "\"}]}}]}";
	}

	private static String part(String members) {
		return "{" + USAGE + ",\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{"
				+ members + "}]}}]}";
	}

	private ModelTransportResult parse(String responseBody) {
		return GeminiResponseEnvelope.parse(
				responseBody.getBytes(StandardCharsets.UTF_8), this.objectMapper);
	}

	private void assertFails(
			String responseBody, ModelTransportFailureReason reason, String providerReasonCode) {
		assertThat(parse(responseBody)).isInstanceOfSatisfying(
				ModelTransportResult.Failed.class,
				failed -> {
					assertThat(failed.reason()).isEqualTo(reason);
					assertThat(failed.providerReasonCode()).isEqualTo(providerReasonCode);
					assertThat(failed.retryable()).isFalse();
				});
	}

	private static ModelTokenUsage usageOf(ModelTransportResult result) {
		return switch (result) {
			case ModelTransportResult.Succeeded succeeded -> succeeded.tokenUsage();
			case ModelTransportResult.Failed failed -> failed.tokenUsage();
		};
	}
}
