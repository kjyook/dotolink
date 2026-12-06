package com.pinpop.modelinference.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;

import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import org.junit.jupiter.api.Test;

class ModelInferenceReadinessServiceTest {

	private static final ModelProviderSnapshot SNAPSHOT = new ModelProviderSnapshot(
			"test-credential", URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(15));

	@Test
	void disabledConfigurationFailsClosedAsDisabled() {
		assertThat(readiness(new ModelProviderResolution.Unavailable(
				ModelProviderResolution.Unavailable.Reason.DISABLED)))
			.isEqualTo(new ModelInferenceReadiness.NotReady(
					ModelInferenceReadiness.NotReady.Reason.DISABLED));
	}

	@Test
	void unusableConfigurationFailsClosedAsMisconfigured() {
		assertThat(readiness(new ModelProviderResolution.Unavailable(
				ModelProviderResolution.Unavailable.Reason.MISCONFIGURED)))
			.isEqualTo(new ModelInferenceReadiness.NotReady(
					ModelInferenceReadiness.NotReady.Reason.MISCONFIGURED));
	}

	@Test
	void resolvedConfigurationReturnsASessionBoundToThatExactSnapshot() {
		ModelInferenceReadiness readiness =
				readiness(new ModelProviderResolution.Resolved(SNAPSHOT));

		assertThat(readiness).isInstanceOfSatisfying(
				ModelInferenceReadiness.Ready.class,
				ready -> assertThat(ready.session())
					.isInstanceOfSatisfying(
							ProviderBoundSession.class,
							session -> assertThat(session.snapshot()).isSameAs(SNAPSHOT)));
	}

	@Test
	void sessionNeverDisclosesTheResolvedConfiguration() {
		ModelInferenceReadiness.Ready ready = (ModelInferenceReadiness.Ready)
				readiness(new ModelProviderResolution.Resolved(SNAPSHOT));

		assertThat(ready.session().toString())
			.doesNotContain("test-credential")
			.doesNotContain("127.0.0.1")
			.contains("<redacted>");
	}

	private static ModelInferenceReadiness readiness(ModelProviderResolution resolution) {
		return new ModelInferenceReadinessService(() -> resolution).check();
	}
}
