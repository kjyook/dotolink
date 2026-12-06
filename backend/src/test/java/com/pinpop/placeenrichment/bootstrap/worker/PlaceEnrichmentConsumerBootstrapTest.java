package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentRuntimeReadiness;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyEndpoint;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerPrerequisites;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerReadiness;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerHealthIndicator;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerStartupGate;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentProviderReadiness;
import com.pinpop.placeenrichment.worker.consumer.RabbitPlaceEnrichmentListener;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class PlaceEnrichmentConsumerBootstrapTest {

	private final PlaceEnrichmentConsumerBootstrapConfiguration configuration =
			new PlaceEnrichmentConsumerBootstrapConfiguration();

    @Test
    void productionTransportUsesTheBridgeAndInitializesOnlyEnabledOperations() {
        for (boolean mapFirst : new boolean[]{false, true}) {
            try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                new ApplicationContextRunner().withUserConfiguration(ObservationFixture.class)
                    .withBean(com.pinpop.opsobservability.application.port.in.ProviderTelemetry.class, () -> metrics.telemetry)
                    .run(context -> {
                        var bridge = context.getBean(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class);
                        var env = new MockEnvironment().withProperty("pinpop.place-enrichment.map-first-worker-enabled", Boolean.toString(mapFirst));
                        try (var transport = this.configuration.placeEnrichmentTavilyTransport(bridge, env)) {
                            assertThat(transport).isInstanceOf(com.pinpop.placeenrichment.infrastructure.tavily.ObservedTavilyHttpTransport.class);
                            assertThat(metrics.registry.find("pinpop.provider.dispatches").tag("operation", "extract").counter()).isNotNull();
                            assertThat(metrics.registry.find("pinpop.provider.dispatches").tag("operation", "search").counter() != null).isEqualTo(mapFirst);
                            assertThat(this.configuration.placeEnrichmentResearchPort(
                                new TavilyEndpoint(java.net.URI.create("http://127.0.0.1:32123"), null), transport,
                                com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.noop(),
                                org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.class)))
                                .isInstanceOf(com.pinpop.placeenrichment.infrastructure.tavily.TavilyStructuredResearchAdapter.class);
                            bridge.open("search", "none").dispatched();
                            assertThat(metrics.count("pinpop.provider.dispatches", "operation", "search")).isEqualTo(1);
                        }
                    });
            }
        }
    }

    @Test
    void productionResearchAndMapFirstFactoriesShareObservedTransportWithoutDatabaseOrModelCalls() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = switch (exchange.getRequestURI().getPath()) {
                case "/extract" -> "{\"results\":[],\"failed_results\":[],\"usage\":{\"credits\":2}}";
                case "/search" -> "{\"results\":[],\"usage\":{\"credits\":1}}";
                case "/research" -> "{\"request_id\":\"research-1\",\"status\":\"pending\"}";
                default -> throw new AssertionError("unexpected provider path");
            };
            byte[] encoded = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/research") ? 201 : 200, encoded.length);
            exchange.getResponseBody().write(encoded); exchange.close();
        });
        server.start();
        try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            new ApplicationContextRunner().withUserConfiguration(ObservationFixture.class)
                .withBean(com.pinpop.opsobservability.application.port.in.ProviderTelemetry.class, () -> metrics.telemetry)
                .run(context -> {
                    var env = new MockEnvironment().withProperty("pinpop.place-enrichment.map-first-worker-enabled", "true");
                    var bridge = context.getBean(com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.class);
                    var endpoint = new TavilyEndpoint(java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort()), null);
                    try (var transport = this.configuration.placeEnrichmentTavilyTransport(bridge, env)) {
                        java.time.Instant now = java.time.Instant.parse("2026-10-10T10:00:00Z");
                        var submissions = mock(com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.class);
                        when(submissions.reserve(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                            .thenReturn(new com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.Reservation(true, null, now, now.plusSeconds(900)));
                        when(submissions.accepted(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
                        var research = this.configuration.placeEnrichmentResearchPort(endpoint, transport,
                            com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.noop(), submissions);
                        research.research(new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Request(
                            "123", "합성카페 성수점", "서울 성동구", null, "카페", now),
                            new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext(java.util.UUID.randomUUID(), 1, java.util.UUID.randomUUID()), 4000);
                        var tx = mock(org.springframework.jdbc.support.JdbcTransactionManager.class);
                        when(tx.getTransaction(org.mockito.ArgumentMatchers.any())).thenAnswer(ignored -> new org.springframework.transaction.support.SimpleTransactionStatus());
                        var jobs = mock(com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.class);
                        when(jobs.hasMapFirstLease(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
                        var ordinal = new java.util.concurrent.atomic.AtomicInteger();
                        when(jobs.reserveMapFirstCall(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                            .thenAnswer(ignored -> new com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.CallReservation(
                                com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED, ordinal.getAndIncrement()));
                        when(jobs.completeMapFirstCall(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
                        var coordinator = new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(
                            com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { });
                        var model = mock(com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase.class);
                        com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase ready = () -> new com.pinpop.modelinference.application.port.in.ModelInferenceReadiness.Ready(
                            new com.pinpop.modelinference.application.port.in.ModelInferenceSession() { });
                        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
                        factory.registerSingleton("model", model); factory.registerSingleton("ready", ready); factory.registerSingleton("coordinator", coordinator);
                        var worker = this.configuration.mapFirstPlaceEnrichmentWorker(env, jobs, tx, endpoint, transport,
                            factory.getBeanProvider(com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase.class),
                            factory.getBeanProvider(com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase.class),
                            factory.getBeanProvider(com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator.class),
                            factory.getBeanProvider(com.pinpop.placeimage.application.port.in.PlaceImageReadiness.class));
                        var job = new com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job(
                            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), "123", com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus.PROCESSING,
                            now, now, 1, 1, java.util.UUID.randomUUID(), now.plusSeconds(240), null, null, 2, 0);
                        var lease = mock(com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease.class);
                        when(lease.job()).thenReturn(job);
                        var place = new com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation(
                            job.id(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), "123", "합성카페 성수점", "서울 성동구", null, "카페", "https://place.map.kakao.com/123");
                        worker.execute(lease, place, now, java.time.Duration.ofSeconds(180));
                        coordinator.close();
                        org.mockito.Mockito.verifyNoInteractions(model);
                        assertThat(metrics.count("pinpop.provider.dispatches", "operation", "extract")).isEqualTo(2);
                        assertThat(metrics.count("pinpop.provider.dispatches", "operation", "search")).isOne();
                        assertThat(metrics.count("pinpop.provider.dispatches", "operation", "research_create")).isOne();
                        assertThat(metrics.count("pinpop.provider.dispatches", "operation", "research_poll")).isZero();
                        assertThat(metrics.count("pinpop.provider.estimated.cost.usd", "operation", "extract")).isCloseTo(0.032, org.assertj.core.data.Offset.offset(1e-12));
                        assertThat(metrics.count("pinpop.provider.estimated.cost.usd", "operation", "search")).isCloseTo(0.008, org.assertj.core.data.Offset.offset(1e-12));
                    }
                });
        } finally { server.stop(0); }
    }

	@Test
	void productionEndpointFailsClosedWithoutKeyWhileLoopbackNeverReceivesOne() {
		assertThatThrownBy(() -> this.configuration.placeEnrichmentTavilyEndpoint(
				new MockEnvironment()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("production Tavily credential must be present");
		TavilyEndpoint production = this.configuration.placeEnrichmentTavilyEndpoint(
				new MockEnvironment().withProperty("TAVILY_API_KEY", "test-secret"));
		assertThat(production.toString()).contains("production=true")
				.doesNotContain("test-secret");
		TavilyEndpoint loopback = this.configuration.placeEnrichmentTavilyEndpoint(
				new MockEnvironment().withProperty(
						"pinpop.place-enrichment.tavily.base-uri", "http://127.0.0.1:32123"));
		assertThat(loopback.toString()).contains("127.0.0.1:32123", "production=false");
	}

	@Test
	void defaultOffCreatesNoConsumerInfrastructureAndExplicitEnableNeedsEveryDependency() {
		new ApplicationContextRunner()
				.withPropertyValues("spring.profiles.active=worker")
				.withUserConfiguration(PlaceEnrichmentConsumerBootstrapConfiguration.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeansOfType(RabbitPlaceEnrichmentListener.class)).isEmpty();
				});
		new ApplicationContextRunner()
				.withPropertyValues(
						"spring.profiles.active=worker",
						"pinpop.place-enrichment.consumer-enabled=true",
						"pinpop.place-enrichment.tavily.enabled=true",
						"pinpop.place-enrichment.tavily.base-uri=http://127.0.0.1:32123")
				.withUserConfiguration(PlaceEnrichmentConsumerBootstrapConfiguration.class)
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void prerequisiteUnionFailsInDatabaseRabbitTopologyThenProviderOrder() {
		PlaceEnrichmentRuntimeReadiness runtime = mock(PlaceEnrichmentRuntimeReadiness.class);
		PlaceEnrichmentMessagingReadinessPort messaging = mock(
				PlaceEnrichmentMessagingReadinessPort.class);
		PlaceEnrichmentMessagePublisherPort publisher = (request, route) ->
				PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED;
		PlaceEnrichmentProviderReadiness provider = mock(PlaceEnrichmentProviderReadiness.class);
		PlaceEnrichmentConsumerPrerequisites prerequisites = this.configuration
				.placeEnrichmentConsumerPrerequisites(runtime, messaging, publisher, provider,
						RabbitPlaceEnrichmentTopology.declarables());
		when(runtime.isReady()).thenReturn(false);
		assertThat(prerequisites.check().reason()).isEqualTo(HoldReason.DATABASE_NOT_READY);
		when(runtime.isReady()).thenReturn(true);
		when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.down(
				PlaceEnrichmentMessagingReadinessPort.Reason.RABBIT_NOT_READY));
		assertThat(prerequisites.check().reason()).isEqualTo(HoldReason.RABBIT_NOT_READY);
		when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.down(
				PlaceEnrichmentMessagingReadinessPort.Reason.TOPOLOGY_NOT_READY));
		assertThat(prerequisites.check().reason()).isEqualTo(HoldReason.TOPOLOGY_NOT_READY);
		when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.up());
		when(provider.ready()).thenReturn(false);
		assertThat(prerequisites.check().reason()).isEqualTo(HoldReason.PROVIDER_NOT_READY);
		when(provider.ready()).thenReturn(true);
		assertThat(prerequisites.check()).isEqualTo(PlaceEnrichmentConsumerPrerequisites.Check.up());
	}

	@Test
	void startupAndLaterCyclesUseTheLiveDatabasePrerequisiteAndRecover() {
		PlaceEnrichmentRuntimeReadiness runtime = mock(PlaceEnrichmentRuntimeReadiness.class);
		PlaceEnrichmentMessagingReadinessPort messaging = mock(
				PlaceEnrichmentMessagingReadinessPort.class);
		PlaceEnrichmentProviderReadiness provider = mock(PlaceEnrichmentProviderReadiness.class);
		when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.up());
		when(provider.ready()).thenReturn(true);
		PlaceEnrichmentConsumerPrerequisites prerequisites = this.configuration
				.placeEnrichmentConsumerPrerequisites(
						runtime,
						messaging,
						(request, route) ->
								PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED,
						provider,
						RabbitPlaceEnrichmentTopology.declarables());
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerStartupGate gate =
				new PlaceEnrichmentConsumerStartupGate(prerequisites, readiness);

		when(runtime.isReady()).thenReturn(false);
		assertThatThrownBy(gate::verify).isInstanceOf(IllegalStateException.class);
		assertThat(readiness.state().reason()).isEqualTo(HoldReason.DATABASE_NOT_READY);

		when(runtime.isReady()).thenReturn(true);
		gate.verify();
		assertThat(readiness.state().status())
				.isEqualTo(PlaceEnrichmentConsumerReadiness.Status.READY);

		when(runtime.isReady()).thenReturn(false);
		assertThat(prerequisites.check().reason()).isEqualTo(HoldReason.DATABASE_NOT_READY);
		when(runtime.isReady()).thenReturn(true);
		assertThat(prerequisites.check()).isEqualTo(PlaceEnrichmentConsumerPrerequisites.Check.up());
	}

    @Test
    void sharedReadinessRequiresTheComposedConsumerAlongsideItsExecutionPort() {
        var runtime=mock(PlaceEnrichmentRuntimeReadiness.class);
        var messaging=mock(PlaceEnrichmentMessagingReadinessPort.class);
        var legacy=mock(PlaceEnrichmentProviderReadiness.class);
        var config=mock(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration.class);
        var store=mock(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.class);
        var execution=mock(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.class);
        when(runtime.isReady()).thenReturn(true);when(legacy.ready()).thenReturn(true);
        when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.up());
        when(config.workerEnabled()).thenReturn(true);when(store.ready()).thenReturn(true);
        when(store.maintenanceHealthy()).thenReturn(true);when(execution.ready()).thenReturn(true);
        var beans=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        beans.registerSingleton("settings",config);beans.registerSingleton("store",store);beans.registerSingleton("execution",execution);
        var prerequisites=this.configuration.profiledPlaceEnrichmentConsumerPrerequisites(runtime,messaging,
            (request,route)->PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED,legacy,RabbitPlaceEnrichmentTopology.declarables(),
            beans.getBeanProvider(com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService.class));
        assertThat(prerequisites.check(com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.SHARED).ready()).isFalse();
        assertThat(prerequisites.healthCheck().ready()).isFalse();
        beans.registerSingleton("sharedConsumer",mock(com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService.class));
        assertThat(prerequisites.check(com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.SHARED).ready()).isTrue();
        assertThat(prerequisites.healthCheck().ready()).isTrue();
    }

    @Test
    void sharedQueueStartupRequiresLegacyReadinessEvenWhenNeutralWorkerIsReady() {
        var runtime=mock(PlaceEnrichmentRuntimeReadiness.class);
        var messaging=mock(PlaceEnrichmentMessagingReadinessPort.class);
        var legacy=mock(PlaceEnrichmentProviderReadiness.class);
        var catalog=mock(com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness.class);
        var settings=mock(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort.class);
        var execution=mock(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.class);
        when(runtime.isReady()).thenReturn(true);
        when(messaging.check()).thenReturn(PlaceEnrichmentMessagingReadinessPort.Readiness.up());
        when(catalog.isReady()).thenReturn(true);when(settings.workerEnabled()).thenReturn(true);when(execution.ready()).thenReturn(true);
        var beans=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        beans.registerSingleton("catalog",catalog);beans.registerSingleton("settings",settings);beans.registerSingleton("execution",execution);
        var prerequisites=this.configuration.profiledPlaceEnrichmentConsumerPrerequisites(runtime,messaging,
            (request,route)->PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED,legacy,RabbitPlaceEnrichmentTopology.declarables(),
            beans.getBeanProvider(com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.class),
            beans.getBeanProvider(com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService.class));
        var gate=new PlaceEnrichmentConsumerStartupGate(prerequisites,new PlaceEnrichmentConsumerReadiness());
        assertThat(prerequisites.check(com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.NEUTRAL).ready()).isTrue();
        assertThat(prerequisites.check().reason()).isEqualTo(HoldReason.PROVIDER_NOT_READY);
        assertThatThrownBy(gate::verify).isInstanceOf(IllegalStateException.class);
        when(legacy.ready()).thenReturn(true);gate.verify();
        when(settings.workerEnabled()).thenReturn(false);
        assertThat(prerequisites.check().ready()).isTrue();
        assertThat(prerequisites.check(com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.NEUTRAL).ready()).isFalse();
    }

	@Test
	void startupFailsClosedAndListenerInventoryIsExact() throws Exception {
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerStartupGate gate = new PlaceEnrichmentConsumerStartupGate(
				() -> PlaceEnrichmentConsumerPrerequisites.Check.down(
						HoldReason.PROVIDER_NOT_READY), readiness);
		assertThatThrownBy(gate::verify).isInstanceOf(IllegalStateException.class);
		assertThat(readiness.state().reason()).isEqualTo(HoldReason.PROVIDER_NOT_READY);
		RabbitListener listener = RabbitPlaceEnrichmentListener.class
				.getMethod("receive", org.springframework.amqp.core.Message.class,
						com.rabbitmq.client.Channel.class)
				.getAnnotation(RabbitListener.class);
		assertThat(listener.id()).isEqualTo(RabbitPlaceEnrichmentListener.LISTENER_ID);
		assertThat(listener.queues()).containsExactly(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE);
		assertThat(listener.ackMode()).isEqualTo("MANUAL");
		assertThat(listener.concurrency()).isEmpty();
		assertThat(listener.containerFactory())
				.isEqualTo(RabbitPlaceEnrichmentListener.CONTAINER_FACTORY);
		var endpoint = new org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint();
		endpoint.setId("capacity-fixture");
		endpoint.setQueueNames(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE);
		endpoint.setMessageListener(message -> { });
		var container = new PlaceEnrichmentConsumerBootstrapConfiguration()
				.placeEnrichmentConsumerContainerFactory(mock(org.springframework.amqp.rabbit.connection.CachingConnectionFactory.class), new org.springframework.mock.env.MockEnvironment())
				.createListenerContainer(endpoint);
		assertThat(org.springframework.test.util.ReflectionTestUtils.getField(container, "concurrentConsumers")).isEqualTo(10);
		assertThat(org.springframework.test.util.ReflectionTestUtils.getField(container, "maxConcurrentConsumers")).isEqualTo(10);
		assertThat(org.springframework.test.util.ReflectionTestUtils.getField(container, "prefetchCount")).isEqualTo(1);
		assertThat(container.getAcknowledgeMode()).isEqualTo(org.springframework.amqp.core.AcknowledgeMode.MANUAL);
	}

	@Test
	void thrownPrerequisiteProbeIsSanitizedToUnexpectedDown() {
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerPrerequisites failing = () -> {
			throw new IllegalStateException("private infrastructure failure");
		};
		assertThatThrownBy(new PlaceEnrichmentConsumerStartupGate(failing, readiness)::verify)
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("place enrichment consumer prerequisite check failed");
		assertThat(readiness.state().reason()).isEqualTo(HoldReason.UNEXPECTED_INTERNAL);
		assertThat(new PlaceEnrichmentConsumerHealthIndicator(failing, readiness).health()
				.getDetails()).containsEntry("reason", HoldReason.UNEXPECTED_INTERNAL.name());
	}
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    static class ObservationFixture {
        @org.springframework.context.annotation.Bean
        com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver observer(
                org.springframework.beans.factory.ObjectProvider<com.pinpop.opsobservability.application.port.in.ProviderTelemetry> telemetry) {
            return new PlaceEnrichmentConsumerBootstrapConfiguration().placeenrichmentProviderUsageObserver(telemetry);
        }
    }

}
