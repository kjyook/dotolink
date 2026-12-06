package com.pinpop.modelinference.application.port.in;

import java.time.Duration;

/** Valid baseline values the port contract tests mutate one field at a time. */
final class PortContractFixtures {

	static final String VALID_HASH = "sha256:" + "0123456789abcdef".repeat(4);

	private PortContractFixtures() {
	}

	static StructuredPromptProfile profile() {
		return new StructuredPromptProfile(
				"gemini-place",
				"gemini-place-v1",
				"gemini-2.5-flash",
				"Extract structured data.\n",
				"{\"type\":\"object\"}",
				65536);
	}

	static ModelInferenceSession session() {
		return new ModelInferenceSession() {
		};
	}

	static RunStructuredPromptCommand command() {
		return new RunStructuredPromptCommand(
				"req-1",
				session(),
				profile(),
				new StructuredPromptInput("SOURCE_CAPTION_JSON:\n{\"caption\":\"text\"}"),
				Duration.ofSeconds(10),
				() -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission());
	}

	static ModelInvocationObservation observation(
			int callCount,
			ModelInvocationOutcome outcome,
			String providerReasonCode) {
		boolean called = callCount == 1;
		return new ModelInvocationObservation(
				"gemini-place",
				"gemini-place-v1",
				"gemini-2.5-flash",
				VALID_HASH,
				VALID_HASH,
				callCount,
				ModelInvocationLatencyBucket.LT_1_S,
				outcome,
				providerReasonCode,
				called ? 10L : null,
				called ? 20L : null,
				called ? 30L : null,
				null);
	}
}
