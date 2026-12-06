package com.pinpop.placeresolution.application.service.proof;

import java.util.Objects;

/** Closed local issuance result; callers only project unavailable to the public warning tuple. */
public sealed interface PlaceSaveProofIssueResult
		permits PlaceSaveProofIssueResult.Issued, PlaceSaveProofIssueResult.Unavailable {

	record Issued(String saveProof) implements PlaceSaveProofIssueResult {

		public Issued {
			Objects.requireNonNull(saveProof, "saveProof");
		}

		@Override
		public String toString() {
			return "Issued[saveProof=<redacted>]";
		}
	}

	record Unavailable(Reason reason) implements PlaceSaveProofIssueResult {

		public Unavailable {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		CAPABILITY_UNAVAILABLE,
		PAYLOAD_TOO_LARGE,
		ENCRYPTION_FAILED
	}
}
