package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.infrastructure.observability.AuthSessionChannelResolver;
import com.pinpop.auth.infrastructure.observability.ObservedApiKakaoUnlinkPort;
import com.pinpop.auth.infrastructure.observability.WithdrawalObservationContext;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ObservedApiOperationsTest {

	private static final CanonicalKakaoSubject SUBJECT =
			new CanonicalKakaoSubject("876543210987654321");

	@Test
	void dualDatabaseAndRabbitFailureIsTheExactCriticalDependencyTuple() {
		List<AuthObservation> recorded = new ArrayList<>();
		AcceptUnlinkWebhookUseCase delegate = (subject, referrer, started) ->
				new AcceptUnlinkWebhookUseCase.Receipt(false);

		var receipt = new ObservedUnlinkIngress(delegate, recorded::add)
				.accept(SUBJECT, UnlinkReferrer.OTHER, System.nanoTime());

		assertThat(receipt.durable()).isFalse();
		assertTuple(recorded.getFirst(), Channel.PROVIDER, Stage.UNLINK_WEBHOOK,
				Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);
	}

	@Test
	void dayZeroProviderResultUsesOnlyTheBoundSessionChannel() {
		List<AuthObservation> recorded = new ArrayList<>();
		WithdrawalObservationContext context = new WithdrawalObservationContext();
		KakaoUnlinkPort delegate = (subject, timeout) ->
				KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED;
		ObservedApiKakaoUnlinkPort observed = new ObservedApiKakaoUnlinkPort(
				delegate, context, recorded::add);

		try (var ignored = context.open(Channel.NATIVE)) {
			assertThat(observed.unlink(SUBJECT, Duration.ofSeconds(1)))
					.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED);
		}

		assertTuple(recorded.getFirst(), Channel.NATIVE, Stage.WITHDRAWAL,
				Outcome.RETRYABLE_FAILURE, Reason.UNEXPECTED);
		assertThat(recorded.getFirst().toString())
				.doesNotContain(SUBJECT.value(), "subject");
	}

	@Test
	void channelEnrichmentFailureNeverBlocksWithdrawalAuthority() {
		JdbcClient unavailable = JdbcClient.create(new DriverManagerDataSource(
				"jdbc:postgresql://127.0.0.1:1/unavailable", "none", "none"));

		assertThat(new AuthSessionChannelResolver(unavailable).resolve(UUID.randomUUID()))
				.isEmpty();
	}

	private static void assertTuple(AuthObservation observation, Channel channel, Stage stage,
			Outcome outcome, Reason reason) {
		assertThat(observation).extracting(AuthObservation::channel, AuthObservation::stage,
				AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(channel, stage, outcome, reason);
	}
}
