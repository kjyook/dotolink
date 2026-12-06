package com.pinpop.placeresolution.application.port.in;

import java.util.Objects;

/** Closed verification result; detailed crypto failures remain inside the application boundary. */
public sealed interface VerifyPlaceSaveProofResult
		permits VerifiedPlaceSaveHandoff, VerifyPlaceSaveProofResult.Rejected {

	record Rejected(Reason reason) implements VerifyPlaceSaveProofResult {

		public Rejected {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		INVALID_FORMAT,
		UNKNOWN_KEY,
		AUTHENTICATION_FAILED,
		UNSUPPORTED_VERSION,
		PURPOSE_MISMATCH,
		NOT_YET_VALID,
		EXPIRED,
		PAYLOAD_TOO_LARGE,
		PAYLOAD_INVALID,
		INVALID_SELECTION,
		CAPABILITY_UNAVAILABLE
	}
}
