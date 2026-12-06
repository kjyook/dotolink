package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.in.account.RunWithdrawalRetryUseCase;
import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase.MaintenanceResult;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.service.account.AccountWithdrawalService;
import com.pinpop.auth.application.service.account.UnlinkEventService;
import com.pinpop.auth.bootstrap.account.AuthUnlinkTopologyReadiness;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;
import com.pinpop.auth.infrastructure.observability.ObservedApiKakaoUnlinkPort;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

class AuthOperationsBootstrapTest {

	@Test
	void observationIsDefaultOffAndExactLowercaseFlagged() {
		ApplicationContextRunner runner = new ApplicationContextRunner()
				.withUserConfiguration(AuthApiOperationsBootstrapConfiguration.class)
				.withPropertyValues("spring.profiles.active=api")
				.withBean(MeterRegistry.class, SimpleMeterRegistry::new);

		runner.withPropertyValues("pinpop.auth.enabled=true")
				.run(context -> assertThat(context).doesNotHaveBean(AuthObservationPort.class));
		runner.withPropertyValues("pinpop.auth.enabled=true",
				"pinpop.auth.observability-enabled=true")
				.run(context -> assertThat(context).hasSingleBean(AuthObservationPort.class));
		runner.withPropertyValues("pinpop.auth.enabled=true",
				"pinpop.auth.observability-enabled=TRUE")
				.run(context -> assertThat(context.getStartupFailure())
						.isInstanceOf(IllegalArgumentException.class)
						.hasMessage("pinpop.auth.observability-enabled must be exact lowercase true or false"));
	}

