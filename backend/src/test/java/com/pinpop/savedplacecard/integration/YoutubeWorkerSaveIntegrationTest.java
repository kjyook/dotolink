package com.pinpop.savedplacecard.integration;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase;
import com.pinpop.extraction.application.service.YoutubeAskAcquisitionService;
import com.pinpop.extraction.bootstrap.YoutubeAskTextNormalizationBridge;
import com.pinpop.extraction.bootstrap.YoutubeSessionRuntimeTest;
import com.pinpop.extraction.infrastructure.youtube.DynamoYoutubeRuntimeState;
import com.pinpop.extraction.infrastructure.youtube.YoutubeAskHttpExchange;
import com.pinpop.extraction.infrastructure.youtube.YoutubeAskPlaceReader;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.application.service.NaverExtractionSourceService;
import com.pinpop.extractionjob.bootstrap.ExtractionJobWorkerBootstrapConfiguration;
import com.pinpop.extractionjob.domain.ExtractionCompletion;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionCompletionReader;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionSelectionAuthority;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcYoutubeWorkerSlot;
import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import com.pinpop.extractionjob.worker.consumer.SqsExtractionJobConsumer;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobRabbitPublisher;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.ModelInvocationLatencyBucket;
import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.modelinference.application.port.in.ModelInvocationOutcome;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;
import com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.placeresolution.application.port.in.NaverPlaceLookup;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.ResolveNaverPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.YoutubeSelectionSource;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.NaverDiscoveryDispatcher;
import com.pinpop.placeresolution.application.service.NaverEntryDiscoveryService;
import com.pinpop.placeresolution.application.service.NaverSourceResolutionService;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.rabbitmq.client.Channel;
import com.sun.net.httpserver.HttpExchange;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.util.ReflectionUtils;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromBool;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromN;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromS;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromSs;

class YoutubeWorkerSaveIntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String VIDEO = "TESTONLY001";
    private static final String URL = "https://www.youtube.com/watch?v=" + VIDEO;
    private static final String INSTAGRAM_URL = "https://www.instagram.com/p/IG-fixture/";
    private static final String READY = """
            {"responseContext":{"mainAppWebResponseContext":{"loggedOut":false}},
             "currentVideoEndpoint":{"watchEndpoint":{"videoId":"TESTONLY001"}},
             "engagementPanels":[{"engagementPanelSectionListRenderer":{"targetId":"PAyouchat",
              "sendUserQueryCommand":{"innertubeCommand":{"continuationCommand":
                {"request":"CONTINUATION_REQUEST_TYPE_GET_PANEL","token":"SYNTHETIC"}}}}}]}
            """;
    private static final String ADDRESS = "서울특별시 성동구 연무장길 81";
    private static MapVisitPostgresFixture db;

    @BeforeAll
    static void start() throws Exception {
        db = new MapVisitPostgresFixture(63, MapVisitPostgresFixture.vectorImage());
    }

    @AfterAll
    static void stop() {
        if (db != null) db.close();
    }

    enum Scenario { HYBRID, MANUAL, WRONG_BRANCH, DIFFERENT_BUILDING, SIMILAR_NAME, PARTIAL, COMMON_REGION, ROW_REGION }

    @Test
    void sharedDevRabbitSavesFirstSeenVideoAndOnlyYoutubeStopsOnOffOrExpiry(@TempDir Path bindings) throws Exception {
        try (var fixture = new Fixture(); var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
            fixture.usePublicPolicy("synthetic-dev-coverage");
            var apiTable = new PolicyTable();
            apiTable.policy = fixture.policyTable.policy;
            var apiFile = Files.createDirectories(bindings.resolve("api")).resolve("credentials.json");
            var workerFile = Files.createDirectories(bindings.resolve("worker")).resolve("credentials.json");
            var live = Instant.now().plusSeconds(900);
            apiTable.credentials = bindDevFixture(apiFile, "api", live);
            fixture.policyTable.credentials = bindDevFixture(workerFile, "worker", live);
            var apiState = new DynamoYoutubeRuntimeState(apiTable, "pinpop-dev-youtube-runtime");
            fixture.admissions.withYoutubeAdmission(() -> YoutubeSessionRuntimeTest.admission(apiState));
            var listener = new RabbitExtractionJobListener(new ExtractionJobMessageCodec(), fixture.policyWorker());
            rabbit.start();
            var connections = new CachingConnectionFactory(rabbit.getHost(), rabbit.getAmqpPort());
            connections.setUsername(rabbit.getAdminUsername());
            connections.setPassword(rabbit.getAdminPassword());
            try {
                declareExtractionQueue(connections);
                var publisher = new ExtractionJobRabbitPublisher(connections, new ExtractionJobMessageCodec());
                fixture.video = newVideoId();
                UUID original = fixture.admit(true);
                assertThat(publisher.publish(original)).isTrue();
                assertThat(publisher.publish(original)).isTrue();
                try (var connection = connections.createConnection(); var channel = connection.createChannel(false)) {
                    receiveFromRabbit(listener, channel);
                    receiveFromRabbit(listener, channel);
                    assertThat(channel.basicGet(RabbitExtractionJobListener.QUEUE, false)).isNull();
                    assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
                    assertThat(fixture.queries).hasSize(1);
                    assertThat(db.count("saved_place_card_batch_requests")).isOne();
                    UUID card = db.admin.sql("select id from pinpop.user_place_cards").query(UUID.class).single();

                    fixture.video = newVideoId();
                    UUID pending = fixture.admit(true);
                    bindDevFixture(workerFile, "worker", Instant.EPOCH);
                    db.admin.sql("update pinpop.youtube_admission_state set enabled=false where singleton").update();
                    assertThat(fixture.admit(ExtractionJobOperation.HOST_CREATE, null,
                            "https://www.youtube.com/watch?v=" + newVideoId(), true))
                            .isEqualTo(new ExtractionJobStore.Rejected(ExtractionJobUseCase.Reason.FEATURE_UNAVAILABLE));
                    assertThat(publisher.publish(pending)).isTrue();
                    receiveFromRabbit(listener, channel);
                    assertThat(fixture.status(pending)).containsEntry("status", "QUEUED").containsEntry("attempt_count", 0);
                    var deferred = channel.basicGet(RabbitExtractionJobListener.QUEUE, false);
                    assertThat(deferred).isNotNull();
                    assertThat(deferred.getEnvelope().isRedeliver()).isTrue();
                    assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
                    assertThat(fixture.flow.reader.read(fixture.flow.owner, card, NaverMapSaveIntegrationTest.deadline())).isNotNull();

                    UUID instagram = ((ExtractionJobStore.Accepted) fixture.admit(ExtractionJobOperation.HOST_CREATE,
                            null, INSTAGRAM_URL, false)).job().jobId();
                    assertThat(publisher.publish(instagram)).isTrue();
                    receiveFromRabbit(listener, channel);
                    assertThat(fixture.instagramPreparations).containsExactly(INSTAGRAM_URL);
                    db.admin.sql("update pinpop.tiktok_admission_state set enabled=true where singleton").update();
                    var tiktok = fixture.admit(ExtractionJobOperation.HOST_CREATE, null, "https://vt.tiktok.com/fixture", false);
                    assertThat(tiktok).isInstanceOf(ExtractionJobStore.Accepted.class);
                    assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
                }
            } finally {
                connections.destroy();
            }
        }
    }

    private static AwsCredentialsProvider bindDevFixture(Path file, String role, Instant expires) throws Exception {
        String account = "123456789012";
        Files.writeString(file, JSON.writeValueAsString(Map.of("schemaVersion", "pinpop-youtube-dev-workload.v1",
                "role", role, "accountId", account, "accessKeyId", "A".repeat(20), "secretAccessKey", "x".repeat(40),
                "sessionToken", "synthetic-token", "expiresAt", expires.truncatedTo(ChronoUnit.SECONDS).toString())));
        Class<?> provider = Class.forName("com.pinpop.extraction.bootstrap.YoutubeDevWorkloadCredentials");
        return (AwsCredentialsProvider) ReflectionUtils.accessibleConstructor(provider,
                Path.class, String.class, String.class, Clock.class).newInstance(file, role, account, Clock.systemUTC());
    }

    private static void declareExtractionQueue(CachingConnectionFactory connections) throws Exception {
        var method = ExtractionJobWorkerBootstrapConfiguration.class.getDeclaredMethod("extractionJobDeclarables");
        ReflectionUtils.makeAccessible(method);
        var topology = (Declarables) method.invoke(new ExtractionJobWorkerBootstrapConfiguration());
        var admin = new RabbitAdmin(connections);
        topology.getDeclarablesByType(DirectExchange.class).forEach(admin::declareExchange);
        topology.getDeclarablesByType(Queue.class).forEach(admin::declareQueue);
        topology.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
    }

    private static void receiveFromRabbit(RabbitExtractionJobListener listener, Channel channel) throws IOException {
        var delivery = channel.basicGet(RabbitExtractionJobListener.QUEUE, false);
        assertThat(delivery).isNotNull();
        var properties = new MessageProperties();
        properties.setDeliveryTag(delivery.getEnvelope().getDeliveryTag());
        listener.receive(new Message(delivery.getBody(), properties), channel);
    }

    @Test
    void firstSubmissionUnderPublicPolicyReachesAnExistingPlaceCardWithoutARegisteredVideo() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.usePublicPolicy("synthetic-coverage");
            fixture.video = newVideoId();
            var worker = fixture.policyWorker();
            UUID job = fixture.admit(true);

            assertThat(fixture.deliver(worker, job)).isZero();
            assertThat(fixture.deliver(fixture.policyWorker(), job)).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            assertThat(fixture.queries).hasSize(1);
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.admin.sql("select source_event_key from pinpop.user_sources where platform='YOUTUBE'")
                    .query(String.class).single()).isEqualTo("YOUTUBE:" + fixture.video);
            assertThat(db.count("saved_place_card_batch_requests")).isOne();
        }
    }

    @Test
    void publicPolicyStillRequiresPublicMetadataAndAskSupportForEachVideo() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.usePublicPolicy("synthetic-coverage");
            var worker = fixture.policyWorker();
            for (String unavailable : List.of("private", "unlisted", "")) {
                fixture.video = newVideoId();
                fixture.privacyStatus = unavailable;
                assertThat(fixture.deliver(worker, fixture.admit(true))).isZero();
            }
            assertThat(fixture.paths).containsExactly("metadata", "metadata", "metadata");
            fixture.video = newVideoId();
            fixture.privacyStatus = "public";
            fixture.askSupported = false;
            assertThat(fixture.deliver(worker, fixture.admit(true))).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "metadata", "metadata", "metadata", "bootstrap");
            assertThat(db.count("user_place_cards")).isZero();

            fixture.video = newVideoId();
            fixture.askSupported = true;
            assertThat(fixture.deliver(worker, fixture.admit(true))).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "metadata", "metadata", "metadata", "bootstrap",
                    "metadata", "bootstrap", "question");
            assertThat(db.count("user_place_cards")).isOne();
        }
    }

    @Test
    void unavailableOrFixedSampleRightsCannotDispatchAnUnregisteredVideo() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.usePublicPolicy("synthetic-coverage");
            fixture.video = newVideoId();
            UUID job = fixture.admit(true);
            var fixed = new HashMap<>(fixture.policyTable.policy);
            for (var invalid : List.of(Map.<String, AttributeValue>of(),
                    withField(fixture.policyTable.policy, "expiresAt", fromS(Instant.EPOCH.toString())),
                    withField(fixture.policyTable.policy, "schemaVersion", fromN("3")))) {
                fixture.policyTable.policy = invalid;
                assertThat(fixture.deliver(fixture.policyWorker(), job)).isPositive();
            }
            fixed.remove("schemaVersion");
            fixed.remove("authorizationRef");
            fixed.put("videos", fromSs(List.of(YoutubeRuntimeState.digest("video:" + VIDEO))));
            fixture.policyTable.policy = Map.copyOf(fixed);

            assertThat(fixture.deliver(fixture.policyWorker(), job)).isZero();
            assertThat(fixture.paths).isEmpty();
            assertThat(db.count("user_place_cards")).isZero();
        }
    }

    private static Map<String, AttributeValue> withField(Map<String, AttributeValue> policy, String key, AttributeValue value) {
        var result = new HashMap<>(policy);
        result.put(key, value);
        return Map.copyOf(result);
    }

    @Test
    void newPolicyReferenceAtPublicationRollsBackTheCardAndDoesNotRepeatAsk() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.usePublicPolicy("synthetic-coverage");
            fixture.video = newVideoId();
            var saves = new AtomicInteger();
            fixture.afterAutoSave = () -> {
                saves.incrementAndGet();
                fixture.replacePublicPolicy("replacement-coverage");
            };
            UUID job = fixture.admit(true);

            assertThat(fixture.deliver(fixture.policyWorker(), job)).isZero();
            assertThat(fixture.deliver(fixture.policyWorker(), job)).isZero();
            assertThat(saves).hasValue(1);
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            assertThat(fixture.queries).hasSize(1);
            assertThat(db.count("extraction_job_results")).isZero();
            assertThat(db.count("user_place_cards")).isZero();
            assertThat(db.count("saved_place_card_batch_requests")).isZero();
        }
    }

    private static String newVideoId() {
        return UUID.randomUUID().toString().substring(0, 11);
    }

    @ParameterizedTest
    @EnumSource(Scenario.class)
    void queueThroughAskAndNaverPreservesEvidenceAndExistingSavePolicy(Scenario scenario) throws Exception {
        try (var fixture = new Fixture()) {
            boolean hybrid = scenario != Scenario.MANUAL;
            boolean autoSave = scenario == Scenario.HYBRID;
            fixture.answer = switch (scenario) {
                case PARTIAL -> places(IntStream.rangeClosed(1, 12).mapToObj(i ->
                        row("카페" + i + " 성수점", "성수점", "서울 성동구", ADDRESS)).toList());
                case COMMON_REGION -> "서울 성수동에서 두 곳입니다. ① 카페봄 ② 빵집달 이상입니다.";
                case ROW_REGION -> places(List.of(Map.of("name", "카페봄", "region", "서울 성동구"),
                        Map.of("name", "빵집달")));
                default -> places(List.of(row("카페봄 성수점", "성수점", "서울 성동구", ADDRESS)));
            };
            fixture.providerNameOverride = switch (scenario) {
                case WRONG_BRANCH -> "카페봄 강남점";
                case SIMILAR_NAME -> "가짜카페봄 성수점";
                default -> null;
            };
            if (scenario == Scenario.DIFFERENT_BUILDING) fixture.providerAddress = "서울특별시 성동구 연무장길 82";
            UUID job = fixture.admit(hybrid);
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            var result = fixture.source(job);
            assertThat(result).as("job=%s, exchanges=%s, map=%s, pipeline=%s",
                    fixture.status(job), fixture.paths, fixture.queries, fixture.failures).isNotNull();
            var selection = fixture.durable.openYoutube(fixture.flow.owner, result.dataEpoch(), result.projection(),
                    NaverMapSaveIntegrationTest.deadline());
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            assertThat(selection.places()).hasSize(switch (scenario) {
                case PARTIAL -> 10;
                case COMMON_REGION, ROW_REGION -> 2;
                default -> 1;
            });
            assertThat(db.count("user_place_cards")).isEqualTo(autoSave ? 1 : 0);
            if (scenario == Scenario.COMMON_REGION) {
                assertThat(fixture.queries).containsExactly("카페봄", "빵집달");
                assertThat(selection.places()).allSatisfy(row -> {
                    assertThat(row.regionHint().value()).isNull();
                    assertThat(row.effectiveRegion()).isNull();
                });
            } else if (scenario == Scenario.ROW_REGION) {
                assertThat(fixture.queries).hasSize(2);
                assertThat(fixture.queries.getFirst()).isEqualTo("서울 카페봄");
                assertThat(fixture.queries.getLast()).isEqualTo("빵집달");
                assertThat(selection.places().getFirst().regionHint().value()).isEqualTo("서울 성동구");
                assertThat(selection.places().getFirst().effectiveRegion()).isNotNull();
                assertThat(selection.places().getLast().effectiveRegion()).isNull();
            } else {
                assertThat(selection.places().getFirst().branchHint().value()).isEqualTo("성수점");
            }
            if (scenario == Scenario.WRONG_BRANCH) {
                assertThat(selection.places().getFirst().recovery().nextAction()).isEqualTo("SELECT");
            }
            if (scenario == Scenario.SIMILAR_NAME || scenario == Scenario.DIFFERENT_BUILDING) {
                assertThat(selection.places().getFirst().lookup().candidates()).hasSize(1);
            }
            if (scenario == Scenario.PARTIAL) {
                assertThat(fixture.queries).hasSize(10);
                assertThat(selection.recovery().reason()).isEqualTo("SOURCE_INCOMPLETE");
            }
            if (hybrid) {
                var completion = new JdbcExtractionCompletionReader(db.jdbc, fixture.authority)
                        .read(fixture.flow.owner, result.dataEpoch(), job, SocialSourceContract.SOCIAL_V2).completion();
                assertThat(completion.outcome()).isEqualTo(autoSave
                        ? ExtractionCompletion.Outcome.AUTO_SAVED : ExtractionCompletion.Outcome.ACTION_REQUIRED);
            }
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            assertThat(fixture.normalizations).hasValue(scenario == Scenario.COMMON_REGION ? 1 : 0);
            if (autoSave) {
                assertThat(db.admin.sql("select source_event_key from pinpop.user_sources where platform='YOUTUBE'")
                        .query(String.class).single()).isEqualTo("YOUTUBE:" + VIDEO);
                assertThat(db.count("saved_place_card_batch_requests")).isOne();
                assertThat(db.count("place_reward_bindings")).isOne();
            }
        }
    }

    @Test
    void naverFailureProducesReadableRecoveryForAllFailedAndMixedResults() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.answer = places(List.of(Map.of("name", "실패카페")));
            UUID allFailed = fixture.admit(true);
            assertThat(fixture.deliver(fixture.worker(), allFailed)).isZero();
            assertThat(fixture.status(allFailed)).containsEntry("status", "FAILED")
                    .containsEntry("failure_code", "PLACE_PROVIDER_UNAVAILABLE");
            fixture.answer = places(List.of(row("카페봄 성수점", "성수점", "서울 성동구", ADDRESS),
                    Map.of("name", "실패카페")));
            UUID mixed = fixture.admit(true);
            assertThat(fixture.deliver(fixture.worker(), mixed)).isZero();
            assertThat(fixture.status(mixed)).containsEntry("status", "READY");
            for (UUID job : List.of(allFailed, mixed)) {
                var source = fixture.source(job);
                assertThat(source).isNotNull();
                var selection = fixture.durable.openYoutube(fixture.flow.owner, source.dataEpoch(), source.projection(),
                        NaverMapSaveIntegrationTest.deadline());
                assertThat(selection.lookupDiagnostic()).isNotNull();
                assertThat(selection.recovery()).isEqualTo(PlaceCandidateResolutionResponseV4.Recovery.NONE);
                var failed = selection.places().getLast();
                assertThat(failed.lookup().status()).isEqualTo(NaverPlaceLookup.Status.FAILED);
                assertThat(failed.recovery()).isEqualTo(PlaceCandidateResolutionResponseV4.Recovery.NONE);
                var completion = new JdbcExtractionCompletionReader(db.jdbc, fixture.authority)
                        .read(fixture.flow.owner, source.dataEpoch(), job, SocialSourceContract.SOCIAL_V2).completion();
                var reason = job.equals(allFailed) ? ExtractionCompletion.Reason.RECOVERY_REQUIRED : ExtractionCompletion.Reason.PARTIAL_RESULT;
                assertThat(completion).isEqualTo(ExtractionCompletion.action(ExtractionCompletion.Mode.HYBRID, reason));
            }
            assertThat(db.count("user_place_cards")).isZero();
        }
    }

    @Test
    void sourceResultAndCorrectedMapSearchSaveIndependentlyAndReplayWithoutAnExtraSource() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.answer = places(List.of(row("카페봄 성수점", "성수점", "서울 성동구", ADDRESS),
                    Map.of("name", "달빵집", "address_hint", ADDRESS)));
            UUID job = fixture.admit(false);
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            var result = fixture.source(job);
            UUID owner = fixture.flow.owner;
            var selection = fixture.durable.openYoutube(owner, result.dataEpoch(), result.projection(),
                    NaverMapSaveIntegrationTest.deadline());
            assertThat(selection.places().getLast().lookup().candidates()).isEmpty();
            fixture.flow.sourceAuthority.set(new NeutralProofAuthority.Source(URL, result.resultDigest(), result.expiresAt(),
                    selection.places().stream().map(row -> new NeutralProofAuthority.Entry(row.placeContextId(),
                            row.placeName().value(), row.branchHint().value(), row.addressHint().value(), row.regionHint().value(),
                            null, false)).toList()));
            var projected = fixture.durable.projectYoutube(owner, job, 1, result.resultDigest(), result.expiresAt(),
                    result.dataEpoch(), result.projection(), NaverMapSaveIntegrationTest.deadline());
            var candidate = selection.places().getFirst().lookup().candidates().getFirst();
            var context = new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT, job, 1);
            var selected = List.of(new NaverSelectionProofUseCase.Input(candidate.candidateId(), "pc-1", "AUTO", null, null));
            var proof = fixture.flow.proofs.composeYoutube(new NaverSelectionProofUseCase.Command(owner, context,
                    URL, null, projected.saveProof(), List.of(), selected, NaverMapSaveIntegrationTest.deadline()));
            var map = (NaverMapPlaceSearchUseCase.Response) fixture.flow.searches.search(new NaverMapPlaceSearchUseCase.Command(
                    owner, "빵집달 본점", NaverMapSaveIntegrationTest.deadline(), () -> false));
            var manual = (NaverPlaceCandidate) map.results().getFirst();
            var mapProof = fixture.flow.compose(map, manual);
            assertThat(manual.roadAddress()).isEqualTo(ADDRESS);
            assertThatThrownBy(() -> fixture.flow.proofs.composeYoutube(new NaverSelectionProofUseCase.Command(owner, context,
                    URL, null, projected.saveProof(), List.of(mapProof.saveProof()), selected, NaverMapSaveIntegrationTest.deadline())))
                    .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            var service = new SaveNaverPlaceBatchService(
                    new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc), fixture.flow.proofs, fixture.flow.access, fixture.flow.identities,
                    fixture.reader, fixture.durable, new JdbcExtractionSelectionAuthority(db.jdbc, () -> true, db.tx),
                    com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
            var comparison = service.compare(new SaveNaverPlaceBatchUseCase.Comparison(owner, URL, proof.saveProof(),
                    List.of(candidate.candidateId()), List.of(), NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2,
                    SocialSourceContract.SOCIAL_V2)).items().getFirst();
            var chosen = new SaveNaverPlaceBatchUseCase.Selection(candidate.candidateId(), null,
                    new SourceInformationChoice(comparison.expectedCardId(), comparison.expectedRevision(), SourceInformationChoice.Decision.AUTO));
            var command = new SaveNaverPlaceBatchUseCase.Command(owner, URL, proof.saveProof(), UUID.randomUUID().toString(),
                    List.of(chosen), NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2, false, SocialSourceContract.SOCIAL_V2);
            var saved = service.save(command);
            assertThat(service.save(command)).isEqualTo(saved);
            String manualKey = UUID.randomUUID().toString();
            var manualSaved = fixture.flow.save(mapProof, manual, manualKey);
            assertThat(fixture.flow.save(mapProof, manual, manualKey)).isEqualTo(manualSaved);
            assertThat(db.count("user_place_cards")).isEqualTo(2);
            assertThat(db.count("place_reward_bindings")).isEqualTo(2);
            assertThat(db.admin.sql("""
                    select link.card_id from pinpop.user_place_card_sources link
                    join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
                    where source.platform='YOUTUBE'
                    """).query(UUID.class).list()).containsExactly(saved.items().getFirst().cardId());
        }
    }

    @Test
    void twoReplicasDeferOneVideoAndRetainTheDispatchAcrossRedelivery() throws Exception {
        try (var fixture = new Fixture(); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            UUID first = fixture.admit(false);
            UUID next = fixture.admit(false);
            fixture.pauseQuestion = true;
            var one = fixture.worker();
            var two = fixture.worker();
            var active = threads.submit(() -> fixture.deliver(one, first));
            try {
                assertThat(fixture.questionStarted.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(fixture.deliver(two, next)).isEqualTo(60);
                assertThat(fixture.deliver(two, first)).isEqualTo(60);
                assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            } finally {
                fixture.resumeQuestion.countDown();
            }
            assertThat(active.get(15, TimeUnit.SECONDS)).isZero();
            assertThat(fixture.deliver(two, first)).isZero();
            assertThat(fixture.deliver(two, next)).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question", "metadata", "bootstrap", "question");
        }
    }

    @Test
    void ignoresAnIncompatiblePolicyAndDistinguishesIncompleteContentFromAnEmptyList() throws Exception {
        try (var fixture = new Fixture()) {
            UUID incompatible = fixture.admit(false);
            fixture.policyVersion = "incompatible-fixture-policy";
            assertThat(fixture.deliver(fixture.worker(), incompatible)).isZero();
            assertThat(fixture.status(incompatible)).containsEntry("failure_code", "SOURCE_UNAVAILABLE");
            assertThat(fixture.paths).isEmpty();

            fixture.policyVersion = YoutubeWorkerSession.POLICY_VERSION;
            UUID incomplete = fixture.admit(false);
            fixture.answer = "영상에 나온 장소를 정리해 드릴게요.";
            assertThat(fixture.deliver(fixture.worker(), incomplete)).isZero();
            assertThat(fixture.status(incomplete)).containsEntry("failure_code", "RESULT_INVALID");

            UUID empty = fixture.admit(true);
            fixture.answer = places(List.of());
            assertThat(fixture.deliver(fixture.worker(), empty)).isZero();
            assertThat(fixture.status(empty)).containsEntry("status", "NO_CANDIDATE");
            UUID epoch = fixture.flow.access.state(fixture.flow.owner).dataEpoch();
            var result = new JdbcExtractionJobResultService(db.jdbc, fixture.cipher, JSON, true).withNaverAuthority(fixture.authority);
            assertThat(result.loadV3(fixture.flow.owner, empty, epoch, SocialSourceContract.SOCIAL_V2))
                    .isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_EMPTY));
            var completion = new JdbcExtractionCompletionReader(db.jdbc, fixture.authority)
                    .read(fixture.flow.owner, epoch, empty, SocialSourceContract.SOCIAL_V2).completion();
            assertThat(completion).isEqualTo(ExtractionCompletion.action(ExtractionCompletion.Mode.HYBRID,
                    ExtractionCompletion.Reason.NO_CANDIDATE));
            assertThat(db.count("extraction_job_results")).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question", "metadata", "bootstrap", "question");
            assertThat(fixture.queries).isEmpty();
        }
    }

    @Test
    void lostQuestionResponseIsNeverDispatchedAgainByAnotherWorker() throws Exception {
        try (var fixture = new Fixture()) {
            UUID job = fixture.admit(true);
            fixture.loseQuestionResponse = true;
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            assertThat(fixture.queries).isEmpty();
            assertThat(fixture.status(job)).containsEntry("status", "FAILED")
                    .containsEntry("failure_code", "PROCESSING_OUTCOME_UNKNOWN").containsEntry("attempt_count", 1);
            assertThat(db.count("user_place_cards")).isZero();
        }
    }

    @Test
    void withdrawnPermissionDuringQuestionPreventsLookupAndPublication() throws Exception {
        try (var fixture = new Fixture(); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            UUID job = fixture.admit(true);
            fixture.pauseQuestion = true;
            var active = threads.submit(() -> fixture.deliver(fixture.worker(), job));
            try {
                assertThat(fixture.questionStarted.await(10, TimeUnit.SECONDS)).isTrue();
                fixture.authorized.set(false);
            } finally {
                fixture.resumeQuestion.countDown();
            }
            assertThat(active.get(15, TimeUnit.SECONDS)).isZero();
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "question");
            assertThat(fixture.queries).isEmpty();
            assertThat(db.count("extraction_job_results")).isZero();
            assertThat(db.count("user_place_cards")).isZero();
        }
    }

    @Test
    void startedJobRedeliveredAfterDeadlineCannotBeRetried() throws Exception {
        try (var fixture = new Fixture()) {
            UUID job = fixture.admit(true);
            var store = fixture.store();
            var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
            assertThat(store.admitProviderDispatch(lease)).isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
            db.admin.sql("""
                    update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes',
                        created_at=created_at-interval '16 minutes',processing_deadline_at=processing_deadline_at-interval '16 minutes',
                        expires_at=expires_at-interval '16 minutes',tombstone_expires_at=tombstone_expires_at-interval '16 minutes',
                        lease_until=lease_until-interval '16 minutes',provider_dispatch_started_at=provider_dispatch_started_at-interval '16 minutes'
                    where id=:job
                    """).param("job", job).update();
            assertThat(fixture.deliver(fixture.worker(), job)).isZero();
            assertThat(fixture.status(job)).containsEntry("status", "FAILED")
                    .containsEntry("failure_code", "PROCESSING_DEADLINE_EXCEEDED").containsEntry("attempt_count", 1);
            assertThat(fixture.admit(ExtractionJobOperation.RETRY, job, null, true))
                    .isEqualTo(new ExtractionJobStore.Rejected(ExtractionJobUseCase.Reason.RETRY_NOT_ALLOWED));
            assertThat(db.count("extraction_jobs")).isOne();
            assertThat(fixture.paths).isEmpty();
        }
    }

    @Test
    void expiredSessionDefersQueuedVideoAndReplacementDoesNotReviveAnExpiredJob() throws Exception {
        try (var fixture = new Fixture()) {
            UUID original = fixture.admit(false);
            UUID queued = fixture.admit(false);
            var worker = fixture.worker();
            fixture.loggedOut = true;
            assertThat(fixture.deliver(worker, original)).isZero();
            assertThat(fixture.deliver(fixture.worker(), queued)).isEqualTo(60);
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap");
            UUID instagram = ((ExtractionJobStore.Accepted) fixture.admit(ExtractionJobOperation.HOST_CREATE, null,
                    INSTAGRAM_URL, false)).job().jobId();
            assertThat(fixture.deliver(fixture.worker(), instagram)).isZero();
            assertThat(fixture.instagramPreparations).containsExactly(INSTAGRAM_URL);
            assertThat(fixture.status(queued)).containsEntry("status", "QUEUED").containsEntry("attempt_count", 0);
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap");
            db.admin.sql("""
                    update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes',
                        created_at=created_at-interval '16 minutes',processing_deadline_at=processing_deadline_at-interval '16 minutes',
                        expires_at=expires_at-interval '16 minutes',tombstone_expires_at=tombstone_expires_at-interval '16 minutes'
                    where id=:job
                    """).param("job", queued).update();
            fixture.loggedOut = false;
            fixture.paused.set(false);
            assertThat(fixture.deliver(worker, queued)).isZero();
            assertThat(fixture.deliver(worker, original)).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap");
            assertThat(fixture.deliver(worker, fixture.admit(false))).isZero();
            assertThat(fixture.paths).containsExactly("metadata", "bootstrap", "metadata", "bootstrap", "question");
        }
    }

    private static Map<String, String> row(String name, String branch, String region, String address) {
        return Map.of("name", name, "branch_hint", branch, "region", region, "address_hint", address);
    }

    private static String places(List<Map<String, String>> rows) {
        return JSON.writeValueAsString(Map.of("places", rows));
    }

    private static void respond(HttpExchange exchange, String response) throws IOException {
        try (exchange) {
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final NaverMapSaveIntegrationTest.Flow flow = new NaverMapSaveIntegrationTest.Flow(db, true, null, true);
        final com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority = ExtractionAutomaticSaveIntegrationTest.authority(flow);
        final AesGcmExtractionDataCipher cipher = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32]), "fixture", new SecureRandom());
        final InMemoryExtractionDigestKeys keys = new InMemoryExtractionDigestKeys(Map.of("fixture", new byte[32]), "fixture");
        final NaverExtractionSourceService reader = new NaverExtractionSourceService(
                new JdbcExtractionJobResultService(db.jdbc, cipher, JSON, true).withNaverAuthority(authority), authority);
        final JdbcExtractionJobStore admissions = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, keys)
                .withNaverAuthority(authority).withAutomaticSaveAvailable(() -> true).withYoutubeAdmission(() ->
                    new YoutubeAdmissionPolicy() {
                        public boolean ready() { return true; }
                        public boolean permits(UUID owner, Instant acceptedAt) { return flow.owner.equals(owner); }
                    });
        final NaverDurableSourceService durable = new NaverDurableSourceService(flow.access, flow.proofs, Clock.systemUTC());
        final NaverSourceResolutionService candidates;
        final YoutubeAskHttpExchange provider;
        final PolicyTable policyTable = new PolicyTable();
        final DynamoYoutubeRuntimeState runtimeState = new DynamoYoutubeRuntimeState(policyTable, "pinpop-dev-youtube-runtime");
        final AtomicBoolean paused = new AtomicBoolean();
        final AtomicBoolean authorized = new AtomicBoolean(true);
        final AtomicInteger normalizations = new AtomicInteger();
        final List<String> paths = new CopyOnWriteArrayList<>();
        final List<String> instagramPreparations = new CopyOnWriteArrayList<>();
        final List<String> queries = new CopyOnWriteArrayList<>();
        final List<String> failures = new CopyOnWriteArrayList<>();
        final CountDownLatch questionStarted = new CountDownLatch(1);
        final CountDownLatch resumeQuestion = new CountDownLatch(1);
        volatile String answer = places(List.of(row("카페봄 성수점", "성수점", "서울 성동구", ADDRESS)));
        volatile String policyVersion = YoutubeWorkerSession.POLICY_VERSION;
        volatile String providerNameOverride;
        volatile String providerAddress = ADDRESS;
        volatile String video = VIDEO;
        volatile String privacyStatus = "public";
        volatile boolean askSupported = true;
        Runnable afterAutoSave = () -> { };
        volatile boolean loggedOut;
        volatile boolean pauseQuestion;
        volatile boolean loseQuestionResponse;

        Fixture() throws Exception {
            db.admin.sql("update pinpop.youtube_admission_state set enabled=true where singleton").update();
            db.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 day' where singleton").update();
            URI origin = URI.create("http://127.0.0.1:" + flow.server.getAddress().getPort());
            flow.server.createContext("/youtube/v3/videos", exchange -> {
                paths.add("metadata");
                respond(exchange, """
                        {"items":[{"id":"%s","status":{"privacyStatus":"%s"},
                         "snippet":{"liveBroadcastContent":"none"},"contentDetails":{}}]}
                        """.formatted(video, privacyStatus));
            });
            flow.server.createContext("/youtubei/v1/next", exchange -> {
                paths.add("bootstrap");
                var bootstrap = (ObjectNode) JSON.readTree(READY.replace(VIDEO, video));
                ((ObjectNode) bootstrap.path("responseContext").path("mainAppWebResponseContext"))
                        .put("loggedOut", loggedOut);
                if (!askSupported) bootstrap.putArray("engagementPanels");
                respond(exchange, bootstrap.toString());
            });
            flow.server.createContext("/youtubei/v1/get_panel", exchange -> {
                paths.add("question");
                questionStarted.countDown();
                try {
                    if (pauseQuestion && !resumeQuestion.await(10, TimeUnit.SECONDS)) throw new IOException("Fixture timeout");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                if (loseQuestionResponse) {
                    try (exchange) {
                        exchange.sendResponseHeaders(200, 50);
                        exchange.getResponseBody().write('{');
                    }
                    return;
                }
                var body = JSON.createObjectNode();
                body.putObject("onResponseReceivedCommand").putObject("listMutationCommand")
                        .putObject("youChatItemViewModel").putObject("text").put("content", answer);
                respond(exchange, body.toString());
            });
            flow.server.removeContext("/search/v1/local");
            flow.server.createContext("/search/v1/local", exchange -> {
                String query = List.of(exchange.getRequestURI().getRawQuery().split("&")).stream()
                        .filter(parameter -> parameter.startsWith("query=")).findFirst().orElseThrow().substring(6);
                String name = URLDecoder.decode(query, StandardCharsets.UTF_8);
                queries.add(name);
                if (name.contains("실패카페")) {
                    try (exchange) { exchange.sendResponseHeaders(500, -1); }
                    return;
                }
                if (name.contains("달빵집")) {
                    respond(exchange, "{\"total\":0,\"items\":[]}");
                    return;
                }
                String providerName = providerNameOverride != null ? providerNameOverride
                        : name.contains("카페") ? name.substring(name.indexOf("카페")) : name;
                respond(exchange, JSON.writeValueAsString(Map.of("total", 1, "items", List.of(Map.of(
                        "title", providerName, "roadAddress", providerAddress, "address", "", "category", "카페,디저트>카페",
                        "mapx", "1270541110", "mapy", "375445880", "link", "")))));
            });
            var context = JSON.createObjectNode();
            context.putObject("client").put("clientName", "WEB").put("clientVersion", "fixture");
            var session = new YoutubeAskHttpExchange.Session("SAPISID=synthetic-test-value", context, Map.of());
            provider = ReflectionUtils.accessibleConstructor(YoutubeAskHttpExchange.class, HttpClient.class,
                    URI.class, URI.class, String.class, YoutubeAskHttpExchange.Session.class, Clock.class)
                    .newInstance(HttpClient.newHttpClient(), origin, origin, "fixture", session, Clock.systemUTC());
            var nav = new NaverDiscoveryAdapter(flow.transport, new NaverDiscoveryAdapter.Endpoints(
                    origin.resolve("/search/v1/local"), origin.resolve("/map-geocode/v2/geocode"), origin.resolve("/extract")),
                    new NaverDiscoveryAdapter.Credentials("local-fixture", "fixture", null, null, null), Map.of());
            candidates = new NaverSourceResolutionService(null, null, null, null, () -> true, () -> true, flow.coordinator,
                    new NaverEntryDiscoveryService(new NaverDiscoveryDispatcher(nav, flow.coordinator)),
                    flow.access, flow.identities, Clock.systemUTC());
        }

        RunStructuredPromptResult normalizer(RunStructuredPromptCommand command) {
            assertThat(command.input().text()).isEqualTo(answer).doesNotContain(URL, VIDEO);
            assertThat(command.recoveryPolicy()).isEqualTo(RunStructuredPromptCommand.RecoveryPolicy.NONE);
            assertThat(command.dispatchAllowed().getAsBoolean()).isTrue();
            var admitted = (StageAdmissionResult.Granted) flow.coordinator.acquireStage(new StageAdmissionCommand(
                    command.admissionLease(), ProviderStage.GEMINI, command.admissionLease().deadlineNanos(), () -> false));
            try (var permit = admitted.lease()) {
                permit.bindExecutionOwner();
                permit.recordDispatch(1);
                normalizations.incrementAndGet();
                assertThatThrownBy(() -> permit.recordDispatch(2)).isInstanceOf(IllegalStateException.class);
                permit.complete("SUCCEEDED", "PROVIDER_TERMINAL");
            }
            String normalized = places(List.of(Map.of("name", "카페봄"), Map.of("name", "빵집달")));
            var observation = new ModelInvocationObservation("youtube-ask-text-normalization", "youtube-ask-text-v1",
                    "gemini-fixture", "sha256:" + "0".repeat(64), "sha256:" + "0".repeat(64), 1,
                    ModelInvocationLatencyBucket.LT_100_MS, ModelInvocationOutcome.SUCCEEDED, null, null, null, null, null);
            return new RunStructuredPromptResult.Succeeded(normalized, observation);
        }

        UUID admit(boolean hybrid) {
            String submitted = "https://www.youtube.com/watch?v=" + video;
            return ((ExtractionJobStore.Accepted) admit(ExtractionJobOperation.HOST_CREATE, null, submitted, hybrid)).job().jobId();
        }

        ExtractionJobStore.Admission admit(ExtractionJobOperation operation, UUID parent, String url, boolean hybrid) {
            UUID session = UUID.randomUUID();
            UUID request = UUID.randomUUID();
            db.admin.sql("""
                    insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,
                        last_refreshed_at,idle_expires_at,absolute_expires_at)
                    values(:id,:owner,:family,'NATIVE','ACTIVE',now()-interval '1 hour',now()-interval '1 hour',
                        now(),now()+interval '1 day',now()+interval '7 days')
                    """).param("id", session).param("owner", flow.owner).param("family", UUID.randomUUID()).update();
            var input = new ExtractionJobRequestDigests.CallerInput(flow.owner, request, operation,
                    parent, url, null, null, null, ExtractionResultProfile.NAVER_V1, hybrid);
            return admissions.admit(new ExtractionJobStore.AdmissionCommand(flow.owner, session, request, operation,
                    parent, url, url, null, null, null, null, input, null, Instant.now(), true, false, true, SocialSourceContract.SOCIAL_V2));
        }

        JdbcExtractionJobWorkerStore store() {
            return new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, keys, JSON, true)
                    .withYoutubeSupport(true).withNaverAuthority(authority).withYoutubeBudget(() -> true).withNaverBudget(() -> true)
                    .withAutoSave(ExtractionAutomaticSaveIntegrationTest.automaticPort(db, cipher, flow, durable,
                            service -> command -> {
                                var saved = service.save(command);
                                afterAutoSave.run();
                                return saved;
                            }, ScheduleSharedEnrichmentUseCase.disabled(), null));
        }

        void usePublicPolicy(String reference) {
            replacePublicPolicy(reference);
            admissions.withYoutubeAdmission(() -> YoutubeSessionRuntimeTest.admission(runtimeState));
        }

        void replacePublicPolicy(String reference) {
            policyTable.policy = Map.of("pk", fromS("policy"), "sk", fromS("active"), "schemaVersion", fromN("2"),
                    "authorizationRef", fromS(reference), "expiresAt", fromS(Instant.now().plusSeconds(3600).toString()),
                    "owners", fromSs(List.of(YoutubeRuntimeState.digest("owner:" + flow.owner))), "normalizeText", fromBool(false));
        }

        ExtractionJobWorkerService policyWorker() {
            return worker(YoutubeSessionRuntimeTest.withSyntheticAsk(runtimeState, provider));
        }

        ExtractionJobWorkerService worker() {
            return worker(() -> paused.get() ? Optional.empty() : Optional.of(new YoutubeWorkerSession.Attempt() {
                public String policyVersion() { return policyVersion; }
                public YoutubeAskAcquisitionUseCase acquisition(YoutubeWorkerSession.AcquisitionContext context) {
                    var normalization = new YoutubeAskTextNormalizationBridge(Fixture.this::normalizer,
                            "gemini-fixture", context.requestId(), new ModelInferenceSession() {}, context.admission(),
                            context.cancelled()::getAsBoolean, context.permitted());
                    return new YoutubeAskAcquisitionService(provider, new YoutubeAskPlaceReader(), normalization, System::nanoTime);
                }
                public boolean permits(UUID owner, Instant acceptedAt, String videoId) {
                    return flow.owner.equals(owner) && VIDEO.equals(videoId) && !paused.get() && authorized.get();
                }
                public boolean unrestrictedAccess(String videoId) { return VIDEO.equals(videoId); }
                public void expired() { paused.set(true); }
            }));
        }

        private ExtractionJobWorkerService worker(YoutubeWorkerSession session) {
            var prepare = new PrepareNaverPlaceCandidatesUseCase() {
                public Prepared prepareNaver(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command) {
                    instagramPreparations.add(command.rawUrl());
                    return new Prepared(new ResolveNaverPlaceCandidatesUseCase.Unavailable(false), List.of(), null, List.of());
                }
                public YoutubePrepared prepareYoutube(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
                        YoutubeSelectionSource source, YoutubeAcquisition acquire) {
                    return candidates.prepareYoutube(owner, epoch, command, source, acquire);
                }
            };
            return new ExtractionJobWorkerService(store(), command -> {
                throw new AssertionError("Legacy source processing is outside this fixture");
            }, Clock.systemUTC()).withNaver(prepare, durable).withObservation(new ExtractionJobObservation() {
                public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long elapsedNanos) { }
                public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason, WorkerPhase phase,
                        WorkerCause cause, FailureLocation location) {
                    failures.add(reason + " " + phase + " " + cause + " " + location);
                }
            }).withYoutube(session, new JdbcYoutubeWorkerSlot(db.runtimeData));
        }

        int deliver(ExtractionJobWorkerService worker, UUID job) {
            var codec = new ExtractionJobMessageCodec();
            return new SqsExtractionJobConsumer(codec, worker).handle(new String(codec.encode(job), StandardCharsets.UTF_8));
        }

        Map<String, Object> status(UUID job) {
            return db.admin.sql("select status,failure_code,attempt_count from pinpop.extraction_jobs where id=:job")
                    .param("job", job).query().singleRow();
        }

        com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.Source source(UUID job) {
            UUID epoch = flow.access.state(flow.owner).dataEpoch();
            return reader.readSource(flow.owner, epoch, job, 1,
                    NaverMapSaveIntegrationTest.deadline(), SocialSourceContract.SOCIAL_V2);
        }

        @Override public void close() { flow.close(); }
    }

    private static final class PolicyTable implements DynamoDbClient {
        private volatile Map<String, AttributeValue> policy = Map.of();
        private AttributeValue sessionStatus;
        private AwsCredentialsProvider credentials;

        @Override public String serviceName() { return SERVICE_NAME; }
        @Override public void close() { }

        @Override public GetItemResponse getItem(GetItemRequest request) {
            if (credentials != null) {
                credentials.resolveCredentials();
                assertThat(request.tableName()).isEqualTo("pinpop-dev-youtube-runtime");
            }
            assertThat(request.consistentRead()).isTrue();
            var row = switch (request.key().get("pk").s()) {
                case "policy" -> policy;
                case "session" -> sessionStatus == null ? Map.<String, AttributeValue>of() : Map.of("status", sessionStatus);
                default -> throw new AssertionError("Unexpected policy table read");
            };
            return GetItemResponse.builder().item(row).build();
        }

        @Override public UpdateItemResponse updateItem(UpdateItemRequest request) {
            if (credentials != null) {
                credentials.resolveCredentials();
                assertThat(request.tableName()).isEqualTo("pinpop-dev-youtube-runtime");
            }
            assertThat(request.key().get("pk").s()).isEqualTo("session");
            var values = request.expressionAttributeValues();
            sessionStatus = values.containsKey(":expected") ? values.get(":running") : values.get(":next");
            return UpdateItemResponse.builder().build();
        }
    }
}
