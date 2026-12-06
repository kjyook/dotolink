package com.pinpop.placeresolution.application.port.in;

import java.util.Objects;

/** Transport-neutral v3 result without altering the existing v1 result type. */
public sealed interface ResolvePlaceCandidatesV2Result {

	record Rejected(ResolvePlaceCandidatesResult.InputFailure failure)
			implements ResolvePlaceCandidatesV2Result {

		public Rejected {
			Objects.requireNonNull(failure, "failure");
		}
	}

	record Resolved(PlaceCandidateResolutionResponseV3 response)
			implements ResolvePlaceCandidatesV2Result {

		public Resolved {
			Objects.requireNonNull(response, "response");
		}
	}
}
