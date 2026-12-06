package com.pinpop.modelinference.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;

import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import org.junit.jupiter.api.Test;

class ConfiguredModelProviderTest {

	@Test
	void defaultOffConfigurationResolvesAsDisabled() {
		assertThat(resolve(new ModelInferenceProperties())).isEqualTo(
				new ModelProviderResolution.Unavailable(
						ModelProviderResolution.Unavailable.Reason.DISABLED));
	}

	@Test
	void enabledWithoutACredentialResolvesAsMisconfigured() {
		assertThat(resolve(properties(true, "", "", Duration.ofSeconds(15))))
			.isEqualTo(new ModelProviderResolution.Unavailable(
					ModelProviderResolution.Unavailable.Reason.MISCONFIGURED));
	}

	@Test
	void enabledWithACredentialResolvesToTheProductionOriginByDefault() {
		ModelProviderResolution resolution =
				resolve(properties(true, "secret-key", "", Duration.ofSeconds(15)));

		assertThat(resolution).isInstanceOfSatisfying(
				ModelProviderResolution.Resolved.class,
				resolved -> {
					assertThat(resolved.snapshot().credential()).isEqualTo("secret-key");
					assertThat(resolved.snapshot().baseUri())
						.isEqualTo(GeminiProtocol.PRODUCTION_BASE_URI);
					assertThat(resolved.snapshot().requestTimeout()).isEqualTo(Duration.ofSeconds(15));
				});
	}

	@Test
	void enabledWithAnExplicitLoopbackEndpointResolvesToThatEndpoint() {
		ModelProviderResolution resolution = resolve(
				properties(true, "secret-key", "http://127.0.0.1:8081/", Duration.ofSeconds(3)));

		assertThat(resolution).isInstanceOfSatisfying(
				ModelProviderResolution.Resolved.class,
				resolved -> {
					assertThat(resolved.snapshot().baseUri())
						.isEqualTo(URI.create("http://127.0.0.1:8081"));
					assertThat(resolved.snapshot().requestTimeout()).isEqualTo(Duration.ofSeconds(3));
				});
	}

	@Test
	void anyOtherDestinationResolvesAsMisconfiguredRatherThanThrowing() {
		for (String baseUri : new String[] {
				"https://example.invalid",
				"http://10.0.0.1:8081",
				"https://generativelanguage.googleapis.com/v1beta",
				":::not a uri"
		}) {
			assertThat(resolve(properties(true, "secret-key", baseUri, Duration.ofSeconds(15))))
				.as(baseUri)
				.isEqualTo(new ModelProviderResolution.Unavailable(
						ModelProviderResolution.Unavailable.Reason.MISCONFIGURED));
		}
	}

	@Test
	void anUntransmissibleCredentialResolvesAsMisconfigured() {
		for (String credential : new String[] {"   ", "key with space", "key\nrotated"}) {
			assertThat(resolve(properties(true, credential, "", Duration.ofSeconds(15))))
				.as(credential)
				.isEqualTo(new ModelProviderResolution.Unavailable(
						ModelProviderResolution.Unavailable.Reason.MISCONFIGURED));
		}
	}

	@Test
	void aTimeoutOutsideTheApprovedRangeResolvesAsMisconfigured() {
		for (Duration timeout : new Duration[] {
				Duration.ZERO, Duration.ofSeconds(-1), Duration.ofSeconds(61), null
		}) {
			assertThat(resolve(properties(true, "secret-key", "", timeout)))
				.as(String.valueOf(timeout))
				.isEqualTo(new ModelProviderResolution.Unavailable(
						ModelProviderResolution.Unavailable.Reason.MISCONFIGURED));
		}
	}

	@Test
	void configurationDiagnosticsNeverDiscloseTheCredential() {
		assertThat(properties(true, "secret-key", "http://127.0.0.1:8081", Duration.ofSeconds(15))
				.toString())
			.doesNotContain("secret-key")
			.contains("apiKey=<redacted>");
	}

	@Test
	void configurationDiagnosticsNeverDiscloseACredentialEmbeddedInTheBaseUri() {
		for (String baseUri : new String[] {
				"https://user:secret@generativelanguage.googleapis.com",
				"//user:secret@generativelanguage.googleapis.com",
				"user:secret@generativelanguage.googleapis.com",
				"mailto:user:secret@generativelanguage.googleapis.com",
				"http://user:secret@ "
		}) {
			assertThat(properties(true, "", baseUri, Duration.ofSeconds(15)).toString())
				.as(baseUri)
				.doesNotContain("secret")
				.contains("baseUri=<redacted>");
		}
	}

	@Test
	void configurationDiagnosticsKeepAnAllowedBaseUriIntact() {
		assertThat(properties(true, "", "http://127.0.0.1:8081", Duration.ofSeconds(15)).toString())
			.contains("baseUri=http://127.0.0.1:8081");
	}

	@Test
	void aBaseUriCarryingUserinfoNeverResolvesToASnapshot() {
		assertThat(resolve(properties(
				true, "secret-key", "https://user:secret@generativelanguage.googleapis.com",
				Duration.ofSeconds(15))))
			.isEqualTo(new ModelProviderResolution.Unavailable(
					ModelProviderResolution.Unavailable.Reason.MISCONFIGURED));
	}

	private static ModelProviderResolution resolve(ModelInferenceProperties properties) {
		return new ConfiguredModelProvider(properties).resolve();
	}

	private static ModelInferenceProperties properties(
			boolean enabled, String apiKey, String baseUri, Duration requestTimeout) {
		ModelInferenceProperties properties = new ModelInferenceProperties();
		properties.setEnabled(enabled);
		properties.getGemini().setApiKey(apiKey);
		properties.getGemini().setBaseUri(baseUri);
		properties.getGemini().setRequestTimeout(requestTimeout);
		return properties;
	}
}
