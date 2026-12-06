package com.pinpop.auth.worker.account;

import java.time.Duration;
import java.util.function.LongSupplier;

import com.pinpop.auth.application.port.in.account.RunWithdrawalRetryUseCase;
import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;

/** Bounded DB-derived maintenance; no progress queue or in-memory cursor. */
public final class AuthOperationsWorker {

	public static final String SCHEDULER = "authOperationsTaskScheduler";

	private static final int BATCH_LIMIT = 100;

	private static final Duration MAINTENANCE_TIME_LIMIT = Duration.ofSeconds(25);

	private static final int WITHDRAWAL_LIMIT = 50;

	private static final Duration WITHDRAWAL_TIME_LIMIT = Duration.ofSeconds(30);

	private final RunAuthMaintenanceUseCase maintenance;

	private final RekeyAuthPiiUseCase rekey;

	private final RunWithdrawalRetryUseCase withdrawal;

	private final AuthOperationsInitialSweepReadiness readiness;

	private final LongSupplier monotonicNanos;

	AuthOperationsWorker(RunAuthMaintenanceUseCase maintenance,
			RekeyAuthPiiUseCase rekey, RunWithdrawalRetryUseCase withdrawal) {
		this(maintenance, rekey, withdrawal, new AuthOperationsInitialSweepReadiness(),
				System::nanoTime);
	}

	@Autowired
	public AuthOperationsWorker(RunAuthMaintenanceUseCase maintenance,
			RekeyAuthPiiUseCase rekey, RunWithdrawalRetryUseCase withdrawal,
			AuthOperationsInitialSweepReadiness readiness) {
		this(maintenance, rekey, withdrawal, readiness, System::nanoTime);
	}

	AuthOperationsWorker(RunAuthMaintenanceUseCase maintenance,
			RekeyAuthPiiUseCase rekey, RunWithdrawalRetryUseCase withdrawal,
			AuthOperationsInitialSweepReadiness readiness, LongSupplier monotonicNanos) {
		this.maintenance = maintenance;
		this.rekey = rekey;
		this.withdrawal = withdrawal;
		this.readiness = readiness;
		this.monotonicNanos = monotonicNanos;
	}

	@Scheduled(fixedRateString = "PT30S", scheduler = SCHEDULER)
	public void maintain() {
		this.readiness.markIncomplete(
				AuthOperationsInitialSweepReadiness.Component.MAINTENANCE);
		long deadline = this.monotonicNanos.getAsLong()
				+ MAINTENANCE_TIME_LIMIT.toNanos();
		while (true) {
			var result = this.maintenance.run(BATCH_LIMIT);
			if (!possiblySaturated(result)) {
				this.readiness.markComplete(
						AuthOperationsInitialSweepReadiness.Component.MAINTENANCE);
				return;
			}
			if (this.monotonicNanos.getAsLong() >= deadline) {
				return;
			}
		}
	}

	private static boolean possiblySaturated(
			RunAuthMaintenanceUseCase.MaintenanceResult result) {
		return result.expiredSessions() >= BATCH_LIMIT
				|| result.unconfirmedNativeSessions() >= BATCH_LIMIT
				|| result.reversibleSecrets() >= BATCH_LIMIT
				|| result.unlinkFences() >= BATCH_LIMIT
				|| result.receiptMetadata() >= BATCH_LIMIT
				|| result.temporaryMetadata() >= BATCH_LIMIT
				|| result.terminalSessions() >= BATCH_LIMIT;
	}

	@Scheduled(fixedDelayString = "PT30S", scheduler = SCHEDULER)
	public void rekeyIdentities() {
		for (int index = 0; index < BATCH_LIMIT && this.rekey.rekeyOneIdentity(); index++) {
			// The next row is rediscovered from its persisted key ID on every iteration.
		}
		this.readiness.markComplete(AuthOperationsInitialSweepReadiness.Component.IDENTITY_REKEY);
	}

	@Scheduled(fixedDelayString = "PT30S", scheduler = SCHEDULER)
	public void rekeyProfiles() {
		for (int index = 0; index < BATCH_LIMIT && this.rekey.rekeyOneProfile(); index++) {
			// Profile locks make interruption and concurrent update safe to resume.
		}
		this.readiness.markComplete(AuthOperationsInitialSweepReadiness.Component.PROFILE_REKEY);
	}

	@Scheduled(fixedDelayString = "PT30S", scheduler = SCHEDULER)
	public void retryWithdrawals() {
		long deadline = this.monotonicNanos.getAsLong() + WITHDRAWAL_TIME_LIMIT.toNanos();
		for (int index = 0; index < WITHDRAWAL_LIMIT; index++) {
			long remaining = deadline - this.monotonicNanos.getAsLong();
			if (remaining <= 0
					|| !this.withdrawal.runOne(Duration.ofNanos(remaining))) {
				break;
			}
			// Each provider call owns one DB claim and one same-token outcome.
		}
		this.readiness.markComplete(AuthOperationsInitialSweepReadiness.Component.WITHDRAWAL);
	}
}
