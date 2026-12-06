package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Rehydrates source presentation and proof material from one immutable snapshot reference. */
@FunctionalInterface
public interface ProjectAsyncPlaceResultUseCase {

	Result project(Command command);

	record Command(PreparedAsyncPlaceCandidateResolution.Selection selection,
			SnapshotIdentity snapshotIdentity) {
		public Command {
			Objects.requireNonNull(selection, "selection");
			Objects.requireNonNull(snapshotIdentity, "snapshotIdentity");
		}
	}

	final class SnapshotIdentity {
		private final UUID snapshotId;
		private final byte[] sourceContentSha256;
		private final byte[] extractionContractSha256;
		private final byte[] extractionOutputSha256;
		private final Instant providerSnapshotObservedAt;

		public SnapshotIdentity(UUID snapshotId, byte[] sourceContentSha256,
				byte[] extractionContractSha256, byte[] extractionOutputSha256,
				Instant providerSnapshotObservedAt) {
			this.snapshotId = Objects.requireNonNull(snapshotId, "snapshotId");
			this.sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
			this.extractionContractSha256 = digest(
					extractionContractSha256, "extractionContractSha256");
			this.extractionOutputSha256 = digest(
					extractionOutputSha256, "extractionOutputSha256");
			this.providerSnapshotObservedAt = Objects.requireNonNull(
					providerSnapshotObservedAt, "providerSnapshotObservedAt");
		}

		public UUID snapshotId() { return this.snapshotId; }
		public byte[] sourceContentSha256() { return this.sourceContentSha256.clone(); }
		public byte[] extractionContractSha256() { return this.extractionContractSha256.clone(); }
		public byte[] extractionOutputSha256() { return this.extractionOutputSha256.clone(); }
		public Instant providerSnapshotObservedAt() { return this.providerSnapshotObservedAt; }

		private static byte[] digest(byte[] value, String field) {
			if (value == null || value.length != 32) {
				throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
			}
			return Arrays.copyOf(value, value.length);
		}
	}

	sealed interface Result permits Projected, Invalid, TemporarilyUnavailable { }
	record Projected(PreparedAsyncPlaceCandidateResolution.Selection selection,
			PreparedAsyncPlaceCandidateResolution.SnapshotReference snapshotReference)
			implements Result {
		public Projected {
			Objects.requireNonNull(selection, "selection");
			Objects.requireNonNull(snapshotReference, "snapshotReference");
		}
	}
	record Invalid() implements Result { }
	record TemporarilyUnavailable() implements Result { }
}