	@Test
	void retiringPiiInventoryKeepsOnlyNonActiveKeyIds() {
		MockEnvironment environment = new MockEnvironment();
		environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of(
				"pinpop.auth.pii-keys", "pii-new=secret-new,pii-old=secret-old",
				"pinpop.auth.pii-active-kid", "pii-new")));

		assertThat(AuthKeyringIds.pii(environment).active()).isEqualTo("pii-new");
		assertThat(AuthKeyringIds.pii(environment).retiring()).containsExactly("pii-old");
		assertThat(AuthKeyringIds.pii(environment).toString())
				.doesNotContain("secret-new", "secret-old");
	}

	@Test
	void healthRequiresBothCompleteOperationsAndAttachedUnlinkTopology() {
		AuthOperationsState state = new AuthOperationsState(
				() -> AuthOperationsSnapshot.EMPTY,
				Clock.fixed(Instant.parse("2026-08-20T00:00:00Z"), ZoneOffset.UTC));
		state.maintenanceCompleted(new MaintenanceResult(0, 0, 0, 0, 0, 0, 0), 100);
		state.identityRekeyCompleted(false);
		state.profileRekeyCompleted(false);
		state.withdrawalCompleted(false);
		AuthUnlinkTopologyReadiness unlink = mock(AuthUnlinkTopologyReadiness.class);
		when(unlink.status()).thenReturn(AuthUnlinkTopologyReadiness.Status.NOT_READY,
				AuthUnlinkTopologyReadiness.Status.READY);
		AuthOperationsRuntimeReadiness runtime = mock(AuthOperationsRuntimeReadiness.class);
		when(runtime.status()).thenReturn(AuthOperationsRuntimeReadiness.Status.READY);
		when(runtime.triggerStatus()).thenReturn(AuthOperationsRuntimeReadiness.Status.READY);
		when(runtime.executorStatus()).thenReturn(AuthOperationsRuntimeReadiness.Status.READY);
		when(runtime.initialSweepStatus()).thenReturn(AuthOperationsRuntimeReadiness.Status.READY);
		when(runtime.operationsStatus()).thenReturn(AuthOperationsRuntimeReadiness.Status.READY);
		AuthOperationsHealthIndicator health =
				new AuthOperationsHealthIndicator(state, runtime, unlink);

		assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.health().getStatus()).isEqualTo(Status.UP);
		assertThat(health.health().getDetails().keySet()).doesNotContain(
				"subject", "credential", "userId", "sessionId", "keyId");
	}

	@Test
	void workerCompositionDecoratesExistingAuthorityWithoutReplacingItsPorts() {
		new ApplicationContextRunner()
				.withUserConfiguration(AuthWorkerOperationsBootstrapConfiguration.class)
				.withBean(com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader.class,
						() -> mock(com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader.class))
				.withPropertyValues("spring.profiles.active=worker",
						"pinpop.auth.enabled=true", "pinpop.auth.operations-enabled=true",
						"pinpop.auth.pii-keys=pii-active=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
						"pinpop.auth.pii-active-kid=pii-active")
				.withBean(org.springframework.jdbc.core.simple.JdbcClient.class,
						() -> mock(org.springframework.jdbc.core.simple.JdbcClient.class))
				.withBean(AuthUnlinkTopologyReadiness.class,
						() -> mock(AuthUnlinkTopologyReadiness.class))
				.withBean("runAuthMaintenanceUseCase", RunAuthMaintenanceUseCase.class,
						() -> limit -> new MaintenanceResult(0, 0, 0, 0, 0, 0, 0))
				.withBean("rekeyAuthPiiUseCase", RekeyAuthPiiUseCase.class,
						() -> mock(RekeyAuthPiiUseCase.class))
				.withBean("workerAccountWithdrawalService", AccountWithdrawalService.class,
						() -> mock(AccountWithdrawalService.class))
				.withBean("workerKakaoUnlinkPort", KakaoUnlinkPort.class,
						() -> mock(KakaoUnlinkPort.class))
				.withBean("workerUnlinkEventService", UnlinkEventService.class,
						() -> mock(UnlinkEventService.class))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(RunAuthMaintenanceUseCase.class))
							.isInstanceOf(ObservedAuthMaintenance.class);
					assertThat(context.getBean(RekeyAuthPiiUseCase.class))
							.isInstanceOf(ObservedAuthPiiRekey.class);
						assertThat(context.getBean(RunWithdrawalRetryUseCase.class))
								.isInstanceOf(ObservedWithdrawalRetry.class);
						assertThat(context.getBean(KakaoUnlinkPort.class))
								.isSameAs(context.getBean("workerKakaoUnlinkPort"));
					assertThat(context.getBean(ProcessUnlinkEventUseCase.class))
							.isInstanceOf(ObservedUnlinkEventProcessor.class);
				});
	}

	@Test
	void apiCompositionDecoratesExistingWithdrawalAndIngressAuthority() {
		new ApplicationContextRunner()
				.withUserConfiguration(AuthApiOperationsBootstrapConfiguration.class)
				.withPropertyValues("spring.profiles.active=api",
						"pinpop.auth.enabled=true",
						"pinpop.auth.observability-enabled=true")
				.withBean(AuthObservationPort.class, () -> ignored -> { })
				.withBean(org.springframework.jdbc.core.simple.JdbcClient.class,
						() -> mock(org.springframework.jdbc.core.simple.JdbcClient.class))
				.withBean("accountWithdrawalUseCase", AccountWithdrawalUseCase.class,
						() -> (principal, confirmed) -> AccountWithdrawalUseCase.Result.DELETED)
				.withBean("kakaoUnlinkPort", KakaoUnlinkPort.class,
						() -> mock(KakaoUnlinkPort.class))
				.withBean("unlinkEventService", UnlinkEventService.class,
						() -> mock(UnlinkEventService.class))
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(AccountWithdrawalUseCase.class))
							.isInstanceOf(ObservedAccountWithdrawal.class);
					assertThat(context.getBean(KakaoUnlinkPort.class))
							.isInstanceOf(ObservedApiKakaoUnlinkPort.class);
					assertThat(context.getBean(AcceptUnlinkWebhookUseCase.class))
							.isInstanceOf(ObservedUnlinkIngress.class);
				});
	}
}
