package com.pinpop.paidadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.application.service.SyncExtractionAdmissionService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import org.junit.jupiter.api.Test;

class SyncExtractionAdmissionTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000201");

	@Test
	void settingsRejectUserStateCapacityAboveTheContractBound() {
		assertThatThrownBy(() -> settings(true, 10, 1, 10_001))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("capacity at most 10000");
	}

	@Test
	void disabledSwitchRejectsBeforeBudget() {
		PaidAdmissionPolicy settings = settings(false, 10, 1, 10_000);
		SyncExtractionAdmission admission = new SyncExtractionAdmissionService(settings);

		assertCode(admission::earlyCheck,
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_DISABLED, 0);
	}

	@Test
	void activeAndHourlyLimitsAreSharedAcrossBudgetVectors() {
		PaidProviderBudgetReservation budget = acceptedBudget();
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 2, 1, 10_000), budget);

		try (SyncExtractionAdmission.Lease first = admission.admit(OWNER,
				PaidExtractionOperation.PREVIEW)) {
			assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.RESOLUTION),
					SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CONCURRENCY_LIMITED, 1);
		}
		try (SyncExtractionAdmission.Lease second = admission.admit(OWNER,
				PaidExtractionOperation.RESOLUTION)) {
			assertThat(second).isNotNull();
		}
		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, null);
	}

	@Test
	void pendingReservationOccupiesTheActiveSlot() throws Exception {
		PaidProviderBudgetReservation budget = mock(PaidProviderBudgetReservation.class);
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		when(budget.reserve(any())).thenAnswer(invocation -> {
			entered.countDown();
			if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("reservation did not release");
			return new PaidProviderBudgetReservation.Reservation(true, 60);
		});
		SyncExtractionAdmission admission = new SyncExtractionAdmissionService(
				settings(true, 10, 1, 10_000), budget);
		AtomicReference<SyncExtractionAdmission.Lease> first = new AtomicReference<>();
		Thread thread = Thread.ofPlatform().start(() -> first.set(
				admission.admit(OWNER, PaidExtractionOperation.PREVIEW)));
		assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.RESOLUTION),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CONCURRENCY_LIMITED, 1);
		release.countDown();
		thread.join(5_000);
		assertThat(thread.isAlive()).isFalse();
		first.get().close();
	}

	@Test
	void confirmedBudgetRejectionReleasesPendingAndDoesNotConsumeUserQuota() {
		PaidProviderBudgetReservation budget = mock(PaidProviderBudgetReservation.class);
		when(budget.reserve(any()))
				.thenReturn(new PaidProviderBudgetReservation.Reservation(false, 47))
				.thenReturn(new PaidProviderBudgetReservation.Reservation(true, 47));
		SyncExtractionAdmission admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), budget);

		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED, 47);
		try (SyncExtractionAdmission.Lease ignored = admission.admit(OWNER,
				PaidExtractionOperation.PREVIEW)) {
			assertThat(ignored).isNotNull();
		}
	}

	@Test
	void confirmedRejectionDoesNotRetainARejectedOnlyCapacityEntry() {
		PaidProviderBudgetReservation budget = mock(PaidProviderBudgetReservation.class);
		when(budget.reserve(any()))
				.thenReturn(new PaidProviderBudgetReservation.Reservation(false, 47))
				.thenReturn(new PaidProviderBudgetReservation.Reservation(true, 47));
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 1), budget);
		UUID other = UUID.fromString("00000000-0000-4000-8000-000000000202");

		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED, 47);
		try (SyncExtractionAdmission.Lease ignored = admission.admit(other,
				PaidExtractionOperation.PREVIEW)) {
			assertThat(ignored).isNotNull();
		}
	}

	@Test
	void unknownBudgetCommitConsumesQuotaButReleasesTheActiveSlot() {
		PaidProviderBudgetReservation budget = mock(PaidProviderBudgetReservation.class);
		when(budget.reserve(any())).thenThrow(
				new PaidProviderBudget.CommitUnknownException(new RuntimeException("unknown")));
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), budget);

		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, null);
		verify(budget).reserve(PaidExtractionOperation.PREVIEW);
	}

	@Test
	void confirmedBudgetRollbackReleasesPendingAndDoesNotConsumeUserQuota() {
		PaidProviderBudgetReservation budget = mock(PaidProviderBudgetReservation.class);
		when(budget.reserve(any()))
				.thenThrow(new PaidProviderBudget.UnavailableException(
						new RuntimeException("rolled back")))
				.thenReturn(new PaidProviderBudgetReservation.Reservation(true, 60));
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), budget);

		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		try (SyncExtractionAdmission.Lease ignored = admission.admit(OWNER,
				PaidExtractionOperation.PREVIEW)) {
			assertThat(ignored).isNotNull();
		}
	}

	@Test
	void shutdownAfterPendingReservationRejectsBeforeBudgetWithoutResidualQuota() throws Exception {
		PaidProviderBudgetReservation budget = acceptedBudget();
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), budget);
		CountDownLatch pending = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger checks = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		Thread thread = Thread.ofPlatform().start(() -> {
			try {
				admission.admit(OWNER, PaidExtractionOperation.PREVIEW, () -> {
					if (checks.incrementAndGet() == 2) {
						pending.countDown();
						try {
							if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("shutdown did not release");
						}
						catch (InterruptedException interrupted) {
							Thread.currentThread().interrupt();
							throw new AssertionError(interrupted);
						}
					}
					return false;
				});
			}
			catch (Throwable thrown) { failure.set(thrown); }
		});
		assertThat(pending.await(5, TimeUnit.SECONDS)).isTrue();
		admission.beginShutdown();
		release.countDown();
		thread.join(5_000);

		assertThat(thread.isAlive()).isFalse();
		assertThat(failure.get()).isInstanceOfSatisfying(SyncExtractionAdmissionException.class,
				rejection -> {
					assertThat(rejection.code()).isEqualTo(
							SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE);
					assertThat(rejection.retryAfterSeconds()).isEqualTo(60);
				});
		verify(budget, never()).reserve(any());
		assertThat(admission.trackedUserStates()).isZero();
	}

	@Test
	void cancellationAfterPendingReservationReleasesCapacityWithoutCallingBudget() {
		PaidProviderBudgetReservation budget = acceptedBudget();
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 1), budget);
		AtomicInteger checks = new AtomicInteger();

		assertThatThrownBy(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW,
				() -> checks.incrementAndGet() == 2))
				.isInstanceOf(java.util.concurrent.CancellationException.class);
		verify(budget, never()).reserve(any());
		assertThat(admission.trackedUserStates()).isZero();
	}

	@Test
	void capacityNeverEvictsTheCurrentWindowOrAnActiveUser() {
		PaidProviderBudgetReservation budget = acceptedBudget();
		SyncExtractionAdmission admission = new SyncExtractionAdmissionService(
				settings(true, 10, 1, 1), budget);
		UUID other = UUID.fromString("00000000-0000-4000-8000-000000000202");

		try (SyncExtractionAdmission.Lease ignored = admission.admit(OWNER,
				PaidExtractionOperation.PREVIEW)) {
			assertCode(() -> admission.admit(other, PaidExtractionOperation.PREVIEW),
					SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		}
		assertCode(() -> admission.admit(other, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
	}

	@Test
	void shutdownAfterReservationRejectsAtProviderEntryAndKeepsTheCommittedDebit() {
		PaidProviderBudgetReservation budget = acceptedBudget();
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), budget);

		try (SyncExtractionAdmission.Lease lease = admission.admit(
				OWNER, PaidExtractionOperation.PREVIEW)) {
			admission.beginShutdown();
			assertCode(lease::enterProviderBoundary,
					SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		}
		verify(budget).reserve(PaidExtractionOperation.PREVIEW);
		assertCode(admission::earlyCheck,
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
	}

	@Test
	void staleClockCannotMoveAUserWindowBackwardOrResetQuota() {
		AtomicLong clock = new AtomicLong(java.time.Duration.ofHours(2).toNanos());
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), acceptedBudget(), clock::get, 0);

		try (SyncExtractionAdmission.Lease ignored = admission.admit(
				OWNER, PaidExtractionOperation.PREVIEW)) {
			assertThat(ignored).isNotNull();
		}
		clock.set(java.time.Duration.ofMinutes(30).toNanos());
		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,
				1_800);
	}

	@Test
	void userQuotaRetryAfterRoundsFractionalSecondsUp() {
		AtomicLong clock = new AtomicLong(1);
		SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
				settings(true, 1, 1, 10_000), acceptedBudget(), clock::get, 0);
		try (SyncExtractionAdmission.Lease ignored = admission.admit(
				OWNER, PaidExtractionOperation.PREVIEW)) {
			assertThat(ignored).isNotNull();
		}

		assertCode(() -> admission.admit(OWNER, PaidExtractionOperation.PREVIEW),
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,
				3_600);
	}

	private static PaidProviderBudgetReservation acceptedBudget() {
		PaidProviderBudgetReservation budget = mock(PaidProviderBudgetReservation.class);
		when(budget.reserve(any())).thenReturn(new PaidProviderBudgetReservation.Reservation(true, 60));
		return budget;
	}

	private static PaidAdmissionPolicy settings(boolean enabled, int hourly, int active,
			int capacity) {
		return new PaidAdmissionPolicy(enabled, hourly, active, capacity, 100, 100, 1_000);
	}

	private static void assertCode(Runnable action,
			SyncExtractionAdmissionException.Code code, Integer retryAfter) {
		assertThatThrownBy(action::run)
				.isInstanceOfSatisfying(SyncExtractionAdmissionException.class, failure -> {
					assertThat(failure.code()).isEqualTo(code);
					if (retryAfter == null) assertThat(failure.retryAfterSeconds()).isBetween(1, 3_600);
					else assertThat(failure.retryAfterSeconds()).isEqualTo(retryAfter);
				});
	}
}
