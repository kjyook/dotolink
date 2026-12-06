package com.pinpop.extractionjob.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class ExtractionJobRecordTest {

	private static final Instant ACCEPTED = Instant.parse("2026-09-15T01:02:03.456Z");
	private static final UUID JOB = UUID.fromString("00000000-0000-4000-8000-000000000001");
	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000002");

	@Test
	void projectsExpiryWithoutPersistingPrivateTerminalContent() {
		ExtractionJobRecord ready = ready(null, 2, 7);

		ExtractionJobView projected = ready.project(ACCEPTED.plus(24, ChronoUnit.HOURS));

		assertThat(projected.status()).isEqualTo(ExtractionJobStatus.EXPIRED);
		assertThat(projected.completedAt()).isNull();
		assertThat(projected.failureCode()).isNull();
		assertThat(projected.candidateCount()).isNull();
		assertThat(projected.retryable()).isFalse();
	}

	@Test
	void retentionWithdrawalIsAStickyHigherRevisionFailedProjection() {
		Instant withdrawn = ACCEPTED.plus(30, ChronoUnit.MINUTES);
		ExtractionJobView projected = ready(withdrawn, 3, 8)
				.project(ACCEPTED.plus(31, ChronoUnit.MINUTES));

		assertThat(projected.status()).isEqualTo(ExtractionJobStatus.FAILED);
		assertThat(projected.notificationRevision()).isEqualTo(3);
		assertThat(projected.failureCode())
				.isEqualTo(ExtractionJobFailureCode.RETENTION_NOT_AUTHORIZED);
		assertThat(projected.completedAt()).isEqualTo(withdrawn);
		assertThat(projected.candidateCount()).isNull();
		assertThat(projected.retryable()).isFalse();
	}

	@Test
	void contentFreeTombstoneProjectsExpiredEvenIfApplicationClockLagsDatabaseClock() {
		ExtractionJobRecord tombstone = new ExtractionJobRecord(JOB, OWNER,
				ExtractionJobStatus.QUEUED, 9, 2, ACCEPTED,
				ACCEPTED.plus(15, ChronoUnit.MINUTES),
				ACCEPTED.plus(24, ChronoUnit.HOURS),
				ACCEPTED.plus(48, ChronoUnit.HOURS), null, null, null, null, null, true);

		ExtractionJobView projected = tombstone.project(
				ACCEPTED.plus(23, ChronoUnit.HOURS));

		assertThat(projected.status()).isEqualTo(ExtractionJobStatus.EXPIRED);
		assertThat(projected.completedAt()).isNull();
		assertThat(projected.failureCode()).isNull();
		assertThat(projected.candidateCount()).isNull();
	}

	@Test
	void rejectsPersistedExpiredAndMalformedRetentionClocks() {
		assertThatThrownBy(() -> record(ExtractionJobStatus.EXPIRED, null, null, 1, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new ExtractionJobRecord(JOB, OWNER, ExtractionJobStatus.QUEUED,
				1, 1, ACCEPTED, ACCEPTED.plus(14, ChronoUnit.MINUTES),
				ACCEPTED.plus(24, ChronoUnit.HOURS), ACCEPTED.plus(48, ChronoUnit.HOURS),
				null, null, null, null, null))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rejectsNotificationRevisionThatDoesNotMatchDurableState() {
		assertThatThrownBy(() -> ready(null, 1, 7))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("notification revision does not match status");
		assertThatThrownBy(() -> new ExtractionJobRecord(JOB, OWNER,
				ExtractionJobStatus.PROCESSING, 2, 2, ACCEPTED,
				ACCEPTED.plus(15, ChronoUnit.MINUTES),
				ACCEPTED.plus(24, ChronoUnit.HOURS),
				ACCEPTED.plus(48, ChronoUnit.HOURS), null, null, null, null, null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("notification revision does not match status");
	}

	private static ExtractionJobRecord ready(Instant withdrawn, int notificationRevision,
			long revision) {
		return record(ExtractionJobStatus.READY, ACCEPTED.plus(10, ChronoUnit.MINUTES),
				withdrawn, notificationRevision, 3, revision);
	}

	private static ExtractionJobRecord record(ExtractionJobStatus status, Instant completed,
			Instant withdrawn, int notificationRevision, Integer candidateCount) {
		return record(status, completed, withdrawn, notificationRevision, candidateCount, 1);
	}

	private static ExtractionJobRecord record(ExtractionJobStatus status, Instant completed,
			Instant withdrawn, int notificationRevision, Integer candidateCount, long revision) {
		return new ExtractionJobRecord(JOB, OWNER, status, revision, notificationRevision,
				ACCEPTED, ACCEPTED.plus(15, ChronoUnit.MINUTES),
				ACCEPTED.plus(24, ChronoUnit.HOURS), ACCEPTED.plus(48, ChronoUnit.HOURS),
				completed, null, candidateCount, null, withdrawn);
	}
}
