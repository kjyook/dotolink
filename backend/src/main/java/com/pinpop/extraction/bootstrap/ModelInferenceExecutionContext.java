package com.pinpop.extraction.bootstrap;

import java.util.Objects;

import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;

/**
 * Request-local extraction context carrying the session the model inference readiness check
 * approved. The session is opaque here; only the capability that issued it can read it back, so
 * provider configuration never becomes visible to this feature.
 */
final class ModelInferenceExecutionContext implements PlaceExtraction.Context {

	private final ModelInferenceSession session;

	ModelInferenceExecutionContext(ModelInferenceSession session) {
		this.session = Objects.requireNonNull(session, "session");
	}

	ModelInferenceSession session() {
		return this.session;
	}

	@Override
	public String toString() {
		return "ModelInferenceExecutionContext[session=<redacted>]";
	}
}
