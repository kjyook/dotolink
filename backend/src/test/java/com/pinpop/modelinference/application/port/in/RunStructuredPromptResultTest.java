package com.pinpop.modelinference.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class RunStructuredPromptResultTest {

	@Test
	void succeededRequiresSucceededOutcomeAndRedactsJson() {
		RunStructuredPromptResult.Succeeded succeeded = new RunStructuredPromptResult.Succeeded(
				"{\"places\":[]}",
				PortContractFixtures.observation(1, ModelInvocationOutcome.SUCCEEDED, null));

		assertThat(succeeded.toString())
			.doesNotContain("places")
			.contains("json=<redacted>");
		assertThatThrownBy(() -> new RunStructuredPromptResult.Succeeded(
				"{\"places\":[]}",
				PortContractFixtures.observation(1, ModelInvocationOutcome.TIMED_OUT, "GEMINI_TIMED_OUT")))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("SUCCEEDED outcome");
	}

	@Test
	void failedRequiresObservationOutcomeMatchingReason() {
		assertThatThrownBy(() -> new RunStructuredPromptResult.Failed(
				ModelInferenceFailureReason.RATE_LIMITED,
				"GEMINI_TIMED_OUT",
				true,
				PortContractFixtures.observation(1, ModelInvocationOutcome.TIMED_OUT, "GEMINI_TIMED_OUT")))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("outcome must match");
	}

	@Test
	void failedRequiresProviderReasonCodeParityWithObservation() {
		assertThatThrownBy(() -> new RunStructuredPromptResult.Failed(
				ModelInferenceFailureReason.RATE_LIMITED,
				"GEMINI_RATE_LIMITED",
				true,
				PortContractFixtures.observation(1, ModelInvocationOutcome.RATE_LIMITED, "GEMINI_TIMED_OUT")))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("providerReasonCode must equal");
	}

	@Test
	void preCallFailureCarriesNoProviderReasonCode() {
		RunStructuredPromptResult.Failed failed = new RunStructuredPromptResult.Failed(
				ModelInferenceFailureReason.MISCONFIGURED,
				null,
				false,
				PortContractFixtures.observation(0, ModelInvocationOutcome.MISCONFIGURED, null));

		assertThat(failed.providerReasonCode()).isNull();
		assertThat(failed.observation().callCount()).isZero();
	}

	@Test
	void everyFailureReasonMapsToItsOutcome() {
		for (ModelInferenceFailureReason reason : ModelInferenceFailureReason.values()) {
			assertThat(reason.toOutcome().name()).isEqualTo(reason.name());
		}
	}
}
