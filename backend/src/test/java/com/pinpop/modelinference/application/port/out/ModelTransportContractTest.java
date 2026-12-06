package com.pinpop.modelinference.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;

class ModelTransportContractTest {

	private static final ModelProviderSnapshot SNAPSHOT = new ModelProviderSnapshot(
			"test-credential", URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(15));

    @Test void outboundOwnsItsValidatedGenericLimitAndLegacyRemainsNone() {
        var old = request(Duration.ofSeconds(5));
        assertThat(old.recoveryPolicy()).isEqualTo(ModelTransportRequest.RecoveryPolicy.NONE);
        assertThat(old.outputArrayLimit()).isNull();
        for (String property : new String[]{null, "", "/items", "nested.items", "a".repeat(65)})
            assertThatThrownBy(() -> new ModelTransportRequest.OutputArrayLimit(property, 2))
                    .isInstanceOf(IllegalArgumentException.class);
        for (int max : new int[]{0, 1001})
            assertThatThrownBy(() -> new ModelTransportRequest.OutputArrayLimit("items", max))
                    .isInstanceOf(IllegalArgumentException.class);
        var limit = new ModelTransportRequest.OutputArrayLimit("items", 2);
        for (var policy : ModelTransportRequest.RecoveryPolicy.values()) {
            var validLimit = policy == ModelTransportRequest.RecoveryPolicy.NONE ? null : limit;
            var valid = new ModelTransportRequest(old.snapshot(), old.modelId(), old.systemInstruction(),
                    old.responseSchemaJson(), old.inputText(), old.maxOutputBytes(), old.remainingBudget(),
                    old.cancellation(), old.outputObserver(), null, policy, validLimit, old.beforeDispatch());
            assertThat(valid.outputArrayLimit()).isEqualTo(validLimit);
            assertThatThrownBy(() -> new ModelTransportRequest(old.snapshot(), old.modelId(), old.systemInstruction(),
                    old.responseSchemaJson(), old.inputText(), old.maxOutputBytes(), old.remainingBudget(),
                    old.cancellation(), old.outputObserver(), null, policy, validLimit == null ? limit : null,
                    old.beforeDispatch())).isInstanceOf(IllegalArgumentException.class);
        }
    }

	@Test
	void requestAcceptsValidatedPromptMaterialAndRedactsIt() {
		ModelTransportRequest request = request(Duration.ofSeconds(10));

		assertThat(request.modelId()).isEqualTo("gemini-2.5-flash");
		assertThat(request.snapshot()).isSameAs(SNAPSHOT);
		assertThat(request.toString())
			.doesNotContain("Extract structured data.")
			.doesNotContain("{\"type\":\"object\"}")
			.doesNotContain("caption body")
			.doesNotContain("test-credential")
			.doesNotContain("127.0.0.1")
			.contains("snapshot=<redacted>")
			.contains("inputText=<redacted>");
	}

	@Test
	void requestRejectsBlankPromptMaterialAndNonPositiveBounds() {
		assertThatThrownBy(() -> new ModelTransportRequest(
				SNAPSHOT, " ", "instruction", "{}", "text", 1, Duration.ofSeconds(1), () -> false))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("modelId must not be blank");
		assertThatThrownBy(() -> new ModelTransportRequest(
				SNAPSHOT, "model", "instruction", "{}", "text", 0, Duration.ofSeconds(1), () -> false))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("maxOutputBytes must be positive");
		assertThatThrownBy(() -> request(Duration.ZERO))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("remainingBudget must be positive");
	}

	@Test
	void requestRequiresTheSessionApprovedSnapshot() {
		assertThatThrownBy(() -> new ModelTransportRequest(
				null, "model", "instruction", "{}", "text", 1, Duration.ofSeconds(1), () -> false))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("snapshot");
	}

	@Test
	void snapshotRejectsAnUntransmissibleCredentialAndRedactsIt() {
		for (String credential : new String[] {"", " ", "key with space", "key\nrotated"}) {
			assertThatThrownBy(() -> new ModelProviderSnapshot(
					credential, URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(15)))
				.as(credential)
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("credential");
		}
		assertThat(SNAPSHOT.toString())
			.doesNotContain("test-credential")
			.contains("credential=<redacted>")
			.contains("127.0.0.1");
	}

	@Test
	void snapshotRejectsARequestTimeoutOutsideTheApprovedRange() {
		for (Duration timeout : new Duration[] {
				Duration.ZERO, Duration.ofSeconds(-1), Duration.ofSeconds(61)
		}) {
			assertThatThrownBy(() -> new ModelProviderSnapshot(
					"test-credential", URI.create("http://127.0.0.1:8081"), timeout))
				.as(String.valueOf(timeout))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("requestTimeout");
		}
		assertThat(new ModelProviderSnapshot(
				"test-credential", URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(60))
				.requestTimeout())
			.isEqualTo(Duration.ofSeconds(60));
	}

