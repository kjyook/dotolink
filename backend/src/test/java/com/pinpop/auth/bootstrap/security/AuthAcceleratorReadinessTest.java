package com.pinpop.auth.bootstrap.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.auth.application.port.in.session.AuthAcceleratorReadinessContributor;
import com.pinpop.auth.application.service.session.AuthAcceleratorReadiness;

import org.junit.jupiter.api.Test;

class AuthAcceleratorReadinessTest {

	@Test
	void flagOffPreservesBaseReadinessWithoutResolvingAContributor() {
		AtomicInteger resolutions = new AtomicInteger();
		AuthAcceleratorReadiness readiness = new AuthAcceleratorReadiness(false, () -> {
			resolutions.incrementAndGet();
			throw new AssertionError("flag-off must not resolve provider readiness");
		});

		assertThat(readiness.snapshot()).isEqualTo(new AuthAcceleratorReadiness.Snapshot(
				true, false, AuthAcceleratorReadiness.Status.DISABLED));
		assertThat(resolutions).hasValue(0);
	}

	@Test
	void absentOrNotReadyContributorDisablesOnlyTheAccelerator() {
		assertThat(new AuthAcceleratorReadiness(true, List::of).snapshot())
				.isEqualTo(new AuthAcceleratorReadiness.Snapshot(
						true, false, AuthAcceleratorReadiness.Status.NOT_READY));
		assertThat(new AuthAcceleratorReadiness(true,
				() -> List.of(() -> AuthAcceleratorReadinessContributor.Status.NOT_READY))
				.snapshot().baseContinuationReady()).isTrue();
		assertThat(new AuthAcceleratorReadiness(true,
				() -> List.of(() -> AuthAcceleratorReadinessContributor.Status.READY))
				.snapshot().acceleratorReady()).isTrue();
	}

	@Test
	void syncOnWithoutBaseAuthAndLoginFailsStaticConfiguration() {
		assertThatThrownBy(() -> new AuthRuntimeSettings(true, true, false, true,
				false, false, "https://pinpop.test", "terms-v1", "privacy-v1", ""))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("requires auth and Kakao login");
	}

	@Test
	void webOriginAllowsHttpOnlyForLoopbackAndRejectsExplicitDefaultPorts() {
		assertThat(new AuthRuntimeSettings(true, true, false, false, false,
				"http://localhost:8080", "terms-v1", "privacy-v1", ""))
				.isNotNull();
		assertThat(new AuthRuntimeSettings(true, true, false, false, false,
				"http://[::1]:3000", "terms-v1", "privacy-v1", ""))
				.isNotNull();
		assertThatThrownBy(() -> new AuthRuntimeSettings(true, true, false, false,
				false, "http://pinpop.test", "terms-v1", "privacy-v1", ""))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AuthRuntimeSettings(true, true, false, false,
				false, "https://pinpop.test:443", "terms-v1", "privacy-v1", ""))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void nonLoopbackServingRequiresCanonicalLowercaseOriginAndUnlinkIngress() {
		assertThatThrownBy(() -> new AuthRuntimeSettings(true, true, false, false,
				false, "https://pinpop.test", "terms-v1", "privacy-v1", ""))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("requires unlink ingress");
		assertThatThrownBy(() -> new AuthRuntimeSettings(true, true, false, true,
				false, "https://PINPOP.test", "terms-v1", "privacy-v1", "1234"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("invalid Web public origin");
		assertThat(new AuthRuntimeSettings(true, true, false, true, false,
				"https://pinpop.test", "terms-v1", "privacy-v1", "1234"))
				.isNotNull();
	}
}
