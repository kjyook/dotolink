package com.pinpop.modelinference.application.port.in;

/**
 * Opaque request-local snapshot of the provider configuration a readiness check approved.
 * Consumers obtain it only from {@link ModelInferenceReadiness.Ready} and pass it back
 * unchanged, so a flag or credential change between preflight and invocation cannot alter the
 * approved snapshot. Implementations keep the resolved configuration inaccessible to callers
 * and must redact it from {@code toString()}.
 */
public interface ModelInferenceSession {
}
