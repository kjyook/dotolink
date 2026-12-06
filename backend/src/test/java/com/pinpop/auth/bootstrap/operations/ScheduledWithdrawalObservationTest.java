package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.FailureReason;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalCandidate;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalClaim;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalOutcome;
import com.pinpop.auth.application.service.account.AccountWithdrawalService;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;

import org.junit.jupiter.api.Test;

class ScheduledWithdrawalObservationTest {

	private static final Instant NOW = Instant.parse("2026-08-23T00:00:00Z");

	private static final SubjectLookup LOOKUP =
			new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]);

	private static final EncryptedValue ENCRYPTED =
			new EncryptedValue("pii", new byte[12], new byte[16]);

	@Test
	void committedDispositionProducesExactlyOneScheduledBusinessObservation() {
		assertScenario(NOW.minus(Duration.ofDays(14)),
				KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE, false,
				WithdrawalOutcome.RETRY, FailureReason.PROVIDER_UNAVAILABLE,
				Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE);
		assertScenario(NOW.minus(Duration.ofDays(30)),
				KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE, false,
				WithdrawalOutcome.TERMINAL, FailureReason.PROVIDER_UNAVAILABLE,
				Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);
		assertScenario(NOW.minus(Duration.ofDays(30)),
				KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED, true,
				WithdrawalOutcome.TERMINAL, FailureReason.PROVIDER_UNEXPECTED,
				Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);
		assertScenario(NOW.minus(Duration.ofDays(1)),
				KakaoUnlinkPort.Result.COMPLETED, false,
				WithdrawalOutcome.PROCESSED, null,
				Outcome.SUCCESS, Reason.NONE);
	}

    @Test void appleTerminalDispositionKeepsProviderWithoutEmittingSuccess() {
        List<AuthObservation> recorded=new ArrayList<>();
        var result=new AccountWithdrawalService.ScheduledAttemptResult(true,KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED,
                WithdrawalOutcome.TERMINAL,com.pinpop.auth.domain.login.OAuthProvider.APPLE);
        var observed=new ObservedWithdrawalRetry(ignored -> result,
                new AuthOperationsState(() -> AuthOperationsSnapshot.EMPTY,Clock.systemUTC()),recorded::add);
        assertThat(observed.runOne(Duration.ofSeconds(30))).isTrue();
        assertThat(recorded).singleElement().satisfies(value -> {
            assertThat(value.provider()).isEqualTo("apple");assertThat(value.outcome()).isEqualTo(Outcome.TERMINAL_FAILURE);
            assertThat(value.reason()).isEqualTo(Reason.RETRY_EXHAUSTED);
        });
    }

	private static void assertScenario(Instant withdrawalStartedAt,
			KakaoUnlinkPort.Result providerResult, boolean decryptFailure,
			WithdrawalOutcome disposition, FailureReason failureReason,
			Outcome expectedOutcome, Reason expectedReason) {
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		AuthUnlinkPersistencePort unlink = mock(AuthUnlinkPersistencePort.class);
		AuthCryptoPort crypto = mock(AuthCryptoPort.class);
		KakaoUnlinkPort provider = mock(KakaoUnlinkPort.class);
		UUID id = UUID.randomUUID();
		WithdrawalCandidate candidate = new WithdrawalCandidate(id, LOOKUP);
		WithdrawalClaim claim = new WithdrawalClaim(id, LOOKUP, ENCRYPTED,
				UUID.randomUUID(), withdrawalStartedAt, 5, NOW.minusSeconds(1));
		when(unlink.findDueWithdrawalCandidate()).thenReturn(Optional.of(candidate));
		when(unlink.claimWithdrawal(eq(candidate), any())).thenReturn(Optional.of(claim));
		when(persistence.databaseNow()).thenReturn(NOW);
		if (decryptFailure) {
			when(crypto.decrypt(any(), any(), eq(ENCRYPTED)))
					.thenThrow(new IllegalArgumentException("corrupt withdrawal tombstone"));
		}
		else {
			when(crypto.decrypt(any(), any(), eq(ENCRYPTED)))
					.thenReturn("42".getBytes(StandardCharsets.US_ASCII));
			when(provider.unlink(eq(new CanonicalKakaoSubject("42")), any(Duration.class)))
					.thenReturn(providerResult);
		}
		when(unlink.completeWithdrawal(claim, disposition, failureReason, NOW))
				.thenReturn(true);
		AccountWithdrawalService service = new AccountWithdrawalService(directTransactions(),
				persistence, unlink, crypto, provider, remaining -> { });
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedWithdrawalRetry observed = new ObservedWithdrawalRetry(
				service::runScheduledOne,
				new AuthOperationsState(() -> AuthOperationsSnapshot.EMPTY, Clock.systemUTC()),
				recorded::add);

		assertThat(observed.runOne(Duration.ofSeconds(30))).isTrue();
		assertThat(recorded).singleElement().satisfies(observation -> assertThat(observation)
				.extracting(AuthObservation::channel, AuthObservation::stage,
						AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(Channel.WORKER, Stage.UNLINK_WORKER,
						expectedOutcome, expectedReason));
		verify(unlink).completeWithdrawal(claim, disposition, failureReason, NOW);
		if (decryptFailure) {
			verify(provider, never()).unlink(any(), any(Duration.class));
		}
	}

	private static AuthTransactionPort directTransactions() {
		return new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				return action.get();
			}

			@Override
			public void required(Runnable action) {
				action.run();
			}
		};
	}
}
