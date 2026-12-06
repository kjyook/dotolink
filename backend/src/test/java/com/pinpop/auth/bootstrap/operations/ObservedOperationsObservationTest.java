package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalOutcome;
import com.pinpop.auth.application.service.account.AccountWithdrawalService.ScheduledAttemptResult;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class ObservedOperationsObservationTest {

	@Test
	void cleanupSeparatesDependencyFailureFromInvariantFailure() {
		List<AuthObservation> recorded = new ArrayList<>();
		AuthOperationsState state = state();
		ObservedAuthMaintenance dependency = new ObservedAuthMaintenance(limit -> {
			throw new DataAccessResourceFailureException("database unavailable");
		}, state, recorded::add);

		assertThatThrownBy(() -> dependency.run(100))
				.isInstanceOf(DataAccessResourceFailureException.class);
		assertTuple(recorded.removeFirst(), Stage.CLEANUP,
				Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);

		RekeyAuthPiiUseCase invariant = new RekeyAuthPiiUseCase() {
			@Override
			public boolean rekeyOneIdentity() {
				throw new IllegalStateException("retained row invariant");
			}

			@Override
			public boolean rekeyOneProfile() {
				return false;
			}
		};
		ObservedAuthPiiRekey rekey = new ObservedAuthPiiRekey(
				invariant, state, recorded::add);
		assertThatThrownBy(rekey::rekeyOneIdentity).isInstanceOf(IllegalStateException.class);
		assertTuple(recorded.removeFirst(), Stage.CLEANUP,
				Outcome.TERMINAL_FAILURE, Reason.UNEXPECTED);
	}

	@Test
	void withdrawalDatabaseFailureUsesWorkerDependencyTuple() {
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedWithdrawalRetry withdrawal = new ObservedWithdrawalRetry(remaining -> {
			throw new DataAccessResourceFailureException("database unavailable");
		}, state(), recorded::add);

		assertThatThrownBy(() -> withdrawal.runOne(java.time.Duration.ofSeconds(5)))
				.isInstanceOf(DataAccessResourceFailureException.class);
		assertTuple(recorded.getFirst(), Stage.UNLINK_WORKER,
				Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);
	}

	@Test
	void withdrawalUsesOnlyTheCommittedFinalDispositionForItsBusinessTuple() {
		assertWithdrawalTuple(new ScheduledAttemptResult(true,
				KakaoUnlinkPort.Result.COMPLETED, WithdrawalOutcome.PROCESSED),
				Outcome.SUCCESS, Reason.NONE);
		assertWithdrawalTuple(new ScheduledAttemptResult(true,
				KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE, WithdrawalOutcome.RETRY),
				Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE);
		assertWithdrawalTuple(new ScheduledAttemptResult(true,
				KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED, WithdrawalOutcome.RETRY),
				Outcome.RETRYABLE_FAILURE, Reason.UNEXPECTED);
		assertWithdrawalTuple(new ScheduledAttemptResult(true,
				KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE, WithdrawalOutcome.TERMINAL),
				Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);
		assertWithdrawalTuple(new ScheduledAttemptResult(true,
				KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED, WithdrawalOutcome.TERMINAL),
				Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);
	}

	@Test
	void withdrawalClaimRaceContinuesWithoutPublishingAProviderOutcome() {
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedWithdrawalRetry withdrawal = new ObservedWithdrawalRetry(
				remaining -> new ScheduledAttemptResult(true, null, null),
				state(), recorded::add);

		assertThat(withdrawal.runOne(java.time.Duration.ofSeconds(5))).isTrue();
		assertThat(recorded).isEmpty();
	}

	private static AuthOperationsState state() {
		return new AuthOperationsState(() -> AuthOperationsSnapshot.EMPTY, Clock.systemUTC());
	}

	private static void assertWithdrawalTuple(ScheduledAttemptResult result,
			Outcome outcome, Reason reason) {
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedWithdrawalRetry withdrawal = new ObservedWithdrawalRetry(
				remaining -> result, state(), recorded::add);

		assertThat(withdrawal.runOne(java.time.Duration.ofSeconds(5))).isTrue();
		assertThat(recorded).singleElement()
				.satisfies(observation -> assertTuple(observation, Stage.UNLINK_WORKER,
						outcome, reason));
	}

	private static void assertTuple(AuthObservation observation, Stage stage,
			Outcome outcome, Reason reason) {
		assertThat(observation).extracting(AuthObservation::channel, AuthObservation::stage,
				AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(Channel.WORKER, stage, outcome, reason);
	}
}
