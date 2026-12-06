package com.pinpop.modelinference.application.port.out;

/**
 * Reads the currently configured provider settings. Resolution is local: it performs no
 * external call and never throws for an absent or unusable setting, which is reported as
 * {@link ModelProviderResolution.Unavailable} instead.
 */
@FunctionalInterface
public interface ModelProviderConfigurationSource {

	ModelProviderResolution resolve();
}
