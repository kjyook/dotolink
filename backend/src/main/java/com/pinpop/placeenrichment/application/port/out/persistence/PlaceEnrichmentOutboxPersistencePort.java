package com.pinpop.placeenrichment.application.port.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Transaction-scoped claim, renewal and confirm persistence for the initial-save outbox. */
public interface PlaceEnrichmentOutboxPersistencePort {

	List<ClaimedOutbox> claimBatch(UUID claimToken);

	Renewal renewForPublish(UUID outboxId, UUID claimToken);

	boolean markPublished(UUID outboxId, UUID claimToken);

	record ClaimedOutbox(
			UUID outboxId,
			UUID jobId,
			UUID providerPlaceId,
			String providerPlaceExternalId,
			Instant requestedAt,
			UUID claimToken,
			Instant claimUntil,
			int publishAttemptCount, String originTraceparent) {
        public ClaimedOutbox(UUID outboxId, UUID jobId, UUID providerPlaceId, String providerPlaceExternalId,
                Instant requestedAt, UUID claimToken, Instant claimUntil, int publishAttemptCount) {
            this(outboxId,jobId,providerPlaceId,providerPlaceExternalId,requestedAt,claimToken,claimUntil,publishAttemptCount,null);
        }

		public ClaimedOutbox {
            originTraceparent=com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.normalize(originTraceparent);
			Objects.requireNonNull(outboxId, "outboxId");
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(providerPlaceExternalId, "providerPlaceExternalId");
			Objects.requireNonNull(requestedAt, "requestedAt");
			Objects.requireNonNull(claimToken, "claimToken");
			Objects.requireNonNull(claimUntil, "claimUntil");
		}
	}

	record Renewal(RenewalStatus status, ClaimedOutbox claim) {

		public Renewal {
			Objects.requireNonNull(status, "status");
			if ((status == RenewalStatus.RENEWED) != (claim != null)) {
				throw new IllegalArgumentException("only a renewed row may expose a claim");
			}
		}
	}

	enum RenewalStatus {
		RENEWED, STALE_OR_EXPIRED, REQUESTED_AT_MISMATCH
	}
}
