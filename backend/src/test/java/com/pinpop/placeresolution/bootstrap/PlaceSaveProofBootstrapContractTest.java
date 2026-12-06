package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofService;

class PlaceSaveProofBootstrapContractTest {

	@Test
	void actualCompositionFailsClosedForPartialOrMalformedConfiguration() {
		PlaceResolutionBootstrapConfiguration configuration =
				new PlaceResolutionBootstrapConfiguration();
		PlaceResolutionProperties properties = new PlaceResolutionProperties();
		properties.getSaveProof().setKeys("kid=" + encodedKey(1));

		assertThatThrownBy(() -> configuration.placeSaveProofService(properties))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("place save proof keyring configuration is invalid");

		properties.getSaveProof().setActiveKid("kid");
		assertThat(configuration.placeSaveProofService(properties).capability())
				.isEqualTo(PlaceSaveProofKeyring.Capability.READY);
	}

	@Test
	void apiPropertyBindingRejectsTheInvalidKeyringMatrixDuringContextRefresh() {
		String valid = "kid=" + encodedKey(1);
		String duplicateDecoded = valid + ",copy=" + encodedKey(1);
		String duplicateKid = valid + "," + valid;
		String padded = valid + "=";
		String fiveKeys = "k1=" + encodedKey(1) + ",k2=" + encodedKey(2)
				+ ",k3=" + encodedKey(3) + ",k4=" + encodedKey(4)
				+ ",k5=" + encodedKey(5);
		String[][] invalid = {
				{ valid, "" },
				{ "", "kid" },
				{ " ", " " },
				{ valid + ",", "kid" },
				{ duplicateKid, "kid" },
				{ duplicateDecoded, "kid" },
				{ padded, "kid" },
				{ "kid=not-base64", "kid" },
				{ valid, "missing" },
				{ fiveKeys, "k1" }
		};

		for (int index = 0; index < invalid.length; index++) {
			String[] fixture = invalid[index];
			int caseNumber = index;
			proofBindingRunner(fixture[0], fixture[1]).run(context ->
					assertThat(context).as("invalid keyring case %s", caseNumber).hasFailed());
		}

		proofBindingRunner(valid, "kid").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(PlaceSaveProofService.class);
			assertThat(context.getBean(PlaceSaveProofService.class).capability())
					.isEqualTo(PlaceSaveProofKeyring.Capability.READY);
		});
	}

	@Test
	void workerProfileDoesNotBindPropertiesIssuerOrVerifier() {
		new ApplicationContextRunner()
				.withUserConfiguration(PlaceResolutionBootstrapConfiguration.class)
				.withPropertyValues(
						"spring.profiles.active=worker",
						"pinpop.placeresolution.save-proof.keys=kid=" + encodedKey(1),
						"pinpop.placeresolution.save-proof.active-kid=kid")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).doesNotHaveBean(PlaceResolutionProperties.class);
					assertThat(context).doesNotHaveBean("placeSaveProofService");
				});
	}

	private static String encodedKey(int seed) {
		byte[] key = new byte[32];
		for (int index = 0; index < key.length; index++) {
			key[index] = (byte) (seed + index);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
	}

	private static ApplicationContextRunner proofBindingRunner(String keys, String activeKid) {
		return new ApplicationContextRunner()
				.withUserConfiguration(ProofBindingConfiguration.class)
				.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
						new MapPropertySource("raw-place-save-proof-test", Map.of(
								"pinpop.placeresolution.save-proof.keys", keys,
								"pinpop.placeresolution.save-proof.active-kid", activeKid))));
	}

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties
	static class ProofBindingConfiguration {

		@Bean
		@ConfigurationProperties("pinpop.placeresolution")
		PlaceResolutionProperties placeResolutionProperties() {
			return new PlaceResolutionProperties();
		}

		@Bean
		PlaceSaveProofService placeSaveProofService(PlaceResolutionProperties properties) {
			return new PlaceResolutionBootstrapConfiguration().placeSaveProofService(properties);
		}
	}
}
