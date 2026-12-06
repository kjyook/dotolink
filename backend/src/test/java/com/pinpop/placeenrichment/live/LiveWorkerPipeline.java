package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.*;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.application.service.outbox.NeutralEnrichmentOutboxRelayService;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.bootstrap.worker.NeutralEnrichmentWorkerAdapter;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.messaging.*;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.worker.messaging.*;
import com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService;
import com.pinpop.placeidentity.infrastructure.JdbcNeutralEnrichmentInputStore;
import com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import java.net.http.HttpClient;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Test entrypoint composition: production scheduling, adapters, relay, consumer and manual ACK. */
final class LiveWorkerPipeline implements AutoCloseable {
    final LiveStoredInputs stored;
    final NeutralEnrichmentConfigurationPort settings;
    final NeutralEnrichmentTransactions transactions;
    final NeutralEnrichmentInputService inputs;
    final ScheduleNeutralEnrichmentUseCase scheduler;
    final JdbcNeutralEnrichmentRepository repository;
    final ConsumeNeutralEnrichmentService consumer;
    final LiveMeasurements measurements = new LiveMeasurements();
    final AtomicInteger acknowledgements = new AtomicInteger();
    private final ConnectionFactory connections;
    private final BoundedProviderConcurrencyCoordinator coordinator;
    private final HttpClient tavilyHttp;
    private final JdkGeminiHttpTransport geminiHttp;

