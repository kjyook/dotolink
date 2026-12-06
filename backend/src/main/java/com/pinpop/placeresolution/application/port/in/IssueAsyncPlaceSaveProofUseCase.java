package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Issues a fresh proof v3 from one authenticated immutable async result. */
@FunctionalInterface
public interface IssueAsyncPlaceSaveProofUseCase {

	Result issue(Command command);

	record Command(
			UUID ownerId,
			UUID jobId,
			long resultRevision,
			byte[] resultDigest,
			Instant resultExpiresAt,
			PreparedAsyncPlaceCandidateResolution.Selection selection,
			PreparedAsyncPlaceCandidateResolution.SnapshotReference snapshotReference) {
		public Command {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(jobId, "jobId");
			if (resultRevision < 1 || resultRevision > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("resultRevision is outside the JS-safe range");
			}
			if (resultDigest == null || resultDigest.length != 32) {
				throw new IllegalArgumentException("resultDigest must contain exactly 32 bytes");
			}
			resultDigest = Arrays.copyOf(resultDigest, resultDigest.length);
			Objects.requireNonNull(resultExpiresAt, "resultExpiresAt");
			Objects.requireNonNull(selection, "selection");
			Objects.requireNonNull(snapshotReference, "snapshotReference");
		}

		@Override public byte[] resultDigest() { return this.resultDigest.clone(); }
	}

	sealed interface Result permits Issued, Unavailable { }
	record Issued(String saveProof, Instant expiresAt) implements Result {
		public Issued {
			if (saveProof == null || saveProof.isBlank()) throw new IllegalArgumentException();
			Objects.requireNonNull(expiresAt, "expiresAt");
		}
	}
	record Unavailable() implements Result { }
}
