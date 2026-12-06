package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.infrastructure.observability.AuthObservationMetricsAdapter;
import com.pinpop.auth.infrastructure.observability.AuthSessionChannelResolver;
import com.pinpop.auth.infrastructure.observability.ObservedApiKakaoUnlinkPort;
import com.pinpop.auth.infrastructure.observability.WithdrawalObservationContext;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Adds day-0 withdrawal and unlink-ingress observation without changing API contracts. */
@ApiRuntime
@Conditional(AuthObservabilityEnabledCondition.class)
public class AuthApiOperationsBootstrapConfiguration {

	@Bean
	@ConditionalOnMissingBean(AuthObservationPort.class)
	AuthObservationPort authObservationPort(MeterRegistry registry) {
		return new AuthObservationMetricsAdapter(registry);
	}

	@Bean
	@ConditionalOnBean(name = "accountWithdrawalUseCase")
	WithdrawalObservationContext withdrawalObservationContext() {
		return new WithdrawalObservationContext();
	}

	@Bean
	@ConditionalOnBean(name = "accountWithdrawalUseCase")
	AuthSessionChannelResolver authSessionChannelResolver(JdbcClient jdbc) {
		return new AuthSessionChannelResolver(jdbc);
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "kakaoUnlinkPort")
	KakaoUnlinkPort observedApiKakaoUnlinkPort(
			@Qualifier("kakaoUnlinkPort") KakaoUnlinkPort delegate,
			WithdrawalObservationContext context, AuthObservationPort observations) {
		return new ObservedApiKakaoUnlinkPort(delegate, context, observations);
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "accountWithdrawalUseCase")
	AccountWithdrawalUseCase observedAccountWithdrawalUseCase(
			@Qualifier("accountWithdrawalUseCase") AccountWithdrawalUseCase delegate,
			AuthSessionChannelResolver channels, WithdrawalObservationContext context,
			AuthObservationPort observations) {
		return new ObservedAccountWithdrawal(delegate, channels, context, observations);
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "unlinkEventService")
	AcceptUnlinkWebhookUseCase observedAcceptUnlinkWebhookUseCase(
			@Qualifier("unlinkEventService") AcceptUnlinkWebhookUseCase delegate,
			AuthObservationPort observations) {
		return new ObservedUnlinkIngress(delegate, observations);
	}
}
