package com.pinpop.modelinference.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.modelinference.infrastructure.gemini.LoopbackOnlyGeminiHttpTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ModelInferenceBootstrapConfigurationTest {

	@Autowired
	private ModelInferenceProperties properties;

	@Autowired
	private List<CheckModelInferenceReadinessUseCase> readinessBindings;

	@Autowired
	private List<RunStructuredPromptUseCase> runBindings;

	@Autowired
	private List<GeminiHttpTransport> geminiHttpTransports;

	@Autowired
	private ObjectProvider<GeminiExchange> geminiExchanges;

	@Test
	void bootsDefaultOffWithBootstrapOwnedSingleUseCaseBindings() {
		assertThat(this.properties.isEnabled()).isFalse();
		assertThat(this.properties.getGemini().getApiKey()).isEmpty();
		assertThat(this.properties.getGemini().getBaseUri()).isEmpty();
		// The yml placeholder default and the Java default must stay the same value.
		assertThat(this.properties.getGemini().getRequestTimeout())
			.isEqualTo(GeminiProtocol.DEFAULT_REQUEST_TIMEOUT);
		assertThat(this.readinessBindings).hasSize(1);
		assertThat(this.runBindings).hasSize(1);
		assertThat(this.readinessBindings.getFirst().check())
			.isEqualTo(new ModelInferenceReadiness.NotReady(
					ModelInferenceReadiness.NotReady.Reason.DISABLED));
	}

	@Test
	void aDisabledCapabilityComposesNoProviderClient() {
		assertThat(this.geminiExchanges.stream()).isEmpty();
		assertThat(this.geminiHttpTransports)
			.singleElement()
			.isInstanceOf(LoopbackOnlyGeminiHttpTransport.class);
	}

	@Test
	void wiredRunUseCaseFailsClosedWithZeroProviderCalls() {
		RunStructuredPromptResult result = this.runBindings.getFirst().run(
				new RunStructuredPromptCommand(
						"req-bootstrap",
						new ModelInferenceSession() {
						},
						new StructuredPromptProfile(
								"gemini-place", "gemini-place-v1", "gemini-2.5-flash",
								"instruction\n", "{\"type\":\"object\"}", 1024),
						new StructuredPromptInput("text"),
						Duration.ofSeconds(5),
						() -> false,
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission()));

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> assertThat(failed.observation().callCount()).isZero());
	}
}
