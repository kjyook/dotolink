package com.pinpop.placeenrichment.application.port.out.persistence;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;

/** Fenced all-or-nothing terminal snapshot persistence boundary. */
@FunctionalInterface
public interface PlaceEnrichmentResultPersistencePort {

	boolean persist(TerminalResult result);

	record TerminalResult(
			UUID jobId,
			long processingFence,
			UUID processingToken,
			AttemptStatus attemptStatus,
			AttemptReason attemptReason,
			PlaceEnrichmentAggregate aggregate,
			MapFirstSnapshot mapFirst) {

		public TerminalResult(UUID jobId, long fence, UUID token, AttemptStatus status,
				AttemptReason reason, PlaceEnrichmentAggregate aggregate) {
			this(jobId, fence, token, status, reason, aggregate, null);
		}

		public static TerminalResult mapFirst(UUID jobId, long fence, UUID token, MapFirstSnapshot snapshot) {
			boolean ready = snapshot.status().equals("READY");
			return new TerminalResult(jobId, fence, token, ready ? AttemptStatus.SUCCEEDED : AttemptStatus.PARTIAL,
					ready ? null : AttemptReason.VALID_SUBSET_ONLY, null, snapshot);
		}

		public TerminalResult {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(processingToken, "processingToken");
			Objects.requireNonNull(attemptStatus, "attemptStatus");
			if ((aggregate == null) == (mapFirst == null)) throw new IllegalArgumentException("exactly one pinned snapshot required");
			if (attemptStatus != AttemptStatus.SUCCEEDED
					&& attemptStatus != AttemptStatus.PARTIAL) {
				throw new IllegalArgumentException("snapshot result must be SUCCEEDED or PARTIAL");
			}
			if ((attemptStatus == AttemptStatus.SUCCEEDED) != (attemptReason == null)) {
				throw new IllegalArgumentException("only a partial attempt has a reason");
			}
			if (!jobId.equals(mapFirst == null ? aggregate.jobId() : mapFirst.jobId())) {
				throw new IllegalArgumentException("aggregate job id mismatch");
			}
			boolean ready = mapFirst == null ? aggregate.status() == SnapshotStatus.READY : mapFirst.status().equals("READY");
			if (ready != (attemptStatus == AttemptStatus.SUCCEEDED)
					|| (!ready && !(mapFirst == null ? attemptReason.name().equals(aggregate.partialReason().name()) : attemptReason == AttemptReason.VALID_SUBSET_ONLY))) {
				throw new IllegalArgumentException("attempt and snapshot terminal states must match");
			}
		}
	}
}
