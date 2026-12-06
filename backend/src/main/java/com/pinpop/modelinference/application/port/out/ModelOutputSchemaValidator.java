package com.pinpop.modelinference.application.port.out;

/**
 * Domain-neutral JSON Schema gate for one structured prompt. Both checks are pure and perform no
 * outbound call, so a schema this capability cannot enforce is refused before the provider is
 * contacted and a delivered response is judged only against the schema its own caller supplied.
 *
 * <p>Neither method explains a rejection. Schema text, model output and validator diagnostics
 * stay inside the implementation, and the capability reports only the closed classification its
 * consumers already know how to map.
 */
public interface ModelOutputSchemaValidator {

	/**
	 * Whether {@code responseSchemaJson} is a schema this validator can actually enforce. A
	 * caller must confirm this before dispatching, because a schema that cannot be enforced is
	 * a configuration fault rather than a provider failure.
	 */
	boolean isEnforceable(String responseSchemaJson);

	/**
	 * Judges one model response. A schema that {@link #isEnforceable} rejects yields
	 * {@link ModelOutputVerdict#SCHEMA_MISMATCH} here rather than an exception, so a caller that
	 * skipped the pre-dispatch check still fails closed.
	 */
	ModelOutputVerdict validate(String responseSchemaJson, String modelJson);
}
