package com.pinpop.auth.bootstrap.operations;

import java.time.Clock;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.in.account.RunWithdrawalRetryUseCase;
import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.service.account.AccountWithdrawalService;
import com.pinpop.auth.application.service.account.UnlinkEventService;
import com.pinpop.auth.bootstrap.account.AuthUnlinkTopologyReadiness;
import com.pinpop.auth.worker.account.AuthOperationsInitialSweepReadiness;
import com.pinpop.auth.worker.account.AuthOperationsWorker;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.observability.AuthObservationMetricsAdapter;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshotReader;
import com.pinpop.auth.infrastructure.observability.JdbcAuthOperationsSnapshotReader;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.amqp.rabbit.config.ContainerCustomizer;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** Composes PP-133 around the existing PP-126/130 application ports. */
@WorkerRuntime
@Conditional(AuthWorkerOperationsEnabledCondition.class)
@ConditionalOnBean(JdbcClient.class)
public class AuthWorkerOperationsBootstrapConfiguration {

	@Bean
	@Conditional(AuthObservabilityEnabledCondition.class)
	@ConditionalOnBean(MeterRegistry.class)
	@ConditionalOnMissingBean(AuthObservationPort.class)
	AuthObservationPort authObservationPort(MeterRegistry registry) {
		return new AuthObservationMetricsAdapter(registry);
	}

	@Bean
	AuthOperationsSnapshotReader authOperationsSnapshotReader(JdbcClient jdbc,
			Environment environment, com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader appleTokens) {
		return new JdbcAuthOperationsSnapshotReader(jdbc, AuthKeyringIds.pii(environment).active(), appleTokens);
	}

	@Bean
	AuthOperationsState authOperationsState(AuthOperationsSnapshotReader snapshots) {
		return new AuthOperationsState(snapshots, Clock.systemUTC());
	}

	@Bean
	@Conditional(AuthObservabilityEnabledCondition.class)
	@ConditionalOnBean(AuthObservationPort.class)
	AuthOperationsMetricsBinder authOperationsMetricsBinder(AuthOperationsState state,
			AuthOperationsRuntimeReadiness runtime) {
		return new AuthOperationsMetricsBinder(state, runtime);
	}

	@Bean
	AuthOperationsRuntimeReadiness authOperationsRuntimeReadiness(AuthOperationsState state,
			ObjectProvider<AuthOperationsInitialSweepReadiness> initialSweep,
			ObjectProvider<AuthOperationsWorker> worker,
			@Qualifier(AuthOperationsWorker.SCHEDULER)
			ObjectProvider<ThreadPoolTaskScheduler> scheduler,
			ObjectProvider<ScheduledTaskHolder> taskHolders) {
		return new AuthOperationsRuntimeReadiness(state, initialSweep.getIfAvailable(),
				worker.getIfAvailable(), scheduler.getIfAvailable(),
				taskHolders.orderedStream().toList());
	}

	@Bean(name = "authOperations")
	AuthOperationsHealthIndicator authOperationsHealthIndicator(AuthOperationsState state,
			AuthOperationsRuntimeReadiness runtime,
			ObjectProvider<AuthUnlinkTopologyReadiness> unlink) {
		return new AuthOperationsHealthIndicator(state, runtime, unlink.getIfAvailable());
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "runAuthMaintenanceUseCase")
	RunAuthMaintenanceUseCase observedRunAuthMaintenanceUseCase(
			@Qualifier("runAuthMaintenanceUseCase") RunAuthMaintenanceUseCase delegate,
			AuthOperationsState state, ObjectProvider<AuthObservationPort> observations) {
		return new ObservedAuthMaintenance(delegate, state, observation(observations));
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "rekeyAuthPiiUseCase")
	RekeyAuthPiiUseCase observedRekeyAuthPiiUseCase(
			@Qualifier("rekeyAuthPiiUseCase") RekeyAuthPiiUseCase delegate,
			AuthOperationsState state, ObjectProvider<AuthObservationPort> observations) {
		return new ObservedAuthPiiRekey(delegate, state, observation(observations));
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "workerAccountWithdrawalService")
	RunWithdrawalRetryUseCase observedRunWithdrawalRetryUseCase(
			@Qualifier("workerAccountWithdrawalService") AccountWithdrawalService delegate,
			AuthOperationsState state, ObjectProvider<AuthObservationPort> observations) {
		return new ObservedWithdrawalRetry(delegate::runScheduledOne, state,
				observation(observations));
	}

	@Bean
	@Primary
	@ConditionalOnBean(name = "workerUnlinkEventService")
	ProcessUnlinkEventUseCase observedProcessUnlinkEventUseCase(
			@Qualifier("workerUnlinkEventService") UnlinkEventService delegate,
			ObjectProvider<AuthObservationPort> observations) {
		return new ObservedUnlinkEventProcessor(delegate, observation(observations));
	}

	@Bean
	@Conditional(AuthObservabilityEnabledCondition.class)
	@ConditionalOnBean(RabbitUnlinkEventCodec.class)
	UnlinkEnvelopeObservationPostProcessor unlinkEnvelopeObservationPostProcessor(
			RabbitUnlinkEventCodec codec, AuthObservationPort observations) {
		return new UnlinkEnvelopeObservationPostProcessor(codec, observations);
	}

	@Bean
	@Conditional(AuthObservabilityEnabledCondition.class)
	@ConditionalOnBean(UnlinkEnvelopeObservationPostProcessor.class)
	ContainerCustomizer<SimpleMessageListenerContainer> authUnlinkObservationCustomizer(
			UnlinkEnvelopeObservationPostProcessor processor) {
		return container -> container.addAfterReceivePostProcessors(processor);
	}

	private static AuthObservationPort observation(
			ObjectProvider<AuthObservationPort> observations) {
		return observations.getIfAvailable(() -> ignored -> { });
	}
}
