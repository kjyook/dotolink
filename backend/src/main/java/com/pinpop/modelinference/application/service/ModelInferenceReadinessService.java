package com.pinpop.modelinference.application.service;

import java.util.Objects;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.out.ModelProviderConfigurationSource;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;

/**
 * Local readiness preflight. It resolves the provider configuration once and hands the caller a
 * session bound to that exact snapshot; no external call is made and an absent or unusable
 * setting fails closed.
 */
public final class ModelInferenceReadinessService implements CheckModelInferenceReadinessUseCase {

	private final ModelProviderConfigurationSource configurationSource;

	public ModelInferenceReadinessService(ModelProviderConfigurationSource configurationSource) {
		this.configurationSource = Objects.requireNonNull(configurationSource, "configurationSource");
	}

	@Override
	public ModelInferenceReadiness check() {
		return switch (this.configurationSource.resolve()) {
			case ModelProviderResolution.Resolved resolved ->
					new ModelInferenceReadiness.Ready(new ProviderBoundSession(resolved.snapshot()));
			case ModelProviderResolution.Unavailable unavailable ->
					new ModelInferenceReadiness.NotReady(switch (unavailable.reason()) {
						case DISABLED -> ModelInferenceReadiness.NotReady.Reason.DISABLED;
						case MISCONFIGURED -> ModelInferenceReadiness.NotReady.Reason.MISCONFIGURED;
					});
		};
	}
}
