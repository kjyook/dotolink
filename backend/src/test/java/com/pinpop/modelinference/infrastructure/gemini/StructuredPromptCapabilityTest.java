package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;

import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.modelinference.application.port.in.ModelInvocationOutcome;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the whole capability — readiness, service and the real Gemini adapter — against a loopback
 * stub, which is where the observation a consumer will publish is actually produced. No test here
 * reaches a real provider or injects a real credential.
 */
class StructuredPromptCapabilityTest {

	private static final String SYSTEM_INSTRUCTION = "extract what the source states";

	private static final String SCHEMA = """
			{"type":"object","additionalProperties":false,"required":["sku"],\
			"properties":{"sku":{"type":"string"}}}""";

	/** Hashes are taken over the exact UTF-8 bytes of the supplied prompt and schema. */
	private static final String PROMPT_HASH =
			"sha256:6d9308cb69e5fbe2578d22b655d4c0a42fd74f7048d9e2cf93aeb2f481302575";

	private final ObjectMapper objectMapper = JsonMapper.builder().build();

	@Test
	void aDeliveredResponseIsObservedWithTheThirteenSanitizedFieldsOnly() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, """
					{"usageMetadata":{"promptTokenCount":31,"candidatesTokenCount":9,\
					"totalTokenCount":45,"thoughtsTokenCount":5},\
					"candidates":[{"finishReason":"STOP","content":{"parts":[\
					{"text":"{\\"sku\\":\\"a-1\\"}"}]}}]}""");

			RunStructuredPromptResult result = run(stub);

			assertThat(result).isInstanceOfSatisfying(
					RunStructuredPromptResult.Succeeded.class,
					succeeded -> {
						assertThat(succeeded.json()).isEqualTo("{\"sku\":\"a-1\"}");
						ModelInvocationObservation observation = succeeded.observation();
						assertThat(observation.profileId()).isEqualTo("inventory-v1");
						assertThat(observation.profileVersion()).isEqualTo("v1");
						assertThat(observation.modelId()).isEqualTo("gemini-3.5-flash-lite");
						assertThat(observation.promptHash()).matches("sha256:[0-9a-f]{64}");
						assertThat(observation.schemaHash()).matches("sha256:[0-9a-f]{64}");
						assertThat(observation.callCount()).isEqualTo(1);
						assertThat(observation.outcome()).isEqualTo(ModelInvocationOutcome.SUCCEEDED);
						assertThat(observation.providerReasonCode()).isNull();
						assertThat(observation.promptTokenCount()).isEqualTo(31L);
						assertThat(observation.candidatesTokenCount()).isEqualTo(9L);
						assertThat(observation.totalTokenCount()).isEqualTo(45L);
						assertThat(observation.thoughtsTokenCount()).isEqualTo(5L);
					});
			assertThat(stub.requests()).hasSize(1);
		}
	}

	@Test
	void observationAndResultCarryNoPromptInputModelTextOrCredential() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, """
					{"candidates":[{"finishReason":"STOP","content":{"parts":[\
					{"text":"{\\"sku\\":\\"secret-sku\\"}"}]}}]}""");

			RunStructuredPromptResult result = run(stub);

			assertThat(result.toString())
				.doesNotContain(SYSTEM_INSTRUCTION)
				.doesNotContain("SOURCE_TEXT")
				.doesNotContain("secret-sku")
				.doesNotContain("test-credential");
			assertThat(result.observation().toString())
				.doesNotContain(SYSTEM_INSTRUCTION)
				.doesNotContain("SOURCE_TEXT")
				.doesNotContain("secret-sku")
				.doesNotContain("test-credential")
				.doesNotContain("finishReason");
		}
	}

	@Test
	void aRejectedResponseIsObservedAsOneCallCarryingItsProviderDiagnostic() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, """
					{"usageMetadata":{"promptTokenCount":31},\
					"candidates":[{"finishReason":"STOP","content":{"parts":[\
					{"text":"{\\"sku\\":7}"}]}}]}""");

			RunStructuredPromptResult result = run(stub);

			assertThat(result).isInstanceOfSatisfying(
					RunStructuredPromptResult.Failed.class,
					failed -> {
						assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.INVALID_OUTPUT);
						assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_SCHEMA_MISMATCH");
						assertThat(failed.retryable()).isFalse();
						assertThat(failed.observation().callCount()).isEqualTo(1);
						assertThat(failed.observation().outcome())
							.isEqualTo(ModelInvocationOutcome.INVALID_OUTPUT);
						assertThat(failed.observation().providerReasonCode())
							.isEqualTo("GEMINI_SCHEMA_MISMATCH");
						assertThat(failed.observation().promptTokenCount()).isEqualTo(31L);
					});
			assertThat(stub.requests()).hasSize(1);
		}
	}

	@Test
	void aSchemaTheCapabilityCannotEnforceIsObservedAsAMisconfigurationWithoutACall()
			throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			RunStructuredPromptResult result = run(stub, "{\"type\":123}");

			assertThat(result).isInstanceOfSatisfying(
					RunStructuredPromptResult.Failed.class,
					failed -> {
						assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.MISCONFIGURED);
						assertThat(failed.providerReasonCode()).isNull();
						assertThat(failed.observation().callCount()).isZero();
						assertThat(failed.observation().outcome())
							.isEqualTo(ModelInvocationOutcome.MISCONFIGURED);
						assertThat(failed.observation().totalTokenCount()).isNull();
					});
			assertThat(stub.requests()).isEmpty();
		}
	}

	@Test
	void hashesTheSuppliedPromptBytesTheWayTheExistingProviderObservationDoes() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, """
					{"candidates":[{"finishReason":"STOP","content":{"parts":[\
					{"text":"{\\"sku\\":\\"a-1\\"}"}]}}]}""");

			assertThat(run(stub).observation().promptHash()).isEqualTo(PROMPT_HASH);
		}
	}

	private RunStructuredPromptResult run(GeminiStubServer stub) {
		return run(stub, SCHEMA);
	}

	private RunStructuredPromptResult run(GeminiStubServer stub, String responseSchemaJson) {
		try (GeminiHttpTransport httpTransport = new LoopbackOnlyGeminiHttpTransport(
				new JdkGeminiHttpTransport(HttpClient.newHttpClient()))) {
			ModelProviderSnapshot snapshot = new ModelProviderSnapshot(
					"test-credential", stub.baseUri(), Duration.ofSeconds(5));
			ModelInferenceReadiness readiness = new ModelInferenceReadinessService(
					() -> new ModelProviderResolution.Resolved(snapshot)).check();
			assertThat(readiness).isInstanceOf(ModelInferenceReadiness.Ready.class);

			StructuredPromptService service = new StructuredPromptService(
					Optional.of(new GeminiModelTransport(
							new GeminiExchange(httpTransport),
							new NetworkntModelOutputSchemaValidator(),
							this.objectMapper)),
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
					System::nanoTime);
			return service.run(new RunStructuredPromptCommand(
					"request-1",
					((ModelInferenceReadiness.Ready) readiness).session(),
					new StructuredPromptProfile(
							"inventory-v1",
							"v1",
							"gemini-3.5-flash-lite",
							SYSTEM_INSTRUCTION,
							responseSchemaJson,
							1_024),
					new StructuredPromptInput("SOURCE_TEXT:{\"body\":\"a-1 in stock\"}"),
					Duration.ofSeconds(5),
					() -> false,
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission()));
		}
	}
}
