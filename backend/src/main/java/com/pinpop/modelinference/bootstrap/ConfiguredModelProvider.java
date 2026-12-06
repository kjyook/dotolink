package com.pinpop.modelinference.bootstrap;

import java.net.URI;

import com.pinpop.modelinference.application.port.out.ModelProviderConfigurationSource;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;

/**
 * Resolves the configured provider settings into an immutable request-local snapshot. Every
 * missing or unusable setting becomes {@code MISCONFIGURED} rather than an exception, so a
 * deployment mistake can never start a provider call.
 */
public final class ConfiguredModelProvider implements ModelProviderConfigurationSource {

	private final ModelInferenceProperties properties;

	public ConfiguredModelProvider(ModelInferenceProperties properties) {
		this.properties = properties;
	}

	@Override
	public ModelProviderResolution resolve() {
		if (!this.properties.isEnabled()) {
			return new ModelProviderResolution.Unavailable(
					ModelProviderResolution.Unavailable.Reason.DISABLED);
		}
		ModelInferenceProperties.Gemini gemini = this.properties.getGemini();
		URI baseUri = baseUri(gemini.getBaseUri());
		if (baseUri == null) {
			return misconfigured();
		}
		try {
			return new ModelProviderResolution.Resolved(new ModelProviderSnapshot(
					gemini.getApiKey().trim(), baseUri, gemini.getRequestTimeout()));
		}
		catch (IllegalArgumentException | NullPointerException exception) {
			// The snapshot owns credential and deadline validity; a rejected value is a
			// configuration fault, never a runtime failure.
			return misconfigured();
		}
	}

	/** An unset base URI means the production origin; anything else must pass the allowlist. */
	private static URI baseUri(String configured) {
		String value = configured.trim();
		if (value.isEmpty()) {
			return GeminiProtocol.PRODUCTION_BASE_URI;
		}
		try {
			return GeminiProtocol.allowedBaseUri(URI.create(value));
		}
		catch (IllegalArgumentException exception) {
			return null;
		}
	}

	private static ModelProviderResolution misconfigured() {
		return new ModelProviderResolution.Unavailable(
				ModelProviderResolution.Unavailable.Reason.MISCONFIGURED);
	}
}
