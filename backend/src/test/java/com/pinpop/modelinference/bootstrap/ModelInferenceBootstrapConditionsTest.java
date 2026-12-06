package com.pinpop.modelinference.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.out.ModelOutputSchemaValidator;
import com.pinpop.modelinference.application.port.out.ModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class ModelInferenceBootstrapConditionsTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(ModelInferenceBootstrapConfiguration.class)
			.withBean(
					ProviderConcurrencyCoordinator.class,
					ProviderConcurrencyTestFixtures::coordinator);

	@Test
	void composesBothUseCasesByDefault() {
		this.runner.run(context -> {
			assertThat(context).hasSingleBean(CheckModelInferenceReadinessUseCase.class);
			assertThat(context).hasSingleBean(RunStructuredPromptUseCase.class);
			assertThat(context).hasSingleBean(ModelInferenceProperties.class);
		});
	}

	@Test
	void composesTheSchemaGateEvenWhileTheCapabilityIsDisabled() {
		this.runner.run(context -> {
			assertThat(context).hasSingleBean(ModelOutputSchemaValidator.class);
			assertThat(context).doesNotHaveBean(ModelTransport.class);
		});
	}

	@Test
	void composesExactlyOneOutboundTransportOnceTheCapabilityIsEnabled() {
		this.runner
			.withPropertyValues("pinpop.modelinference.enabled=true")
			.withBean(ObjectMapper.class, () -> JsonMapper.builder().build())
			.run(context -> {
				assertThat(context).hasSingleBean(ModelTransport.class);
				assertThat(context.getBean(ModelTransport.class))
					.isInstanceOf(GeminiModelTransport.class);
			});
	}

	@Test
	void backsOffWhenTheContextAlreadyOwnsATransportBinding() {
		ModelTransport custom = request -> {
			throw new UnsupportedOperationException("test binding must never send");
		};

		this.runner
			.withPropertyValues("pinpop.modelinference.enabled=true")
			.withBean(ObjectMapper.class, () -> JsonMapper.builder().build())
			.withBean(ModelTransport.class, () -> custom)
			.run(context -> {
				assertThat(context).hasSingleBean(ModelTransport.class);
				assertThat(context.getBean(ModelTransport.class)).isSameAs(custom);
			});
	}

	@Test
	void backsOffWhenTheContextAlreadyOwnsAReadinessBinding() {
		CheckModelInferenceReadinessUseCase custom = () -> new ModelInferenceReadiness.NotReady(
				ModelInferenceReadiness.NotReady.Reason.MISCONFIGURED);

		this.runner
			.withBean(CheckModelInferenceReadinessUseCase.class, () -> custom)
			.run(context -> {
				assertThat(context).hasSingleBean(CheckModelInferenceReadinessUseCase.class);
				assertThat(context.getBean(CheckModelInferenceReadinessUseCase.class))
					.isSameAs(custom);
			});
	}

	@Test
	void backsOffWhenTheContextAlreadyOwnsARunBinding() {
		RunStructuredPromptUseCase custom = command -> {
			throw new UnsupportedOperationException("test binding must never run");
		};

		this.runner
			.withBean(RunStructuredPromptUseCase.class, () -> custom)
			.run(context -> {
				assertThat(context).hasSingleBean(RunStructuredPromptUseCase.class);
				assertThat(context.getBean(RunStructuredPromptUseCase.class)).isSameAs(custom);
			});
	}
}
