package com.pinpop.savedplacecard.application.port.out;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Read-only completed-row authority consulted before proof decryption and rights checks. */
@FunctionalInterface
public interface SavedPlaceCardCommittedReplayPort {

	Lookup find(UUID ownerId, byte[] idempotencyDigest, int expectedItemCount);

	default MapLookup findMap(UUID ownerId,byte[] idempotencyDigest) { throw new UnsupportedOperationException(); }
    record MapLookup(byte[] fingerprint, SavedPlaceCardPersistenceResult result, boolean complete) {
        public MapLookup { fingerprint=fingerprint.clone(); }
        @Override public byte[] fingerprint(){return fingerprint.clone();}
        @Override public String toString(){return "MapSaveReplay[redacted]";}
    }
    sealed interface Lookup permits Missing, Legacy, V3 { }
	record Missing() implements Lookup { }
	record Legacy() implements Lookup { }
	record V3(String keyId, byte[] verifier, SavedPlaceCardPersistenceResult result,
			boolean complete) implements Lookup {
		public V3 {
			Objects.requireNonNull(keyId, "keyId");
			if (verifier == null || verifier.length != 32) throw new IllegalArgumentException();
			verifier = Arrays.copyOf(verifier, verifier.length);
		}
		@Override public byte[] verifier() { return this.verifier.clone(); }
	}
}
