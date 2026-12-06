package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.time.Duration;

import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;

import org.junit.jupiter.api.Test;

class GeminiErrorDiagnosticsTest {

    @Test
    void extractsOnlyKnownQuotaAndBoundedRetryHints() {
        byte[] response = """
                {"error":{"code":429,"status":"RESOURCE_EXHAUSTED","message":"private detail",
                  "details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure",
                    "violations":[{"quotaMetric":"generativelanguage.googleapis.com/generate_content_free_tier_input_token_count"}]},
                    {"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"17s"}]}}
                """.getBytes(StandardCharsets.UTF_8);
        assertThat(GeminiErrorDiagnostics.rateLimit(response, null)).isEqualTo(
                new GeminiErrorDiagnostics.RateLimit(GeminiErrorDiagnostics.ProviderStatus.RESOURCE_EXHAUSTED,
                        GeminiErrorDiagnostics.QuotaKind.TOKENS, 17));
        assertThat(GeminiErrorDiagnostics.rateLimit(response, 25).retryAfterSeconds()).isEqualTo(25);
        assertThat(GeminiErrorDiagnostics.rateLimit(new byte[32_769], null).quota())
                .isEqualTo(GeminiErrorDiagnostics.QuotaKind.UNKNOWN);
        assertThat(GeminiErrorDiagnostics.rateLimit("{broken".getBytes(StandardCharsets.UTF_8), null).status())
                .isEqualTo(GeminiErrorDiagnostics.ProviderStatus.UNKNOWN);
        assertThat(GeminiErrorDiagnostics.boundedSeconds(java.util.List.of("15", "30"))).isNull();
        assertThat(GeminiErrorDiagnostics.boundedSeconds(java.util.List.of("99999"))).isNull();
        assertThat(GeminiErrorDiagnostics.boundedSeconds(java.util.List.of("retry in 30 seconds"))).isNull();
    }

