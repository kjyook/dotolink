package com.pinpop.placeenrichment.application.port.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;

/**
 * Transaction-scoped authoritative job/attempt repository. Callers own transaction boundaries;
 * every mutating method is a conditional fence operation.
 */
public interface PlaceEnrichmentJobPersistencePort {

	/** Returns the transaction-scoped, UTC-second database clock used for one provider attempt. */
	Instant databaseNow();

	/** Reloads the current owner-free Kakao observation immediately before provider dispatch. */
	Optional<ProviderObservation> findCurrentProviderObservation(UUID jobId);

	Optional<Job> find(UUID jobId, boolean forUpdate);

	List<Attempt> attempts(UUID jobId, boolean forUpdate);

	Optional<AttemptLease> claimDue(UUID jobId, UUID attemptId, UUID processingToken);

	ExpiredRecovery recoverExpired(UUID jobId);

	boolean markRetryPending(RetryPending transition);

	boolean markRetryPublished(UUID jobId, long processingFence);

	boolean markFailed(FailedTransition transition);

	/** Committed before dispatch; UNKNOWN consumes the job's pinned ordinary/description budget. */
	default CallReservation reserveMapFirstCall(UUID jobId, long fence, UUID token,
			MapFirstCallObservation.Stage stage) {
		throw new UnsupportedOperationException("map-first dispatch persistence is not configured");
	}

	default boolean completeMapFirstCall(UUID jobId, long fence, UUID token, int ordinal,
			MapFirstCallObservation observation) {
		throw new UnsupportedOperationException("map-first dispatch persistence is not configured");
	}

	default boolean hasMapFirstLease(UUID jobId, long fence, UUID token) {
		throw new UnsupportedOperationException("map-first dispatch persistence is not configured");
	}

	record CallReservation(CallReservationStatus status, int ordinal) {
		public CallReservation {
			Objects.requireNonNull(status, "status");
			if ((status == CallReservationStatus.RESERVED && (ordinal < 0 || ordinal >= 16))
					|| (status != CallReservationStatus.RESERVED && ordinal != -1)) {
				throw new IllegalArgumentException("invalid call reservation");
			}
		}
	}

	enum CallReservationStatus {
		RESERVED, FENCE_LOST, CALL_LIMIT
	}

	record ProviderObservation(
			UUID jobId,
			UUID providerPlaceId,
			UUID providerSnapshotId,
			String providerPlaceExternalId,
			String placeName,
			String roadAddressName,
			String addressName,
			String categoryName,
			String placeUrl) {

		public ProviderObservation {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(providerSnapshotId, "providerSnapshotId");
			Objects.requireNonNull(providerPlaceExternalId, "providerPlaceExternalId");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(placeUrl, "placeUrl");
			if (!providerPlaceExternalId.matches("[0-9]{1,32}")) {
				throw new IllegalArgumentException("providerPlaceExternalId must be decimal 1..32");
			}
			if (!placeUrl.equals("https://place.map.kakao.com/" + providerPlaceExternalId)) {
				throw new IllegalArgumentException("placeUrl must match the Kakao provider identity");
			}
			if (roadAddressName == null && addressName == null) {
				throw new IllegalArgumentException("current provider observation requires an address");
			}
		}

		public String preferredAddress() {
			return roadAddressName != null ? roadAddressName : addressName;
		}
	}

	record Job(
			UUID id,
			UUID providerPlaceId,
			String providerPlaceExternalId,
			JobStatus status,
			Instant requestedAt,
			Instant nextAttemptAt,
			int attemptCount,
			long processingFence,
			UUID processingToken,
			Instant processingUntil,
			JobTerminalReason terminalReason,
			Instant terminalAt,
			int enrichmentVersion,
			int providerCallCount,
            String descriptionPolicyVersion) {

        public Job(UUID id, UUID providerPlaceId, String providerPlaceExternalId,
                JobStatus status, Instant requestedAt, Instant nextAttemptAt, int attemptCount,
                long processingFence, UUID processingToken, Instant processingUntil,
                JobTerminalReason terminalReason, Instant terminalAt, int enrichmentVersion, int providerCallCount) {
            this(id, providerPlaceId, providerPlaceExternalId, status, requestedAt, nextAttemptAt, attemptCount,
                    processingFence, processingToken, processingUntil, terminalReason, terminalAt,
                    enrichmentVersion, providerCallCount, null);
        }
        public boolean hasDescriptionPolicy() {
            return com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription.POLICY.equals(descriptionPolicyVersion);
        }

		public Job(UUID id, UUID providerPlaceId, String providerPlaceExternalId,
				JobStatus status, Instant requestedAt, Instant nextAttemptAt, int attemptCount,
				long processingFence, UUID processingToken, Instant processingUntil,
				JobTerminalReason terminalReason, Instant terminalAt) {
			this(id, providerPlaceId, providerPlaceExternalId, status, requestedAt,
					nextAttemptAt, attemptCount, processingFence, processingToken,
					processingUntil, terminalReason, terminalAt, 1, 0);
		}

		public Job {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(providerPlaceExternalId, "providerPlaceExternalId");
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(requestedAt, "requestedAt");
			if ((enrichmentVersion != 1 && enrichmentVersion != 2)
					|| providerCallCount < 0 || providerCallCount > (descriptionPolicyVersion == null ? 15 : 16)
					|| descriptionPolicyVersion != null && (enrichmentVersion != 2 || !hasKnownDescriptionPolicy(descriptionPolicyVersion))
					|| (enrichmentVersion == 1 && providerCallCount != 0)) {
				throw new IllegalArgumentException("invalid pinned profile or call count");
			}
		}

        private static boolean hasKnownDescriptionPolicy(String policy) {
            return com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription.POLICY.equals(policy);
        }
	}

