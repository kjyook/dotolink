package com.pinpop.placeresolution.application.port.in;

import java.util.Objects;

/** Transport-neutral split between URL validation failure and a typed HTTP-200 response model. */
public sealed interface ResolvePlaceCandidatesResult {

	record Rejected(InputFailure failure) implements ResolvePlaceCandidatesResult {

		public Rejected {
			Objects.requireNonNull(failure, "failure");
		}
	}

	record Resolved(PlaceCandidateResolutionResponse response)
			implements ResolvePlaceCandidatesResult {

		public Resolved {
			Objects.requireNonNull(response, "response");
		}
	}

	enum InputFailure {
		URL_REQUIRED,
		INVALID_URL,
		URL_TOO_LONG,
		UNSUPPORTED_HOST,
		UNSUPPORTED_URL_FORMAT
	}
}
