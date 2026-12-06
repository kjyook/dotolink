package com.pinpop.modelinference.application.port.out;

/**
 * Outcome of judging one model response against the schema its caller supplied. The two
 * rejections stay apart because a response that is not JSON at all and one that parses but does
 * not fit the schema are different provider diagnostics to the consuming feature.
 */
public enum ModelOutputVerdict {

	/** The response is a single well-formed JSON document that conforms to the schema. */
	CONFORMS,

	/** The response is not one well-formed JSON document, so no schema check was possible. */
	MALFORMED_JSON,

	/** The response parsed but violates the schema. */
	SCHEMA_MISMATCH
}
