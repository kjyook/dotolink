package com.pinpop.auth.domain.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.Test;

class LoginProtocolTest {

	@Test
	void statePkceAndVerifierUseSeparateCanonicalSha256Domains() throws Exception {
		byte[] entropy = new byte[32];
		for (int index = 0; index < entropy.length; index++) {
			entropy[index] = (byte) index;
		}
		String opaque = LoginProtocol.opaque32(entropy);
		assertThat(opaque).hasSize(43).matches("^[A-Za-z0-9_-]{43}$");
		assertThat(LoginProtocol.canonicalOpaque32(opaque)).isTrue();
		assertThat(LoginProtocol.decodeOpaque32(opaque)).isEqualTo(entropy);

		MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
		assertThat(LoginProtocol.verifierChallenge(opaque))
				.isEqualTo(sha256.digest(opaque.getBytes(StandardCharsets.US_ASCII)));
		assertThat(LoginProtocol.pkceChallenge(opaque)).isEqualTo(
				Base64.getUrlEncoder().withoutPadding()
						.encodeToString(LoginProtocol.verifierChallenge(opaque)));

		sha256.reset();
		sha256.update("pinpop-oauth-state-v1\0".getBytes(StandardCharsets.UTF_8));
		assertThat(LoginProtocol.stateDigest(opaque))
				.isEqualTo(sha256.digest(opaque.getBytes(StandardCharsets.US_ASCII)))
				.isNotEqualTo(LoginProtocol.verifierChallenge(opaque));
	}

	@Test
	void noncanonicalOpaqueAndUriAlternatesFailClosed() {
		String valid = LoginProtocol.opaque32(new byte[32]);
		assertThat(LoginProtocol.canonicalOpaque32(valid + "=")).isFalse();
		assertThat(LoginProtocol.canonicalOpaque32(valid.substring(1))).isFalse();
		assertThat(LoginProtocol.canonicalOpaque32(valid.substring(0, 42) + "+")).isFalse();
		assertThatThrownBy(() -> LoginProtocol.decodeOpaque32(valid + "="))
				.isInstanceOf(IllegalArgumentException.class);

		assertThat(LoginProtocol.rfc3986("account_email,name +한글"))
				.isEqualTo("account_email%2Cname%20%2B%ED%95%9C%EA%B8%80");
		assertThat(LoginProtocol.canonicalInstant(
				Instant.parse("2026-08-21T00:00:00Z")))
				.isEqualTo("2026-08-21T00:00:00Z");
	}
}
