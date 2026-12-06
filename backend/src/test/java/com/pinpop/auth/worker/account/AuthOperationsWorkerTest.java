package com.pinpop.auth.worker.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.auth.application.port.in.account.RunWithdrawalRetryUseCase;
import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase.MaintenanceResult;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

class AuthOperationsWorkerTest {

	@Test
	void replayCleanupHasAnIndependentThirtySecondFixedRateCadence() throws Exception {
		Scheduled maintenance = AuthOperationsWorker.class.getMethod("maintain")
				.getAnnotation(Scheduled.class);
		assertThat(maintenance.fixedRateString()).isEqualTo("PT30S");
		assertThat(maintenance.scheduler()).isEqualTo(AuthOperationsWorker.SCHEDULER);

		for (String method : new String[] {
				"rekeyIdentities", "rekeyProfiles", "retryWithdrawals" }) {
			Scheduled scheduled = AuthOperationsWorker.class.getMethod(method)
					.getAnnotation(Scheduled.class);
			assertThat(scheduled.fixedDelayString()).isEqualTo("PT30S");
			assertThat(scheduled.scheduler()).isEqualTo(AuthOperationsWorker.SCHEDULER);
		}
	}

	@Test
	void readinessRequiresEveryIndependentCleanupClassToComplete() {
		RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
		RekeyAuthPiiUseCase rekey = mock(RekeyAuthPiiUseCase.class);
		RunWithdrawalRetryUseCase withdrawal = mock(RunWithdrawalRetryUseCase.class);
		when(maintenance.run(100)).thenReturn(maintenance(0));
		when(withdrawal.runOne(any())).thenReturn(false);
		AuthOperationsInitialSweepReadiness readiness =
				new AuthOperationsInitialSweepReadiness();
		AtomicLong nanos = new AtomicLong();
		AuthOperationsWorker worker = new AuthOperationsWorker(maintenance, rekey,
				withdrawal, readiness, nanos::get);

		assertThat(readiness.status())
				.isEqualTo(AuthOperationsInitialSweepReadiness.Status.INITIALIZING);
		worker.maintain();
		assertThat(readiness.status())
				.isEqualTo(AuthOperationsInitialSweepReadiness.Status.INITIALIZING);
		worker.rekeyIdentities();
		worker.rekeyProfiles();
		worker.retryWithdrawals();
		assertThat(readiness.status())
				.isEqualTo(AuthOperationsInitialSweepReadiness.Status.READY);
		verify(withdrawal).runOne(any());
	}

	@Test
	void persistentRekeyFailureCannotStarveMaintenanceOrWithdrawal() {
		RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
		RekeyAuthPiiUseCase rekey = mock(RekeyAuthPiiUseCase.class);
		RunWithdrawalRetryUseCase withdrawal = mock(RunWithdrawalRetryUseCase.class);
		when(maintenance.run(100)).thenReturn(maintenance(0));
		when(rekey.rekeyOneIdentity()).thenThrow(new IllegalStateException("stale key"));
		when(withdrawal.runOne(any())).thenReturn(false);
		AuthOperationsInitialSweepReadiness readiness =
				new AuthOperationsInitialSweepReadiness();
		AuthOperationsWorker worker = new AuthOperationsWorker(maintenance, rekey,
				withdrawal, readiness, System::nanoTime);

		assertThatThrownBy(worker::rekeyIdentities)
				.isInstanceOf(IllegalStateException.class);
		worker.maintain();
		worker.rekeyProfiles();
		worker.retryWithdrawals();

		verify(maintenance).run(100);
		verify(withdrawal).runOne(any());
		assertThat(readiness.status())
				.isEqualTo(AuthOperationsInitialSweepReadiness.Status.INITIALIZING);
	}

	@Test
	void withdrawalSweepPassesAnAbsoluteRemainingBudgetToAStartedSlowAttempt() {
		RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
		RekeyAuthPiiUseCase rekey = mock(RekeyAuthPiiUseCase.class);
		RunWithdrawalRetryUseCase withdrawal = mock(RunWithdrawalRetryUseCase.class);
		AtomicLong nanos = new AtomicLong();
		when(withdrawal.runOne(any())).thenAnswer(invocation -> {
			Duration remaining = invocation.getArgument(0);
			nanos.addAndGet(remaining.toNanos());
			return true;
		});
		AuthOperationsWorker worker = new AuthOperationsWorker(maintenance, rekey,
				withdrawal, new AuthOperationsInitialSweepReadiness(),
				nanos::get);

		worker.retryWithdrawals();

		verify(withdrawal, times(1)).runOne(Duration.ofSeconds(30));
		assertThat(nanos.get()).isEqualTo(Duration.ofSeconds(30).toNanos());
	}

