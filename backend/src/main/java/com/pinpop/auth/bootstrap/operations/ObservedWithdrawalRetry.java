package com.pinpop.auth.bootstrap.operations;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.auth.application.port.in.account.RunWithdrawalRetryUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalOutcome;
import com.pinpop.auth.application.service.account.AccountWithdrawalService.ScheduledAttemptResult;

/** Makes replica-local overlap explicit while the DB claim remains global authority. */
public final class ObservedWithdrawalRetry implements RunWithdrawalRetryUseCase {

	private final ScheduledAttempt delegate;

	private final AuthOperationsState state;

	private final AuthObservationEmitter observations;

	private final AtomicBoolean inFlight = new AtomicBoolean();

	public ObservedWithdrawalRetry(ScheduledAttempt delegate,
			AuthOperationsState state, AuthObservationPort observations) {
		this.delegate = delegate;
		this.state = state;
		this.observations = new AuthObservationEmitter(observations);
	}

	@Override
	public boolean runOne(Duration remainingBudget) {
		if (!this.inFlight.compareAndSet(false, true)) {
			this.state.coalesced();
			return false;
		}
		long started = System.nanoTime();
		this.state.withdrawalStarted();
		try {
			ScheduledAttemptResult result = this.delegate.run(remainingBudget);
			this.state.withdrawalCompleted(result.continueScanning());
			emitDisposition(result, started);
			return result.continueScanning();
		}
		catch (RuntimeException failure) {
			this.state.withdrawalFailed();
			this.observations.emitOperationFailure(Stage.UNLINK_WORKER, failure, started);
			throw failure;
		}
		finally {
			this.inFlight.set(false);
		}
	}

	private void emitDisposition(ScheduledAttemptResult result, long started) {
		if (!result.hasDisposition()) {
			return;
		}
		if (result.disposition() == WithdrawalOutcome.TERMINAL) {
			this.observations.emit(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED, result.provider().wireValue(), started);
			return;
		}
		this.observations.emit(Channel.WORKER, Stage.UNLINK_WORKER,
				result.providerResult() == KakaoUnlinkPort.Result.COMPLETED
						? Outcome.SUCCESS : Outcome.RETRYABLE_FAILURE,
				switch (result.providerResult()) {
					case COMPLETED -> Reason.NONE;
					case PROVIDER_UNAVAILABLE -> Reason.PROVIDER_UNAVAILABLE;
					case PROVIDER_UNEXPECTED -> Reason.UNEXPECTED;
				}, result.provider().wireValue(), started);
	}

	@FunctionalInterface
	public interface ScheduledAttempt {

		ScheduledAttemptResult run(Duration remainingBudget);
	}
}