    LiveWorkerPipeline(LiveStoredInputs stored, JdbcTransactionManager manager,
            NeutralEnrichmentConfigurationPort settings, DirectPlaceObservationPort direct,
            CollectNeutralPlaceImagesUseCase images, ConnectionFactory connections,
            TavilyEndpoint tavily, ModelProviderSnapshot modelSnapshot, NeutralEnrichmentUsageCostPort costs) {
        this(stored,manager,settings,direct,images,connections,tavily,modelSnapshot,costs,null);
    }
    LiveWorkerPipeline(LiveStoredInputs stored, JdbcTransactionManager manager,
            NeutralEnrichmentConfigurationPort settings, DirectPlaceObservationPort direct,
            CollectNeutralPlaceImagesUseCase images, ConnectionFactory connections,
            TavilyEndpoint tavily, ModelProviderSnapshot modelSnapshot, NeutralEnrichmentUsageCostPort costs,LiveRunLedger ledger) {
        this.stored = stored; this.settings = settings; this.connections = connections;
        transactions = new NeutralEnrichmentTransactions() {
            public <T> T read(Supplier<T> work) { return execute(work, true); }
            public <T> T write(Supplier<T> work) { return execute(work, false); }
            private <T> T execute(Supplier<T> work, boolean read) {
                var tx = new TransactionTemplate(manager); tx.setReadOnly(read); tx.setTimeout(2);
                if (read) tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                return tx.execute(status -> work.get());
            }
        };
        repository = new JdbcNeutralEnrichmentRepository(stored.db.jdbc);
        var catalog = new NeutralEnrichmentCatalogReadiness(stored.db.jdbc);
        inputs = new NeutralEnrichmentInputService(new JdbcNeutralEnrichmentInputStore(stored.db.jdbc), stored::inputProfiles, Clock.systemUTC());
        // The original V31 live/offline harness keeps its frozen v1 producer; current production admission requires V33.
        scheduler = new LegacyV31Scheduler(settings, inputs, repository, repository,
            new JdbcNeutralEnrichmentAdmission(stored.db.jdbc), catalog::isReady);
        coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
        tavilyHttp = JdkTavilyHttpTransport.productionClient();
        geminiHttp = new JdkGeminiHttpTransport(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
        var model = new StructuredPromptService(Optional.of(new GeminiModelTransport(new GeminiExchange(geminiHttp),
            new NetworkntModelOutputSchemaValidator(), JsonMapper.builder().build())), coordinator, System::nanoTime);
        var readiness = new ModelInferenceReadinessService(() -> modelSnapshot == null
            ? new ModelProviderResolution.Unavailable(ModelProviderResolution.Unavailable.Reason.DISABLED)
            : new ModelProviderResolution.Resolved(modelSnapshot));
        var worker = new NeutralEnrichmentWorkerAdapter(direct, tavily, tavily == null ? null : new JdkTavilyHttpTransport(tavilyHttp), model, readiness, coordinator);
        var guardedJobs=ledger==null?repository:ledger.guard(repository);
        consumer = new ConsumeNeutralEnrichmentService(guardedJobs, repository, transactions,
            new NeutralEnrichmentAuthority(inputs, settings, guardedJobs), worker, images, measurements, costs);
    }
    NeutralEnrichmentJob job(LiveStoredInputs.Saved input) {
        return transactions.read(() -> repository.latestJob(new NeutralEnrichmentScope(stored.owner, input.epoch(), input.bindingId())).orElseThrow());
    }
    void deliver(LiveStoredInputs.Saved input) throws Exception {
        try (var publisher = new RabbitPlaceEnrichmentPublisher(connections)) {
            var result = new NeutralEnrichmentOutboxRelayService(repository, transactions, publisher).runOnce();
            if (result.published() != 1) throw new IllegalStateException("expected one published input job");
            receive(job(input).id());
        }
    }
    void replay(LiveStoredInputs.Saved input) throws Exception {
        var current = job(input);
        try (var publisher = new RabbitPlaceEnrichmentPublisher(connections)) {
            if (!publisher.publish(PublishRequest.neutral(current.id(), current.requestedAt()), Route.PRIMARY).confirmed())
                throw new IllegalStateException("replay publish not confirmed");
            receive(current.id());
        }
    }
    private void receive(UUID expectedJob) throws Exception {
        var ready = new PlaceEnrichmentConsumerReadiness();
        PlaceEnrichmentConsumerPrerequisites prerequisites = PlaceEnrichmentConsumerPrerequisites.Check::up;
        var listener = new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(), consumer,
            new ManualPlaceEnrichmentDelivery(), prerequisites, ready,
            new PlaceEnrichmentConsumerHoldRecovery(prerequisites, ready, ignored -> {}), ObservePlaceEnrichmentConsumerUseCase.noop());
        try (var connection = connections.createConnection(); var channel = connection.createChannel(false)) {
            var delivery = channel.basicGet(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE, false);
            if (delivery == null) throw new IllegalStateException("input job delivery missing");
            if (!expectedJob.toString().equals(JsonMapper.builder().build().readTree(delivery.getBody()).path("jobId").asString()))
                throw new IllegalStateException("unexpected job delivery");
            var guarded = (com.rabbitmq.client.Channel)java.lang.reflect.Proxy.newProxyInstance(com.rabbitmq.client.Channel.class.getClassLoader(),
                new Class<?>[]{com.rabbitmq.client.Channel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("basicAck")) {
                        if (!transactions.read(() -> repository.find(expectedJob, false).orElseThrow().terminal()))
                            throw new IllegalStateException("ACK before committed terminal result");
                        acknowledgements.incrementAndGet();
                    }
                    if (method.getName().equals("basicNack")) throw new IllegalStateException("input job held instead of terminal");
                    try { return method.invoke(channel, args); }
                    catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                });
            listener.receive(new Message(delivery.getBody(), new StrictPlaceEnrichmentMessagePropertiesConverter()
                .toMessageProperties(delivery.getProps(), delivery.getEnvelope(), "UTF-8")), guarded);
            if (channel.queueDeclarePassive(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getMessageCount() != 0)
                throw new IllegalStateException("unexpected remaining input jobs");
        }
    }
    @Override public void close() {
        try { geminiHttp.close(); } finally { try { tavilyHttp.close(); } finally { coordinator.close(); } }
    }
}
