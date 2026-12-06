package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase.MaintenanceResult;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshotReader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuthOperationsStateTest {

	@Test
	void failedRefreshRetainsSnapshotButInvalidatesFreshnessWithoutInventingCleanup() {
		var snapshots = new ArrayDeque<AuthOperationsSnapshot>();
		snapshots.add(snapshotWithStalePii(2));
		var state = new AuthOperationsState(snapshots::remove, CLOCK);
		assertThat(state.snapshotValid()).isFalse();
		assertThat(state.snapshotLastSuccessTimestamp()).isEqualTo(-1);
		state.refreshForReadiness();
		assertThat(state.snapshotValid()).isTrue();
		assertThat(state.snapshotLastSuccessTimestamp()).isEqualTo(CLOCK.instant().getEpochSecond());
		state.refreshForReadiness();
		assertThat(state.snapshotValid()).isFalse();
		assertThat(state.snapshot().stalePiiReferences()).isEqualTo(2);
		assertThat(state.snapshotLastSuccessTimestamp()).isEqualTo(CLOCK.instant().getEpochSecond());
		assertThat(state.cleanupSuccessAgeSeconds()).isEqualTo(-1);
	}

	private static final Clock CLOCK = Clock.fixed(
			Instant.parse("2026-08-20T00:00:00Z"), ZoneOffset.UTC);

	@Test
	void readinessNeedsCleanupWithdrawalAndCompleteZeroReferenceRekeyScans() {
		Queue<AuthOperationsSnapshot> snapshots = new ArrayDeque<>();
		snapshots.add(empty());
		snapshots.add(empty());
		snapshots.add(empty());
		snapshots.add(empty());
		AuthOperationsState state = new AuthOperationsState(snapshots::remove, CLOCK);

		state.maintenanceStarted();
		state.maintenanceCompleted(maintenance(0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);
		assertThat(state.cleanupSuccessAgeSeconds()).isZero();
		assertThat(state.rekeySuccessAgeSeconds()).isZero();
	}

	@Test
	void stalePiiReferenceKeepsReadinessBlockedUntilANewCompleteScanIsZero() {
		Queue<AuthOperationsSnapshot> snapshots = new ArrayDeque<>();
		snapshots.add(snapshotWithStalePii(2));
		snapshots.add(snapshotWithStalePii(2));
		snapshots.add(snapshotWithStalePii(2));
		snapshots.add(empty());
		AuthOperationsState state = new AuthOperationsState(snapshots::remove, CLOCK);

		state.maintenanceCompleted(maintenance(0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);

		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);
	}

	@Test
	void staleAppleTokenReferencesNeedANewCompleteRekeyScan() {
		var references = new java.util.concurrent.atomic.AtomicLong(1);
		var state = new AuthOperationsState(() -> new AuthOperationsSnapshot(
				0, 0, 0, 0, 0, 0, 0, references.get(), Duration.ZERO), CLOCK);
		state.maintenanceCompleted(maintenance(0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
		references.set(0);
		state.refreshForReadiness();
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);
	}

	@Test
	void saturatedMaintenanceNeedsAnotherPass() {
		AuthOperationsState state = new AuthOperationsState(AuthOperationsStateTest::empty, CLOCK);
		state.maintenanceCompleted(maintenance(100), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
	}

	@Test
	void overlappingMaintenanceIsCoalescedAndNeverRunsTheDelegateTwice() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger calls = new AtomicInteger();
		RunAuthMaintenanceUseCase delegate = limit -> {
			calls.incrementAndGet();
			entered.countDown();
			try {
				release.await(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(failure);
			}
			return maintenance(0);
		};
		AuthOperationsState state = new AuthOperationsState(AuthOperationsStateTest::empty, CLOCK);
		ObservedAuthMaintenance observed = new ObservedAuthMaintenance(
				delegate, state, ignored -> { });

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = executor.submit(() -> observed.run(100));
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			assertThat(observed.run(100)).isEqualTo(maintenance(0));
			release.countDown();
			first.get(5, TimeUnit.SECONDS);
		}

		assertThat(calls).hasValue(1);
		assertThat(state.coalescedCount()).isEqualTo(1);
	}

	@Test
	void concurrentSnapshotReadIsFollowedByOneFreshRekeyValidation()
			throws Exception {
		CountDownLatch snapshotEntered = new CountDownLatch(1);
		CountDownLatch releaseSnapshot = new CountDownLatch(1);
		AtomicInteger reads = new AtomicInteger();
		AuthOperationsSnapshotReader reader = () -> {
			if (reads.incrementAndGet() == 3) {
				snapshotEntered.countDown();
				try {
					releaseSnapshot.await(5, TimeUnit.SECONDS);
				}
				catch (InterruptedException failure) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(failure);
				}
			}
			return empty();
		};
		AuthOperationsState state = new AuthOperationsState(reader, CLOCK);
		state.maintenanceCompleted(maintenance(0), 100);
		state.withdrawalCompleted(false);

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var readinessRefresh = executor.submit(state::refreshForReadiness);
			assertThat(snapshotEntered.await(5, TimeUnit.SECONDS)).isTrue();

			state.identityRekeyCompleted(false);
			CountDownLatch completionStarted = new CountDownLatch(1);
			var lastLaneCompletion = executor.submit(() -> {
				completionStarted.countDown();
				state.profileRekeyCompleted(false);
			});
			assertThat(completionStarted.await(5, TimeUnit.SECONDS)).isTrue();

			assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
			assertThat(state.failureCount()).isZero();

			releaseSnapshot.countDown();
			assertThat(readinessRefresh.get(5, TimeUnit.SECONDS)).isTrue();
			lastLaneCompletion.get(5, TimeUnit.SECONDS);
		}

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);
		assertThat(state.rekeySuccessAgeSeconds()).isZero();
		assertThat(reads).hasValue(4);
	}

	@Test
	void failedPostCompletionSnapshotKeepsRekeyBlocked() {
		AuthOperationsState state = new AuthOperationsState(
				() -> { throw new IllegalStateException("snapshot unavailable"); }, CLOCK);

		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
		assertThat(state.failureCount()).isEqualTo(1);
		assertThat(state.rekeySuccessAgeSeconds()).isEqualTo(-1);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void cleanupAndWithdrawalCompletionWaitForTheirOwnFreshSnapshot(boolean cleanup)
			throws Exception {
		AuthOperationsState state = completeDuringReadinessRead(cleanup,
				AuthOperationsStateTest::empty);

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);
		assertThat(state.failureCount()).isZero();
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void failedCompletionSnapshotCannotBorrowSuccessfulReadinessSnapshot(boolean cleanup)
			throws Exception {
		AuthOperationsState state = completeDuringReadinessRead(cleanup,
				() -> { throw new IllegalStateException("snapshot unavailable"); });

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
		assertThat(state.failureCount()).isEqualTo(1);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void freshCompletionSnapshotWithBacklogKeepsReadinessBlocked(boolean cleanup)
			throws Exception {
		AuthOperationsState state = completeDuringReadinessRead(cleanup,
				() -> new AuthOperationsSnapshot(cleanup ? 1 : 0, 0, 0, 0, 0,
						cleanup ? 0 : 1, 0, Duration.ZERO));

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
		assertThat(state.failureCount()).isZero();
	}

	private static AuthOperationsState completeDuringReadinessRead(boolean cleanup,
			Supplier<AuthOperationsSnapshot> completionSnapshot) throws Exception {
		CountDownLatch snapshotEntered = new CountDownLatch(1);
		CountDownLatch releaseSnapshot = new CountDownLatch(1);
		CountDownLatch completionStarted = new CountDownLatch(1);
		AtomicInteger reads = new AtomicInteger();
		AuthOperationsState state = new AuthOperationsState(() -> {
			int read = reads.incrementAndGet();
			if (read == 4) {
				snapshotEntered.countDown();
				try {
					if (!releaseSnapshot.await(5, TimeUnit.SECONDS)) {
						throw new IllegalStateException("snapshot test timed out");
					}
				}
				catch (InterruptedException failure) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(failure);
				}
			}
			return read == 5 ? completionSnapshot.get() : empty();
		}, CLOCK);
		state.maintenanceCompleted(maintenance(0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			try {
				var readiness = executor.submit(state::refreshForReadiness);
				assertThat(snapshotEntered.await(5, TimeUnit.SECONDS)).isTrue();
				var completion = executor.submit(() -> {
					if (cleanup) {
						state.maintenanceStarted();
					}
					else {
						state.withdrawalStarted();
					}
					completionStarted.countDown();
					if (cleanup) {
						state.maintenanceCompleted(maintenance(0), 100);
					}
					else {
						state.withdrawalCompleted(false);
					}
				});
				assertThat(completionStarted.await(5, TimeUnit.SECONDS)).isTrue();
				assertThatThrownBy(() -> completion.get(100, TimeUnit.MILLISECONDS))
						.isInstanceOf(TimeoutException.class);
				assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
				// Polls stay nonblocking even while completion waits for a DB snapshot.
				assertThat(executor.submit(state::refreshForReadiness)
						.get(1, TimeUnit.SECONDS)).isFalse();
				releaseSnapshot.countDown();
				assertThat(readiness.get(5, TimeUnit.SECONDS)).isTrue();
				completion.get(5, TimeUnit.SECONDS);
			}
			finally {
				releaseSnapshot.countDown();
			}
		}
		assertThat(reads).hasValue(5);
		return state;
	}

	@Test
	void oneRekeyLaneFailureDoesNotEraseTheOtherLaneInFlightSignal() {
		MutableClock clock = new MutableClock(Instant.parse("2026-08-20T00:00:00Z"));
		AuthOperationsState state = new AuthOperationsState(
				AuthOperationsStateTest::empty, clock, Duration.ofSeconds(30),
				Duration.ofMinutes(2));

		state.identityRekeyStarted();
		state.profileRekeyStarted();
		state.identityRekeyFailed();
		clock.advance(Duration.ofSeconds(31));

		assertThat(state.stalled()).isTrue();
		state.profileRekeyFailed();
		assertThat(state.stalled()).isFalse();
		assertThat(state.failureCount()).isEqualTo(2);
	}

	@Test
	void staleLaneHeartbeatFailsReadinessClosed() {
		MutableClock clock = new MutableClock(Instant.parse("2026-08-20T00:00:00Z"));
		AuthOperationsState state = readyState(clock, Duration.ofSeconds(30),
				Duration.ofSeconds(90));

		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.READY);
		clock.advance(Duration.ofSeconds(91));

		assertThat(state.heartbeatStale()).isTrue();
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
	}

	@Test
	void inFlightLanePastItsBudgetIsStalledAndFailsReadinessClosed() {
		MutableClock clock = new MutableClock(Instant.parse("2026-08-20T00:00:00Z"));
		AuthOperationsState state = readyState(clock, Duration.ofSeconds(30),
				Duration.ofMinutes(2));
		state.maintenanceStarted();
		clock.advance(Duration.ofSeconds(31));

		assertThat(state.stalled()).isTrue();
		assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);

		state.maintenanceFailed();
		assertThat(state.stalled()).isFalse();
	}

	private static AuthOperationsState readyState(Clock clock, Duration stall,
			Duration heartbeat) {
		AuthOperationsState state = new AuthOperationsState(
				AuthOperationsStateTest::empty, clock, stall, heartbeat);
		state.maintenanceCompleted(maintenance(0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);
		return state;
	}

	private static MaintenanceResult maintenance(int reversible) {
		return new MaintenanceResult(0, 0, reversible, 0, 0, 0, 0);
	}

	private static AuthOperationsSnapshot empty() {
		return AuthOperationsSnapshot.EMPTY;
	}

	private static AuthOperationsSnapshot snapshotWithStalePii(long count) {
		return new AuthOperationsSnapshot(0, 0, 0, 0, 0, 0, count, Duration.ZERO);
	}

	private static final class MutableClock extends Clock {

		private Instant now;

		private MutableClock(Instant now) {
			this.now = now;
		}

		private void advance(Duration duration) {
			this.now = this.now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return this.now;
		}
	}
}