	@Test
	void resolutionCarriesEitherASnapshotOrAClosedUnavailableReason() {
		assertThat(new ModelProviderResolution.Resolved(SNAPSHOT).snapshot()).isSameAs(SNAPSHOT);
		assertThat(new ModelProviderResolution.Unavailable(
				ModelProviderResolution.Unavailable.Reason.DISABLED).reason())
			.isEqualTo(ModelProviderResolution.Unavailable.Reason.DISABLED);
		assertThatThrownBy(() -> new ModelProviderResolution.Resolved(null))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("snapshot");
		assertThatThrownBy(() -> new ModelProviderResolution.Unavailable(null))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("reason");
	}

	@Test
	void succeededResultRedactsModelJson() {
		ModelTransportResult.Succeeded succeeded = new ModelTransportResult.Succeeded(
				"{\"places\":[]}", ModelTokenUsage.absent());

		assertThat(succeeded.toString())
			.doesNotContain("places")
			.contains("modelJson=<redacted>");
		assertThatThrownBy(() -> new ModelTransportResult.Succeeded(" ", ModelTokenUsage.absent()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("modelJson must not be blank");
	}

	@Test
	void failedResultRequiresSanitizedDiagnosticCode() {
		ModelTransportResult.Failed failed = new ModelTransportResult.Failed(
				ModelTransportFailureReason.RATE_LIMITED,
				"GEMINI_RATE_LIMITED",
				true,
				ModelTokenUsage.absent());

		assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_RATE_LIMITED");
		assertThatThrownBy(() -> new ModelTransportResult.Failed(
				ModelTransportFailureReason.SAFETY_BLOCKED,
				"blocked because the caption mentioned a person",
				false,
				ModelTokenUsage.absent()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("diagnostic code");
	}

	@Test
	void onlyAPreDispatchAttemptOmitsTheProviderReasonCode() {
		for (ModelTransportFailureReason reason : ModelTransportFailureReason.values()) {
			assertThat(reason.isPreDispatch())
				.as(reason.name())
				.isEqualTo(reason == ModelTransportFailureReason.CANCELLED
						|| reason == ModelTransportFailureReason.MISCONFIGURED);
		}
		for (ModelTransportFailureReason reason : new ModelTransportFailureReason[] {
				ModelTransportFailureReason.CANCELLED, ModelTransportFailureReason.MISCONFIGURED
		}) {
			assertThat(new ModelTransportResult.Failed(
					reason, null, false, ModelTokenUsage.absent()).providerReasonCode()).isNull();
			assertThatThrownBy(() -> new ModelTransportResult.Failed(
					reason, "GEMINI_TIMED_OUT", false, ModelTokenUsage.absent()))
				.as(reason.name())
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("carries no provider reason code");
		}
		assertThatThrownBy(() -> new ModelTransportResult.Failed(
				ModelTransportFailureReason.TIMED_OUT, null, false, ModelTokenUsage.absent()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("must carry its sanitized provider reason code");
	}

	@Test
	void aPreDispatchAttemptCannotClaimTokenUsage() {
		assertThatThrownBy(() -> new ModelTransportResult.Failed(
				ModelTransportFailureReason.MISCONFIGURED, null, false,
				new ModelTokenUsage(10L, null, null, null)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("reports no token usage");
		assertThat(new ModelTransportResult.Failed(
				ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true,
				new ModelTokenUsage(10L, null, null, null)).tokenUsage().promptTokenCount())
			.isEqualTo(10L);
	}

	@Test
	void acceptsMaxLengthDiagnosticCodeAndRejectsLonger() {
		String maxLengthCode = "G" + "A".repeat(63);

		assertThat(new ModelTransportResult.Failed(
				ModelTransportFailureReason.TRANSPORT_FAILED, maxLengthCode, true,
				ModelTokenUsage.absent()).providerReasonCode()).isEqualTo(maxLengthCode);
		assertThatThrownBy(() -> new ModelTransportResult.Failed(
				ModelTransportFailureReason.TRANSPORT_FAILED, maxLengthCode + "A", true,
				ModelTokenUsage.absent()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("diagnostic code");
	}

	@Test
	void tokenUsageRejectsNegativeCounts() {
		assertThatThrownBy(() -> new ModelTokenUsage(-1L, null, null, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("promptTokenCount must be non-negative");
		assertThat(ModelTokenUsage.absent().totalTokenCount()).isNull();
	}

	private static ModelTransportRequest request(Duration budget) {
		return new ModelTransportRequest(
				SNAPSHOT,
				"gemini-2.5-flash",
				"Extract structured data.\n",
				"{\"type\":\"object\"}",
				"caption body",
				65536,
				budget,
				() -> false);
	}
}
