package com.pinpop.modelinference.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.LoopbackOnlyGeminiHttpTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = {
				"pinpop.modelinference.enabled=true",
				"pinpop.modelinference.gemini.api-key=test-credential",
				"pinpop.modelinference.gemini.base-uri=http://127.0.0.1:8081",
				"pinpop.modelinference.gemini.request-timeout=3s"
		})
class ModelInferenceBootstrapConfiguredProviderTest {

	@Autowired
	private CheckModelInferenceReadinessUseCase readiness;

	@Autowired
	private List<GeminiExchange> geminiExchanges;

	@Autowired
	private List<GeminiHttpTransport> geminiHttpTransports;

	@Test
	void anEnabledCapabilityComposesOneExchangeBehindTheTestLoopbackGuard() {
		assertThat(this.geminiExchanges).hasSize(1);
		assertThat(this.geminiHttpTransports)
			.singleElement()
			.isInstanceOf(LoopbackOnlyGeminiHttpTransport.class);
	}

	@Test
	void aFullyConfiguredLoopbackProviderBecomesReadyWithoutDisclosingItsSnapshot() {
		ModelInferenceReadiness result = this.readiness.check();

		assertThat(result).isInstanceOfSatisfying(
				ModelInferenceReadiness.Ready.class,
				ready -> assertThat(ready.session().toString())
					.doesNotContain("test-credential")
					.contains("<redacted>"));
	}
}
