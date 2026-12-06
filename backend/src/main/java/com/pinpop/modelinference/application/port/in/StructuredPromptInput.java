package com.pinpop.modelinference.application.port.in;

import java.util.Objects;

/**
 * Opaque prompt input assembled and framed by the consuming feature. The capability never
 * inspects, logs or persists it.
 */
public record StructuredPromptInput(String text) {

	public StructuredPromptInput {
		Objects.requireNonNull(text, "text");
	}

	@Override
	public String toString() {
		return "StructuredPromptInput[text=<redacted>]";
	}
}
