package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.application.service.scheduling.PlaceEnrichmentSchedulingService;
import com.pinpop.placeenrichment.application.service.outbox.*;
import com.pinpop.placeenrichment.bootstrap.outbox.JdbcPlaceEnrichmentOutboxTransactions;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryPolicy;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.placeenrichment.infrastructure.messaging.*;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.worker.messaging.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.*;
import com.pinpop.savedplacecard.domain.query.libraryv2.*;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.*;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.application.service.query.SavedPlaceCardDetailV2QueryService;
import com.pinpop.savedplacecard.bootstrap.persistence.TransactionalSavedPlaceCardBatchUseCase;
import com.pinpop.savedplacecard.bootstrap.query.TransactionTemplateSavedPlaceCardReadTransaction;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;
import com.pinpop.savedplacecard.infrastructure.query.*;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.JdbcSavedPlaceLibraryQueryAdapter;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Credential-free production transaction, relay, manual ACK, worker, owner read and HTTP projection. */
class MapFirstServiceFlowIntegrationTest {
	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000801");
	private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000802");
	private static final ObjectMapper JSON = JsonMapper.builder().build();
	private static PostgreSQLContainer postgres;
	private static DataSource dataSource;
	private static JdbcClient jdbc;
	private static TransactionTemplate writes;
	private static JdbcPlaceEnrichmentPersistenceAdapter persistence;
	private static ConfigurableApplicationContext app;
	private static int port;
	private static final String MAP_BODY = """
			# 카카오맵 본문
			## 장소 기본정보
			합성카페 성수점
			주소 서울 성동구 예시로 7
			메뉴 아메리카노 5,000원
			주차 불가
			영업시간 매일 10:00~20:00 / 매일 10:00~21:00
			## 리뷰
			조용한 분위기, 혼자 방문하기 좋음
			""";
	private static final String SECOND_MAP_BODY = MAP_BODY.replace("성수점", "을지로점")
			.replace("아메리카노 5,000원", "카페라테 6,000원").replace("혼자 방문하기 좋음", "단체 방문하기 좋음");

