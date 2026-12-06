package com.pinpop.auth.bootstrap.account;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicIntegerArray;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.account.UnlinkTransactionBudgetPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.service.account.AccountWithdrawalService;
import com.pinpop.auth.application.service.account.UnlinkEventService;
import com.pinpop.auth.application.service.maintenance.AuthMaintenanceService;
import com.pinpop.auth.application.service.maintenance.AuthPiiRekeyService;
import com.pinpop.auth.infrastructure.kakao.account.JdkKakaoUnlinkAdapter;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.JdbcUnlinkTransactionBudgetAdapter;
import com.pinpop.auth.worker.account.AuthOperationsWorker;
import com.pinpop.auth.worker.account.AuthOperationsInitialSweepReadiness;
import com.pinpop.auth.worker.account.RabbitUnlinkListener;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.SchedulingAwareRunnable;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Worker-only unlink listener, withdrawal retry, cleanup and DB-derived PII rekey. */
@WorkerRuntime
@EnableScheduling
@Conditional(AuthOperationsEnabledCondition.class)
@Import({ AuthWorkerAccountBootstrapConfiguration.RabbitDelivery.class, AuthOperationsWorker.class,
		AuthRabbitTopologyConfiguration.class, AuthWorkerRabbitConnectionConfiguration.class })
public class AuthWorkerAccountBootstrapConfiguration {

    @WorkerRuntime
    @Conditional(AuthOperationsEnabledCondition.class)
    @ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
    @EnableRabbit
    @Import(RabbitUnlinkListener.class)
    static class RabbitDelivery { }

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	AuthRabbitSettings workerAuthRabbitSettings(Environment environment) {
		return AuthRabbitSettings.from(environment);
	}

	@Bean
	KakaoAdminCredential workerKakaoAdminCredential(Environment environment) {
		return new KakaoAdminCredential(
				environment.getRequiredProperty("PINPOP_KAKAO_LOGIN_ADMIN_KEY"));
	}

