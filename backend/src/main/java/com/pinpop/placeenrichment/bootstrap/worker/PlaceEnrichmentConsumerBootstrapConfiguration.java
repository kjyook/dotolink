package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.Map;
import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.beans.factory.ObjectProvider;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;

import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.SubmissionAccessFailure;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentAggregateFactory;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerService;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentRuntimeReadiness;
import com.pinpop.placeenrichment.bootstrap.outbox.RabbitStreamQueueFeatureFlagProbe;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryComposer;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryPolicy;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentPublisher;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopologyReadiness;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcResearchSubmissionAdapter;
import com.pinpop.placeenrichment.infrastructure.tavily.JdkTavilyHttpTransport;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyEndpoint;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyHttpTransport;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyStructuredResearchAdapter;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerHealthIndicator;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerHoldRecovery;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerPrerequisites;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerReadiness;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerStartupGate;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentProviderReadiness;
import com.pinpop.placeenrichment.worker.consumer.RabbitPlaceEnrichmentListener;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.pinpop.placeenrichment.infrastructure.observability.QueuedMapFirstDiagnosticAdapter;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeenrichment.worker.messaging.StrictPlaceEnrichmentMessagePropertiesConverter;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/** Worker-only default-off consumer, provider and common W1-W4 composition. */
@WorkerRuntime
@ConditionalOnProperty(
		name = "pinpop.place-enrichment.consumer-enabled", havingValue = "true")
@Import({PlaceEnrichmentConsumerBootstrapConfiguration.ConsumerOnlyInfrastructure.class,
        PlaceEnrichmentConsumerBootstrapConfiguration.RabbitDelivery.class})
public class PlaceEnrichmentConsumerBootstrapConfiguration {

    @WorkerRuntime
    @ConditionalOnProperty(name = "pinpop.place-enrichment.consumer-enabled", havingValue = "true")
    @ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
    @EnableRabbit
    static class RabbitDelivery { }

