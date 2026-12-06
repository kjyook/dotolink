package com.pinpop.placeresolution.application.port.out.contextcache;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;

/** Validated miss output proposed for immutable insert-or-read. */
public record SourceContextCacheWrite(
		UUID proposedSnapshotId,
		String exactCaption,
		SourceContextSnapshot snapshot,
		SourceContextDigests digests,
		Instant recordedAt) {

	public SourceContextCacheWrite {
		Objects.requireNonNull(proposedSnapshotId, "proposedSnapshotId");
		Objects.requireNonNull(exactCaption, "exactCaption");
		if (exactCaption.isEmpty()) {
			throw new IllegalArgumentException("exactCaption must be present");
		}
		Objects.requireNonNull(snapshot, "snapshot");
		Objects.requireNonNull(digests, "digests");
		Objects.requireNonNull(recordedAt, "recordedAt");
		if (recordedAt.isBefore(Instant.EPOCH)) {
			throw new IllegalArgumentException("recordedAt must not precede the Unix epoch");
		}
	}

	public SourceContextCacheKey key() {
		return new SourceContextCacheKey(
				this.digests.sourceContentSha256(),
				this.digests.extractionContractSha256());
	}

	@Override
	public String toString() {
		return "SourceContextCacheWrite[fields=<redacted>]";
	}
}
