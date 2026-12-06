package com.pinpop.modelinference.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ModelInvocationObservationTest {

	@Test
	void acceptsSanitizedSuccessObservation() {
		ModelInvocationObservation observation = PortContractFixtures.observation(
				1, ModelInvocationOutcome.SUCCEEDED, null);

		assertThat(observation.callCount()).isEqualTo(1);
		assertThat(observation.thoughtsTokenCount()).isNull();
	}

    @Test void acceptsTransportRejectionBeforeDispatchWithoutInventingAProviderCall() {
        var observation=PortContractFixtures.observation(0,ModelInvocationOutcome.TRANSPORT_FAILED,null);
        assertThat(observation.callCount()).isZero();
        assertThat(observation.outcome()).isEqualTo(ModelInvocationOutcome.TRANSPORT_FAILED);
        assertThat(observation.providerReasonCode()).isNull();
        assertThat(observation.promptTokenCount()).isNull();assertThat(observation.candidatesTokenCount()).isNull();
        assertThat(observation.totalTokenCount()).isNull();assertThat(observation.thoughtsTokenCount()).isNull();
    }
    @Test void zeroCallTransportStillRejectsProviderCodeAndEveryTokenField() {
        assertThatThrownBy(()->PortContractFixtures.observation(0,ModelInvocationOutcome.TRANSPORT_FAILED,"GEMINI_TRANSPORT_FAILED"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("without any provider call");
        for(int index=0;index<4;index++) {
            Long[] tokens={null,null,null,null};tokens[index]=0L;
            assertThatThrownBy(()->new ModelInvocationObservation("fixture","fixture","fixture",
                    PortContractFixtures.VALID_HASH,PortContractFixtures.VALID_HASH,0,ModelInvocationLatencyBucket.LT_100_MS,
                    ModelInvocationOutcome.TRANSPORT_FAILED,null,tokens[0],tokens[1],tokens[2],tokens[3]))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cannot carry token counts");
        }
        assertThatThrownBy(()->PortContractFixtures.observation(1,ModelInvocationOutcome.TRANSPORT_FAILED,null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must carry its provider reason code");
    }

	@Test
	void rejectsMalformedHashes() {
		assertThatThrownBy(() -> observationWithHashes("sha256:short", PortContractFixtures.VALID_HASH))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("promptHash");
		assertThatThrownBy(() -> observationWithHashes(
				PortContractFixtures.VALID_HASH,
				"SHA256:" + "0123456789abcdef".repeat(4)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("schemaHash");
	}

	@Test
	void rejectsCallCountOutsideZeroOrOne() {
		assertThatThrownBy(() -> PortContractFixtures.observation(
				2, ModelInvocationOutcome.SUCCEEDED, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("callCount must describe at most two source attempts");
		assertThatThrownBy(() -> PortContractFixtures.observation(
				-1, ModelInvocationOutcome.MISCONFIGURED, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("callCount must describe at most two source attempts");
	}

	@Test
	void rejectsProviderPhaseOutcomesWithoutAnyProviderCall() {
		for (ModelInvocationOutcome outcome : new ModelInvocationOutcome[] {
				ModelInvocationOutcome.RATE_LIMITED,
				ModelInvocationOutcome.SAFETY_BLOCKED,
				ModelInvocationOutcome.INVALID_OUTPUT,
				ModelInvocationOutcome.RESPONSE_TOO_LARGE
		}) {
			assertThatThrownBy(() -> PortContractFixtures.observation(0, outcome, null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("cannot occur without a provider call");
		}
	}

	@Test
	void acceptsLocallyDecidableZeroCallOutcomes() {
		for (ModelInvocationOutcome outcome : new ModelInvocationOutcome[] {
				ModelInvocationOutcome.DISABLED,
				ModelInvocationOutcome.MISCONFIGURED,
				ModelInvocationOutcome.TIMED_OUT,
				ModelInvocationOutcome.CANCELLED
		}) {
			assertThat(PortContractFixtures.observation(0, outcome, null).callCount()).isZero();
		}
	}

	@Test
	void rejectsProviderReasonCodeThatIsNotADiagnosticCode() {
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.SAFETY_BLOCKED, "gemini blocked: unsafe prompt"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("diagnostic code");
	}

	@Test
	void rejectsProviderReasonCodeWithoutAnyProviderCall() {
		assertThatThrownBy(() -> PortContractFixtures.observation(
				0, ModelInvocationOutcome.TIMED_OUT, "GEMINI_TIMED_OUT"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("without any provider call");
	}

	@Test
	void rejectsPostCallFailureWithoutProviderReasonCode() {
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.TIMED_OUT, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("must carry its provider reason code");
	}

	@Test
	void rejectsTokenCountsWithoutAnyProviderCall() {
		assertThatThrownBy(() -> new ModelInvocationObservation(
				"gemini-place", "gemini-place-v1", "gemini-2.5-flash",
				PortContractFixtures.VALID_HASH, PortContractFixtures.VALID_HASH,
				0, ModelInvocationLatencyBucket.LT_100_MS, ModelInvocationOutcome.MISCONFIGURED,
				null, 1L, null, null, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("cannot carry token counts");
	}

	@Test
	void acceptsMaxLengthDiagnosticCodeAndRejectsLonger() {
		String maxLengthCode = "G" + "A".repeat(63);

		assertThat(PortContractFixtures.observation(
				1, ModelInvocationOutcome.SAFETY_BLOCKED, maxLengthCode).providerReasonCode())
			.isEqualTo(maxLengthCode);
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.SAFETY_BLOCKED, maxLengthCode + "A"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("diagnostic code");
	}

	@Test
	void rejectsInconsistentSuccessShape() {
		assertThatThrownBy(() -> PortContractFixtures.observation(
				0, ModelInvocationOutcome.SUCCEEDED, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("succeeded invocation");
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.SUCCEEDED, "GEMINI_RATE_LIMITED"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("succeeded invocation");
	}

	@Test
	void rejectsPreCallOutcomesWithAProviderCall() {
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.DISABLED, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("zero provider calls");
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.MISCONFIGURED, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("zero provider calls");
		assertThatThrownBy(() -> PortContractFixtures.observation(
				1, ModelInvocationOutcome.CANCELLED, "GEMINI_TIMED_OUT"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("zero provider calls");
	}

	@Test
	void rejectsNegativeTokenCounts() {
		assertThatThrownBy(() -> new ModelInvocationObservation(
				"gemini-place", "gemini-place-v1", "gemini-2.5-flash",
				PortContractFixtures.VALID_HASH, PortContractFixtures.VALID_HASH,
				1, ModelInvocationLatencyBucket.LT_1_S, ModelInvocationOutcome.SUCCEEDED,
				null, -1L, null, null, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("promptTokenCount must be non-negative");
	}

	private static ModelInvocationObservation observationWithHashes(
			String promptHash, String schemaHash) {
		return new ModelInvocationObservation(
				"gemini-place", "gemini-place-v1", "gemini-2.5-flash",
				promptHash, schemaHash,
				1, ModelInvocationLatencyBucket.LT_1_S, ModelInvocationOutcome.SUCCEEDED,
				null, null, null, null, null);
	}
}
