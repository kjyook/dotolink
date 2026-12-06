package com.pinpop.modelinference.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class RunStructuredPromptCommandTest {
    @Test void genericArrayLimitIsBoundedAndExplicitWhileLegacyConstructorsStayNone() {
        var old = PortContractFixtures.command();
        assertThat(old.recoveryPolicy()).isEqualTo(RunStructuredPromptCommand.RecoveryPolicy.NONE);
        assertThat(old.outputArrayLimit()).isNull();
        for (String property : new String[]{null, "", "/items", "nested.items", "a".repeat(65)})
            assertThatThrownBy(() -> new RunStructuredPromptCommand.OutputArrayLimit(property, 2))
                    .isInstanceOf(IllegalArgumentException.class);
        for (int max : new int[]{0, 1001})
            assertThatThrownBy(() -> new RunStructuredPromptCommand.OutputArrayLimit("items", max))
                    .isInstanceOf(IllegalArgumentException.class);
        var limit = new RunStructuredPromptCommand.OutputArrayLimit("items", 2);
        var profile = new StructuredPromptProfile("generic", "gemini-place-collection-context-v3",
                "fixture-model", "instruction", "{\"type\":\"object\"}", 4096);
        for (var policy : RunStructuredPromptCommand.RecoveryPolicy.values()) {
            var validLimit = policy == RunStructuredPromptCommand.RecoveryPolicy.NONE ? null : limit;
            var valid = new RunStructuredPromptCommand(old.requestId(), old.session(), profile, old.input(),
                    old.remainingBudget(), old.cancellation(), old.admissionLease(), old.outputObserver(), null, policy, validLimit);
            assertThat(valid.outputArrayLimit()).isEqualTo(validLimit);
            assertThatThrownBy(() -> new RunStructuredPromptCommand(old.requestId(), old.session(), profile, old.input(),
                    old.remainingBudget(), old.cancellation(), old.admissionLease(), old.outputObserver(), null,
                    policy, validLimit == null ? limit : null)).isInstanceOf(IllegalArgumentException.class);
        }
    }

	@Test
	void acceptsCompleteCommand() {
		assertThat(PortContractFixtures.command().requestId()).isEqualTo("req-1");
	}

	@Test
	void rejectsBlankRequestId() {
		assertThatThrownBy(() -> commandWith(" ", Duration.ofSeconds(10)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("requestId must not be blank");
	}

	@Test
	void rejectsMissingParts() {
		assertThatThrownBy(() -> new RunStructuredPromptCommand(
				"req-1", null, PortContractFixtures.profile(),
				new StructuredPromptInput("text"), Duration.ofSeconds(10), () -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission()))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("session");
		assertThatThrownBy(() -> new RunStructuredPromptCommand(
				"req-1", PortContractFixtures.session(), PortContractFixtures.profile(),
				new StructuredPromptInput("text"), Duration.ofSeconds(10), null,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission()))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("cancellation");
	}

	@Test
	void rejectsBudgetOutsideApprovedRange() {
		assertThatThrownBy(() -> commandWith("req-1", Duration.ZERO))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("remainingBudget");
		assertThatThrownBy(() -> commandWith("req-1", Duration.ofSeconds(61)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("remainingBudget");
		assertThat(commandWith("req-1", Duration.ofSeconds(60)).remainingBudget())
			.isEqualTo(Duration.ofSeconds(60));
	}

	@Test
	void rejectsNullInputTextWhileAllowingEmptyText() {
		assertThatThrownBy(() -> new StructuredPromptInput(null))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("text");
		assertThat(new StructuredPromptInput("").text()).isEmpty();
	}

	@Test
	void redactsInputTextFromDiagnostics() {
		assertThat(new StructuredPromptInput("private caption").toString())
			.doesNotContain("private caption")
			.contains("<redacted>");
	}

	@Test
	void commandToStringNeverEchoesPromptMaterial() {
		assertThat(PortContractFixtures.command().toString())
			.doesNotContain("caption")
			.doesNotContain("Extract structured data")
			.doesNotContain("{\"type\":\"object\"}");
	}

	private static RunStructuredPromptCommand commandWith(String requestId, Duration budget) {
		return new RunStructuredPromptCommand(
				requestId,
				PortContractFixtures.session(),
				PortContractFixtures.profile(),
				new StructuredPromptInput("text"),
				budget,
				() -> false,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission());
	}
}