	@Test
	void maintenanceDrainsEveryPossibleFullBatchBeforeReportingReady() {
		RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
		when(maintenance.run(100)).thenReturn(maintenance(100), maintenance(100),
				maintenance(17));
		RekeyAuthPiiUseCase rekey = mock(RekeyAuthPiiUseCase.class);
		RunWithdrawalRetryUseCase withdrawal = mock(RunWithdrawalRetryUseCase.class);
		when(withdrawal.runOne(any())).thenReturn(false);
		AuthOperationsInitialSweepReadiness readiness =
				new AuthOperationsInitialSweepReadiness();
		AuthOperationsWorker worker = new AuthOperationsWorker(maintenance, rekey,
				withdrawal, readiness, () -> 0L);
		worker.rekeyIdentities();
		worker.rekeyProfiles();
		worker.retryWithdrawals();

		worker.maintain();

		verify(maintenance, times(3)).run(100);
		assertThat(readiness.status()).isEqualTo(AuthOperationsInitialSweepReadiness.Status.READY);
	}

	@Test
	void saturatedMaintenanceStopsAtTheAbsoluteBudgetAndStaysNotReady() {
		RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
		AtomicLong nanos = new AtomicLong();
		when(maintenance.run(100)).thenAnswer(invocation -> {
			nanos.addAndGet(Duration.ofSeconds(13).toNanos());
			return maintenance(100);
		});
		RekeyAuthPiiUseCase rekey = mock(RekeyAuthPiiUseCase.class);
		RunWithdrawalRetryUseCase withdrawal = mock(RunWithdrawalRetryUseCase.class);
		when(withdrawal.runOne(any())).thenReturn(false);
		AuthOperationsInitialSweepReadiness readiness =
				new AuthOperationsInitialSweepReadiness();
		AuthOperationsWorker worker = new AuthOperationsWorker(maintenance, rekey,
				withdrawal, readiness, nanos::get);
		worker.rekeyIdentities();
		worker.rekeyProfiles();
		worker.retryWithdrawals();

		worker.maintain();

		verify(maintenance, times(2)).run(100);
		assertThat(readiness.status())
				.isEqualTo(AuthOperationsInitialSweepReadiness.Status.INITIALIZING);
	}

	@Test
	void everyCleanupClassSaturationRequiresAnotherFairPass() {
		for (MaintenanceResult saturated : List.of(
				new MaintenanceResult(100, 0, 0, 0, 0, 0, 0),
				new MaintenanceResult(0, 100, 0, 0, 0, 0, 0),
				new MaintenanceResult(0, 0, 100, 0, 0, 0, 0),
				new MaintenanceResult(0, 0, 0, 100, 0, 0, 0),
				new MaintenanceResult(0, 0, 0, 0, 100, 0, 0),
				new MaintenanceResult(0, 0, 0, 0, 0, 100, 0),
				new MaintenanceResult(0, 0, 0, 0, 0, 0, 100))) {
			RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
			when(maintenance.run(100)).thenReturn(saturated, maintenance(0));
			AuthOperationsWorker worker = new AuthOperationsWorker(maintenance,
					mock(RekeyAuthPiiUseCase.class), mock(RunWithdrawalRetryUseCase.class),
					new AuthOperationsInitialSweepReadiness(), () -> 0L);

			worker.maintain();

			verify(maintenance, times(2)).run(100);
		}
	}

	@Test
	void maintenanceFailureStaysDownUntilALaterDrainedSweep() {
		RunAuthMaintenanceUseCase maintenance = mock(RunAuthMaintenanceUseCase.class);
		when(maintenance.run(100)).thenThrow(new IllegalStateException("cleanup failed"))
				.thenReturn(maintenance(0));
		RekeyAuthPiiUseCase rekey = mock(RekeyAuthPiiUseCase.class);
		RunWithdrawalRetryUseCase withdrawal = mock(RunWithdrawalRetryUseCase.class);
		when(withdrawal.runOne(any())).thenReturn(false);
		AuthOperationsInitialSweepReadiness readiness =
				new AuthOperationsInitialSweepReadiness();
		AuthOperationsWorker worker = new AuthOperationsWorker(maintenance, rekey,
				withdrawal, readiness, System::nanoTime);
		worker.rekeyIdentities();
		worker.rekeyProfiles();
		worker.retryWithdrawals();

		assertThatThrownBy(worker::maintain).isInstanceOf(IllegalStateException.class);
		assertThat(readiness.status())
				.isEqualTo(AuthOperationsInitialSweepReadiness.Status.INITIALIZING);
		worker.maintain();
		assertThat(readiness.status()).isEqualTo(AuthOperationsInitialSweepReadiness.Status.READY);
	}

	private static MaintenanceResult maintenance(int reversibleSecrets) {
		return new MaintenanceResult(0, 0, reversibleSecrets, 0, 0, 0, 0);
	}
}
