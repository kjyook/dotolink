package com.pinpop.modelinference.application.port.in;

/**
 * Local preflight over flag, credential and provider configuration. It performs no external
 * call; a {@link ModelInferenceReadiness.Ready} result carries the request-local session
 * snapshot that {@link RunStructuredPromptUseCase} requires.
 */
@FunctionalInterface
public interface CheckModelInferenceReadinessUseCase {

	ModelInferenceReadiness check();
}
