package com.pinpop.placeresolution.application.service;

import java.util.Objects;

import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;

/** Opaque bridge token carrying the exact readiness-pinned model session to composition. */
public record ModelInferenceContext(ModelInferenceSession session)
		implements CollectionContextExtraction.Context {

	public ModelInferenceContext {
		Objects.requireNonNull(session, "session");
	}

	@Override
	public String toString() {
		return "ModelInferenceContext[session=<redacted>]";
	}
}
