package com.pinpop.placeenrichment.bootstrap.outbox;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledExecutorService;

import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentOutboxRelayService;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentOutboxTransactions;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentPublisher;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopologyReadiness;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentOutboxWorker;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayPrerequisites;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness.Reason;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Worker-only, default-off exact topology and durable outbox relay composition. */
@WorkerRuntime
@ConditionalOnProperty(
		name = "pinpop.place-enrichment.relay-enabled", havingValue = "true")
public class PlaceEnrichmentRelayBootstrapConfiguration {

	@Bean("placeEnrichmentDeclarables")
	Declarables placeEnrichmentDeclarables() {
		return RabbitPlaceEnrichmentTopology.declarables();
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	RabbitAdmin placeEnrichmentRabbitAdmin(
			@Qualifier("placeEnrichmentControlConnectionFactory") ConnectionFactory connections) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		admin.setAutoStartup(false);
		return admin;
	}

	@Bean
	PlaceEnrichmentRuntimeReadiness workerPlaceEnrichmentRuntimeReadiness(
			JdbcClient jdbcClient,
			AuthRoutinePrivilegeReadiness routinePrivileges,
			Environment environment) {
		if (PlaceEnrichmentFeatureFlags.from(environment).consumer()) {
			return PlaceEnrichmentRuntimeReadiness.requiringResearchCheckpoint(
					jdbcClient, routinePrivileges);
		}
		return new PlaceEnrichmentRuntimeReadiness(jdbcClient, routinePrivileges);
	}

