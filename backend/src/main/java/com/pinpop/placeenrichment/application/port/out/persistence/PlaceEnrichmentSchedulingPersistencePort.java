package com.pinpop.placeenrichment.application.port.out.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Transaction-scoped first-winner job/outbox scheduling boundary used by the save work. */
@FunctionalInterface
public interface PlaceEnrichmentSchedulingPersistencePort {

	ScheduleResult schedule(ScheduleCommand command);

	record ScheduleCommand(UUID providerPlaceId, UUID jobId, UUID outboxId,
			int enrichmentVersion, String descriptionPolicyVersion) {

        public ScheduleCommand(UUID providerPlaceId, UUID jobId, UUID outboxId, int enrichmentVersion) {
            this(providerPlaceId, jobId, outboxId, enrichmentVersion, null);
        }

		public ScheduleCommand(UUID providerPlaceId, UUID jobId, UUID outboxId) {
			this(providerPlaceId, jobId, outboxId, 1);
		}

		public ScheduleCommand {
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(outboxId, "outboxId");
			if (enrichmentVersion != 1 && enrichmentVersion != 2) {
				throw new IllegalArgumentException("unsupported enrichment version");
			}
            if (descriptionPolicyVersion != null && (enrichmentVersion != 2
                    || !com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription.POLICY.equals(descriptionPolicyVersion)))
                throw new IllegalArgumentException("unsupported description policy");
		}
	}

	record ScheduleResult(Admission admission, UUID jobId, UUID outboxId, Instant requestedAt) {

		public ScheduleResult {
			Objects.requireNonNull(admission, "admission");
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(outboxId, "outboxId");
			Objects.requireNonNull(requestedAt, "requestedAt");
		}
	}

	enum Admission {
		WINNER, EXISTING
	}
}
