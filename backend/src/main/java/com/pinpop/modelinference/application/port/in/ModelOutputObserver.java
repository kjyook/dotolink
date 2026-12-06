package com.pinpop.modelinference.application.port.in;

/** Optional in-process diagnostic tap. Never part of public observations or result DTOs. */
@FunctionalInterface
public interface ModelOutputObserver {

	ModelOutputObserver NONE = (json, verdict) -> { };

	void observe(String modelJson, SchemaVerdict verdict);

	enum SchemaVerdict { CONFORMS, SCHEMA_MISMATCH, MALFORMED_JSON, NOT_EVALUATED }

	/** Diagnostic failure must not change inference, its budget, or its result. */
	default void safelyObserve(String json, SchemaVerdict verdict) {
		try {
			observe(json, verdict);
		}
		catch (RuntimeException ignored) {
			// No payload or exception fallback to application logging.
		}
	}
}
