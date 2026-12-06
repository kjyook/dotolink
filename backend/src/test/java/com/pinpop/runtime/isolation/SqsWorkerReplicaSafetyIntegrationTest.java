package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.account.UnlinkEventService;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkQueue;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.messaging.SqsExtractionJobQueue;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore;
import com.pinpop.extractionjob.worker.consumer.SqsExtractionJobConsumer;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentUsageCostPort;
import com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.infrastructure.messaging.SqsPlaceEnrichmentQueue;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerPrerequisites;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerReadiness;
import com.pinpop.placeenrichment.worker.consumer.SqsPlaceEnrichmentConsumer;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityResponse;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageResponse;
import tools.jackson.databind.ObjectMapper;

/** Two independent consumer lifecycles against the same migrated PostgreSQL and scripted Standard SQS. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SqsWorkerReplicaSafetyIntegrationTest {
    private static final Runnable NOOP = () -> {};
    private static final BooleanSupplier DB_READY = () -> true;
    private static final String PLACE = "place-enrichment";
    private static final String EXTRACT = "extraction-job";
    private static final String UNLINK = "auth-unlink";

    private Object fixture;
    private PostgreSQLContainer postgres;
    private JdbcClient admin;
    private AesGcmExtractionDataCipher cipher;
    private InMemoryExtractionDigestKeys digests;

    @BeforeAll void start() throws Exception {
        // Reuse the existing shared-enrichment fixture's real V46 migration, runtime grants,
        // policy and synthetic place inputs. The two tested Workers each construct a new store.
        fixture = construct("com.pinpop.placeenrichment.infrastructure.persistence.EnrichmentBatchThroughputIntegrationTest");
        ReflectionTestUtils.invokeMethod(fixture, "start");
        Object database = ReflectionTestUtils.getField(fixture, "db");
        postgres = (PostgreSQLContainer) ReflectionTestUtils.getField(database, "postgres");
        admin = (JdbcClient) ReflectionTestUtils.getField(database, "admin");
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        cipher = new AesGcmExtractionDataCipher(Map.of("fixture-data", key), "fixture-data", new SecureRandom());
        digests = new InMemoryExtractionDigestKeys(Map.of("fixture-digest", key), "fixture-digest");
    }

    @AfterAll void stop() {
        if (fixture != null) ReflectionTestUtils.invokeMethod(fixture, "stop");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void extractionSharesTheLeaseAndPreservesItsTerminalOutcomeOnRedelivery(boolean unknown) throws Exception {
        long reserved = reservations();
        UUID job = insertExtraction();
        String wire = new String(new ExtractionJobMessageCodec().encode(job), StandardCharsets.UTF_8);
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var providerCalls = new AtomicInteger();
        PrepareAsyncPlaceCandidatesUseCase provider = command -> {
            providerCalls.incrementAndGet();
            entered.countDown();
            await(finish);
            if (unknown) {
                throw new IllegalStateException("synthetic provider outcome unknown");
            }
            return new PreparedAsyncPlaceCandidateResolution(
                    PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE, false, null, null);
        };
        Supplier<String> status = () -> admin.sql("select status from pinpop.extraction_jobs where id=:id")
                .param("id", job).query(String.class).single();
        try (var broker = new Broker(EXTRACT, status, unknown ? "FAILED" : "NO_CANDIDATE");
             var first = extraction(broker.first, provider);
             var second = extraction(broker.second, provider)) {
            try {
                broker.first.offer(wire, "lost-delete");
                await(entered);
                broker.second.offer(wire, "active-duplicate");
                broker.second.expect("defer:active-duplicate");
                assertThat(status.get()).isEqualTo("PROCESSING");
            } finally {
                finish.countDown();
            }
            broker.first.expect("delete-failed:lost-delete");
            broker.second.offer(wire, "redelivered");
            broker.second.expect("delete:redelivered");
            broker.second.poison();
        }
        assertThat(providerCalls.get()).isEqualTo(1);
        assertThat(reservations() - reserved).isEqualTo(1);
        if (unknown) {
            assertThat(admin.sql("select failure_code from pinpop.extraction_jobs where id=:id")
                    .param("id", job).query(String.class).single()).isEqualTo("PROCESSING_OUTCOME_UNKNOWN");
        }
        assertThat(admin.sql("select attempt_count from pinpop.extraction_jobs where id=:id")
                .param("id", job).query(Integer.class).single()).isEqualTo(1);
    }

    @Test void sharedEnrichmentKeepsOneFencedResultAcrossWorkers() throws Exception {
        ReflectionTestUtils.invokeMethod(fixture, "ready");
        UUID owner = ReflectionTestUtils.invokeMethod(fixture, "owner");
        Object request = ReflectionTestUtils.invokeMethod(fixture, "request", owner);
        ReflectionTestUtils.invokeMethod(fixture, "schedule", request);
        UUID publicId = ReflectionTestUtils.invokeMethod(request, "publicPlaceId");
        var store = new JdbcSharedEnrichmentStore(JdbcClient.create(connection()));
        var job = store.active(publicId).orElseThrow();
        String wire = """
                {"schemaVersion":"shared-place-enrichment-job.v1","profile":"shared-place-enrichment.v1","jobId":"%s","requestedAt":"%s"}
                """.formatted(job.id(), job.requestedAt());
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var dispatches = new AtomicInteger();
        Supplier<String> status = () -> admin.sql("select case when terminal_at is not null then 'COMMITTED' else 'IN_FLIGHT' end from pinpop.shared_place_enrichment_jobs where id=:id")
                .param("id", job.id()).query(String.class).single();
        try (var firstCoordinator = coordinator(); var secondCoordinator = coordinator();
             var broker = new Broker(PLACE, status, "COMMITTED");
             var first = enrichment(broker.first, ReflectionTestUtils.invokeMethod(fixture, "execution", firstCoordinator, entered, finish, dispatches));
             var second = enrichment(broker.second, ReflectionTestUtils.invokeMethod(fixture, "execution", secondCoordinator, entered, finish, dispatches))) {
            try {
                broker.first.offer(wire, "lost-delete");
                await(entered);
                broker.second.offer(wire, "active-duplicate");
                broker.second.expect("defer:active-duplicate");
            } finally {
                finish.countDown();
            }
            broker.first.expect("delete-failed:lost-delete");
            broker.second.offer(wire, "redelivered");
            broker.second.expect("delete:redelivered");
            broker.second.poison();
        }
        assertThat(dispatches.get()).isEqualTo(2); // One acquisition and one model call.
        assertThat(admin.sql("""
                select operation || ':' || state from pinpop.shared_place_enrichment_attempts
                where job_id=:id order by ordinal
                """).param("id", job.id()).query(String.class).list())
                .containsExactly("NAVER_DIRECT_HTTP:SUCCEEDED", "MODEL_MAP:SUCCEEDED");
    }

    @Test void unlinkCommitsOneReceiptAcrossConcurrentDeliveryAndRedelivery() throws Exception {
        var codec = new RabbitUnlinkEventCodec();
        var lookup = new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]);
        var event = new UnlinkEvent(UUID.randomUUID(), 0, lookup,
                Instant.now().truncatedTo(ChronoUnit.MICROS), UnlinkReferrer.OTHER);
        UUID owner = ReflectionTestUtils.invokeMethod(fixture, "owner");
        UUID identity = UUID.randomUUID();
        admin.sql("""
                insert into pinpop.auth_oauth_identities
                  (id,user_id,provider,subject_lookup_hmac,subject_lookup_key_id,subject_ciphertext,subject_key_id,subject_nonce,created_at)
                values (:id,:owner,'kakao',:hmac,:key,decode(repeat('aa',16),'hex'),'fixture-key',decode(repeat('bb',12),'hex'),now())
                """).param("id", identity).param("owner", owner).param("hmac", lookup.hmac()).param("key", lookup.keyId()).update();
        String wire = new String(codec.encode(event), StandardCharsets.UTF_8);
        Supplier<String> status = () -> admin.sql("""
                select status from pinpop.auth_unlink_events
                where id=:id and fence_order>0 and processed_at is not null
                  and not exists (select 1 from pinpop.auth_users where id=:owner)
                  and not exists (select 1 from pinpop.auth_oauth_identities where id=:identity)
                """).param("id", event.eventId()).param("owner", owner).param("identity", identity).query(String.class).single();
        try (var broker = new Broker(UNLINK, status, "PROCESSED");
             var first = unlink(broker.first, codec);
             var second = unlink(broker.second, codec)) {
            var source = connection();
            var lock = new JdbcAuthPersistenceAdapter(JdbcClient.create(source));
            transactions(source).executeWithoutResult(transaction -> {
                lock.acquireSubjectLock(lookup);
                broker.first.offer(wire, "lost-delete");
                broker.second.offer(wire, "concurrent");
                await(broker.first.firstDelivery);
                await(broker.second.firstDelivery);
            });
            broker.first.expect("delete-failed:lost-delete");
            broker.second.expect("delete:concurrent");
            broker.second.offer(wire, "redelivered");
            broker.second.expect("delete:redelivered");
            broker.second.poison();
        }
        assertThat(admin.sql("select count(*) from pinpop.auth_unlink_events where id=:id")
                .param("id", event.eventId()).query(Integer.class).single()).isEqualTo(1);
    }

    private Worker extraction(Client client, PrepareAsyncPlaceCandidatesUseCase provider) throws Exception {
        var source = connection();
        var jdbc = JdbcClient.create(source);
        var budget = new JdbcPaidProviderBudget(jdbc, new PaidAdmissionPolicy(true, 10, 1, 10, 10, 10, 30));
        var store = new JdbcExtractionJobWorkerStore(jdbc, transactions(source), cipher, digests,
                new ObjectMapper(), true, () -> budget.reserve(new PaidProviderBudget.Vector(1, 1, 1)).accepted());
        var processor = new ExtractionJobWorkerService(store, provider, Clock.systemUTC());
        var queue = new SqsExtractionJobQueue(client.sqs, client.url, client.url + "-dlq");
        var consumer = new SqsExtractionJobConsumer(new ExtractionJobMessageCodec(), processor);
        ToIntFunction<SqsExtractionJobQueue.Delivery> handler = d -> consumer.handle(d.body(), d.traceparent());
        return new Worker((SmartLifecycle) construct("com.pinpop.extractionjob.bootstrap.ExtractionSqsConsumerLifecycle",
                queue, DB_READY, handler, 1, NOOP, NOOP, NOOP), queue);
    }

    private Worker enrichment(Client client, NeutralEnrichmentExecutionPort provider) throws Exception {
        var source = connection();
        var store = new JdbcSharedEnrichmentStore(JdbcClient.create(source));
        var transaction = transactions(source);
        var tx = new NeutralEnrichmentTransactions() {
            public <T> T read(Supplier<T> action) { return transaction.execute(s -> action.get()); }
            public <T> T write(Supplier<T> action) { return transaction.execute(s -> action.get()); }
        };
        var processor = new ConsumeSharedEnrichmentService(store, store,
                (com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration)
                        ReflectionTestUtils.getField(fixture, "config"), tx,
                (com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase)
                        ReflectionTestUtils.getField(fixture, "inputs"),
                provider, NeutralEnrichmentUsageCostPort.unknown(), null);
        var queue = new SqsPlaceEnrichmentQueue(client.sqs, client.url, client.url + "-dlq");
        var consumer = new SqsPlaceEnrichmentConsumer(new PlaceEnrichmentRequestDecoder(), processor,
                PlaceEnrichmentConsumerPrerequisites.Check::up, new PlaceEnrichmentConsumerReadiness());
        ToIntFunction<SqsPlaceEnrichmentQueue.Delivery> handler = d -> consumer.handle(d.body(), d.traceparent());
        return new Worker((SmartLifecycle) construct("com.pinpop.placeenrichment.bootstrap.worker.PlaceSqsConsumerLifecycle",
                queue, DB_READY, handler, 1, NOOP, NOOP, null), queue);
    }

    private Worker unlink(Client client, RabbitUnlinkEventCodec codec) throws Exception {
        var source = connection();
        var transaction = transactions(source);
        AuthTransactionPort tx = new AuthTransactionPort() {
            @Override public <T> T required(Supplier<T> action) { return transaction.execute(s -> action.get()); }
            @Override public void required(Runnable action) { transaction.executeWithoutResult(s -> action.run()); }
        };
        var persistence = new JdbcAuthPersistenceAdapter(JdbcClient.create(source));
        var queue = new SqsUnlinkQueue(client.sqs, client.url, client.url + "-dlq");
        PublishUnlinkEventPort publisher = new SqsUnlinkPublisher(queue, codec);
        var processor = new UnlinkEventService(tx, persistence, persistence, null, publisher, null);
        var delivery = construct("com.pinpop.auth.bootstrap.account.SqsUnlinkDelivery", codec, processor, publisher,
                new AuthUnlinkInvariantReadiness(persistence), Clock.systemUTC());
        ToIntFunction<SqsUnlinkQueue.Delivery> handler = value -> ReflectionTestUtils.invokeMethod(delivery, "handle", value);
        return new Worker((SmartLifecycle) construct("com.pinpop.auth.bootstrap.account.AuthSqsConsumerLifecycle",
                queue, DB_READY, handler, 1, NOOP, NOOP), () -> {
                    processor.close();
                    queue.close();
                });
    }

    private UUID insertExtraction() {
        UUID owner = ReflectionTestUtils.invokeMethod(fixture, "owner");
        UUID id = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        String url = "https://www.instagram.com/p/AbCdEf12345/";
        var envelope = cipher.encrypt(url.getBytes(StandardCharsets.UTF_8),
                ExtractionEnvelopeAad.jobUrl(owner, id, ExtractionJobOperation.HOST_CREATE, request));
        byte[] effective = ExtractionJobRequestDigests.effective(digests.key(digests.activeKeyId()),
                new ExtractionJobRequestDigests.EffectiveInput(owner, request, ExtractionJobOperation.HOST_CREATE,
                        null, url, null, null, null, null));
        admin.sql("""
                insert into pinpop.extraction_jobs (
                  id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,
                  status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,
                  accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at)
                values (:id,:owner,:request,'HOST_CREATE',:key,decode(repeat('aa',32),'hex'),:key,:effective,
                  'QUEUED',false,1,1,:urlKey,:nonce,:cipher,now(),now()+interval '15 minutes',now()+interval '24 hours',
                  now()+interval '48 hours',now(),now())
                """).param("id", id).param("owner", owner).param("request", request).param("key", digests.activeKeyId())
                .param("effective", effective).param("urlKey", envelope.keyId()).param("nonce", envelope.nonce())
                .param("cipher", envelope.ciphertext()).update();
        return id;
    }

    private long reservations() {
        return admin.sql("select coalesce(sum(apify_used),0) from pinpop.paid_extraction_budget_windows").query(Long.class).single();
    }

    private DriverManagerDataSource connection() {
        return new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_auth_runtime", "neutral-v31-fixture-runtime");
    }

    private static TransactionTemplate transactions(DriverManagerDataSource source) {
        return new TransactionTemplate(new JdbcTransactionManager(source));
    }

    private static BoundedProviderConcurrencyCoordinator coordinator() {
        return new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
    }

    private static Object construct(String name, Object... args) throws Exception {
        var constructors = Class.forName(name).getDeclaredConstructors();
        assertThat(constructors).hasSize(1);
        constructors[0].setAccessible(true);
        return constructors[0].newInstance(args);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(12, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static final class Worker implements AutoCloseable {
        private final SmartLifecycle lifecycle;
        private final AutoCloseable resources;

        Worker(SmartLifecycle lifecycle, AutoCloseable resources) {
            this.lifecycle = lifecycle;
            this.resources = resources;
            lifecycle.start();
        }

        @Override public void close() throws Exception {
            var stopped = new CountDownLatch(1);
            lifecycle.stop(stopped::countDown);
            try {
                await(stopped);
            } finally {
                resources.close();
            }
        }
    }

    /** Delivers new receipt handles to distinct clients of the same test queue. */
    private static final class Broker implements AutoCloseable {
        final Client first;
        final Client second;

        Broker(String lane, Supplier<String> readStatus, String expected) {
            first = new Client(lane, readStatus, expected);
            second = new Client(lane, readStatus, expected);
        }

        @Override public void close() {
            assertThat(first.messages).isEmpty();
            assertThat(second.messages).isEmpty();
            assertThat(first.observations).isEmpty();
            assertThat(second.observations).isEmpty();
        }
    }

    private static final class Client {
        final String url;
        final SqsClient sqs = mock(SqsClient.class);
        final BlockingQueue<Message> messages = new LinkedBlockingQueue<>();
        final BlockingQueue<String> observations = new LinkedBlockingQueue<>();
        final CountDownLatch firstDelivery = new CountDownLatch(1);

        Client(String lane, Supplier<String> readStatus, String expected) {
            url = "https://sqs.ap-northeast-2.amazonaws.com/123456789012/pinpop-prod-" + lane;
            when(sqs.receiveMessage(any(ReceiveMessageRequest.class))).thenAnswer(invocation -> {
                ReceiveMessageRequest request = invocation.getArgument(0);
                assertThat(request.queueUrl()).isEqualTo(url);
                assertThat(request.maxNumberOfMessages()).isEqualTo(1);
                Message message = messages.poll(50, TimeUnit.MILLISECONDS);
                if (message != null) firstDelivery.countDown();
                return message == null ? ReceiveMessageResponse.builder().build()
                        : ReceiveMessageResponse.builder().messages(message).build();
            });
            when(sqs.changeMessageVisibility(any(ChangeMessageVisibilityRequest.class))).thenAnswer(invocation -> {
                ChangeMessageVisibilityRequest request = invocation.getArgument(0);
                assertThat(request.queueUrl()).isEqualTo(url);
                observations.add("defer:" + request.receiptHandle());
                return ChangeMessageVisibilityResponse.builder().build();
            });
            when(sqs.deleteMessage(any(DeleteMessageRequest.class))).thenAnswer(invocation -> {
                DeleteMessageRequest request = invocation.getArgument(0);
                assertThat(request.queueUrl()).isEqualTo(url);
                if (!request.receiptHandle().equals("poison")) assertThat(readStatus.get()).isEqualTo(expected);
                if (request.receiptHandle().equals("lost-delete")) {
                    observations.add("delete-failed:lost-delete");
                    throw SdkClientException.create("synthetic lost DeleteMessage response");
                }
                observations.add("delete:" + request.receiptHandle());
                return DeleteMessageResponse.builder().build();
            });
            when(sqs.sendMessage(any(SendMessageRequest.class))).thenAnswer(invocation -> {
                SendMessageRequest request = invocation.getArgument(0);
                assertThat(request.queueUrl()).isEqualTo(url + "-dlq");
                assertThat(request.messageBody()).isEqualTo("{}");
                observations.add("dlq");
                return SendMessageResponse.builder().messageId("synthetic-dlq").build();
            });
        }

        void offer(String body, String receipt) {
            messages.add(Message.builder().body(body).receiptHandle(receipt)
                    .attributes(Map.of(MessageSystemAttributeName.SENT_TIMESTAMP, Long.toString(System.currentTimeMillis())))
                    .build());
        }

        void expect(String expected) throws InterruptedException {
            assertThat(observations.poll(12, TimeUnit.SECONDS)).isEqualTo(expected);
        }

        void poison() throws InterruptedException {
            offer("{}", "poison");
            expect("dlq");
            expect("delete:poison");
        }
    }
}
