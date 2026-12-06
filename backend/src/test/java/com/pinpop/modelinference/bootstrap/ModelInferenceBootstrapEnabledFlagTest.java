package com.pinpop.modelinference.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = "pinpop.modelinference.enabled=true")
class ModelInferenceBootstrapEnabledFlagTest {

	@Autowired
	private ModelInferenceProperties properties;

	@Autowired
	private CheckModelInferenceReadinessUseCase readiness;

	@Test
	void enabledFlagBindsButStaysFailClosedWithoutACredential() {
		assertThat(this.properties.isEnabled()).isTrue();
		assertThat(this.properties.getGemini().getApiKey()).isEmpty();
		assertThat(this.readiness.check())
			.isEqualTo(new ModelInferenceReadiness.NotReady(
					ModelInferenceReadiness.NotReady.Reason.MISCONFIGURED));
	}
}