	@BeforeAll static void start() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
				.withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString());
		postgres.start();
		dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of("V1__initialize_pinpop_schema.sql", "V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql", "V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql", "V6__add_place_enrichment_pipeline.sql",
					"V7__add_user_place_visit_plan_and_records.sql", "V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql"))
				try (var statement = connection.createStatement()) {
					statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", migration)));
				}
		}
		jdbc = JdbcClient.create(dataSource); writes = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		persistence = new JdbcPlaceEnrichmentPersistenceAdapter(jdbc);
		for (UUID owner : List.of(OWNER, OTHER)) jdbc.sql("insert into pinpop.auth_users (id, status, created_at, updated_at) values (:id, 'ACTIVE', transaction_timestamp(), transaction_timestamp())").param("id", owner).update();
		// Populate V10 before the forward migration: old admission/checkpoint remain profile1.
		var legacy = saveUseCase(1).save(new com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand(OWNER, "proof", List.of("candidate-1"), UUID.randomUUID().toString()));
		assertThat(legacy).isInstanceOf(com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Saved.class);
		var oldJob = jdbc.sql("select id from pinpop.place_enrichment_jobs").query(UUID.class).single();
		var oldLease = writes.execute(ignored -> persistence.claimDue(oldJob, UUID.randomUUID(), UUID.randomUUID()).orElseThrow());
		var oldContext = new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext(oldJob, oldLease.job().processingFence(), oldLease.job().processingToken());
		var receipts = new com.pinpop.placeenrichment.infrastructure.persistence.JdbcResearchSubmissionAdapter(jdbc);
		assertThat(writes.execute(ignored -> receipts.reserve(oldContext, new byte[32])).maySubmit()).isTrue();
		assertThat(writes.<Boolean>execute(ignored -> receipts.accepted(oldContext, "synthetic-legacy-checkpoint"))).isTrue();
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", "V18__add_map_first_enrichment_profile.sql")));
            // This text-flow fixture uses V1-V10, V18 and V25. Full Flyway/runtime ACL is checked by ImageWorkerRecoveryIntegrationTest.
            statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", "V25__add_provider_place_images.sql")));
			statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", "V28__add_map_first_natural_description.sql")));
		}
		assertThat(persistence.find(oldJob, false).orElseThrow().enrichmentVersion()).isOne();
		assertThat(writes.execute(ignored -> receipts.reserve(oldContext, new byte[32])).requestId()).isEqualTo("synthetic-legacy-checkpoint");
		// Keep old rows, but don't publish a processing legacy job during the new-profile test.
		jdbc.sql("update pinpop.place_enrichment_outbox set status = 'PUBLISHED', published_at = date_trunc('second', transaction_timestamp()) where job_id = :job").param("job", oldJob).update();
		app = new SpringApplicationBuilder(ApiFixture.class).web(WebApplicationType.SERVLET).profiles("api").run(
				"--server.port=0", "--pinpop.saved-place-card-detail-v2.enabled=true", "--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost",
				"--PINPOP_AUTH_TERMS_VERSION=terms-v1", "--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1");
		port = ((WebServerApplicationContext) app).getWebServer().getPort();
	}
	@AfterAll static void stop() { if (app != null) app.close(); if (postgres != null) postgres.stop(); }

	@Test void newerPendingProcessingAndFailedProfileDoesNotHideUsableLegacyDetailOrSearch() throws Exception {
		var oldJob = jdbc.sql("select j.id from pinpop.place_enrichment_jobs j join pinpop.provider_places p on p.id = j.provider_place_fk where p.provider_place_id = '111'").query(UUID.class).single();
		var old = persistence.find(oldJob, false).orElseThrow();
		Instant now = jdbc.sql("select date_trunc('second', transaction_timestamp())").query(Instant.class).single();
		var citation = new com.pinpop.placeenrichment.domain.research.ResearchFact.Citation(
				com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind.GENERAL_WEB_PAGE,
				com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod.TAVILY_SEARCH,
				"https://example.org/legacy-menu", "합성 메뉴", null, now);
		var fact = new com.pinpop.placeenrichment.domain.research.ResearchFact(
				new com.pinpop.placeenrichment.domain.research.ResearchFact.SignatureFeature("말차", com.pinpop.placeenrichment.domain.research.ResearchFact.Predicate.SELLS), List.of(citation));
		var research = new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result(
				new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult(com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus.AVAILABLE, List.of(fact), null, false, false),
				new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult(com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus.NOT_FOUND, List.of(), null, false, false));
		var aggregate = new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(), UUID::randomUUID)
				.create(old, research, com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus.READY, null, now).aggregate();
		assertThat(writes.<Boolean>execute(ignored -> persistence.persist(new com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult(
				oldJob, old.processingFence(), old.processingToken(), com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus.SUCCEEDED, null, aggregate)))).isTrue();
		UUID card = jdbc.sql("select id from pinpop.user_place_cards where provider_place_fk = :place").param("place", old.providerPlaceId()).query(UUID.class).single();
		var next = writes.execute(ignored -> persistence.schedule(new com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand(old.providerPlaceId(), UUID.randomUUID(), UUID.randomUUID(), 2)));
		jdbc.sql("update pinpop.place_enrichment_outbox set status = 'PUBLISHED', published_at = date_trunc('second', transaction_timestamp()) where job_id = :job").param("job", next.jobId()).update();
		assertLegacyStillVisible(card);
		var lease = writes.execute(ignored -> persistence.claimDue(next.jobId(), UUID.randomUUID(), UUID.randomUUID()).orElseThrow());
		assertLegacyStillVisible(card);
		assertThat(writes.<Boolean>execute(ignored -> persistence.markFailed(new com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition(
				next.jobId(), lease.job().processingFence(), lease.job().processingToken(), com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus.FAILED_PERMANENT,
				com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason.PROVIDER_RESPONSE_INVALID,
				com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason.PROVIDER_PERMANENT_FAILURE)))).isTrue();
		assertLegacyStillVisible(card);
	}

	private static void assertLegacyStillVisible(UUID card) throws Exception {
		var legacy = get(HttpClient.newHttpClient(), "/api/v2/saved-place-cards/" + card, "owner", null);
		assertThat(legacy.statusCode()).isEqualTo(200);
		assertThat(legacy.body()).contains("말차", "READY").doesNotContain("mapFirstEnrichment");
		var selected = JSON.readTree(get(HttpClient.newHttpClient(), "/api/v2/saved-place-cards/" + card, "owner", "map-first-v1").body());
		assertThat(selected.get("mapFirstEnrichment").isNull()).isTrue();
		assertLibraryKeyword(OWNER, "말차", card);
		writes.executeWithoutResult(ignored -> {
			var repository = new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(jdbc);
			assertThat(repository.keywords(OWNER, card).keywords()).containsExactly("말차");
			var query = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(OWNER, "말차", "말차",
					com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category.ALL, false,
					com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution.ALL,
					com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.RECENT, 20, null);
			assertThat(repository.count(query, null, null).counts().total()).isOne();
		});
	}

	@Test void httpSaveThroughRabbitAndWorkerCommitsBeforeAckAndReturnsReadyWithWarnings() throws Exception {
		HttpClient client = HttpClient.newHttpClient();
		var saved = client.send(HttpRequest.newBuilder(uri("/api/v1/saved-place-cards/batch"))
				.header("Authorization", "Bearer owner").header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"saveProof\":\"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA\",\"selectedCandidateIds\":[\"candidate-1\",\"candidate-2\"],\"idempotencyKey\":\"" + UUID.randomUUID() + "\"}")).build(), HttpResponse.BodyHandlers.ofString());
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(saved.body()).get("items")).hasSize(2);
		UUID card = UUID.fromString(JSON.readTree(saved.body()).get("items").get(0).get("cardId").stringValue());
		UUID secondCard = UUID.fromString(JSON.readTree(saved.body()).get("items").get(1).get("cardId").stringValue());
		UUID job = jdbc.sql("select j.id from pinpop.place_enrichment_jobs j join pinpop.provider_places p on p.id = j.provider_place_fk where j.enrichment_version = 2 and p.provider_place_id = '987654321'").query(UUID.class).single();
		UUID secondJob = jdbc.sql("select j.id from pinpop.place_enrichment_jobs j join pinpop.provider_places p on p.id = j.provider_place_fk where j.enrichment_version = 2 and p.provider_place_id = '987654322'").query(UUID.class).single();
		assertThat(secondJob).isNotEqualTo(job);
		assertThat(jdbc.sql("select count(*) from pinpop.place_enrichment_outbox where job_id = :job and status = 'PENDING'").param("job", job).query(Integer.class).single()).isOne();
		String detailPath = "/api/v2/saved-place-cards/" + card;
		assertThat(JSON.readTree(get(client, detailPath, "owner", "map-first-v1").body()).get("mapFirstEnrichment").isNull()).isTrue();
		var calls = new AtomicInteger(); var modelCalls = new AtomicInteger(); var descriptionCalls = new AtomicInteger();
        var returnedAcks = new AtomicInteger(); var descriptionInputs = new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();
        var captured = new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();
        var imageCalls = new AtomicInteger();
        var imageRuns = new java.util.concurrent.CopyOnWriteArrayList<com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort.Run>();
        var uploads = new java.util.concurrent.ConcurrentHashMap<String,byte[]>();
        var imageEvents = new java.util.concurrent.CopyOnWriteArrayList<com.pinpop.placeimage.application.port.out.ImageCollectionObserver.Event>();
        var imageRepository = new com.pinpop.placeimage.bootstrap.database.TransactionalImageRepository(
            new com.pinpop.placeimage.infrastructure.persistence.JdbcImageRepository(jdbc),new JdbcTransactionManager(dataSource));
        var png = new java.io.ByteArrayOutputStream();
        var synthetic = new java.awt.image.BufferedImage(32,24,java.awt.image.BufferedImage.TYPE_INT_RGB);
        synthetic.setRGB(16,12,0x008000);javax.imageio.ImageIO.write(synthetic,"png",png);
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/extract", exchange -> {
			calls.incrementAndGet(); JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes()); captured.add(request);
			String url = request.get("urls").get(0).stringValue(); boolean second = url.endsWith("987654322");
			String content = second ? SECOND_MAP_BODY : MAP_BODY + "\n![정원](https://images.example.org/body.jpg?signature=integration-sentinel)";
            var images = second ? List.of("https://images.example.org/failed.jpg?signature=integration-sentinel",
                "https://images.example.org/fallback.jpg?signature=integration-sentinel")
                : List.of("https://images.example.org/not-used-fallback.jpg?signature=integration-sentinel");
            byte[] body = JSON.writeValueAsBytes(Map.of("results", List.of(Map.of("url", url, "title", second ? "합성카페 을지로점" : "합성카페 성수점",
                "raw_content",content,"images",images)), "failed_results", List.of(), "usage", Map.of("credits", 2)));
			exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
		}); server.start();
		try (var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start(); var connectionFactory = new CachingConnectionFactory(rabbit.getHost(), rabbit.getAmqpPort());
			connectionFactory.setUsername(rabbit.getAdminUsername()); connectionFactory.setPassword(rabbit.getAdminPassword());
			try (var transport = new JdkTavilyHttpTransport(HttpClient.newHttpClient()); var publisher = new RabbitPlaceEnrichmentPublisher(connectionFactory);
                var codec = new com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec()) {
				var admin = new RabbitAdmin(connectionFactory);
				for (var item : RabbitPlaceEnrichmentTopology.declarables().getDeclarables()) {
					if (item instanceof org.springframework.amqp.core.Exchange exchange) admin.declareExchange(exchange);
					else if (item instanceof org.springframework.amqp.core.Queue queue) admin.declareQueue(queue);
					else if (item instanceof org.springframework.amqp.core.Binding binding) admin.declareBinding(binding);
				}
				new PlaceEnrichmentOutboxRelayService(new JdbcPlaceEnrichmentOutboxTransactions(persistence, writes), publisher, PlaceEnrichmentObservation.noop()).runOnce();
				var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
				RunStructuredPromptUseCase model = command -> {
					boolean writing = command.profile().profileId().equals("place-map-first-description");
                    if (writing) descriptionCalls.incrementAndGet();
                    else { int modelCall = modelCalls.incrementAndGet(); assertThat(calls).hasValue(modelCall); }
					boolean second = command.input().text().contains("단체 방문하기 좋음");
					assertThat(command.input().text()).doesNotContain(second ? "혼자 방문하기 좋음" : "단체 방문하기 좋음");
					assertThat(command.profile().modelId()).isEqualTo("gemini-3.5-flash-lite");
					assertThat(command.profile().responseSchemaJson()).doesNotContain("maxItems", "minItems", "maxLength", "minLength");
					var leaseResult = coordinator.acquireStage(new StageAdmissionCommand(command.admissionLease(), ProviderStage.GEMINI,
							System.nanoTime() + command.remainingBudget().toNanos(), () -> false));
					assertThat(leaseResult).isInstanceOf(StageAdmissionResult.Granted.class);
					try (var stage = ((StageAdmissionResult.Granted) leaseResult).lease()) {
						stage.bindExecutionOwner(); stage.recordDispatch(1); stage.complete("SUCCEEDED", "NONE");
					}
                    if (writing) {
                        assertThat(command.profile().profileVersion()).isEqualTo("map-first-description.v1");
                        assertThat(command.remainingBudget()).isLessThanOrEqualTo(Duration.ofSeconds(30));
                        var input = JSON.readTree(command.input().text().substring(command.input().text().indexOf('\n') + 1));
                        descriptionInputs.add(input);
                        assertThat(input.get("items")).allSatisfy(item -> {
                            assertThat(item.get("field").stringValue()).isNotEqualTo("BUSINESS_HOURS");
                            assertThat(item.propertyNames()).containsExactlyInAnyOrder("ref", "field", "value", "citationIds");
                        });
                        assertThat(input.toString()).doesNotContain("raw_content", "quote", "sourceUrl", "합성 설명", "20:00", "21:00");
                        if (second) return new RunStructuredPromptResult.Failed(ModelInferenceFailureReason.RATE_LIMITED, "GEMINI_RATE_LIMITED", true,
                            new ModelInvocationObservation(command.profile().profileId(), command.profile().profileVersion(), command.profile().modelId(),
                                "sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64), 1, ModelInvocationLatencyBucket.LT_100_MS,
                                ModelInvocationOutcome.RATE_LIMITED, "GEMINI_RATE_LIMITED", null, null, null, null));
                        String ref = java.util.stream.StreamSupport.stream(input.get("items").spliterator(), false)
                            .filter(item -> item.get("field").stringValue().equals("FEATURE_REVIEW")).findFirst().orElseThrow().get("ref").stringValue();
                        return new RunStructuredPromptResult.Succeeded(JSON.writeValueAsString(Map.of("sentences", List.of(
                            Map.of("text", "혼자 편하게 방문하기 좋은 카페예요.", "itemRefs", List.of(ref))))), observation(command));
                    }
					return new RunStructuredPromptResult.Succeeded(modelOutput(second), observation(command));
				};
				var worker = new MapFirstWorkerAdapter(true, persistence, writes,
						new TavilyEndpoint(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), null), transport, model,
						() -> new ModelInferenceReadiness.Ready(new ModelInferenceSession() {}), coordinator, () -> true);
                var ownedWorker = new com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort() {
                    public boolean ready() { return worker.ready(); }
                    public Run execute(com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease lease,
                            com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation place,Instant now,Duration budget) {
                        Run result=worker.execute(lease,place,now,budget);imageRuns.add(result);return result;
                    }
                };
                // Image fetching/storage are stubs; encoding is the actual packaged codec and DB transactions are real.
                var imageService = new com.pinpop.placeimage.application.service.PlaceImageService(imageRepository,(image,budget)->{
                    imageCalls.incrementAndGet();
                    assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    assertThat(image.toString()).doesNotContain("not-used-fallback");
                    if (image.getPath().equals("/failed.jpg")) throw new com.pinpop.placeimage.application.port.out.ImageFailure(
                        com.pinpop.placeimage.application.port.out.ImageFailure.Reason.TRANSPORT);
                    return codec.encode(png.toByteArray(),budget);
                },(key,bytes,budget)->{
                    assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    assertThat(jdbc.sql("select count(*) from pinpop.provider_place_image_runs r join pinpop.place_enrichment_jobs j on j.id=r.delivery_id where r.state='PROCESSING' and j.status in ('READY','PARTIAL','FAILED')").query(Integer.class).single()).isOne();
                    uploads.put(key,bytes);
                },imageEvents::add);
				var consumer = new PlaceEnrichmentConsumerService(new JdbcPlaceEnrichmentConsumerTransactions(persistence, persistence, writes),
						request -> { throw new AssertionError("new profile must never fall back to Research"); }, publisher,
						new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(), UUID::randomUUID), ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID, ownedWorker, imageService);
				var readiness = new PlaceEnrichmentConsumerReadiness(); PlaceEnrichmentConsumerPrerequisites prerequisites = PlaceEnrichmentConsumerPrerequisites.Check::up;
				var listener = new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(), consumer, new ManualPlaceEnrichmentDelivery(), prerequisites,
						readiness, new PlaceEnrichmentConsumerHoldRecovery(prerequisites, readiness), ObservePlaceEnrichmentConsumerUseCase.noop());
				try (var connection = connectionFactory.createConnection(); var channel = connection.createChannel(false)) {
					for (int i = 0; i < 2; i++) {
						var delivery = channel.basicGet(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE, false); assertThat(delivery).isNotNull();
                        assertThat(new String(delivery.getBody(),StandardCharsets.UTF_8)).doesNotContain("integration-sentinel","images.example.org");
                        UUID deliveredJob = UUID.fromString(JSON.readTree(delivery.getBody()).get("jobId").stringValue());
                        var observedChannel = (com.rabbitmq.client.Channel) java.lang.reflect.Proxy.newProxyInstance(
                            com.rabbitmq.client.Channel.class.getClassLoader(), new Class<?>[] { com.rabbitmq.client.Channel.class },
                            (proxy, method, args) -> {
                                if (method.getName().equals("basicAck")) assertThat(persistence.find(deliveredJob, false).orElseThrow().status().name()).isEqualTo("READY");
                                try {
                                    Object result = method.invoke(channel, args);
                                    if (method.getName().equals("basicAck")) returnedAcks.incrementAndGet();
                                    return result;
                                } catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                            });
						listener.receive(new Message(delivery.getBody(), new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(delivery.getProps(), delivery.getEnvelope(), "UTF-8")), observedChannel);
					}
					assertThat(persistence.find(job, false).orElseThrow().status().name()).isEqualTo("READY");
					assertThat(persistence.find(secondJob, false).orElseThrow().status().name()).isEqualTo("READY");
					assertThat(channel.queueDeclarePassive(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getMessageCount()).isZero();
					assertThat(consumer.consume(new com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Request(job, "987654321",
							persistence.find(job, false).orElseThrow().requestedAt()))).isEqualTo(com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption.ack());
				}
			}
			finally { connectionFactory.destroy(); }
		}
		finally { server.stop(0); }
        assertThat(imageCalls).hasValue(3);assertThat(uploads).hasSize(2);
        assertThat(uploads.values()).allSatisfy(bytes->{
            assertThat(new String(bytes,0,4,StandardCharsets.US_ASCII)).isEqualTo("RIFF");
            assertThat(new String(bytes,8,4,StandardCharsets.US_ASCII)).isEqualTo("WEBP");
        });
        assertThat(imageRuns).hasSize(2).allSatisfy(run->assertThat(run.images().candidates()).isEmpty());
        assertThat(imageEvents).extracting(com.pinpop.placeimage.application.port.out.ImageCollectionObserver.Event::basis)
            .containsExactlyInAnyOrder(com.pinpop.placeimage.application.port.out.ImageCollectionObserver.Basis.BODY,
                com.pinpop.placeimage.application.port.out.ImageCollectionObserver.Basis.PAGE_IMAGES);
        var places=List.of(persistence.find(job,false).orElseThrow().providerPlaceId(),persistence.find(secondJob,false).orElseThrow().providerPlaceId());
        assertThat(imageRepository.current(places).values()).allSatisfy(current->{
            assertThat(current.status()).isEqualTo(com.pinpop.placeimage.application.port.out.ImageRepository.ReadState.READY);
            assertThat(current.images()).singleElement().satisfies(image->{assertThat(image.width()).isEqualTo(32);assertThat(image.height()).isEqualTo(24);});
        });
        for(String table:List.of("provider_place_image_state","provider_place_image_runs","provider_place_images",
                "place_enrichment_jobs","place_enrichment_snapshots","place_enrichment_outbox")) {
            String retained=jdbc.sql("select coalesce(string_agg(row_to_json(r)::text,','),'') from pinpop."+table+" r").query(String.class).single();
            assertThat(retained).as(table).doesNotContain("integration-sentinel","images.example.org");
        }
        assertThat(imageEvents.toString()).doesNotContain("integration-sentinel","images.example.org");
		assertThat(calls).hasValue(2); assertThat(modelCalls).hasValue(2);
        assertThat(descriptionCalls).hasValue(2); assertThat(descriptionInputs).hasSize(2); assertThat(returnedAcks).hasValue(2);
		assertThat(captured).hasSize(2).allSatisfy(body -> { assertThat(body.path("extract_depth").stringValue()).isEqualTo("advanced"); assertThat(body.path("timeout").intValue()).isEqualTo(60); assertThat(body.path("include_images").booleanValue()).isTrue(); });
		for (UUID id : List.of(job, secondJob)) {
            assertThat(jdbc.sql("select provider_call_count from pinpop.place_enrichment_jobs where id = :job").param("job", id).query(Integer.class).single()).isEqualTo(3);
            assertThat(persistence.find(id, false).orElseThrow().descriptionPolicyVersion()).isEqualTo("map-first-description.v1");
        }
		var usage = JSON.readTree(jdbc.sql("select provider_call_observations::text from pinpop.place_enrichment_jobs where id = :job").param("job", job).query(String.class).single());
		assertThat(usage.get(0).get("tavilyCredits").intValue()).isEqualTo(2); assertThat(usage.get(1).get("promptTokens").intValue()).isEqualTo(20);
		var projected = get(client, detailPath, "owner", "map-first-v1"); assertThat(projected.statusCode()).isEqualTo(200);
		assertThat(projected.headers().firstValue("Cache-Control")).contains("private, no-store, max-age=0");
		var root = JSON.readTree(projected.body()); var value = root.get("mapFirstEnrichment");
		assertThat(root.get("schemaVersion").stringValue()).isEqualTo("pinpop-saved-place-card-detail.v4");
		assertThat(value.get("status").stringValue()).isEqualTo("READY"); assertThat(value.get("facts")).hasSize(4); assertThat(value.get("keywords")).hasSize(1);
		assertThat(value.get("conflicts").get(0).get("selectionReason").stringValue()).isEqualTo("UNRESOLVED");
		assertThat(value.get("warnings")).isNotEmpty();
		assertThat(value.toString()).contains("아메리카노 5,000원", "혼자 방문하기 좋음").doesNotContain("카페라테 6,000원", "단체 방문하기 좋음");
		var secondValue = JSON.readTree(get(client, "/api/v2/saved-place-cards/" + secondCard, "owner", "map-first-v1").body()).get("mapFirstEnrichment");
		assertThat(secondValue.toString()).contains("카페라테 6,000원", "단체 방문하기 좋음").doesNotContain("아메리카노 5,000원", "혼자 방문하기 좋음");
        for (var pair : Map.of(card, value, secondCard, secondValue).entrySet()) {
            var descriptionResponse = get(client, "/api/v2/saved-place-cards/" + pair.getKey(), "owner", "map-first-v2");
            assertThat(descriptionResponse.statusCode()).isEqualTo(200);
            var wire = JSON.readTree(descriptionResponse.body());
            assertThat(wire.get("schemaVersion").stringValue()).isEqualTo("pinpop-saved-place-card-detail.v6");
            var enrichment = wire.get("mapFirstEnrichment");
            for (String field : pair.getValue().propertyNames()) assertThat(enrichment.get(field)).isEqualTo(pair.getValue().get(field));
            if (pair.getKey().equals(card)) assertThat(enrichment.get("description").get("text").stringValue()).isEqualTo("혼자 편하게 방문하기 좋은 카페예요.");
            else assertThat(enrichment.get("description").isNull()).isTrue();
            // Ignored test output can be consumed by the explicit Shared/UI bridge check, never by production.
            Path output = Path.of("build", "description-flow", pair.getKey().equals(card) ? "success.json" : "optional-failure.json");
            Files.createDirectories(output.getParent()); Files.writeString(output, descriptionResponse.body());
        }
        var failedGeneration = JSON.readTree(jdbc.sql("select map_first_metadata::text from pinpop.place_enrichment_snapshots where job_id=:job")
            .param("job", secondJob).query(String.class).single()).get("descriptionGeneration");
        assertThat(failedGeneration.get("status").stringValue()).isEqualTo("FAILED");
        assertThat(failedGeneration.get("reason").stringValue()).isEqualTo("RATE_LIMITED");
        assertThat(failedGeneration.get("text").isNull()).isTrue();
		assertLibraryKeyword(OWNER, "혼자 방문하기 좋음", card);
		assertLibraryKeyword(OWNER, "단체 방문하기 좋음", secondCard);
		assertLibraryKeyword(OTHER, "혼자 방문하기 좋음", null);
		assertThat(calls).hasValue(2); assertThat(modelCalls).hasValue(2); // Reads never invoke providers.
		assertThat(get(client, detailPath, "other", "map-first-v1").statusCode()).isEqualTo(404);
		assertThat(get(client, detailPath, "owner", "").statusCode()).isEqualTo(400);
		assertThat(get(client, detailPath, "owner", "unsupported").statusCode()).isEqualTo(400);
		var legacy = get(client, detailPath, "owner", null); assertThat(legacy.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(legacy.body()).get("schemaVersion").stringValue()).isEqualTo("pinpop-saved-place-card-detail.v2");
		assertThat(legacy.body()).doesNotContain("mapFirstEnrichment", "UNRESOLVED", "provider_call", "raw_content");
        assertThat(saveUseCase(2).save(new com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand(OTHER,"proof",List.of("candidate-1","candidate-2"),UUID.randomUUID().toString())))
            .isInstanceOf(com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Saved.class);
        assertThat(imageRepository.current(places).get(places.getFirst()).images()).hasSize(1);
        assertThat(imageCalls).hasValue(3);assertThat(uploads).hasSize(2);
        assertThat(jdbc.sql("select count(*) from pinpop.user_place_cards where user_id=:owner and provider_place_fk=:place")
            .param("owner",OTHER).param("place",places.getFirst()).query(Integer.class).single()).isOne();
        assertThat(calls).hasValue(2);assertThat(modelCalls).hasValue(2);assertThat(descriptionCalls).hasValue(2);
	}
	private static void assertLibraryKeyword(UUID owner, String keyword, UUID expectedCard) {
		writes.executeWithoutResult(ignored -> {
			var repository = new JdbcSavedPlaceLibraryQueryAdapter(jdbc);
			var criteria = new SearchCriteria(SavedPlaceLibrarySearchPolicy.specification(owner, SavedPlaceLibrarySearchNormalizer.query(keyword)), CategoryFilter.ALL);
			var count = repository.count(new CountRequest(criteria, null));
			var items = repository.list(new ItemRequest(criteria, ExecutionFilter.ALL, count.week(), null, 21));
			assertThat(count.counts().total()).isEqualTo(expectedCard == null ? 0 : 1);
			if (expectedCard == null) assertThat(items).isEmpty();
			else assertThat(items).singleElement().satisfies(item -> {
				assertThat(item.cardId()).isEqualTo(expectedCard);
				assertThat(SavedPlaceLibraryKeywordPolicy.select(item.providerPlaceId(), item.enrichment(), item.v5Contexts()).values()).containsExactly(keyword);
			});
		});
	}
	private static URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
	private static HttpResponse<String> get(HttpClient client, String path, String credential, String selector) throws Exception {
		var request = HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + credential).GET();
		if (selector != null) request.header("X-PinPop-Enrichment-Projection", selector);
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
	private static ModelInvocationObservation observation(RunStructuredPromptCommand command) {
		return new ModelInvocationObservation(command.profile().profileId(), command.profile().profileVersion(), command.profile().modelId(),
				"sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64), 1, ModelInvocationLatencyBucket.LT_100_MS, ModelInvocationOutcome.SUCCEEDED, null, 20L, 10L, 30L, null);
	}
	private static String modelOutput(boolean second) {
		var facts = new ArrayList<Map<String, Object>>();
		for (var entry : Map.of("MENU", second ? "카페라테" : "아메리카노", "PRICE", second ? "카페라테 6,000원" : "아메리카노 5,000원", "PARKING", "주차 불가", "BUSINESS_HOURS", "매일 10:00~20:00").entrySet())
			facts.add(Map.of("field", entry.getKey(), "value", entry.getValue(), "evidence", List.of(Map.of("sourceId", "kakao-map-basic", "quote", entry.getValue()))));
		String keyword = second ? "단체 방문하기 좋음" : "혼자 방문하기 좋음";
		facts.add(Map.of("field", "FEATURE_REVIEW", "value", keyword, "evidence", List.of(Map.of("sourceId", "kakao-map-review", "quote", keyword))));
		return JSON.writeValueAsString(Map.of("facts", facts, "officialSources", List.of(), "keywordMerges", List.of(), "conflicts", List.of(Map.of("field", "BUSINESS_HOURS", "subject", "마감시간", "alternatives",
				List.of(Map.of("value", "매일 10:00~20:00", "sourceId", "kakao-map-basic", "quote", "매일 10:00~20:00"), Map.of("value", "매일 10:00~21:00", "sourceId", "kakao-map-basic", "quote", "매일 10:00~21:00"))))));
	}
	private static SavePlaceCardBatchUseCase saveUseCase(int version) {
		return new TransactionalSavedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(ignored -> handoff(version == 1 ? "111" : "987654321")),
				new JdbcSavedPlaceCardPersistenceAdapter(jdbc), writes, new PlaceEnrichmentSchedulingService(persistence, PlaceEnrichmentObservation.noop(), version, version == 2));
	}
	private static VerifiedPlaceSaveHandoff handoff(String externalId) {
		return new VerifiedPlaceSaveHandoff("synthetic-request", 1700000000L, 1700000900L, 1700000000L, 1,
				new VerifiedPlaceSaveHandoff.Source("https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST", null),
				externalId.equals("111") ? List.of(candidate("candidate-1", externalId, "합성카페 성수점", 1)) : List.of(
						candidate("candidate-1", externalId, "합성카페 성수점", 1), candidate("candidate-2", "987654322", "합성카페 을지로점", 2)));
	}
	private static VerifiedPlaceSaveHandoff.SelectedCandidate candidate(String candidateId, String externalId, String name, int ordinal) {
		return new VerifiedPlaceSaveHandoff.SelectedCandidate("synthetic-context", "합성 설명", candidateId, "KAKAO", externalId, name, "Cafe", "CE7", "Cafe", null,
				"서울 성동구 성수동 " + ordinal, "서울 성동구 예시로 " + ordinal, new BigDecimal("127.000000000000000"), new BigDecimal("37.500000000000000"), "https://place.map.kakao.com/" + externalId, ordinal, "VERIFIED");
	}
	@org.springframework.boot.SpringBootConfiguration
	@org.springframework.boot.autoconfigure.EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
	@Import({com.pinpop.savedplacecard.bootstrap.api.SavedPlaceCardApiBootstrapConfiguration.class,
			com.pinpop.savedplacecard.bootstrap.api.query.SavedPlaceCardQueryApiBootstrapConfiguration.class,
			com.pinpop.auth.bootstrap.security.AuthSecurityBootstrapConfiguration.class})
	static class ApiFixture {
		@Bean @Primary AuthRuntimeSettings fixtureSettings() { return new AuthRuntimeSettings(true, true, true, false, false, "http://localhost", "terms-v1", "privacy-v1", ""); }
		@Bean ResolveSessionUseCase fixtureSession() { return command -> new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(command.credential().equals("other") ? OTHER : OWNER, UUID.randomUUID()),
				command.source() == ResolveSessionUseCase.CredentialSource.COOKIE ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE, ResolveSessionUseCase.State.ACTIVE, false); }
		@Bean SavePlaceCardBatchUseCase fixtureSave() { return saveUseCase(2); }
		@Bean GetSavedPlaceCardDetailV2UseCase fixtureDetail() {
			var read = new TransactionTemplate(new JdbcTransactionManager(dataSource)); read.setReadOnly(true); read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ); read.setTimeout(2);
			return new SavedPlaceCardDetailV2QueryService(new JdbcSavedPlaceCardDetailV2QueryAdapter(jdbc, new JdbcSavedPlaceCardQueryAdapter(jdbc)),
					new TransactionTemplateSavedPlaceCardReadTransaction(read), ignored -> {}, System::nanoTime);
		}
	}
}