	@Bean
	KakaoUnlinkPort workerKakaoUnlinkPort(KakaoAdminCredential credential) {
		return new JdkKakaoUnlinkAdapter(HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(3))
				.followRedirects(HttpClient.Redirect.NEVER).build(), credential.headerValue());
	}

	@Bean
	RabbitUnlinkEventCodec workerRabbitUnlinkEventCodec() {
		return new RabbitUnlinkEventCodec();
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean(destroyMethod = "close")
	RabbitUnlinkPublisher workerPublishUnlinkEventPort(
			@Qualifier("authRabbitPublisherConnectionFactory") ConnectionFactory connectionFactory,
			RabbitUnlinkEventCodec codec) {
		return new RabbitUnlinkPublisher(connectionFactory, codec);
	}

	@Bean
	AccountWithdrawalService workerAccountWithdrawalService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, KakaoUnlinkPort provider,
			UnlinkTransactionBudgetPort budget,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort> apple) {
        return new AccountWithdrawalService(transactions, persistence, unlink, crypto, provider,
                apple.getIfAvailable(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort::unavailable), budget);
	}

	@Bean
	UnlinkTransactionBudgetPort workerUnlinkTransactionBudgetPort(JdbcClient jdbcClient,
			DataSource dataSource) {
		return new JdbcUnlinkTransactionBudgetAdapter(jdbcClient, dataSource);
	}

	@Bean
	UnlinkEventService workerUnlinkEventService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, PublishUnlinkEventPort publisher,
			UnlinkTransactionBudgetPort budget) {
		return new UnlinkEventService(transactions, persistence, unlink, crypto, publisher,
				budget);
	}

	@Bean
	AuthUnlinkInvariantReadiness authUnlinkInvariantReadiness(
			AuthUnlinkPersistencePort persistence) {
		return new AuthUnlinkInvariantReadiness(persistence);
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	AuthUnlinkTopologyReadiness authUnlinkTopologyReadiness(
			@Qualifier("authUnlinkDeclarables") Declarables topology,
			RabbitListenerEndpointRegistry listeners,
			@Qualifier("authRabbitControlConnectionFactory") ConnectionFactory connections,
			AuthUnlinkInvariantReadiness invariants) {
		return new AuthUnlinkTopologyReadiness(topology, listeners, connections, invariants);
	}

	@Bean
	AuthOperationsInitialSweepReadiness authOperationsInitialSweepReadiness() {
		return new AuthOperationsInitialSweepReadiness();
	}

	@Bean(name = AuthOperationsWorker.SCHEDULER)
	ThreadPoolTaskScheduler authOperationsTaskScheduler() {
		ThreadPoolTaskScheduler scheduler = new AuthOperationsTaskScheduler();
		scheduler.setPoolSize(4);
		scheduler.setThreadNamePrefix("pinpop-auth-operations-");
		scheduler.setRemoveOnCancelPolicy(true);
		scheduler.setWaitForTasksToCompleteOnShutdown(false);
		return scheduler;
	}

	/** Tracks only the four auth lanes; Spring still owns scheduling and cancellation. */
	public static final class AuthOperationsTaskScheduler extends ThreadPoolTaskScheduler {

		public static final List<String> REQUIRED_TASK_DESCRIPTIONS = List.of(
				AuthOperationsWorker.class.getName() + ".maintain",
				AuthOperationsWorker.class.getName() + ".rekeyIdentities",
				AuthOperationsWorker.class.getName() + ".rekeyProfiles",
				AuthOperationsWorker.class.getName() + ".retryWithdrawals");

		private final AtomicIntegerArray executions =
				new AtomicIntegerArray(REQUIRED_TASK_DESCRIPTIONS.size());

		public boolean isExecuting(String description) {
			int slot = REQUIRED_TASK_DESCRIPTIONS.indexOf(description);
			return slot >= 0 && this.executions.get(slot) > 0;
		}

		@Override
		public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Duration period) {
			return super.scheduleAtFixedRate(trackExecution(task), period);
		}

		@Override
		public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Instant startTime,
				Duration period) {
			return super.scheduleAtFixedRate(trackExecution(task), startTime, period);
		}

		@Override
		public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
			return super.scheduleWithFixedDelay(trackExecution(task), delay);
		}

		@Override
		public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant startTime,
				Duration delay) {
			return super.scheduleWithFixedDelay(trackExecution(task), startTime, delay);
		}

		Runnable trackExecution(Runnable task) {
			int slot = REQUIRED_TASK_DESCRIPTIONS.indexOf(task.toString());
			if (slot < 0) {
				return task;
			}
			return new SchedulingAwareRunnable() {
				@Override
				public void run() {
					// Health reads the same atomic slot; Spring's outcome field is not volatile.
					executions.incrementAndGet(slot);
					try {
						task.run();
					}
					finally {
						executions.decrementAndGet(slot);
					}
				}

				@Override
				public String getQualifier() {
					return task instanceof SchedulingAwareRunnable aware ? aware.getQualifier() : null;
				}

				@Override
				public boolean isLongLived() {
					return task instanceof SchedulingAwareRunnable aware && aware.isLongLived();
				}

				@Override
				public String toString() {
					return task.toString();
				}
			};
		}
	}

	@Bean
	RunAuthMaintenanceUseCase runAuthMaintenanceUseCase(AuthTransactionPort transactions,
			AuthMaintenancePort maintenance, AuthPersistencePort persistence) {
		return new AuthMaintenanceService(transactions, maintenance, persistence);
	}

	@Bean
	RekeyAuthPiiUseCase rekeyAuthPiiUseCase(AuthTransactionPort transactions,
			AuthMaintenancePort maintenance, AuthCryptoPort crypto) {
		return new AuthPiiRekeyService(transactions, maintenance, crypto);
	}
}