	@Test
	void recognizesOnlyExplicitProviderFieldPaths() {
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'generation_config.response_json_schema.properties.place': not supported")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.RESPONSE_JSON_SCHEMA);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'generationConfig.thinkingConfig.thinkingLevel'")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.THINKING_CONFIG);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'generation_config.max_output_tokens'")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.MAX_OUTPUT_TOKENS);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'contents[0].parts[0].text'")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.CONTENTS);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'system_instruction.parts[0].text'")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.SYSTEM_INSTRUCTION);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'model'")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.MODEL);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'store'")))
				.extracting(GeminiErrorDiagnostics.ErrorClassification::field)
				.isEqualTo(GeminiErrorDiagnostics.FieldCategory.STORE);
	}

	@Test
	void genericAndAmbiguousErrorsStayUnknown() {
		var generic = GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"The request is invalid. Please inspect the schema and caption."));
		assertThat(generic.status()).isEqualTo(GeminiErrorDiagnostics.ProviderStatus.INVALID_ARGUMENT);
		assertThat(generic.field()).isEqualTo(GeminiErrorDiagnostics.FieldCategory.UNKNOWN);
		assertThat(generic.disposition()).isEqualTo(GeminiErrorDiagnostics.Disposition.CLASSIFIED);
		var ambiguous = GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT",
				"Invalid value at 'contents[0]' and at 'generationConfig.responseJsonSchema'"));
		assertThat(ambiguous.field()).isEqualTo(GeminiErrorDiagnostics.FieldCategory.UNKNOWN);
		assertThat(GeminiErrorDiagnostics.classify(error("PERMISSION_DENIED", "not authorized")).status())
				.isEqualTo(GeminiErrorDiagnostics.ProviderStatus.PERMISSION_DENIED);
		assertThat(GeminiErrorDiagnostics.classify(error("RESOURCE_EXHAUSTED", "busy")).status())
				.isEqualTo(GeminiErrorDiagnostics.ProviderStatus.RESOURCE_EXHAUSTED);
		assertThat(GeminiErrorDiagnostics.classify(error("INTERNAL", "error")).status())
				.isEqualTo(GeminiErrorDiagnostics.ProviderStatus.INTERNAL);
	}

	@Test
	void rejectsMalformedDuplicateAndInvalidUtf8WithoutReportingAnyProviderText() {
		assertThat(GeminiErrorDiagnostics.classify(new byte[0]).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.EMPTY);
		assertThat(GeminiErrorDiagnostics.classify("{not json}".getBytes(StandardCharsets.UTF_8)).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.INVALID_JSON);
		assertThat(GeminiErrorDiagnostics.classify(
				"{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"status\":\"INTERNAL\",\"message\":\"x\"}}"
					.getBytes(StandardCharsets.UTF_8)).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.INVALID_JSON);
		assertThat(GeminiErrorDiagnostics.classify(new byte[] { (byte) 0xc3, (byte) 0x28 }).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.INVALID_JSON);
		assertThat(GeminiErrorDiagnostics.classify("{}{}".getBytes(StandardCharsets.UTF_8)).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.INVALID_JSON);
	}

	@Test
	void enforcesDocumentArrayDepthAndUtf8StringLimits() {
		String base = "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"x\"},\"pad\":[";
		String fixed = base + ("\"" + "a".repeat(4_000) + "\",").repeat(8);
		byte[] exact = (fixed + "\"" + "b".repeat(32_768 - fixed.length() - 4) + "\"]}")
				.getBytes(StandardCharsets.UTF_8);
		assertThat(exact).hasSize(32_768);
		assertThat(GeminiErrorDiagnostics.classify(exact).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.CLASSIFIED);
		byte[] oversized = java.util.Arrays.copyOf(exact, 32_769);
		assertThat(GeminiErrorDiagnostics.classify(oversized).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.LIMIT_EXCEEDED);
		String array = "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"x\"},\"other\":["
				+ "0,".repeat(16) + "0]}";
		assertThat(GeminiErrorDiagnostics.classify(array.getBytes(StandardCharsets.UTF_8)).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.LIMIT_EXCEEDED);
		String deep = "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"x\"},\"other\":"
				+ "[".repeat(9) + "0" + "]".repeat(9) + "}";
		assertThat(GeminiErrorDiagnostics.classify(deep.getBytes(StandardCharsets.UTF_8)).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.LIMIT_EXCEEDED);
		assertThat(GeminiErrorDiagnostics.classify(error("INVALID_ARGUMENT", "한".repeat(1_366))).disposition())
				.isEqualTo(GeminiErrorDiagnostics.Disposition.LIMIT_EXCEEDED);
	}

	@Test
	void reportsBoundedSchemaShapeWithoutFieldNamesOrInputText() {
		var shape = GeminiErrorDiagnostics.shape(request("""
				{"properties":{"first":{"$ref":"#/$defs/Thing"},"second":{"type":"string"}}}
				"""));
		assertThat(shape.schemaPropertyCount()).isEqualTo(2);
		assertThat(shape.schemaRefCount()).isEqualTo(1);
		assertThat(shape.schemaMaxDepth()).isEqualTo(3);
		assertThat(shape.shapeCountsSaturated()).isFalse();
		assertThat(shape.inputTextUtf8Bytes()).isEqualTo("한글".getBytes(StandardCharsets.UTF_8).length);

		StringBuilder many = new StringBuilder("{\"properties\":{");
		for (int index = 0; index < 4_097; index++) {
			if (index > 0) many.append(',');
			many.append("\"p").append(index).append("\":{}");
		}
		many.append("}}");
		var capped = GeminiErrorDiagnostics.shape(request(many.toString()));
		assertThat(capped.schemaPropertyCount()).isEqualTo(4_096);
		assertThat(capped.schemaRefCount()).isEqualTo(4_096);
		assertThat(capped.schemaMaxDepth()).isEqualTo(32);
		assertThat(capped.shapeCountsSaturated()).isTrue();
	}

	private static ModelTransportRequest request(String schema) {
		return new ModelTransportRequest(new ModelProviderSnapshot("test-key", URI.create("http://127.0.0.1:8081"),
				Duration.ofSeconds(5)), "gemini-3.5-flash-lite", "instruction", schema, "한글", 131_072,
				Duration.ofSeconds(5), () -> false);
	}

	private static byte[] error(String status, String message) {
		return ("{\"error\":{\"code\":400,\"status\":\"" + status
				+ "\",\"message\":\"" + message + "\"}}")
				.getBytes(StandardCharsets.UTF_8);
	}
}
