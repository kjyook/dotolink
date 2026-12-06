package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldResolution;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldState;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.Route;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Attempt;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ExpiredRecovery;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RecoveryStatus;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RetryPending;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Failure;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.FailureReason;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentAggregateFactory;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerService;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Claimed;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.PublishRetry;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.RetryCause;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.domain.persistence.CanonicalJson;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryPolicy;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentPublisher;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.placeenrichment.infrastructure.tavily.JdkTavilyHttpTransport;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyEndpoint;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyPlaceResearchAdapter;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerHoldRecovery;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerPrerequisites;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerReadiness;
import com.pinpop.placeenrichment.worker.consumer.RabbitPlaceEnrichmentListener;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeenrichment.worker.messaging.StrictPlaceEnrichmentMessagePropertiesConverter;
import com.rabbitmq.client.GetResponse;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class JdbcPlaceEnrichmentConsumerIntegrationTest {

	private static final UUID PLACE_ID = uuid(1);

	private static final UUID PROVIDER_SNAPSHOT_ID = uuid(2);

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static JdbcPlaceEnrichmentPersistenceAdapter persistence;

	private static TransactionTemplate transactionTemplate;

	private static JdbcPlaceEnrichmentConsumerTransactions consumerTransactions;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql",
					"V6__add_place_enrichment_pipeline.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
		jdbc = JdbcClient.create(dataSource);
		persistence = new JdbcPlaceEnrichmentPersistenceAdapter(jdbc);
		transactionTemplate = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		consumerTransactions = new JdbcPlaceEnrichmentConsumerTransactions(
				persistence, persistence, transactionTemplate);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		consumerTransactions = null;
		transactionTemplate = null;
		persistence = null;
		jdbc = null;
		postgres = null;
	}

	@BeforeEach
	void resetDatabase() {
		jdbc.sql("""
				truncate table
				  pinpop.place_enrichment_summary_item_citations,
				  pinpop.place_enrichment_summary_item_facts,
				  pinpop.place_enrichment_summary_items,
				  pinpop.place_enrichment_fact_sources,
				  pinpop.place_enrichment_citations,
				  pinpop.place_enrichment_facts,
				  pinpop.place_enrichment_snapshots,
				  pinpop.place_enrichment_outbox,
				  pinpop.place_enrichment_attempts,
				  pinpop.place_enrichment_jobs,
				  pinpop.provider_place_snapshots,
				  pinpop.provider_places
				cascade
				""").update();
		insertProviderPlace();
	}

	@Test
	void requestedAtMismatchIsPoisonBeforeClaimAndOneCapturedDatabaseSecondPersistsEverywhere() {
		ScheduleResult scheduled = schedule();
		AtomicInteger providerCalls = new AtomicInteger();
		AtomicInteger identifiers = new AtomicInteger(100);
		var service = service(request -> {
			providerCalls.incrementAndGet();
			assertThat(request.observedAt().getNano()).isZero();
			return usable(request.observedAt());
		}, identifiers);

		var mismatch = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt().minusSeconds(1));
		assertThat(service.consume(mismatch))
				.isEqualTo(ConsumePlaceEnrichmentJobUseCase.Consumption.reject());
		assertThat(providerCalls).hasValue(0);
		assertThat(count("place_enrichment_attempts")).isZero();

		var valid = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt());
		assertThat(service.consume(valid))
				.isEqualTo(ConsumePlaceEnrichmentJobUseCase.Consumption.ack());
		assertThat(providerCalls).hasValue(1);
		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status())
				.isEqualTo(JobStatus.READY);
		assertThat(jdbc.sql("""
				select snapshot.researched_at = citation.observed_at
				       and date_trunc('second', snapshot.researched_at) = snapshot.researched_at
				from pinpop.place_enrichment_snapshots snapshot
				join pinpop.place_enrichment_citations citation
				  on citation.snapshot_id = snapshot.id
				where snapshot.job_id = :job_id
				""").param("job_id", scheduled.jobId()).query(Boolean.class).single()).isTrue();
		assertThat(persistence.attempts(scheduled.jobId(), false))
				.singleElement().extracting(attempt -> attempt.status())
				.isEqualTo(AttemptStatus.SUCCEEDED);
		assertThat(outboxStatus(scheduled.jobId())).isEqualTo("PENDING");
		assertThat(service.consume(valid)).isEqualTo(Consumption.ack());
		assertThat(providerCalls).hasValue(1);
		claimOutbox(scheduled.jobId(), scheduled.requestedAt().plusSeconds(30));
		assertThat(service.consume(valid)).isEqualTo(Consumption.ack());
		assertThat(providerCalls).hasValue(1);
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set claim_until = requested_at + interval '1 second'
				where job_id = :job_id
				""").param("job_id", scheduled.jobId()).update();
		assertThat(service.consume(valid)).isEqualTo(Consumption.ack());
		assertThat(providerCalls).hasValue(1);
		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status())
				.isEqualTo(JobStatus.READY);
	}

	@Test
	void failedTerminalDuplicateRejectsAcrossPendingClaimedAndExpiredOutboxWithoutProvider() {
		ScheduleResult scheduled = schedule();
		var request = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt());
		Claimed claimed = (Claimed) consumerTransactions.decide(request, uuid(60), uuid(61));
		assertThat(consumerTransactions.markFailed(new FailedTransition(
				scheduled.jobId(), claimed.lease().job().processingFence(),
				claimed.lease().job().processingToken(), AttemptStatus.FAILED_PERMANENT,
				AttemptReason.PROVIDER_CLIENT_ERROR,
				JobTerminalReason.PROVIDER_PERMANENT_FAILURE))).isTrue();
		AtomicInteger providerCalls = new AtomicInteger();
		PlaceEnrichmentConsumerService service = service(research -> {
			providerCalls.incrementAndGet();
			return usable(research.observedAt());
		}, new AtomicInteger(400));

		assertThat(outboxStatus(scheduled.jobId())).isEqualTo("PENDING");
		assertThat(service.consume(request)).isEqualTo(Consumption.reject());
		claimOutbox(scheduled.jobId(), scheduled.requestedAt().plusSeconds(30));
		assertThat(service.consume(request)).isEqualTo(Consumption.reject());
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set claim_until = requested_at + interval '1 second'
				where job_id = :job_id
				""").param("job_id", scheduled.jobId()).update();
		assertThat(service.consume(request)).isEqualTo(Consumption.reject());
		assertThat(providerCalls).hasValue(0);
		assertThat(count("place_enrichment_snapshots")).isZero();
		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status())
				.isEqualTo(JobStatus.FAILED);
	}

	@Test
	void dueRetryPendingIsPublishedBeforeAnyNewClaimThenAllowsAttemptTwo() {
		ScheduleResult scheduled = schedule();
		var request = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt());
		Claimed first = (Claimed) consumerTransactions.decide(request, uuid(20), uuid(21));
		assertThat(consumerTransactions.markRetryPending(new RetryPending(
				scheduled.jobId(), first.lease().job().processingFence(),
				first.lease().job().processingToken(), AttemptReason.PROVIDER_TIMEOUT, 60)))
				.isTrue();
		makeDue(scheduled.jobId());

		PublishRetry recovery = (PublishRetry) consumerTransactions.decide(
				request, uuid(22), uuid(23));
		assertThat(recovery.cause()).isEqualTo(RetryCause.RETRY_PENDING);
		assertThat(persistence.attempts(scheduled.jobId(), false)).hasSize(1);
		assertThat(consumerTransactions.markRetryPublished(
				scheduled.jobId(), recovery.processingFence())).isTrue();

		Claimed second = (Claimed) consumerTransactions.decide(request, uuid(24), uuid(25));
		assertThat(second.lease().attempt().attemptNumber()).isEqualTo(2);
		assertThat(persistence.attempts(scheduled.jobId(), false)).hasSize(2);
	}

	@Test
	void currentProviderIdentityMismatchIsPoisonBeforeAnyAttemptMutation() {
		ScheduleResult scheduled = schedule();
		jdbc.sql("""
				update pinpop.provider_places
				set provider_place_id = '456'
				where id = :id
				""").param("id", PLACE_ID).update();
		var request = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt());

		assertThat(consumerTransactions.decide(request, uuid(30), uuid(31)))
				.isInstanceOf(
						com.pinpop.placeenrichment.application.service.consumer
								.PlaceEnrichmentConsumerTransactions.TransportPoison.class);
		assertThat(count("place_enrichment_attempts")).isZero();
		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status())
				.isEqualTo(JobStatus.PENDING);
	}

	@Test
	@org.junit.jupiter.api.Timeout(60)
	void freshEightJobsDrainAfterTwoTimeoutRetriesWithoutLeakingPublisherCheckouts() throws Exception {
		List<ScheduleResult> jobs = new java.util.ArrayList<>();
		for (int index = 0; index < 8; index++) {
			UUID placeId = uuid(1_000 + index);
			insertProviderPlace(placeId, uuid(2_000 + index), Integer.toString(8_000 + index));
			final int marker = index;
			jobs.add(transactionTemplate.execute(ignored -> persistence.schedule(
					new ScheduleCommand(placeId, uuid(3_000 + marker), uuid(4_000 + marker)))));
		}
		try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			var environment = new org.springframework.mock.env.MockEnvironment()
					.withProperty("PINPOP_RABBITMQ_HOST", "127.0.0.1")
					.withProperty("PINPOP_RABBITMQ_PORT", Integer.toString(rabbit.getAmqpPort()))
					.withProperty("PINPOP_RABBITMQ_VHOST", "/")
					.withProperty("PINPOP_RABBITMQ_USERNAME", rabbit.getAdminUsername())
					.withProperty("PINPOP_RABBITMQ_PASSWORD", rabbit.getAdminPassword())
					.withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
			var configuration = new PlaceEnrichmentRabbitConnectionConfiguration();
			CachingConnectionFactory controls = configuration.placeEnrichmentControlConnectionFactory(environment);
			CachingConnectionFactory publishers = configuration.placeEnrichmentPublisherConnectionFactory(environment);
			CachingConnectionFactory consumers = configuration.placeEnrichmentConsumerConnectionFactory(environment);
			// CI may expose this isolated broker through a non-loopback Docker host. Keep the
			// production bootstrap/role settings, then retarget only these unopened test factories.
			// Production plaintext rejection is covered by PlaceEnrichmentRabbitConnectionConfigurationTest.
			for (CachingConnectionFactory factory : List.of(controls, publishers, consumers)) {
				factory.setHost(rabbit.getHost());
			}
			try (var publisher = new RabbitPlaceEnrichmentPublisher(publishers)) {
				declare(controls, RabbitPlaceEnrichmentTopology.declarables());
				var relay = new com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentOutboxRelayService(
						new com.pinpop.placeenrichment.bootstrap.outbox.JdbcPlaceEnrichmentOutboxTransactions(
								persistence, transactionTemplate), publisher,
						com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.noop());
				relay.runOnce();
				assertThat(jdbc.sql("select count(*) from pinpop.place_enrichment_outbox where status = 'PUBLISHED'")
						.query(Long.class).single()).isEqualTo(8);
				java.util.Map<String, Integer> calls = new java.util.HashMap<>();
				var service = new PlaceEnrichmentConsumerService(consumerTransactions, request -> {
					int attempt = calls.merge(request.providerPlaceId(), 1, Integer::sum);
					if (attempt == 3 && Integer.parseInt(request.providerPlaceId()) % 2 == 0) {
						return usable(request.observedAt());
					}
					StageResult timeout = StageResult.failed(new Failure(FailureReason.PROVIDER_TIMEOUT, true, 60));
					return new Result(timeout, timeout);
				}, publisher, new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(), UUID::randomUUID),
						ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
				var messaging = new com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopologyReadiness(
						RabbitPlaceEnrichmentTopology.declarables(), controls, () -> true);
				PlaceEnrichmentConsumerPrerequisites prerequisites = () -> messaging.check().ready()
						? PlaceEnrichmentConsumerPrerequisites.Check.up()
						: PlaceEnrichmentConsumerPrerequisites.Check.down(
								ConsumePlaceEnrichmentJobUseCase.HoldReason.RABBIT_NOT_READY);
				var readiness = new PlaceEnrichmentConsumerReadiness();
				var listener = new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(), service,
						new ManualPlaceEnrichmentDelivery(), prerequisites, readiness,
						new PlaceEnrichmentConsumerHoldRecovery(prerequisites, readiness),
						ObservePlaceEnrichmentConsumerUseCase.noop());
				try (var connection = consumers.createConnection(); var channel = connection.createChannel(false)) {
					for (int round = 0; round < 3; round++) {
						for (int index = 0; index < 8; index++) {
							GetResponse delivery = channel.basicGet(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE, false);
							assertThat(delivery).isNotNull();
							listener.receive(new Message(delivery.getBody(), new StrictPlaceEnrichmentMessagePropertiesConverter()
									.toMessageProperties(delivery.getProps(), delivery.getEnvelope(), "UTF-8")), channel);
						}
						if (round < 2) {
							for (ScheduleResult job : jobs) {
								assertThat(persistence.find(job.jobId(), false).orElseThrow().status()).isEqualTo(JobStatus.RETRY_WAIT);
								assertThat(jdbc.sql("""
										select extract(epoch from (retry_not_before - finished_at))::int
										from pinpop.place_enrichment_attempts where job_id = :id order by attempt_no desc limit 1
										""").param("id", job.jobId()).query(Integer.class).single()).isEqualTo(60);
								makeDue(job.jobId());
							}
							// Test-only clock/transport fast-forward; production queue TTL remains 60,000ms.
							for (int index = 0; index < 8; index++) {
								GetResponse retry = channel.basicGet(RabbitPlaceEnrichmentTopology.RETRY_QUEUE, true);
								assertThat(retry).isNotNull();
								var decoded = new PlaceEnrichmentRequestDecoder().decode(new Message(retry.getBody(),
										new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(
												retry.getProps(), retry.getEnvelope(), "UTF-8")));
								assertThat(publisher.publish(new PublishRequest(decoded.jobId(), decoded.providerPlaceId(),
										decoded.requestedAt()), Route.PRIMARY).confirmed()).isTrue();
							}
						}
					}
					assertThat(channel.queueDeclarePassive(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getMessageCount()).isZero();
					assertThat(channel.queueDeclarePassive(RabbitPlaceEnrichmentTopology.RETRY_QUEUE).getMessageCount()).isZero();
				}
				assertThat(calls).hasSize(8).allSatisfy((id, attempts) -> assertThat(attempts).isEqualTo(3));
				assertThat(count("place_enrichment_attempts")).isEqualTo(24);
				for (int index = 0; index < jobs.size(); index++) {
					assertThat(persistence.find(jobs.get(index).jobId(), false).orElseThrow().status())
							.isEqualTo(index % 2 == 0 ? JobStatus.READY : JobStatus.FAILED);
				}
				assertThat(prerequisites.check().ready()).isTrue();
			}
			finally {
				consumers.destroy();
				publishers.destroy();
				controls.destroy();
			}
		}
	}

	@Test
	void actualRabbitPostgresqlAndLoopbackProviderPreserveTheDatabaseClockBarrier()
			throws Exception {
		useLoopbackFixtureIdentity();
		ScheduleResult scheduled = schedule();
		AtomicBoolean capturedBeforeDispatch = new AtomicBoolean();
		AtomicBoolean everyDispatchObservedCapture = new AtomicBoolean(true);
		AtomicInteger databaseClockReads = new AtomicInteger();
		CountDownLatch dispatches = new CountDownLatch(2);
		ClockWitnessPersistence witnessed = new ClockWitnessPersistence(
				persistence, databaseClockReads, capturedBeforeDispatch);
		JdbcPlaceEnrichmentConsumerTransactions witnessedTransactions =
				new JdbcPlaceEnrichmentConsumerTransactions(
						witnessed, persistence, transactionTemplate);
		byte[] searchBody = loopbackSearchResponse();
		byte[] extractBody = loopbackExtractResponse();
		ExecutorService httpExecutor = Executors.newFixedThreadPool(2);
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(httpExecutor);
		server.createContext("/search", exchange -> respondAfterBarrier(exchange, searchBody,
				capturedBeforeDispatch, everyDispatchObservedCapture, dispatches));
		server.createContext("/extract", exchange -> respondAfterBarrier(exchange, extractBody,
				capturedBeforeDispatch, everyDispatchObservedCapture, dispatches));
		server.start();

		try (RabbitMQContainer rabbit =
				new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			CachingConnectionFactory connections = new CachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort());
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			try (JdkTavilyHttpTransport transport = new JdkTavilyHttpTransport(
					JdkTavilyHttpTransport.productionClient());
					RabbitPlaceEnrichmentPublisher publisher =
							new RabbitPlaceEnrichmentPublisher(connections)) {
				declare(connections, RabbitPlaceEnrichmentTopology.declarables());
				TavilyPlaceResearchAdapter research = new TavilyPlaceResearchAdapter(
						new TavilyEndpoint(URI.create("http://127.0.0.1:"
								+ server.getAddress().getPort()), null),
						transport, TavilyTelemetry.noop());
				PlaceEnrichmentConsumerService service = new PlaceEnrichmentConsumerService(
						witnessedTransactions, research, publisher,
						new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(),
								UUID::randomUUID),
						ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
				PlaceEnrichmentConsumerReadiness readiness =
						new PlaceEnrichmentConsumerReadiness();
				RabbitPlaceEnrichmentListener listener = new RabbitPlaceEnrichmentListener(
						new PlaceEnrichmentRequestDecoder(), service,
						new ManualPlaceEnrichmentDelivery(),
						PlaceEnrichmentConsumerPrerequisites.Check::up,
						readiness,
						new PlaceEnrichmentConsumerHoldRecovery(
								PlaceEnrichmentConsumerPrerequisites.Check::up,
								readiness, ignored -> { }),
						ObservePlaceEnrichmentConsumerUseCase.noop());
				PublishRequest request = new PublishRequest(
						scheduled.jobId(), "12345", scheduled.requestedAt());
				assertThat(publisher.publish(request, Route.PRIMARY).confirmed()).isTrue();

				try (var connection = connections.createConnection();
						var channel = connection.createChannel(false)) {
					GetResponse delivery = channel.basicGet(
							RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE, false);
					assertThat(delivery).isNotNull();
					Message message = new Message(delivery.getBody(),
							new StrictPlaceEnrichmentMessagePropertiesConverter()
									.toMessageProperties(delivery.getProps(),
											delivery.getEnvelope(), "UTF-8"));
					listener.receive(message, channel);
					assertThat(channel.queueDeclarePassive(
							RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getMessageCount())
							.isZero();
				}

				assertThat(dispatches.getCount()).isZero();
				assertThat(everyDispatchObservedCapture).isTrue();
				assertThat(databaseClockReads).hasValue(2);
				Job terminal = persistence.find(scheduled.jobId(), false).orElseThrow();
				assertThat(terminal.status()).isEqualTo(JobStatus.READY);
				Instant researchedAt = jdbc.sql("""
						select researched_at from pinpop.place_enrichment_snapshots
						where job_id = :job_id
						""").param("job_id", scheduled.jobId())
						.query((row, number) -> row.getTimestamp(1).toInstant()).single();
				List<CitationDigestRow> citations = jdbc.sql("""
						select source_kind, retrieval_method, source_url, source_title,
						       observed_at, encode(citation_digest, 'hex')
						from pinpop.place_enrichment_citations
						where snapshot_id = (
						  select id from pinpop.place_enrichment_snapshots where job_id = :job_id
						)
						order by citation_ordinal
						""").param("job_id", scheduled.jobId()).query((row, number) ->
							new CitationDigestRow(
									row.getString(1), row.getString(2), row.getString(3),
									row.getString(4), row.getTimestamp(5).toInstant(),
									row.getString(6))).list();
				assertThat(citations).hasSizeGreaterThanOrEqualTo(2)
						.allSatisfy(citation -> {
							assertThat(citation.observedAt()).isEqualTo(researchedAt);
							byte[] digest = CanonicalJson.citationDigest(
									com.pinpop.placeenrichment.domain.persistence
											.PlaceEnrichmentPersistenceTypes.SourceKind
											.valueOf(citation.sourceKind()),
									com.pinpop.placeenrichment.domain.persistence
											.PlaceEnrichmentPersistenceTypes.RetrievalMethod
											.valueOf(citation.retrievalMethod()),
									citation.sourceUrl(), citation.sourceTitle(), citation.observedAt());
							assertThat(citation.digest()).isEqualTo(HexFormat.of().formatHex(digest));
						});
			}
			finally {
				connections.destroy();
			}
		}
		finally {
			server.stop(0);
			httpExecutor.shutdownNow();
			assertThat(httpExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}
	}

	@Test
	void expiredLeaseAndTerminalCommitRaceHasExactlyOneFencedWinner() throws Exception {
		ScheduleResult scheduled = schedule();
		var request = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt());
		Claimed claimed = (Claimed) consumerTransactions.decide(request, uuid(40), uuid(41));
		AtomicInteger aggregateIds = new AtomicInteger(200);
		var aggregate = new PlaceEnrichmentAggregateFactory(
				new PlaceEnrichmentSummaryPolicy(),
				() -> uuid(aggregateIds.incrementAndGet()))
				.create(claimed.lease().job(), usable(claimed.observedAt()),
						SnapshotStatus.READY, null, claimed.observedAt()).aggregate();
		TerminalResult terminal = new TerminalResult(
				scheduled.jobId(), claimed.lease().job().processingFence(),
				claimed.lease().job().processingToken(), AttemptStatus.SUCCEEDED, null, aggregate);
		expireLease(scheduled.jobId());
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService racers = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> finalWrite = racers.submit(() -> {
				start.await();
				return transactionTemplate.execute(ignored -> persistence.persist(terminal));
			});
			Future<ExpiredRecovery> recovery = racers.submit(() -> {
				start.await();
				return transactionTemplate.execute(
						ignored -> persistence.recoverExpired(scheduled.jobId()));
			});
			start.countDown();
			boolean finalWon = finalWrite.get(10, TimeUnit.SECONDS);
			ExpiredRecovery recoveryResult = recovery.get(10, TimeUnit.SECONDS);

			assertThat(finalWon)
					.isNotEqualTo(recoveryResult.status() == RecoveryStatus.RETRY_WAIT);
			Job current = persistence.find(scheduled.jobId(), false).orElseThrow();
			if (finalWon) {
				assertThat(recoveryResult.status()).isEqualTo(RecoveryStatus.NOT_EXPIRED);
				assertThat(current.status()).isEqualTo(JobStatus.READY);
			}
			else {
				assertThat(recoveryResult.status()).isEqualTo(RecoveryStatus.RETRY_WAIT);
				assertThat(current.status()).isEqualTo(JobStatus.RETRY_WAIT);
				assertThat(persistence.attempts(scheduled.jobId(), false).getLast().status())
						.isEqualTo(AttemptStatus.ABANDONED);
			}
		}
		finally {
			racers.shutdownNow();
			assertThat(racers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}
	}

	@Test
	void heldOldFenceRereadsWithoutProviderThenRedeliveryClaimsOneNewFence() throws Exception {
		ScheduleResult scheduled = schedule();
		var request = new ConsumePlaceEnrichmentJobUseCase.Request(
				scheduled.jobId(), "123", scheduled.requestedAt());
		Claimed first = (Claimed) consumerTransactions.decide(request, uuid(50), uuid(51));
		HoldState held = new HoldState(
				scheduled.jobId(), first.lease().job().processingFence(),
				first.lease().job().processingToken(), HoldState.Kind.FINAL_WRITE);
		expireLease(scheduled.jobId());
		assertThat(transactionTemplate.execute(
				ignored -> persistence.recoverExpired(scheduled.jobId())).status())
				.isEqualTo(RecoveryStatus.RETRY_WAIT);
		makeDue(scheduled.jobId());
		AtomicInteger providerCalls = new AtomicInteger();
		PlaceEnrichmentConsumerService service = service(research -> {
			providerCalls.incrementAndGet();
			return usable(research.observedAt());
		}, new AtomicInteger(300));

		assertThat(service.reconcile(held))
				.isEqualTo(HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE));
		assertThat(providerCalls).hasValue(0);
		assertThat(service.consume(request)).isEqualTo(Consumption.ack());
		assertThat(providerCalls).hasValue(1);
		List<Attempt> attempts = persistence.attempts(scheduled.jobId(), false);
		assertThat(attempts).hasSize(2);
		assertThat(attempts.getLast().processingFence())
				.isGreaterThan(first.lease().job().processingFence());
		assertThat(attempts.getLast().status()).isEqualTo(AttemptStatus.SUCCEEDED);
	}

	private static PlaceEnrichmentConsumerService service(
			com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort research,
			AtomicInteger identifiers) {
		PlaceEnrichmentMessagePublisherPort publisher = (request, route) ->
				PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED;
		return new PlaceEnrichmentConsumerService(
				consumerTransactions, research, publisher,
				new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(),
						() -> uuid(identifiers.incrementAndGet())),
				ObservePlaceEnrichmentConsumerUseCase.noop(),
				() -> uuid(identifiers.incrementAndGet()));
	}

	private static Result usable(Instant observedAt) {
		ResearchFact.Citation citation = new ResearchFact.Citation(
				SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_SEARCH,
				"https://example.org/menu", "메뉴", null, observedAt);
		ResearchFact fact = new ResearchFact(
				new ResearchFact.RepresentativeMenu("말차"), List.of(citation));
		return new Result(
				new StageResult(StageStatus.AVAILABLE, List.of(fact), null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));
	}

	@SuppressWarnings("unused")
	private static StageResult retryable() {
		return new StageResult(StageStatus.FAILED, List.of(),
				new Failure(FailureReason.PROVIDER_SERVER_ERROR, true, 60), false, false);
	}

	private ScheduleResult schedule() {
		return transactionTemplate.execute(ignored -> persistence.schedule(
				new ScheduleCommand(PLACE_ID, uuid(10), uuid(11))));
	}

	private void makeDue(UUID jobId) {
		jdbc.sql("""
				with clock as (
				  select date_trunc('second', transaction_timestamp()) as now
				), attempt_update as (
				  update pinpop.place_enrichment_attempts attempt
				  set retry_not_before = clock.now
				  from pinpop.place_enrichment_jobs job, clock
				  where job.id = :job_id and attempt.job_id = job.id
				    and attempt.attempt_no = job.attempt_count
				  returning attempt.id
				)
				update pinpop.place_enrichment_jobs job
				set next_attempt_at = clock.now
				from clock, attempt_update
				where job.id = :job_id
				""").param("job_id", jobId).update();
	}

	private void claimOutbox(UUID jobId, Instant claimUntil) {
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set status = 'CLAIMED', claim_token = :claim_token,
				    claim_until = :claim_until
				where job_id = :job_id and status = 'PENDING'
				""").param("claim_token", uuid(900))
				.param("claim_until", java.sql.Timestamp.from(claimUntil))
				.param("job_id", jobId).update();
	}

	private String outboxStatus(UUID jobId) {
		return jdbc.sql("""
				select status from pinpop.place_enrichment_outbox where job_id = :job_id
				""").param("job_id", jobId).query(String.class).single();
	}

	private void expireLease(UUID jobId) throws InterruptedException {
		Thread.sleep(1_100);
		jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set processing_until = date_trunc('second', transaction_timestamp())
				where id = :job_id and status = 'PROCESSING'
				""").param("job_id", jobId).update();
	}

	private void useLoopbackFixtureIdentity() {
		jdbc.sql("""
				update pinpop.provider_places
				set provider_place_id = '12345'
				where id = :id
				""").param("id", PLACE_ID).update();
		jdbc.sql("""
				update pinpop.provider_place_snapshots
				set place_name = '카페 온',
				    address_name = '서울특별시 마포구 서교동 12',
				    road_address_name = '서울특별시 마포구 어울마당로 12',
				    place_url = 'https://place.map.kakao.com/12345'
				where id = :id
				""").param("id", PROVIDER_SNAPSHOT_ID).update();
	}

	private static byte[] loopbackSearchResponse() {
		return """
				{"results":[{"url":"https://example.org/cafe-on","title":"카페 온 소개",\
				"content":"카페 온은 서울특별시 마포구 어울마당로 12에 있다.\\n말차라떼가 인기다.",\
				"raw_content":"카페 온\\n서울 마포구 어울마당로 12\\n도자기 체험을 제공한다."}]}
				""".strip().getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] loopbackExtractResponse() {
		return """
				{"results":[{"url":"https://place.map.kakao.com/12345/",\
				"raw_content":"월요일은 09:00-18:00 운영합니다.\\n일요일에는 휴무입니다."}]}
				""".strip().getBytes(StandardCharsets.UTF_8);
	}

	private static void respondAfterBarrier(
			HttpExchange exchange,
			byte[] response,
			AtomicBoolean capturedBeforeDispatch,
			AtomicBoolean everyDispatchObservedCapture,
			CountDownLatch dispatches) throws IOException {
		try (exchange) {
			if (!capturedBeforeDispatch.get()) {
				everyDispatchObservedCapture.set(false);
			}
			dispatches.countDown();
			try {
				if (!dispatches.await(5, TimeUnit.SECONDS)) {
					throw new IOException("Search and Extract were not dispatched in parallel");
				}
			}
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				throw new IOException("loopback provider barrier interrupted", failure);
			}
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, response.length);
			exchange.getResponseBody().write(response);
		}
	}

	private static void declare(
			CachingConnectionFactory connections, Declarables declarables) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		declarables.getDeclarablesByType(DirectExchange.class)
				.forEach(admin::declareExchange);
		declarables.getDeclarablesByType(Queue.class).forEach(admin::declareQueue);
		declarables.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
	}

	private void insertProviderPlace() {
		insertProviderPlace(PLACE_ID, PROVIDER_SNAPSHOT_ID, "123");
	}

	private void insertProviderPlace(UUID placeId, UUID snapshotId, String providerId) {
		transactionTemplate.executeWithoutResult(ignored -> {
			jdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (
					  :id, 'KAKAO', :provider_id, :snapshot_id,
					  date_trunc('second', transaction_timestamp()),
					  date_trunc('second', transaction_timestamp())
					)
					""").param("id", placeId).param("provider_id", providerId)
					.param("snapshot_id", snapshotId).update();
			jdbc.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
					  observation_digest, recorded_at, place_name, category_name,
					  address_name, road_address_name, longitude, latitude, place_url
					) values (
					  :id, :provider_place_fk,
					  date_trunc('second', transaction_timestamp()), 1,
					  :digest, date_trunc('second', transaction_timestamp()), 'PinPop Cafe',
					  '음식점 > 카페', '서울 중구 태평로1가 31', '서울 중구 세종대로 110',
					  :longitude, :latitude, :place_url
					)
					""").param("id", snapshotId)
					.param("provider_place_fk", placeId)
					.param("place_url", "https://place.map.kakao.com/" + providerId)
					.param("digest", digest(1))
					.param("longitude", new BigDecimal("126.978000000000000"))
					.param("latitude", new BigDecimal("37.566500000000000"))
					.update();
		});
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from pinpop." + table).query(Long.class).single();
	}

	private static byte[] digest(int marker) {
		byte[] value = new byte[32];
		value[31] = (byte) marker;
		return value;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}

	private record CitationDigestRow(
			String sourceKind,
			String retrievalMethod,
			String sourceUrl,
			String sourceTitle,
			Instant observedAt,
			String digest) {
	}

	private record ClockWitnessPersistence(
			PlaceEnrichmentJobPersistencePort delegate,
			AtomicInteger databaseClockReads,
			AtomicBoolean capturedBeforeDispatch) implements PlaceEnrichmentJobPersistencePort {

		@Override
		public Instant databaseNow() {
			Instant value = this.delegate.databaseNow();
			if (this.databaseClockReads.incrementAndGet() == 2) {
				this.capturedBeforeDispatch.set(true);
			}
			return value;
		}

		@Override
		public Optional<ProviderObservation> findCurrentProviderObservation(UUID jobId) {
			return this.delegate.findCurrentProviderObservation(jobId);
		}

		@Override
		public Optional<Job> find(UUID jobId, boolean forUpdate) {
			return this.delegate.find(jobId, forUpdate);
		}

		@Override
		public List<Attempt> attempts(UUID jobId, boolean forUpdate) {
			return this.delegate.attempts(jobId, forUpdate);
		}

		@Override
		public Optional<AttemptLease> claimDue(
				UUID jobId, UUID attemptId, UUID processingToken) {
			return this.delegate.claimDue(jobId, attemptId, processingToken);
		}

		@Override
		public ExpiredRecovery recoverExpired(UUID jobId) {
			return this.delegate.recoverExpired(jobId);
		}

		@Override
		public boolean markRetryPending(RetryPending transition) {
			return this.delegate.markRetryPending(transition);
		}

		@Override
		public boolean markRetryPublished(UUID jobId, long processingFence) {
			return this.delegate.markRetryPublished(jobId, processingFence);
		}

		@Override
		public boolean markFailed(FailedTransition transition) {
			return this.delegate.markFailed(transition);
		}
	}
}
