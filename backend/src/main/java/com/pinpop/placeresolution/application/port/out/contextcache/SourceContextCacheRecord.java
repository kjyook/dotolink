package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;

/** One validated immutable source-context cache winner. */
public record SourceContextCacheRecord(
		UUID snapshotId,
		SourceContextSnapshot snapshot,
		SourceContextDigests digests) {

	public SourceContextCacheRecord {
		Objects.requireNonNull(snapshotId, "snapshotId");
		Objects.requireNonNull(snapshot, "snapshot");
		Objects.requireNonNull(digests, "digests");
	}

	@Override
	public String toString() {
		return "SourceContextCacheRecord[snapshotId=<redacted>, values=<redacted>]";
	}
}
