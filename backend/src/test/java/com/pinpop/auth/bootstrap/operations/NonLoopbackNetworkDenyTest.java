package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ProxySelector;
import java.net.URI;

import org.junit.jupiter.api.Test;

class NonLoopbackNetworkDenyTest {

	@Test
	void authVerificationInjectsTheGuardIntoTheBackendTestJvm() {
		String required = System.getenv().getOrDefault(
				"PINPOP_AUTH_NETWORK_DENY_REQUIRED", "false");
		assertThat(required).isIn("true", "false");
		if (!required.equals("true")) {
			return;
		}

		assertThat(System.getProperty("pinpop.auth.network-deny.active")).isEqualTo("true");
		assertThatThrownBy(() -> ProxySelector.getDefault()
				.select(URI.create("https://192.0.2.1/test-jvm-sentinel")))
				.isInstanceOf(SecurityException.class)
				.hasMessageContaining("non-loopback JDK HttpClient access denied");
	}
}
