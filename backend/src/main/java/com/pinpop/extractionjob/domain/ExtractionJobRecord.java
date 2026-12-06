package com.pinpop.extractionjob.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Internal durable state. EXPIRED is deliberately never persisted as a business state. */
public record ExtractionJobRecord(
		UUID jobId,
		UUID ownerId,
		ExtractionJobStatus status,
		long revision,
		int notificationRevision,
		Instant acceptedAt,
		Instant processingDeadlineAt,
		Instant expiresAt,
		Instant tombstoneExpiresAt,
		Instant completedAt,
		ExtractionJobFailureCode failureCode,
		Integer candidateCount,
		Instant dismissedAt,
		Instant retentionRevokedAt,
		boolean tombstoned,ExtractionResultProfile resultProfile,UUID dataEpoch,boolean storedRetryable,NaverFailureDiagnostic failureDiagnostic) {
    public ExtractionJobRecord(UUID id,UUID owner,ExtractionJobStatus status,long revision,int notification,Instant accepted,Instant deadline,Instant expiry,Instant tombstoneExpiry,Instant completed,ExtractionJobFailureCode failure,Integer count,Instant dismissed,Instant revoked,boolean tombstoned){
        this(id,owner,status,revision,notification,accepted,deadline,expiry,tombstoneExpiry,completed,failure,count,dismissed,revoked,tombstoned,ExtractionResultProfile.LEGACY_V1,null,failure!=null&&failure.retryable(),null);
    }

	private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

	public ExtractionJobRecord {
		Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(resultProfile);
        if((resultProfile==ExtractionResultProfile.NAVER_V1)!=(dataEpoch!=null)||failureDiagnostic!=null&&(resultProfile!=ExtractionResultProfile.NAVER_V1||status!=ExtractionJobStatus.FAILED||failureCode!=ExtractionJobFailureCode.PLACE_PROVIDER_UNAVAILABLE||tombstoned))throw new IllegalArgumentException("invalid Naver job tuple");
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(status, "status");
		Objects.requireNonNull(acceptedAt, "acceptedAt");
		Objects.requireNonNull(processingDeadlineAt, "processingDeadlineAt");
		Objects.requireNonNull(expiresAt, "expiresAt");
		Objects.requireNonNull(tombstoneExpiresAt, "tombstoneExpiresAt");
		if (status == ExtractionJobStatus.EXPIRED) {
			throw new IllegalArgumentException("EXPIRED is a clock projection");
		}
		if (revision < 1 || revision > MAX_SAFE_INTEGER
				|| notificationRevision < 1 || notificationRevision > 3) {
			throw new IllegalArgumentException("revision out of range");
		}
		if (!processingDeadlineAt.equals(acceptedAt.plus(Duration.ofMinutes(15)))
				|| !expiresAt.equals(acceptedAt.plus(Duration.ofHours(24)))
				|| !tombstoneExpiresAt.equals(acceptedAt.plus(Duration.ofHours(48)))) {
			throw new IllegalArgumentException("retention clocks do not match acceptedAt");
		}
		boolean terminal = status == ExtractionJobStatus.READY
				|| status == ExtractionJobStatus.NO_CANDIDATE
				|| status == ExtractionJobStatus.FAILED;
		if (terminal != (completedAt != null)) {
			throw new IllegalArgumentException("completedAt does not match status");
		}
		if ((status == ExtractionJobStatus.FAILED) != (failureCode != null)) {
			throw new IllegalArgumentException("failureCode does not match status");
		}
		if ((status == ExtractionJobStatus.READY) != (candidateCount != null)
				|| candidateCount != null && (candidateCount < 1 || candidateCount > 50)) {
			throw new IllegalArgumentException("candidateCount does not match READY");
		}
		if (retentionRevokedAt != null
				&& (status != ExtractionJobStatus.READY || notificationRevision != 3
						|| retentionRevokedAt.isBefore(completedAt))) {
			throw new IllegalArgumentException("invalid retention withdrawal overlay");
		}
		if (!tombstoned) {
			boolean initialNotification = status == ExtractionJobStatus.QUEUED
					|| status == ExtractionJobStatus.PROCESSING;
			int expectedNotificationRevision = retentionRevokedAt == null
					? (initialNotification ? 1 : 2) : 3;
			if (notificationRevision != expectedNotificationRevision) {
				throw new IllegalArgumentException("notification revision does not match status");
			}
		}
		if (tombstoned && (completedAt != null || failureCode != null || candidateCount != null
				|| retentionRevokedAt != null)) {
			throw new IllegalArgumentException("content-free tombstone retains business state");
		}
	}

	public ExtractionJobRecord(UUID jobId, UUID ownerId, ExtractionJobStatus status,
			long revision, int notificationRevision, Instant acceptedAt,
			Instant processingDeadlineAt, Instant expiresAt, Instant tombstoneExpiresAt,
			Instant completedAt, ExtractionJobFailureCode failureCode, Integer candidateCount,
			Instant dismissedAt, Instant retentionRevokedAt) {
		this(jobId, ownerId, status, revision, notificationRevision, acceptedAt,
				processingDeadlineAt, expiresAt, tombstoneExpiresAt, completedAt,
				failureCode, candidateCount, dismissedAt, retentionRevokedAt, false);
	}

	public ExtractionJobView project(Instant now) {
		Objects.requireNonNull(now, "now");
		if (this.tombstoned || !now.isBefore(this.expiresAt)) {
			return new ExtractionJobView(this.jobId, ExtractionJobStatus.EXPIRED,
					this.revision, this.notificationRevision, this.acceptedAt,
					this.processingDeadlineAt, this.expiresAt, null, null, false,
					null, this.dismissedAt != null,this.resultProfile,this.dataEpoch,null);
		}
		if (this.retentionRevokedAt != null) {
			return new ExtractionJobView(this.jobId, ExtractionJobStatus.FAILED,
					this.revision, 3, this.acceptedAt, this.processingDeadlineAt,
					this.expiresAt, this.retentionRevokedAt,
					ExtractionJobFailureCode.RETENTION_NOT_AUTHORIZED, false,
					null, this.dismissedAt != null,this.resultProfile,this.dataEpoch,null);
		}
		return new ExtractionJobView(this.jobId, this.status, this.revision,
				this.notificationRevision, this.acceptedAt, this.processingDeadlineAt,
				this.expiresAt, this.completedAt, this.failureCode,
				this.resultProfile==ExtractionResultProfile.NAVER_V1?this.storedRetryable:this.failureCode != null && this.failureCode.retryable(),
				this.candidateCount, this.dismissedAt != null,this.resultProfile,this.dataEpoch,this.failureDiagnostic);
	}
}
