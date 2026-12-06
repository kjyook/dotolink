package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;

class PlaceSaveProofKeyringTest {

	@Test
	void bothEmptyIsHealthyDisabledAndValidOneToFourKeysAreReady() {
		assertThat(PlaceSaveProofKeyring.parse(null, "").capability())
				.isEqualTo(PlaceSaveProofKeyring.Capability.DISABLED);
		for (int count = 1; count <= 4; count++) {
			StringBuilder keys = new StringBuilder();
			for (int index = 1; index <= count; index++) {
				if (index > 1) {
					keys.append(',');
				}
				keys.append(entry("k" + index, index));
			}
			PlaceSaveProofKeyring keyring = PlaceSaveProofKeyring.parse(
					keys.toString(), "k" + count);
			assertThat(keyring.capability()).isEqualTo(PlaceSaveProofKeyring.Capability.READY);
			assertThat(keyring.size()).isEqualTo(count);
		}
	}

	@Test
	void malformedPartialWhitespaceDuplicateAndMissingActiveConfigurationsFailClosed() {
		String valid = entry("active", 1);
		String sameKey = encodedKey(1);
		String[] invalid = {
				valid + "|",
				"|active",
				" | ",
				valid + ",|active",
				valid + "," + valid + "|active",
				valid + ",copy=" + sameKey + "|active",
				"active=" + sameKey + "=|active",
				"active=not-base64|active",
				valid + "|missing",
				entry("k1", 1) + "," + entry("k2", 2) + "," + entry("k3", 3)
						+ "," + entry("k4", 4) + "," + entry("k5", 5) + "|k1"
		};

		for (String fixture : invalid) {
			String[] values = fixture.split("\\|", -1);
			assertThatThrownBy(() -> PlaceSaveProofKeyring.parse(values[0], values[1]))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessage("place save proof keyring configuration is invalid")
					.satisfies(exception -> assertThat(exception.toString())
							.doesNotContain(valid, sameKey, "active=", "missing"));
		}
	}

	@Test
	void diagnosticsExposeOnlyCapabilityAndCount() {
		PlaceSaveProofKeyring keyring = PlaceSaveProofKeyring.parse(entry("secret-kid", 7),
				"secret-kid");

		assertThat(keyring.toString())
				.contains("capability=READY", "keyCount=1", "keys=<redacted>")
				.doesNotContain("secret-kid", encodedKey(7));
	}

	private static String entry(String kid, int seed) {
		return kid + "=" + encodedKey(seed);
	}

	private static String encodedKey(int seed) {
		byte[] key = new byte[32];
		for (int index = 0; index < key.length; index++) {
			key[index] = (byte) (seed + index);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
	}
}
