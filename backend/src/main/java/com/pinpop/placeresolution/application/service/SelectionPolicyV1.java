package com.pinpop.placeresolution.application.service;

import java.util.List;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceCandidate;

/** Internal v1 selection policy: every non-empty candidate set requires an explicit choice. */
final class SelectionPolicyV1 {

	static final String POLICY_VERSION = "selection-v1";

	private SelectionPolicyV1() {
	}

	static boolean requiresSelection(List<PlaceCandidate> candidates) {
		if (candidates == null) {
			throw new IllegalArgumentException("candidates must be present");
		}
		return !candidates.isEmpty();
	}
}
