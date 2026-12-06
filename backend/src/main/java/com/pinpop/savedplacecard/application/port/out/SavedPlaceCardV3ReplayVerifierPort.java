package com.pinpop.savedplacecard.application.port.out;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Purpose-separated keyed verifier for exact committed proof-v3 request replay. */
public interface SavedPlaceCardV3ReplayVerifierPort {

	default boolean available() { return false; }

	Binding bind(Input input);

	boolean matches(String keyId, byte[] expected, Input input);

	record Input(UUID ownerId, String idempotencyKey, String saveProof,
			List<String> selectedCandidateIds, int proofVersion, List<String> mixedRequestSlots) {
        public Input(UUID ownerId, String idempotencyKey, String saveProof, List<String> selectedCandidateIds, int proofVersion) {
            this(ownerId, idempotencyKey, saveProof, selectedCandidateIds, proofVersion, null);
        }
        public Input(UUID ownerId, String idempotencyKey, String saveProof, List<String> selectedCandidateIds) {
            this(ownerId, idempotencyKey, saveProof, selectedCandidateIds, 3);
        }
        public Input {
            if (mixedRequestSlots != null) mixedRequestSlots = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(mixedRequestSlots));
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(idempotencyKey, "idempotencyKey");
			Objects.requireNonNull(saveProof, "saveProof");
			selectedCandidateIds = List.copyOf(Objects.requireNonNull(
					selectedCandidateIds, "selectedCandidateIds"));
		}
        @Override public String toString() { return "ReplayInput[redacted]"; }
	}

	record Binding(String keyId, byte[] verifier) {
		public Binding {
			Objects.requireNonNull(keyId, "keyId");
			if (verifier == null || verifier.length != 32) throw new IllegalArgumentException();
			verifier = Arrays.copyOf(verifier, verifier.length);
		}
		@Override public byte[] verifier() { return this.verifier.clone(); }
	}
}