	@Bean
	JdbcPlaceEnrichmentPersistenceAdapter relayPlaceEnrichmentPersistence(
			JdbcClient jdbcClient) {
		return new JdbcPlaceEnrichmentPersistenceAdapter(jdbcClient);
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean(destroyMethod = "close")
	RabbitPlaceEnrichmentPublisher placeEnrichmentMessagePublisher(
			@Qualifier("placeEnrichmentPublisherConnectionFactory") ConnectionFactory connections) {
		return new RabbitPlaceEnrichmentPublisher(connections);
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	PlaceEnrichmentMessagingReadinessPort placeEnrichmentMessagingReadiness(
			@Qualifier("placeEnrichmentDeclarables") Declarables topology,
			@Qualifier("placeEnrichmentControlConnectionFactory") ConnectionFactory connections) {
		return new RabbitPlaceEnrichmentTopologyReadiness(topology, connections,
				new RabbitStreamQueueFeatureFlagProbe(connections));
	}

	@Bean
	PlaceEnrichmentOutboxTransactions placeEnrichmentOutboxTransactions(
			PlaceEnrichmentOutboxPersistencePort persistence,
			JdbcTransactionManager transactionManager) {
		return new JdbcPlaceEnrichmentOutboxTransactions(
				persistence, new TransactionTemplate(transactionManager));
	}

	@Bean
    RunPlaceEnrichmentOutboxRelayUseCase runPlaceEnrichmentOutboxRelayUseCase(
            PlaceEnrichmentOutboxTransactions transactions,PlaceEnrichmentMessagePublisherPort publisher,
            ObjectProvider<MeterRegistry> registries,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentOutboxPort> neutralOutbox,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions> neutralTransactions,
            ObjectProvider<com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness> neutralCatalog,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort> neutralSettings,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration> sharedSettings,
            ObjectProvider<com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore> sharedStore) {
        MeterRegistry registry=registries.getIfAvailable();
        PlaceEnrichmentObservation observation=registry==null?PlaceEnrichmentObservation.noop():new MicrometerPlaceEnrichmentObservation(registry);
        var legacy=new PlaceEnrichmentOutboxRelayService(transactions,publisher,observation);
        return ()->{
            var first=legacy.runOnce();var settings=neutralSettings.getIfAvailable();var catalog=neutralCatalog.getIfAvailable();
            var outbox=neutralOutbox.getIfAvailable();var tx=neutralTransactions.getIfAvailable();
            var second=settings!=null&&settings.workerEnabled()&&catalog!=null&&catalog.isReady()&&outbox!=null&&tx!=null
                ?new com.pinpop.placeenrichment.application.service.outbox.NeutralEnrichmentOutboxRelayService(outbox,tx,publisher).runOnce()
                :new RunPlaceEnrichmentOutboxRelayUseCase.RelayResult(0,0,0,0);
            var shared=sharedStore.getIfAvailable();var sharedConfig=sharedSettings.getIfAvailable();
            var third=shared!=null&&sharedConfig!=null&&sharedConfig.workerEnabled()&&shared.ready()&&tx!=null
                ?new com.pinpop.placeenrichment.application.service.outbox.SharedEnrichmentOutboxRelayService(shared,tx,publisher).runOnce()
                :new RunPlaceEnrichmentOutboxRelayUseCase.RelayResult(0,0,0,0);
            return new RunPlaceEnrichmentOutboxRelayUseCase.RelayResult(first.claimed()+second.claimed()+third.claimed(),first.published()+second.published()+third.published(),
                first.skipped()+second.skipped()+third.skipped(),first.unconfirmed()+second.unconfirmed()+third.unconfirmed());
        };
    }

	@Bean
	PlaceEnrichmentRelayReadiness placeEnrichmentRelayReadiness() {
		return new PlaceEnrichmentRelayReadiness();
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	PlaceEnrichmentRelayPrerequisites placeEnrichmentRelayPrerequisites(
			PlaceEnrichmentRuntimeReadiness runtime,
			PlaceEnrichmentMessagingReadinessPort messaging,
			@Qualifier("placeEnrichmentRabbitAdmin") RabbitAdmin rabbitAdmin,
			@Qualifier("placeEnrichmentDeclarables") Declarables topology) {
		topology.getDeclarablesByType(DirectExchange.class)
				.forEach(rabbitAdmin::declareExchange);
		topology.getDeclarablesByType(Queue.class).forEach(rabbitAdmin::declareQueue);
		topology.getDeclarablesByType(Binding.class).forEach(rabbitAdmin::declareBinding);
		return () -> {
			if (!runtime.isReady()) {
				return PlaceEnrichmentRelayPrerequisites.Check.down(
						Reason.DATABASE_NOT_READY);
			}
			var rabbit = messaging.check();
			if (!rabbit.ready()) {
				return PlaceEnrichmentRelayPrerequisites.Check.down(switch (rabbit.reason()) {
					case RABBIT_NOT_READY -> Reason.RABBIT_NOT_READY;
					case TOPOLOGY_NOT_READY -> Reason.TOPOLOGY_NOT_READY;
					case NONE -> Reason.UNEXPECTED_INTERNAL;
				});
			}
			return PlaceEnrichmentRelayPrerequisites.Check.up();
		};
	}

	@Bean(destroyMethod = "shutdown")
	ScheduledExecutorService placeEnrichmentRelayScheduler() {
		var scheduler = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform()
				.name("pinpop-place-enrichment-relay-").daemon(false).factory());
		scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
		scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
		scheduler.setRemoveOnCancelPolicy(true);
		return scheduler;
	}

	@Bean(initMethod = "start", destroyMethod = "close")
	PlaceEnrichmentOutboxWorker placeEnrichmentOutboxWorker(
			RunPlaceEnrichmentOutboxRelayUseCase relay,
			PlaceEnrichmentRelayPrerequisites prerequisites,
			PlaceEnrichmentRelayReadiness readiness,
			ScheduledExecutorService scheduler) {
		return new PlaceEnrichmentOutboxWorker(
				relay, prerequisites, readiness, scheduler);
	}

	@Bean("placeEnrichmentRelayHealthIndicator")
	PlaceEnrichmentRelayHealthIndicator placeEnrichmentRelayHealthIndicator(
			PlaceEnrichmentRelayReadiness readiness) {
		return new PlaceEnrichmentRelayHealthIndicator(readiness);
	}
}