	@Bean
    @ConditionalOnMissingBean(ProviderUsageObserver.class)
    ProviderUsageObserver placeenrichmentProviderUsageObserver(ObjectProvider<ProviderTelemetry> telemetry) {
        ProviderTelemetry target=telemetry.getIfAvailable();
        if(target==null) return ProviderUsageObserver.noop();
        return ProviderUsageObserver.safe(new ProviderUsageObserver() {
            @Override public void activate(String operation,String model) { target.activate("tavily",operation,model); }
            @Override public Call open(String operation,String model) {
                ProviderTelemetry.Call call=target.open("tavily",operation,model);
                return new Call() {
                    @Override public void dispatched() { call.dispatched(); }
                    @Override public void result(String outcome) { call.result(outcome); }
                    @Override public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd) {
                        call.usage(units,complete,state,usd);
                    }
                };
            }
        });
    }


	private static final Logger DIAGNOSTICS = LoggerFactory.getLogger(
			"com.pinpop.placeenrichment.tavily.diagnostic");

	@Bean
    @ConditionalOnProperty(name="pinpop.place-enrichment.tavily.enabled",havingValue="true")
	TavilyEndpoint placeEnrichmentTavilyEndpoint(Environment environment) {
		URI origin = URI.create(environment.getProperty(
				"pinpop.place-enrichment.tavily.base-uri", "https://api.tavily.com"));
		String credential = URI.create("https://api.tavily.com").equals(origin)
				? environment.getProperty("TAVILY_API_KEY") : null;
		return new TavilyEndpoint(origin, credential);
	}

	@Bean(destroyMethod = "close")
    @ConditionalOnProperty(name="pinpop.place-enrichment.tavily.enabled",havingValue="true")
	TavilyHttpTransport placeEnrichmentTavilyTransport(
			ProviderUsageObserver observer, Environment environment) {
        var safe = ProviderUsageObserver.safe(observer);
        for (String operation : java.util.Set.of("research_create", "research_poll", "research_run", "extract")) safe.activate(operation, "none");
        if (environment.getProperty("pinpop.place-enrichment.map-first-worker-enabled", Boolean.class, false)) safe.activate("search", "none");
		return new com.pinpop.placeenrichment.infrastructure.tavily.ObservedTavilyHttpTransport(
				new JdkTavilyHttpTransport(JdkTavilyHttpTransport.productionClient()), safe);
	}

	@Bean
	TavilyTelemetry placeEnrichmentTavilyTelemetry(
			ObjectProvider<MeterRegistry> registries, Environment environment) {
		MeterRegistry registry = registries.getIfAvailable();
		boolean localDiagnostics = environment.acceptsProfiles(Profiles.of("local-compose"));
		TavilyTelemetry events = event -> {
			if (localDiagnostics ){
				// Event accepts only closed enums, a fixed policy revision and numeric counts.
				// Never log the request, result, exception or source/provider text here.
				DIAGNOSTICS.info("tavily_stage {}", event);
			}
			if (registry == null) {
				return;
			}
			Tags tags = Tags.of(
					"provider", "tavily",
					"operation", event.operation().name(),
					"stage", event.stage().name(),
					"outcome", event.outcome().name(),
					"reason", event.reason().name(),
					"diagnostic", event.diagnostic().name(),
					"normalizationPolicy", event.normalizationPolicy());
			registry.counter("pinpop.place.enrichment.provider.calls", tags)
					.increment(event.callCount());
			registry.counter("pinpop.place.enrichment.provider.local.rejections", tags)
					.increment(event.localRejectionCount());
			registry.counter("pinpop.place.enrichment.provider.bounded.truncations", tags)
					.increment(event.boundedInputTruncationCount());
			registry.counter("pinpop.place.enrichment.provider.results", tags)
					.increment(event.resultCount());
			registry.counter("pinpop.place.enrichment.provider.failed.results", tags)
					.increment(event.failedResultCount());
			registry.counter("pinpop.place.enrichment.provider.matching.sources", tags)
					.increment(event.matchingSourceCount());
			registry.counter("pinpop.place.enrichment.provider.valid.text.channels", tags)
					.increment(event.validTextChannelCount());
			registry.counter("pinpop.place.enrichment.provider.candidates", tags)
					.increment(event.candidateCount());
			registry.counter("pinpop.place.enrichment.provider.accepted.candidates", tags)
					.increment(event.acceptedCandidateCount());
			registry.counter("pinpop.place.enrichment.provider.rejected.candidates", tags)
					.increment(event.rejectedCandidateCount());
			registry.counter("pinpop.place.enrichment.provider.deduplicated.candidates", tags)
					.increment(event.deduplicatedCandidateCount());
			registry.counter("pinpop.place.enrichment.provider.conflict.removed.candidates", tags)
					.increment(event.conflictRemovedCandidateCount());
			registry.counter("pinpop.place.enrichment.provider.cap.dropped.candidates", tags)
					.increment(event.capDroppedCandidateCount());
			registry.timer("pinpop.place.enrichment.provider.duration", tags)
					.record(Duration.ofMillis(event.durationMillis()));
		};
		return new TavilyTelemetry() {
			@Override public void record(Event event) { events.record(event); }
			@Override public void researchCredits(double credits) {
				if (!Double.isFinite(credits) || credits < 0) return;
				if (localDiagnostics )DIAGNOSTICS.info("tavily_research reported_credits={}", credits);
				if (registry != null) registry.counter("pinpop.place.enrichment.research.reported.credits")
						.increment(credits);
			}
		};
	}

	@Bean
	ResearchSubmissionPort placeEnrichmentResearchSubmissions(JdbcClient jdbc,
			JdbcTransactionManager transactionManager) {
		JdbcResearchSubmissionAdapter adapter = new JdbcResearchSubmissionAdapter(jdbc);
		TransactionTemplate transactions = new TransactionTemplate(transactionManager);
		transactions.setTimeout(2);
		return new ResearchSubmissionPort() {
			@Override public Reservation reserve(ExecutionContext execution, byte[] digest) {
				return researchTransaction(() -> java.util.Objects.requireNonNull(
						transactions.execute(ignored -> adapter.reserve(execution, digest))));
			}
			@Override public boolean accepted(ExecutionContext execution, String requestId) {
				return researchTransaction(() -> Boolean.TRUE.equals(
						transactions.execute(ignored -> adapter.accepted(execution, requestId))));
			}
			@Override public boolean reservePoll(ExecutionContext execution, String requestId) {
				return researchTransaction(() -> Boolean.TRUE.equals(
						transactions.execute(ignored -> adapter.reservePoll(execution, requestId))));
			}
		};
	}

	private static <T> T researchTransaction(java.util.function.Supplier<T> operation) {
		try {
			return operation.get();
		}
		catch (DataAccessException | TransactionException failure) {
			throw new SubmissionAccessFailure();
		}
	}

	@Bean
    @ConditionalOnProperty(name="pinpop.place-enrichment.tavily.enabled",havingValue="true")
	PlaceResearchPort placeEnrichmentResearchPort(
			TavilyEndpoint endpoint,
			TavilyHttpTransport transport,
			TavilyTelemetry telemetry,
			ResearchSubmissionPort submissions) {
		return new TavilyStructuredResearchAdapter(endpoint, transport, telemetry, submissions);
	}

	@Bean
	PlaceEnrichmentProviderReadiness placeEnrichmentProviderReadiness(
			ObjectProvider<TavilyEndpoint> endpoint,
			ObjectProvider<PlaceResearchPort> research) {
		return () -> endpoint.getIfAvailable() != null && research.getIfAvailable() != null;
	}

	@Bean
	PlaceEnrichmentConsumerTransactions placeEnrichmentConsumerTransactions(
			PlaceEnrichmentJobPersistencePort jobs,
			PlaceEnrichmentResultPersistencePort results,
			JdbcTransactionManager transactionManager) {
		return new JdbcPlaceEnrichmentConsumerTransactions(
				jobs, results, new TransactionTemplate(transactionManager));
	}

	@Bean
	PlaceEnrichmentSummaryComposer placeEnrichmentSummaryComposer() {
		return new PlaceEnrichmentSummaryPolicy();
	}

	@Bean
	PlaceEnrichmentAggregateFactory placeEnrichmentAggregateFactory(
			PlaceEnrichmentSummaryComposer summaries) {
		return new PlaceEnrichmentAggregateFactory(summaries, UUID::randomUUID);
	}

	@Bean
	ObservePlaceEnrichmentConsumerUseCase consumerPlaceEnrichmentObservation(
			ObjectProvider<MeterRegistry> registries) {
		MeterRegistry registry = registries.getIfAvailable();
		if (registry == null) {
			return ObservePlaceEnrichmentConsumerUseCase.noop();
		}
		return event -> {
			Tags tags = Tags.of(
					"provider", "none",
					"operation", "NONE",
					"stage", event.stage().name(),
					"outcome", event.outcome().name(),
					"reason", event.reason().name());
			registry.counter("pinpop.place.enrichment.events", tags)
					.increment(event.count());
			registry.timer("pinpop.place.enrichment.duration", tags)
					.record(event.duration());
		};
	}

    @Bean
    MapFirstWorkerPort composeMapFirstPlaceEnrichmentWorker(Environment environment,
            PlaceEnrichmentJobPersistencePort jobs,JdbcTransactionManager manager,ObjectProvider<TavilyEndpoint> endpoint,
            ObjectProvider<TavilyHttpTransport> transport,ObjectProvider<RunStructuredPromptUseCase> model,
            ObjectProvider<CheckModelInferenceReadinessUseCase> readiness,ObjectProvider<ProviderConcurrencyCoordinator> concurrency,
            ObjectProvider<com.pinpop.placeimage.application.port.in.PlaceImageReadiness> images) {
        return mapFirstPlaceEnrichmentWorker(environment,jobs,manager,endpoint.getIfAvailable(),transport.getIfAvailable(),model,readiness,concurrency,images);
    }
	MapFirstWorkerPort mapFirstPlaceEnrichmentWorker(Environment environment,
			PlaceEnrichmentJobPersistencePort jobs, JdbcTransactionManager transactionManager,
			TavilyEndpoint endpoint, TavilyHttpTransport transport,
			ObjectProvider<RunStructuredPromptUseCase> model,
			ObjectProvider<CheckModelInferenceReadinessUseCase> readiness,
			ObjectProvider<ProviderConcurrencyCoordinator> concurrency,
            ObjectProvider<com.pinpop.placeimage.application.port.in.PlaceImageReadiness> imageReadiness) {
		TransactionTemplate transactions = new TransactionTemplate(transactionManager);
		transactions.setTimeout(2);
		return new MapFirstWorkerAdapter(environment.getProperty("pinpop.place-enrichment.map-first-worker-enabled", Boolean.class, false),
				jobs, transactions, endpoint, transport, model.getIfAvailable(), readiness.getIfAvailable(), concurrency.getIfAvailable(),
                () -> { var images=imageReadiness.getIfAvailable(); return images!=null && images.isReady(); });
	}

	@Bean
    @org.springframework.context.annotation.Primary
	ConsumePlaceEnrichmentJobUseCase consumePlaceEnrichmentJobUseCase(
			PlaceEnrichmentConsumerTransactions transactions,
			ObjectProvider<PlaceResearchPort> research,
			PlaceEnrichmentMessagePublisherPort publisher,
			PlaceEnrichmentAggregateFactory aggregates,
			ObservePlaceEnrichmentConsumerUseCase observation, MapFirstWorkerPort mapFirst,
            ObjectProvider<com.pinpop.placeimage.application.port.in.PlaceImageCollectionUseCase> images,
            ObjectProvider<com.pinpop.placeenrichment.application.service.consumer.ConsumeNeutralEnrichmentService> neutral,
            ObjectProvider<com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService> shared,
            ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries,
            org.springframework.core.env.Environment environment) {
        PlaceResearchPort legacy=research.getIfAvailable(()->request->{throw new IllegalStateException("legacy enrichment provider unavailable");});
        var consumer=new PlaceEnrichmentConsumerService(
				transactions, legacy, publisher, aggregates, observation, UUID::randomUUID, mapFirst, images.getIfAvailable());
        var profiled=new com.pinpop.placeenrichment.application.service.consumer.ProfiledPlaceEnrichmentConsumer(
            consumer,neutral::getIfAvailable,shared::getIfAvailable);
        var registry=registries.getIfAvailable();
        if(registry==null)return profiled;
        return new PlaceEnrichmentDeliveryObservation(profiled,registry,PlaceEnrichmentConsumerCapacity.deliveries(environment));
	}

    @Bean
    PlaceEnrichmentConsumerPrerequisites profiledPlaceEnrichmentConsumerPrerequisites(
            PlaceEnrichmentRuntimeReadiness runtime,PlaceEnrichmentMessagingReadinessPort messaging,
            PlaceEnrichmentMessagePublisherPort publisher,PlaceEnrichmentProviderReadiness provider,
            @Qualifier("placeEnrichmentDeclarables") Declarables topology,
            ObjectProvider<com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness> catalogs,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort> settings,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort> execution,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration> sharedSettings,
            ObjectProvider<com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore> sharedStores,
            ObjectProvider<com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService> sharedConsumers) {
        var legacy=placeEnrichmentConsumerPrerequisites(runtime,messaging,publisher,provider,topology);
        var neutral=placeEnrichmentConsumerPrerequisites(runtime,messaging,publisher,()->{
            var config=settings.getIfAvailable();var catalog=catalogs.getIfAvailable();var worker=execution.getIfAvailable();
            return config!=null&&config.workerEnabled()&&catalog!=null&&catalog.isReady()&&worker!=null&&worker.ready();
        },topology);
        var shared=placeEnrichmentConsumerPrerequisites(runtime,messaging,publisher,()->{
            var config=sharedSettings.getIfAvailable();var store=sharedStores.getIfAvailable();var worker=execution.getIfAvailable();
            return config!=null&&config.workerEnabled()&&store!=null&&store.ready()&&store.maintenanceHealthy()&&worker!=null&&worker.ready()&&sharedConsumers.getIfAvailable()!=null;
        },topology);
        return new PlaceEnrichmentConsumerPrerequisites(){
            // A shared single-consumer queue must still be able to drain existing v1 deliveries.
            public Check check(){return legacy.check();}
            public Check healthCheck(){
                var base=legacy.check();if(!base.ready())return base;
                var config=sharedSettings.getIfAvailable();
                return config!=null&&config.workerEnabled()?shared.check():base;
            }
            public Check check(String profile){return ConsumePlaceEnrichmentJobUseCase.SHARED.equals(profile)?shared.check():ConsumePlaceEnrichmentJobUseCase.NEUTRAL.equals(profile)?neutral.check():legacy.check();}
        };
    }
	PlaceEnrichmentConsumerPrerequisites placeEnrichmentConsumerPrerequisites(
			PlaceEnrichmentRuntimeReadiness runtime,
			PlaceEnrichmentMessagingReadinessPort messaging,
			PlaceEnrichmentMessagePublisherPort publisher,
			PlaceEnrichmentProviderReadiness provider,
			@Qualifier("placeEnrichmentDeclarables") Declarables topology) {
		// topology is expected-contract data only; this Work never provisions broker state.
		java.util.Objects.requireNonNull(topology, "topology");
		return () -> {
			if (!runtime.isReady()) {
				return PlaceEnrichmentConsumerPrerequisites.Check.down(
						HoldReason.DATABASE_NOT_READY);
			}
			PlaceEnrichmentMessagingReadinessPort.Readiness rabbit = messaging.check();
			if (!rabbit.ready()) {
				return PlaceEnrichmentConsumerPrerequisites.Check.down(switch (rabbit.reason() ){
					case RABBIT_NOT_READY ->
							HoldReason.RABBIT_NOT_READY;
					case TOPOLOGY_NOT_READY ->
							HoldReason.TOPOLOGY_NOT_READY;
					case NONE -> HoldReason.RABBIT_NOT_READY;
				});
			}
			if (publisher == null || !provider.ready()) {
				return PlaceEnrichmentConsumerPrerequisites.Check.down(
						HoldReason.PROVIDER_NOT_READY);
			}
			return PlaceEnrichmentConsumerPrerequisites.Check.up();
		};
	}

	@Bean
	PlaceEnrichmentConsumerReadiness placeEnrichmentConsumerReadiness() {
		return new PlaceEnrichmentConsumerReadiness();
	}

	@Bean
	PlaceEnrichmentConsumerHoldRecovery placeEnrichmentConsumerHoldRecovery(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness) {
		return new PlaceEnrichmentConsumerHoldRecovery(prerequisites, readiness);
	}

	@Bean(initMethod = "verify")
	PlaceEnrichmentConsumerStartupGate placeEnrichmentConsumerStartupGate(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness) {
		return new PlaceEnrichmentConsumerStartupGate(prerequisites, readiness);
	}

	@Bean("placeEnrichmentConsumerHealthIndicator")
	PlaceEnrichmentConsumerHealthIndicator placeEnrichmentConsumerHealthIndicator(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness) {
		return new PlaceEnrichmentConsumerHealthIndicator(prerequisites, readiness);
	}

	@Bean
	PlaceEnrichmentRequestDecoder placeEnrichmentRequestDecoder() {
		return new PlaceEnrichmentRequestDecoder();
	}

	@Bean
	ManualPlaceEnrichmentDelivery manualPlaceEnrichmentDelivery(WorkerDiagnosticObserver diagnostics) {
		return new ManualPlaceEnrichmentDelivery(diagnostics);
	}

	@Bean(destroyMethod = "close")
	QueuedMapFirstDiagnosticAdapter mapFirstDiagnosticSink(ObjectProvider<MeterRegistry> registries) {
		Logger logger = LoggerFactory.getLogger("com.pinpop.placeenrichment.mapfirst.diagnostic");
		MeterRegistry registry = registries.getIfAvailable();
		var metrics = new com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticMetrics(registry);
		return new QueuedMapFirstDiagnosticAdapter(payload -> logger.info("map_first {}", payload), metrics::dropped, metrics::emitted);
	}

	@Bean
	WorkerDiagnosticObserver workerDiagnosticObserver(@org.springframework.beans.factory.annotation.Qualifier("mapFirstDiagnosticSink") QueuedMapFirstDiagnosticAdapter diagnostics) {
		return WorkerDiagnosticObserver.safe(new MapFirstWorkerDiagnosticBridge(diagnostics));
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	RabbitPlaceEnrichmentListener rabbitPlaceEnrichmentListener(
			PlaceEnrichmentRequestDecoder decoder,
			ConsumePlaceEnrichmentJobUseCase consumer,
			ManualPlaceEnrichmentDelivery deliveries,
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness,
			PlaceEnrichmentConsumerHoldRecovery hold,
			ObservePlaceEnrichmentConsumerUseCase observation,
			WorkerDiagnosticObserver diagnostics, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext> traceContexts) {
		return new RabbitPlaceEnrichmentListener(
				decoder, consumer, deliveries, prerequisites, readiness, hold, observation, diagnostics, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext::none));
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean(RabbitPlaceEnrichmentListener.CONTAINER_FACTORY)
	SimpleRabbitListenerContainerFactory placeEnrichmentConsumerContainerFactory(
			@Qualifier("placeEnrichmentConsumerConnectionFactory") CachingConnectionFactory connections,
            org.springframework.core.env.Environment environment) {
		// Positive checkout timeout makes the cache size a hard channel limit.
		// Configure this consumer-owned connection before listener lifecycle startup.
        int capacity = PlaceEnrichmentConsumerCapacity.deliveries(environment);
		connections.setChannelCacheSize(capacity);
		SimpleRabbitListenerContainerFactory factory =
				new SimpleRabbitListenerContainerFactory();
		factory.setConnectionFactory(connections);
		factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
		factory.setConcurrentConsumers(capacity);
		factory.setMaxConcurrentConsumers(capacity);
		factory.setPrefetchCount(1);
		factory.setConsumerBatchEnabled(false);
		factory.setBatchListener(false);
		factory.setDeBatchingEnabled(false);
		factory.setDefaultRequeueRejected(false);
		factory.setMissingQueuesFatal(true);
		factory.setRecoveryInterval(5_000L);
		factory.setContainerCustomizer(container -> {
			// Relay provisions on its control connection; consumer-only mode requires existing topology.
			container.setAutoDeclare(false);
			container.setMessagePropertiesConverter(new StrictPlaceEnrichmentMessagePropertiesConverter());
		});
		return factory;
	}

	@WorkerRuntime
	@ConditionalOnProperty(
			name = "pinpop.place-enrichment.consumer-enabled", havingValue = "true")
	@ConditionalOnProperty(name = "pinpop.place-enrichment.relay-enabled",
			havingValue = "false", matchIfMissing = true)
	static class ConsumerOnlyInfrastructure {

		@Bean("placeEnrichmentDeclarables")
		Declarables placeEnrichmentDeclarables() {
			return RabbitPlaceEnrichmentTopology.declarables();
		}

		@Bean
		PlaceEnrichmentRuntimeReadiness workerPlaceEnrichmentRuntimeReadiness(
				JdbcClient jdbcClient,
				AuthRoutinePrivilegeReadiness routinePrivileges, Environment environment) {
			var readiness = PlaceEnrichmentRuntimeReadiness.requiringResearchCheckpoint(
					jdbcClient, routinePrivileges);
			if (environment.getProperty("pinpop.place-enrichment.map-first-worker-enabled", Boolean.class, false)
					&& !readiness.mapFirstReady()) throw new IllegalStateException("map-first Worker schema is not ready");
			return readiness;
		}

		@Bean
		JdbcPlaceEnrichmentPersistenceAdapter consumerPlaceEnrichmentPersistence(
				JdbcClient jdbcClient) {
			return new JdbcPlaceEnrichmentPersistenceAdapter(jdbcClient);
		}

		@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
		@Bean(destroyMethod = "close")
		RabbitPlaceEnrichmentPublisher placeEnrichmentMessagePublisher(
				@Qualifier("placeEnrichmentPublisherConnectionFactory") ConnectionFactory connections, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext> traceContexts) {
			return new RabbitPlaceEnrichmentPublisher(connections, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext::none));
		}

		@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
		@Bean
		PlaceEnrichmentMessagingReadinessPort placeEnrichmentMessagingReadiness(
				@Qualifier("placeEnrichmentDeclarables") Declarables topology,
				@Qualifier("placeEnrichmentControlConnectionFactory") ConnectionFactory connections) {
			return new RabbitPlaceEnrichmentTopologyReadiness(topology, connections,
					new RabbitStreamQueueFeatureFlagProbe(connections));
		}
	}
}
