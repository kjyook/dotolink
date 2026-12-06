package com.pinpop.placeenrichment.application.service.consumer;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Request;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Attempt;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RetryPending;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;

/** Short primary transactions around decision, state transition, reread and terminal commit. */
public interface PlaceEnrichmentConsumerTransactions {

	Decision decide(Request request, UUID attemptId, UUID processingToken);

	boolean markRetryPending(RetryPending transition);

	boolean markRetryPublished(UUID jobId, long processingFence);

	boolean markFailed(FailedTransition transition);

	boolean persist(TerminalResult result);

	Snapshot reread(UUID jobId);

	sealed interface Decision permits TransportPoison, Terminal, PublishRetry, Claimed, Recheck {
	}

	record TransportPoison() implements Decision {
	}

	record Terminal(JobStatus status) implements Decision {

		public Terminal {
			if (status != JobStatus.READY && status != JobStatus.PARTIAL
					&& status != JobStatus.FAILED) {
				throw new IllegalArgumentException("terminal decision requires a terminal job");
			}
		}
	}

	record PublishRetry(RetryCause cause, long processingFence) implements Decision {

		public PublishRetry {
			Objects.requireNonNull(cause, "cause");
			if ((cause == RetryCause.RETRY_PENDING) != (processingFence > 0)) {
				throw new IllegalArgumentException("only RETRY_PENDING carries an update fence");
			}
		}
	}

	record Claimed(
			AttemptLease lease,
			ProviderObservation observation,
			Instant observedAt) implements Decision {

		public Claimed {
			Objects.requireNonNull(lease, "lease");
			Objects.requireNonNull(observation, "observation");
			Objects.requireNonNull(observedAt, "observedAt");
			if (!observation.jobId().equals(lease.job().id())
					|| !observation.providerPlaceExternalId()
							.equals(lease.job().providerPlaceExternalId())) {
				throw new IllegalArgumentException("claimed provider observation is not authoritative");
			}
		}
	}

	record Recheck() implements Decision {
	}

	enum RetryCause {
		ACTIVE_CLAIM,
		NOT_DUE,
		RETRY_PENDING,
		EXPIRED_LEASE
	}

	record Snapshot(Optional<Job> job, Optional<Attempt> lastAttempt) {

		public Snapshot {
			job = Objects.requireNonNull(job, "job");
			lastAttempt = Objects.requireNonNull(lastAttempt, "lastAttempt");
		}
	}

	/** Sanitized DB/transaction classification used only at the application failure boundary. */
	final class DatabaseAccessFailure extends RuntimeException {

		private static final long serialVersionUID = 1L;

		public DatabaseAccessFailure() {
			super("place enrichment database access failed", null, false, false);
		}
	}
}
