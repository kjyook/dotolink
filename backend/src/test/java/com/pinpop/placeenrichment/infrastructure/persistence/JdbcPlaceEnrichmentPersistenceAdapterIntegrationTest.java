package com.pinpop.placeenrichment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ExpiredRecovery;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RecoveryStatus;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RetryPending;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.RenewalStatus;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.Admission;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleResult;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Citation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Fact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.FactSource;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItem;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemCitation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemFact;
import com.pinpop.placeenrichment.domain.persistence.CanonicalJson;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.CallReservationStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.RetrievalMethod;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SourceKind;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.StageStatus;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcPlaceEnrichmentPersistenceAdapterIntegrationTest {

	private static final UUID PLACE_ID = uuid(100);

	private static final UUID PLACE_SNAPSHOT_ID = uuid(101);

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static JdbcPlaceEnrichmentPersistenceAdapter persistence;

	private static TransactionTemplate transactions;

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
					"V10__add_tavily_research_checkpoint_and_provenance.sql",
					"V18__add_map_first_enrichment_profile.sql")) {
				if (migration.startsWith("V18__")) {
					// PostgreSQL parses dollar-quoted DO blocks; ScriptUtils splits their internal semicolons.
					try (var statement = connection.createStatement()) {
						statement.execute(java.nio.file.Files.readString(Path.of("..", "infra", "postgresql", "sql", migration)));
					}
				}
				else ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
		jdbc = JdbcClient.create(dataSource);
		persistence = new JdbcPlaceEnrichmentPersistenceAdapter(jdbc);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		transactions = null;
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
	void pinsProfilesAndConservesFencedCallReservationsAcrossRedelivery() {
		ScheduleResult legacy = schedule(uuid(900), uuid(901));
		ScheduleResult mapped = transactions.execute(ignored -> persistence.schedule(
				new ScheduleCommand(PLACE_ID, uuid(902), uuid(903), 2)));
		assertThat(mapped.jobId()).isNotEqualTo(legacy.jobId());
		assertThat(persistence.find(legacy.jobId(), false).orElseThrow().enrichmentVersion()).isOne();
		var first = transactions.execute(ignored -> persistence.claimDue(
				mapped.jobId(), uuid(904), uuid(905)).orElseThrow());
		long fence = first.job().processingFence();
		UUID token = first.job().processingToken();
		var reserved = transactions.execute(ignored -> persistence.reserveMapFirstCall(
				mapped.jobId(), fence, token, MapFirstCallObservation.Stage.TAVILY_MAP));
		assertThat(reserved.status()).isEqualTo(CallReservationStatus.RESERVED);
		assertThat(reserved.ordinal()).isZero();
		assertThat(transactions.execute(ignored -> persistence.reserveMapFirstCall(
				mapped.jobId(), fence, UUID.randomUUID(), MapFirstCallObservation.Stage.MODEL_MAP)).status())
				.isEqualTo(CallReservationStatus.FENCE_LOST);
		assertThat(transactions.<Boolean>execute(ignored -> persistence.completeMapFirstCall(
				mapped.jobId(), fence, token, reserved.ordinal(), new MapFirstCallObservation(
						MapFirstCallObservation.Stage.TAVILY_MAP, MapFirstCallObservation.Outcome.SUCCEEDED,
						500, 1, new BigDecimal("2"), null, null, null, null)))).isTrue();
		assertThat(transactions.<Boolean>execute(ignored -> persistence.markRetryPending(new RetryPending(
				mapped.jobId(), fence, token, AttemptReason.PROVIDER_TIMEOUT, 60)))).isTrue();
		assertThat(transactions.<Boolean>execute(ignored -> persistence.markRetryPublished(mapped.jobId(), fence))).isTrue();
		makeDue(mapped.jobId());
		var second = transactions.execute(ignored -> persistence.claimDue(
				mapped.jobId(), uuid(906), uuid(907)).orElseThrow());
		assertThat(second.job().enrichmentVersion()).isEqualTo(2);
		assertThat(second.job().providerCallCount()).isOne();
		for (int ordinal = 1; ordinal < 15; ordinal++) {
			var next = transactions.execute(ignored -> persistence.reserveMapFirstCall(mapped.jobId(),
					second.job().processingFence(), second.job().processingToken(),
					MapFirstCallObservation.Stage.MODEL_WEB));
			assertThat(next.ordinal()).isEqualTo(ordinal);
		}
		assertThat(transactions.execute(ignored -> persistence.reserveMapFirstCall(mapped.jobId(),
				second.job().processingFence(), second.job().processingToken(),
				MapFirstCallObservation.Stage.MODEL_WEB)).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
		assertThat(persistence.find(mapped.jobId(), false).orElseThrow().providerCallCount()).isEqualTo(15);
		assertThat(jdbc.sql("select provider_call_observations -> 1 -> 'actualCallCount' = 'null'::jsonb "
				+ "from pinpop.place_enrichment_jobs where id = :id").param("id", mapped.jobId())
				.query(Boolean.class).single()).isTrue();
	}

	@Test
	void callHistoryRejectsRawExtraFieldsAndLegacyDispatchReservations() {
		ScheduleResult legacy = schedule(uuid(910), uuid(911));
		var claim = transactions.execute(ignored -> persistence.claimDue(
				legacy.jobId(), uuid(912), uuid(913)).orElseThrow());
		assertThat(transactions.execute(ignored -> persistence.reserveMapFirstCall(legacy.jobId(),
				claim.job().processingFence(), claim.job().processingToken(),
				MapFirstCallObservation.Stage.TAVILY_MAP)).status()).isEqualTo(CallReservationStatus.FENCE_LOST);
		ScheduleResult mapped = transactions.execute(ignored -> persistence.schedule(
				new ScheduleCommand(PLACE_ID, uuid(914), uuid(915), 2)));
		var lease = transactions.execute(ignored -> persistence.claimDue(
				mapped.jobId(), uuid(916), uuid(917)).orElseThrow());
		transactions.execute(ignored -> persistence.reserveMapFirstCall(mapped.jobId(),
				lease.job().processingFence(), lease.job().processingToken(), MapFirstCallObservation.Stage.TAVILY_MAP));
		assertThatThrownBy(() -> jdbc.sql("update pinpop.place_enrichment_jobs "
				+ "set provider_call_observations = jsonb_set(provider_call_observations, '{0,prompt}', '\"forbidden\"') "
				+ "where id = :id").param("id", mapped.jobId()).update())
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
	}

	@Test
	void concurrentSamePlaceSchedulesExactlyOneJobAndOutboxWithOneDatabaseInstant()
			throws Exception {
		CountDownLatch ready = new CountDownLatch(2);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<ScheduleResult> first = executor.submit(() -> scheduleAfterBarrier(
					new ScheduleCommand(PLACE_ID, uuid(200), uuid(201)), ready));
			Future<ScheduleResult> second = executor.submit(() -> scheduleAfterBarrier(
					new ScheduleCommand(PLACE_ID, uuid(202), uuid(203)), ready));
			List<ScheduleResult> results = List.of(
					first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));

			assertThat(results).extracting(ScheduleResult::admission)
					.containsExactlyInAnyOrder(Admission.WINNER, Admission.EXISTING);
			assertThat(results).extracting(ScheduleResult::jobId).containsOnly(results.getFirst().jobId());
			assertThat(results).extracting(ScheduleResult::outboxId)
					.containsOnly(results.getFirst().outboxId());
			assertThat(results).extracting(ScheduleResult::requestedAt)
					.containsOnly(results.getFirst().requestedAt());
		}

		assertThat(count("place_enrichment_jobs")).isOne();
		assertThat(count("place_enrichment_outbox")).isOne();
		assertThat(jdbc.sql("""
				select job.requested_at = outbox.requested_at
				  and date_trunc('second', job.requested_at) = job.requested_at
				from pinpop.place_enrichment_jobs job
				join pinpop.place_enrichment_outbox outbox on outbox.job_id = job.id
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void exposesOneDatabaseClockAndTheCurrentOwnerFreeKakaoObservation() {
		ScheduleResult scheduled = schedule(uuid(205), uuid(206));
		Instant before = Instant.now().minusSeconds(1);
		Instant databaseNow = transactions.execute(status -> persistence.databaseNow());
		ProviderObservation observation = transactions.execute(status -> persistence
				.findCurrentProviderObservation(scheduled.jobId()).orElseThrow());

		assertThat(databaseNow).isAfterOrEqualTo(before);
		assertThat(databaseNow.getNano()).isZero();
		assertThat(observation.jobId()).isEqualTo(scheduled.jobId());
		assertThat(observation.providerPlaceId()).isEqualTo(PLACE_ID);
		assertThat(observation.providerSnapshotId()).isEqualTo(PLACE_SNAPSHOT_ID);
		assertThat(observation.providerPlaceExternalId()).isEqualTo("123");
		assertThat(observation.placeName()).isEqualTo("PinPop Cafe");
		assertThat(observation.roadAddressName()).isEqualTo("서울 중구 세종대로 110");
		assertThat(observation.addressName()).isEqualTo("서울 중구 태평로1가 31");
		assertThat(observation.preferredAddress()).isEqualTo("서울 중구 세종대로 110");
		assertThat(observation.categoryName()).isEqualTo("음식점 > 카페");
		assertThat(observation.placeUrl()).isEqualTo("https://place.map.kakao.com/123");
	}

	@Test
	void outboxRequiresMatchingRequestedTimeAndLiveSameTokenBeforeIncrementOrPublish() {
		ScheduleResult scheduled = schedule(uuid(210), uuid(211));
		UUID token = uuid(212);
		var claimed = transactions.execute(status -> persistence.claimBatch(token).getFirst());

		var renewed = transactions.execute(
				status -> persistence.renewForPublish(claimed.outboxId(), token));
		assertThat(renewed.status()).isEqualTo(RenewalStatus.RENEWED);
		assertThat(renewed.claim().publishAttemptCount()).isEqualTo(1);
		boolean published = transactions.execute(
				status -> persistence.markPublished(claimed.outboxId(), token));
		boolean duplicatePublished = transactions.execute(
				status -> persistence.markPublished(claimed.outboxId(), token));
		assertThat(published).isTrue();
		assertThat(duplicatePublished).isFalse();

		ScheduleResult mismatch = scheduleSecondPlace(uuid(220), uuid(221));
		UUID mismatchToken = uuid(222);
		var mismatchClaim = transactions.execute(
				status -> persistence.claimBatch(mismatchToken).getFirst());
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set requested_at = requested_at - interval '1 second'
				where id = :outbox_id
				""").param("outbox_id", mismatch.outboxId()).update();

		var mismatchResult = transactions.execute(
				status -> persistence.renewForPublish(mismatchClaim.outboxId(), mismatchToken));
		assertThat(mismatchResult.status()).isEqualTo(RenewalStatus.REQUESTED_AT_MISMATCH);
		assertThat(publishAttemptCount(mismatch.outboxId())).isZero();

		ScheduleResult expired = scheduleThirdPlace(uuid(230), uuid(231));
		UUID expiredToken = uuid(232);
		transactions.executeWithoutResult(status -> persistence.claimBatch(expiredToken));
		jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set requested_at = requested_at - interval '1 hour'
				where id = :job_id
				""").param("job_id", expired.jobId()).update();
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set requested_at = requested_at - interval '1 hour',
				    claim_until = date_trunc('second', transaction_timestamp())
				where id = :outbox_id
				""").param("outbox_id", expired.outboxId()).update();

		var expiredResult = transactions.execute(
				status -> persistence.renewForPublish(expired.outboxId(), expiredToken));
		assertThat(expiredResult.status()).isEqualTo(RenewalStatus.STALE_OR_EXPIRED);
		assertThat(publishAttemptCount(expired.outboxId())).isZero();
	}

	@Test
	void retryPendingBlocksNewAttemptUntilPublishedAndThirdLeaseExpiryKeepsAbandoned()
			throws Exception {
		ScheduleResult scheduled = schedule(uuid(300), uuid(301));
		UUID firstToken = uuid(302);
		AttemptLease first = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(303), firstToken).orElseThrow());

		boolean retryPending = transactions.execute(status -> persistence.markRetryPending(
				new RetryPending(scheduled.jobId(), first.job().processingFence(), firstToken,
						AttemptReason.PROVIDER_TIMEOUT, 60)));
		assertThat(retryPending).isTrue();
		makeDue(scheduled.jobId());
		var blockedClaim = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(304), uuid(305)));
		assertThat(blockedClaim).isEmpty();
		boolean retryPublished = transactions.execute(status -> persistence.markRetryPublished(
				scheduled.jobId(), first.job().processingFence()));
		assertThat(retryPublished).isTrue();

		AttemptLease second = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(306), uuid(307)).orElseThrow());
		expireLease(scheduled.jobId());
		ExpiredRecovery secondRecovery = transactions.execute(
				status -> persistence.recoverExpired(scheduled.jobId()));
		assertThat(secondRecovery.status()).isEqualTo(RecoveryStatus.RETRY_WAIT);
		assertThat(secondRecovery.attempt().status()).isEqualTo(AttemptStatus.ABANDONED);
		assertThat(secondRecovery.attempt().retryNotBefore()).isNotNull();

		makeDue(scheduled.jobId());
		AttemptLease third = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(308), uuid(309)).orElseThrow());
		assertThat(third.attempt().attemptNumber()).isEqualTo(3);
		expireLease(scheduled.jobId());
		ExpiredRecovery thirdRecovery = transactions.execute(
				status -> persistence.recoverExpired(scheduled.jobId()));

		assertThat(thirdRecovery.status()).isEqualTo(RecoveryStatus.FAILED_EXHAUSTED);
		assertThat(thirdRecovery.job().status()).isEqualTo(JobStatus.FAILED);
		assertThat(thirdRecovery.job().terminalReason())
				.isEqualTo(JobTerminalReason.ATTEMPT_EXHAUSTED);
		assertThat(thirdRecovery.attempt().status()).isEqualTo(AttemptStatus.ABANDONED);
		assertThat(thirdRecovery.attempt().retryNotBefore()).isNull();
		assertThat(persistence.attempts(scheduled.jobId(), false)).hasSize(3);
	}

	@Test
	void terminalAggregateCommitsAllRelationsUnderOneFenceAndStaleWriterMutatesZero() {
		ScheduleResult scheduled = schedule(uuid(400), uuid(401));
		UUID token = uuid(402);
		AttemptLease lease = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(403), token).orElseThrow());
		PlaceEnrichmentAggregate aggregate = aggregate(
				scheduled.jobId(), lease.job().providerPlaceId(), lease.databaseNow());
		var receipts = new JdbcResearchSubmissionAdapter(jdbc);
		var execution = new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext(
				scheduled.jobId(), lease.job().processingFence(), token);
		assertThat(transactions.execute(status -> receipts.reserve(execution, digest(42))).maySubmit()).isTrue();
		assertThat(Boolean.TRUE.equals(transactions.execute(
				status -> receipts.accepted(execution, "research-one")))).isTrue();

		boolean committed = transactions.execute(status -> persistence.persist(
				new TerminalResult(
						scheduled.jobId(), lease.job().processingFence(), token,
						AttemptStatus.SUCCEEDED, null, aggregate)));
		assertThat(committed).isTrue();
		assertThat(jdbc.sql("select state from pinpop.place_enrichment_research_requests where job_id = :job")
				.param("job", scheduled.jobId()).query(String.class).single()).isEqualTo("TERMINAL");
		assertThat(jdbc.sql("select request_id is null from pinpop.place_enrichment_research_requests where job_id = :job")
				.param("job", scheduled.jobId()).query(Boolean.class).single()).isTrue();
		boolean staleCommit = transactions.execute(status -> persistence.persist(
				new TerminalResult(
						scheduled.jobId(), lease.job().processingFence(), token,
						AttemptStatus.SUCCEEDED, null, aggregate)));
		assertThat(staleCommit).isFalse();

		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status())
				.isEqualTo(JobStatus.READY);
		assertThat(count("place_enrichment_snapshots")).isOne();
		assertThat(count("place_enrichment_facts")).isOne();
		assertThat(count("place_enrichment_citations")).isOne();
		assertThat(count("place_enrichment_fact_sources")).isOne();
		assertThat(count("place_enrichment_summary_items")).isOne();
		assertThat(count("place_enrichment_summary_item_facts")).isOne();
		assertThat(count("place_enrichment_summary_item_citations")).isOne();
		assertThat(jdbc.sql("""
				select citation.observed_at = snapshot.researched_at
				from pinpop.place_enrichment_snapshots snapshot
				join pinpop.place_enrichment_citations citation
				  on citation.snapshot_id = snapshot.id
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void mapFirstGraphKeepsLiteralValuesProvenanceAndSixteenKeywordsUnderOneFence() {
		var scheduled = transactions.execute(ignored -> persistence.schedule(new ScheduleCommand(PLACE_ID, uuid(420), uuid(421), 2)));
		var lease = transactions.execute(ignored -> persistence.claimDue(scheduled.jobId(), uuid(422), uuid(423)).orElseThrow());
		var snapshot = com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshotFixtures.ready(
				scheduled.jobId(), PLACE_ID, lease.databaseNow());
		var terminal = TerminalResult.mapFirst(scheduled.jobId(), lease.job().processingFence(), lease.job().processingToken(), snapshot);
		assertThat(transactions.<Boolean>execute(ignored -> persistence.persist(terminal))).isTrue();
		assertThat(transactions.<Boolean>execute(ignored -> persistence.persist(terminal))).isFalse();
		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status()).isEqualTo(JobStatus.READY);
		assertThat(count("place_enrichment_research_requests")).isZero();
		assertThat(count("place_enrichment_facts")).isEqualTo(20);
		assertThat(count("place_enrichment_citations")).isEqualTo(2);
		assertThat(count("place_enrichment_summary_items")).isEqualTo(16);
		assertThat(jdbc.sql("select fact_value ->> 'text' from pinpop.place_enrichment_facts where fact_type = 'PARKING'")
				.query(String.class).single()).isEqualTo("자체 주차장 없음·인근 유료주차장 이용 가능");
		assertThat(jdbc.sql("select map_first_metadata -> 'conflicts' -> 0 ->> 'selectionReason' from pinpop.place_enrichment_snapshots")
				.query(String.class).single()).isEqualTo("UNRESOLVED");
		assertThat(jdbc.sql("select bool_and(retrieval_method = 'TAVILY_EXTRACT') from pinpop.place_enrichment_citations")
				.query(Boolean.class).single()).isTrue();
		assertThat(jdbc.sql("select keyword_values[1] from pinpop.place_enrichment_summary_items order by item_ordinal")
				.query(String.class).list()).containsExactlyElementsOf(snapshot.keywords().stream().map(k -> k.text()).toList());
		assertThat(jdbc.sql("select bool_and(array_length(keyword_values, 1) = 1 and template_key = 'map-first.keyword.v1') from pinpop.place_enrichment_summary_items")
				.query(Boolean.class).single()).isTrue();
	}

	@Test
	void researchReservationSurvivesAdapterRestartAndRejectsExpiredFence() {
		ScheduleResult scheduled = schedule(uuid(450), uuid(451));
		AttemptLease lease = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(452), uuid(453)).orElseThrow());
		assertThat(java.time.Duration.between(lease.databaseNow(), lease.job().processingUntil()).toSeconds()).isEqualTo(240);
		var execution = new com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext(
				scheduled.jobId(), lease.job().processingFence(), lease.job().processingToken());
		var first = new JdbcResearchSubmissionAdapter(jdbc);
		assertThat(transactions.execute(status -> first.reserve(execution, digest(42))).maySubmit()).isTrue();
		var restarted = new JdbcResearchSubmissionAdapter(jdbc);
		var unknown = transactions.execute(status -> restarted.reserve(execution, digest(42)));
		assertThat(unknown.maySubmit()).isFalse();
		assertThat(unknown.requestId()).isNull();
		assertThat(Boolean.TRUE.equals(transactions.execute(
				status -> first.accepted(execution, "research-one")))).isTrue();
		var known = transactions.execute(status -> restarted.reserve(execution, digest(42)));
		assertThat(known.maySubmit()).isFalse();
		assertThat(known.requestId()).isEqualTo("research-one");
		for (int index = 0; index < 36; index++) {
			assertThat(Boolean.TRUE.equals(transactions.execute(
					status -> restarted.reservePoll(execution, "research-one")))).isTrue();
		}
		assertThat(Boolean.TRUE.equals(transactions.execute(
				status -> restarted.reservePoll(execution, "research-one")))).isFalse();
		expireLease(scheduled.jobId());
		assertThat(Boolean.TRUE.equals(transactions.execute(
				status -> restarted.accepted(execution, "replacement")))).isFalse();
		assertThat(Boolean.TRUE.equals(transactions.execute(status -> persistence.persist(new TerminalResult(scheduled.jobId(),
				lease.job().processingFence(), lease.job().processingToken(), AttemptStatus.SUCCEEDED, null,
				aggregate(scheduled.jobId(), lease.job().providerPlaceId(), lease.databaseNow())))))).isFalse();
	}

	@Test
	void failedTransitionWritesNoSnapshotAndRequiresExactFence() {
		ScheduleResult scheduled = schedule(uuid(500), uuid(501));
		UUID token = uuid(502);
		AttemptLease lease = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(503), token).orElseThrow());

		boolean staleFailure = transactions.execute(status -> persistence.markFailed(
				new FailedTransition(
						scheduled.jobId(), lease.job().processingFence() + 1, token,
						AttemptStatus.FAILED_PERMANENT,
						AttemptReason.PROVIDER_CLIENT_ERROR,
						JobTerminalReason.PROVIDER_PERMANENT_FAILURE)));
		boolean failed = transactions.execute(status -> persistence.markFailed(
				new FailedTransition(
						scheduled.jobId(), lease.job().processingFence(), token,
						AttemptStatus.FAILED_PERMANENT,
						AttemptReason.PROVIDER_CLIENT_ERROR,
						JobTerminalReason.PROVIDER_PERMANENT_FAILURE)));
		assertThat(staleFailure).isFalse();
		assertThat(failed).isTrue();

		assertThat(persistence.find(scheduled.jobId(), false).orElseThrow().status())
				.isEqualTo(JobStatus.FAILED);
		assertThat(count("place_enrichment_snapshots")).isZero();
	}

	private ScheduleResult scheduleAfterBarrier(ScheduleCommand command, CountDownLatch ready)
			throws InterruptedException {
		return transactions.execute(status -> {
			ready.countDown();
			try {
				if (!ready.await(5, TimeUnit.SECONDS)) {
					throw new IllegalStateException("schedule barrier timed out");
				}
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(interrupted);
			}
			return persistence.schedule(command);
		});
	}

	private ScheduleResult schedule(UUID jobId, UUID outboxId) {
		return transactions.execute(
				status -> persistence.schedule(new ScheduleCommand(PLACE_ID, jobId, outboxId)));
	}

	private ScheduleResult scheduleSecondPlace(UUID jobId, UUID outboxId) {
		UUID placeId = uuid(120);
		insertProviderPlace(placeId, uuid(121), "456");
		return transactions.execute(
				status -> persistence.schedule(new ScheduleCommand(placeId, jobId, outboxId)));
	}

	private ScheduleResult scheduleThirdPlace(UUID jobId, UUID outboxId) {
		UUID placeId = uuid(130);
		insertProviderPlace(placeId, uuid(131), "789");
		return transactions.execute(
				status -> persistence.schedule(new ScheduleCommand(placeId, jobId, outboxId)));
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

	private void expireLease(UUID jobId) {
		jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set requested_at = requested_at - interval '1 hour',
				    processing_until = date_trunc('second', transaction_timestamp())
				where id = :job_id
				""").param("job_id", jobId).update();
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set requested_at = requested_at - interval '1 hour'
				where job_id = :job_id
				""").param("job_id", jobId).update();
	}

	private PlaceEnrichmentAggregate aggregate(
			UUID jobId, UUID providerPlaceId, Instant researchedAt) {
		UUID snapshotId = uuid(410);
		UUID factId = uuid(411);
		UUID citationId = uuid(412);
		UUID itemId = uuid(413);
		return new PlaceEnrichmentAggregate(
				snapshotId, jobId, providerPlaceId, SnapshotStatus.READY,
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, researchedAt, null,
				List.of(new Fact(
						factId, FactType.REPRESENTATIVE_MENU, 0,
						"{\"name\":\"말차라떼\"}", CanonicalJson.factDigest(
								FactType.REPRESENTATIVE_MENU, "{\"name\":\"말차라떼\"}"))),
				List.of(new Citation(
						citationId, 0, SourceKind.GENERAL_WEB_PAGE,
						RetrievalMethod.TAVILY_SEARCH,
						"https://public.pinpop.example/menu", "대표 메뉴", null,
						researchedAt, CanonicalJson.citationDigest(
								SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_SEARCH,
								"https://public.pinpop.example/menu", "대표 메뉴", researchedAt))),
				List.of(new FactSource(factId, citationId, 0)),
				List.of(new SummaryItem(
						itemId, 0, FactType.REPRESENTATIVE_MENU,
						"place-summary.representative-menu/v1",
						"말차라떼가 대표 메뉴예요.", List.of("말차라떼"))),
				List.of(new SummaryItemFact(itemId, factId, 0)),
				List.of(new SummaryItemCitation(itemId, citationId, 0)));
	}

	private void insertProviderPlace() {
		insertProviderPlace(PLACE_ID, PLACE_SNAPSHOT_ID, "123");
	}

	private void insertProviderPlace(UUID placeId, UUID snapshotId, String externalId) {
		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (
					  :id, 'KAKAO', :provider_place_id, :snapshot_id,
					  date_trunc('second', transaction_timestamp()),
					  date_trunc('second', transaction_timestamp())
					)
					""")
					.param("id", placeId)
					.param("provider_place_id", externalId)
					.param("snapshot_id", snapshotId)
					.update();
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
					""")
					.param("id", snapshotId)
					.param("provider_place_fk", placeId)
					.param("digest", digest(1))
					.param("longitude", new BigDecimal("126.978000000000000"))
					.param("latitude", new BigDecimal("37.566500000000000"))
					.param("place_url", "https://place.map.kakao.com/" + externalId)
					.update();
		});
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from pinpop." + table).query(Long.class).single();
	}

	private int publishAttemptCount(UUID outboxId) {
		return jdbc.sql("""
				select publish_attempt_count from pinpop.place_enrichment_outbox
				where id = :id
				""").param("id", outboxId).query(Integer.class).single();
	}

	private static byte[] digest(int marker) {
		byte[] value = new byte[32];
		value[31] = (byte) marker;
		return value;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}
}