	record Attempt(
			UUID id,
			UUID jobId,
			int attemptNumber,
			long processingFence,
			UUID processingToken,
			AttemptStatus status,
			Instant startedAt,
			Instant finishedAt,
			Instant retryNotBefore,
			AttemptReason reason) {

		public Attempt {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(processingToken, "processingToken");
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(startedAt, "startedAt");
		}
	}

	record AttemptLease(Job job, Attempt attempt, Instant databaseNow) {

		public AttemptLease {
			Objects.requireNonNull(job, "job");
			Objects.requireNonNull(attempt, "attempt");
			Objects.requireNonNull(databaseNow, "databaseNow");
		}
	}

	record ExpiredRecovery(RecoveryStatus status, Job job, Attempt attempt) {

		public ExpiredRecovery {
			Objects.requireNonNull(status, "status");
		}
	}

	enum RecoveryStatus {
		NOT_EXPIRED, RETRY_WAIT, FAILED_EXHAUSTED
	}

	record RetryPending(
			UUID jobId,
			long processingFence,
			UUID processingToken,
			AttemptReason reason,
			int retryDelaySeconds) {

		public RetryPending {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(processingToken, "processingToken");
			Objects.requireNonNull(reason, "reason");
			if (retryDelaySeconds < 60 || retryDelaySeconds > 900) {
				throw new IllegalArgumentException("retry delay must be between 60 and 900 seconds");
			}
		}
	}

	record FailedTransition(
			UUID jobId,
			long processingFence,
			UUID processingToken,
			AttemptStatus attemptStatus,
			AttemptReason attemptReason,
			JobTerminalReason jobReason) {

		public FailedTransition {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(processingToken, "processingToken");
			Objects.requireNonNull(attemptStatus, "attemptStatus");
			Objects.requireNonNull(attemptReason, "attemptReason");
			Objects.requireNonNull(jobReason, "jobReason");
			if (attemptStatus != AttemptStatus.FAILED_PERMANENT
					&& attemptStatus != AttemptStatus.FAILED_EXHAUSTED) {
				throw new IllegalArgumentException("failed transition requires a failed attempt status");
			}
			boolean permanent = attemptStatus == AttemptStatus.FAILED_PERMANENT;
			boolean retryableReason = attemptReason == AttemptReason.PROVIDER_TIMEOUT
					|| attemptReason == AttemptReason.PROVIDER_RATE_LIMITED
					|| attemptReason == AttemptReason.PROVIDER_SERVER_ERROR
					|| attemptReason == AttemptReason.PROVIDER_TRANSPORT_UNAVAILABLE;
			boolean permanentReason = attemptReason == AttemptReason.RETRY_AFTER_OUT_OF_POLICY
					|| attemptReason == AttemptReason.PROVIDER_CLIENT_ERROR
					|| attemptReason == AttemptReason.PROVIDER_RESPONSE_INVALID
					|| attemptReason == AttemptReason.PROVIDER_RESPONSE_TOO_LARGE
					|| attemptReason == AttemptReason.PROVIDER_POLICY_REJECTED
					|| attemptReason == AttemptReason.SOURCE_IDENTITY_UNVERIFIED
					|| attemptReason == AttemptReason.UNSUPPORTED_HOURS_SHAPE;
			if ((permanent && !permanentReason) || (!permanent && !retryableReason)
					|| (permanent
							&& jobReason != JobTerminalReason.PROVIDER_PERMANENT_FAILURE)
					|| (!permanent && jobReason != JobTerminalReason.ATTEMPT_EXHAUSTED)) {
				throw new IllegalArgumentException("failed attempt and job reasons must match");
			}
		}
	}
}
