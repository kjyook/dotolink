package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentAggregateFactory;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.research.GeneralResearchParser;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryPolicy;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.CursorPosition;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRequest;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcSavedPlaceCardQueryAdapterIntegrationTest {

	private static final UUID OWNER = uuid(1);

	private static final UUID OTHER_OWNER = uuid(2);

	private static PostgreSQLContainer postgres;

	private static JdbcClient admin;

	private static TransactionTemplate transactions;

	private static DataSource runtimeDataSource;

	private CountingDataSource counting;

	private JdbcSavedPlaceCardQueryAdapter adapter;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (Connection connection = dataSource.getConnection()) {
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
		admin = JdbcClient.create(dataSource);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		admin.sql("create role pinpop_auth_runtime login password 'pp149-query-test-runtime'")
				.update();
		admin.sql("grant connect on database pinpop to pinpop_auth_runtime").update();
		admin.sql("grant usage on schema pinpop to pinpop_auth_runtime").update();
		admin.sql("""
				grant select on
				  pinpop.provider_places,
				  pinpop.provider_place_snapshots,
				  pinpop.user_sources,
				  pinpop.user_place_cards,
				  pinpop.user_place_card_sources,
				  pinpop.saved_place_card_batch_requests,
				  pinpop.saved_place_card_batch_results,
				  pinpop.source_context_snapshots,
				  pinpop.source_place_contexts,
				  pinpop.place_enrichment_jobs,
				  pinpop.place_enrichment_snapshots,
				  pinpop.place_enrichment_facts,
				  pinpop.place_enrichment_citations,
				  pinpop.place_enrichment_fact_sources,
				  pinpop.place_enrichment_summary_items,
				  pinpop.place_enrichment_summary_item_facts,
				  pinpop.place_enrichment_summary_item_citations
				to pinpop_auth_runtime
				""").update();
		runtimeDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", "pp149-query-test-runtime");
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void reset() {
		admin.sql("""
				truncate table
				  pinpop.saved_place_card_batch_results,
				  pinpop.saved_place_card_batch_requests,
				  pinpop.user_place_card_sources,
				  pinpop.user_place_cards,
				  pinpop.user_sources,
				  pinpop.provider_place_snapshots,
				  pinpop.provider_places,
				  pinpop.auth_users
				cascade
				""").update();
		insertOwner(OWNER);
		insertOwner(OTHER_OWNER);
		this.counting = new CountingDataSource(runtimeDataSource);
		this.adapter = new JdbcSavedPlaceCardQueryAdapter(JdbcClient.create(this.counting));
	}

	@Test
	void detailUsesAtMostTwoStatementsOwnerPredicateCurrentSnapshotAndBoundedSources() {
		Seed seed = seedCard(10, OWNER, "Current place", "대구광역시 중구 도로 1",
				"대구 중구 지번 1", "CE7", "카페", 22, true,
				Instant.parse("2026-08-26T10:00:00.123456Z"));
		long beforeRows = privateRowCount();
		JdbcClient runtime = JdbcClient.create(runtimeDataSource);
		assertThat(runtime.sql("select current_user").query(String.class).single())
				.isEqualTo("pinpop_auth_runtime");
		assertThat(runtime.sql("""
				select has_table_privilege(
				  current_user, 'pinpop.user_place_cards', 'INSERT')
				""").query(Boolean.class).single()).isFalse();

		DetailRecord detail = this.adapter.findDetail(OWNER, seed.cardId(), 21).orElseThrow();

		assertThat(this.counting.statements()).isEqualTo(2);
		assertThat(detail.placeName()).isEqualTo("Current place");
		assertThat(detail.roadAddress()).isEqualTo("대구광역시 중구 도로 1");
		assertThat(detail.providerObservedAt()).isEqualTo(seed.currentObservedAt());
		assertThat(detail.providerSnapshotRevision()).isEqualTo(1);
		assertThat(detail.cardRevision()).isEqualTo(22);
		assertThat(detail.sources()).hasSize(20);
		assertThat(detail.sourcesTruncated()).isTrue();
		assertThat(detail.sources().getFirst().sourceId())
				.isEqualTo(detail.representativeSourceId());
		assertThat(detail.sources().getFirst().representative()).isTrue();
		assertThat(privateRowCount()).isEqualTo(beforeRows);

		this.counting.reset();
		assertThat(this.adapter.findDetail(OTHER_OWNER, seed.cardId(), 21)).isEmpty();
		assertThat(this.counting.statements()).isEqualTo(1);
		this.counting.reset();
		assertThat(this.adapter.findDetail(OWNER, uuid(9999), 21)).isEmpty();
		assertThat(this.counting.statements()).isEqualTo(1);
	}

	@Test
	void detailV2NoJobExecutesTheBoundedFourStatementReadWithoutWriting() {
		Seed seed = seedCard(11, OWNER, "V2 place", "서울특별시 마포구 도로 1",
				"서울 마포구 지번 1", "CE7", "카페", 2, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		long beforeRows = privateRowCount();
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		var result = detailV2.findDetailV2(OWNER, seed.cardId()).orElseThrow();

		assertThat(this.counting.statements()).isEqualTo(4);
		assertThat(result.inherited().cardId()).isEqualTo(seed.cardId());
		assertThat(result.sourceContexts()).isEmpty();
		assertThat(result.sharedPlaceClaims()).isEmpty();
		assertThat(result.placeEnrichment()).isNull();
		assertThat(privateRowCount()).isEqualTo(beforeRows);
	}

	@Test
	void detailV2ReadsPersistedTerminalFactsCitationsSummaryAndKeywordsInFourStatements() {
		Seed seed = seedCard(12, OWNER, "Enriched place", "서울특별시 마포구 도로 2",
				"서울 마포구 지번 2", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		UUID factId = uuid(12_901);
		UUID citationId = uuid(12_902);
		seedReadyEnrichment(seed, factId, citationId);
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		var result = detailV2.findDetailV2(OWNER, seed.cardId()).orElseThrow();

		assertThat(this.counting.statements()).isEqualTo(4);
		assertThat(result.placeEnrichment()).satisfies(enrichment -> {
			assertThat(enrichment.status()).isEqualTo("READY");
			assertThat(enrichment.facts()).singleElement().satisfies(fact -> {
				assertThat(fact.id()).isEqualTo(factId);
				assertThat(fact.type()).isEqualTo("REPRESENTATIVE_MENU");
				assertThat(fact.value().get("name").textValue()).isEqualTo("말차라떼");
				assertThat(fact.citationIds()).containsExactly(citationId);
			});
			assertThat(enrichment.citations()).singleElement();
			assertThat(enrichment.summaryItems()).singleElement().satisfies(summary -> {
				assertThat(summary.topic()).isEqualTo("MENU");
				assertThat(summary.text()).isEqualTo("말차라떼가 대표 메뉴예요.");
				assertThat(summary.factIds()).containsExactly(factId);
			});
			assertThat(enrichment.keywords()).containsExactly("말차라떼");
			assertThat(enrichment.businessHours().status()).isEqualTo("NOT_FOUND");
		});
	}

	@Test
	void detailV2RoundTripsParsedSourceReviewThroughRealPersistenceWithoutChangingStoredContract() {
		Seed seed = seedCard(21, OWNER, "카페 온", "서울 마포구 길 12",
				"서울 마포구 지번 12", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		var persistence = new JdbcPlaceEnrichmentPersistenceAdapter(admin);
		var scheduled = transactions.execute(status -> persistence.schedule(
				new ScheduleCommand(seed.placeId(), uuid(21_001), uuid(21_002))));
		var lease = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(21_003), uuid(21_004)).orElseThrow());
		var citation = new ResearchFact.Citation(ResearchFact.SourceKind.GENERAL_WEB_PAGE,
				ResearchFact.RetrievalMethod.TAVILY_SEARCH,
				"https://food.example.org/review", "카페 온 후기", null, lease.databaseNow());
		var parsed = GeneralResearchParser.parse(List.of(new GeneralResearchParser.SearchSource(citation,
				"카페 온\n서울 마포구 길 12\n음식은 맛있었지만 서비스는 아쉬웠어요.", 0)),
				"카페 온", "서울 마포구 길 12");
		var research = new Result(new StageResult(StageStatus.AVAILABLE, parsed.facts(), null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));
		AtomicInteger ids = new AtomicInteger(21_100);
		var aggregate = new PlaceEnrichmentAggregateFactory(
				new PlaceEnrichmentSummaryPolicy(), () -> uuid(ids.incrementAndGet()))
				.create(lease.job(), research, SnapshotStatus.READY, null, lease.databaseNow()).aggregate();
		boolean committed = transactions.execute(status -> persistence.persist(new TerminalResult(
				scheduled.jobId(), lease.job().processingFence(), lease.job().processingToken(),
				AttemptStatus.SUCCEEDED, null, aggregate)));
		assertThat(committed).isTrue();
		long beforeRows = privateRowCount();
		var detailV2 = new JdbcSavedPlaceCardDetailV2QueryAdapter(
				JdbcClient.create(this.counting), this.adapter);

		var result = detailV2.findDetailV2(OWNER, seed.cardId()).orElseThrow();

		assertThat(this.counting.statements()).isEqualTo(4);
		assertThat(result.placeEnrichment()).satisfies(enrichment -> {
			assertThat(enrichment.status()).isEqualTo("READY");
			assertThat(enrichment.facts()).singleElement().satisfies(fact -> {
				assertThat(fact.type()).isEqualTo("SIGNATURE_FEATURE");
				assertThat(fact.value().get("predicate").textValue()).isEqualTo("HAS");
				assertThat(fact.value().get("label").textValue())
						.isEqualTo("「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기");
				assertThat(fact.citationIds()).containsExactly(aggregate.citations().getFirst().id());
			});
			assertThat(enrichment.citations()).singleElement();
			assertThat(enrichment.summaryItems()).singleElement().satisfies(summary -> {
				assertThat(summary.text()).isEqualTo("「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기가 있어요.");
				assertThat(summary.factIds()).containsExactly(aggregate.facts().getFirst().id());
			});
			assertThat(enrichment.keywords()).containsExactly("방문 후기");
		});
		assertThat(privateRowCount()).isEqualTo(beforeRows);
	}

	@Test
	void detailV2RoundTripsResearchDateAndHoursWithoutKakaoMisattribution() {
		Seed seed = seedCard(22, OWNER, "카페 온", "서울 마포구 길 12",
				"서울 마포구 지번 12", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		var persistence = new JdbcPlaceEnrichmentPersistenceAdapter(admin);
		var scheduled = transactions.execute(status -> persistence.schedule(
				new ScheduleCommand(seed.placeId(), uuid(22_001), uuid(22_002))));
		var lease = transactions.execute(status -> persistence.claimDue(
				scheduled.jobId(), uuid(22_003), uuid(22_004)).orElseThrow());
		Instant published = lease.databaseNow().minusSeconds(86_400);
		var citation = new ResearchFact.Citation(ResearchFact.SourceKind.GENERAL_WEB_PAGE,
				ResearchFact.RetrievalMethod.TAVILY_RESEARCH,
				"https://food.example.org/review", "카페 온 후기", published, lease.databaseNow());
		var days = java.util.Arrays.stream(ResearchFact.Day.values()).map(day ->
				new ResearchFact.DayHours(day, ResearchFact.HoursStatus.OPEN,
						List.of(new ResearchFact.Interval("10:00", "21:00", false)), List.of())).toList();
		var hours = new ResearchFact(new ResearchFact.BusinessHours("Asia/Seoul", days, List.of()), List.of(citation));
		var feature = new ResearchFact(new ResearchFact.SignatureFeature("음악이 좋다는 후기", ResearchFact.Predicate.HAS),
				List.of(citation));
		var research = new Result(new StageResult(StageStatus.AVAILABLE, List.of(feature), null, false, false),
				new StageResult(StageStatus.AVAILABLE, List.of(hours), null, false, false));
		AtomicInteger ids = new AtomicInteger(22_100);
		var aggregate = new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(), () -> uuid(ids.incrementAndGet()))
				.create(lease.job(), research, SnapshotStatus.READY, null, lease.databaseNow()).aggregate();
		assertThat(Boolean.TRUE.equals(transactions.execute(status -> persistence.persist(new TerminalResult(
				scheduled.jobId(), lease.job().processingFence(), lease.job().processingToken(),
				AttemptStatus.SUCCEEDED, null, aggregate))))).isTrue();
		var detail = new JdbcSavedPlaceCardDetailV2QueryAdapter(JdbcClient.create(this.counting), this.adapter)
				.findDetailV2(OWNER, seed.cardId()).orElseThrow();
		assertThat(detail.placeEnrichment().citations()).singleElement().satisfies(row -> {
			assertThat(row.retrievalMethod()).isEqualTo("TAVILY_RESEARCH");
			assertThat(row.publishedAt()).isEqualTo(published);
		});
		assertThat(detail.placeEnrichment().businessHours().status()).isEqualTo("AVAILABLE");
		assertThat(detail.placeEnrichment().businessHours().citationIds())
				.containsExactly(aggregate.citations().getFirst().id());
	}

	@Test
	void detailV2HidesConflictedHoursSurvivorAndItsPrivateCitation() {
		Seed seed = seedCard(13, OWNER, "Conflicted hours place", "서울특별시 마포구 도로 3",
				"서울 마포구 지번 3", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		seedConflictedHoursEnrichment(seed, uuid(13_901), uuid(13_902));
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		var result = detailV2.findDetailV2(OWNER, seed.cardId()).orElseThrow();

		assertThat(this.counting.statements()).isEqualTo(4);
		assertThat(result.placeEnrichment()).satisfies(enrichment -> {
			assertThat(enrichment.status()).isEqualTo("PARTIAL");
			assertThat(enrichment.facts()).isEmpty();
			assertThat(enrichment.citations()).isEmpty();
			assertThat(enrichment.summaryItems()).isEmpty();
			assertThat(enrichment.keywords()).isEmpty();
			assertThat(enrichment.businessHours().status()).isEqualTo("CONFLICTED");
			assertThat(enrichment.businessHours().value()).isNull();
			assertThat(enrichment.businessHours().citationIds()).isEmpty();
		});
	}

	@Test
	void detailV2RejectsPersistedOrphanCitationInsteadOfSilentlyFilteringIt() {
		Seed seed = seedCard(14, OWNER, "Orphan citation place", "서울특별시 마포구 도로 4",
				"서울 마포구 지번 4", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		seedReadyEnrichment(seed, uuid(14_901), uuid(14_902));
		admin.sql("""
				insert into pinpop.place_enrichment_citations (
				  id, snapshot_id, citation_ordinal, source_kind, retrieval_method,
				  source_url, source_title, observed_at, citation_digest, created_at
				) values (
				  :id, :snapshot_id, 1, 'GENERAL_WEB_PAGE', 'TAVILY_SEARCH',
				  'https://public.pinpop.example/orphan', '고립된 출처', :observed_at,
				  decode(repeat('05', 32), 'hex'), :created_at)
				""").param("id", uuid(14_905)).param("snapshot_id", uuid(12_903))
				.param("observed_at", timestamp(Instant.parse("2026-09-01T00:00:01Z")))
				.param("created_at", timestamp(Instant.parse("2026-09-01T00:00:02Z")))
				.update();
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		assertThatThrownBy(() -> detailV2.findDetailV2(OWNER, seed.cardId()))
				.isInstanceOfSatisfying(SavedPlaceCardQueryFailure.class,
						failure -> assertThat(failure.kind())
								.isEqualTo(SavedPlaceCardQueryFailure.Kind.INVARIANT));
	}

	@Test
	void detailV2RejectsUncitedHiddenConflictedHoursFact() {
		Seed seed = seedCard(15, OWNER, "Uncited hours place", "서울특별시 마포구 도로 5",
				"서울 마포구 지번 5", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		seedConflictedHoursEnrichment(seed, uuid(15_901), uuid(15_902));
		admin.sql("delete from pinpop.place_enrichment_fact_sources").update();
		admin.sql("delete from pinpop.place_enrichment_citations").update();
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		assertThatThrownBy(() -> detailV2.findDetailV2(OWNER, seed.cardId()))
				.isInstanceOfSatisfying(SavedPlaceCardQueryFailure.class,
						failure -> assertThat(failure.kind())
								.isEqualTo(SavedPlaceCardQueryFailure.Kind.INVARIANT));
	}

	@Test
	void detailV2RejectsHiddenConflictedHoursWithoutAnyStatedSchedule() {
		Seed seed = seedCard(18, OWNER, "Unstated conflicted hours place",
				"서울특별시 마포구 도로 8", "서울 마포구 지번 8", "CE7", "카페", 1,
				false, Instant.parse("2026-08-26T10:00:00Z"));
		seedConflictedHoursEnrichment(seed, uuid(18_901), uuid(18_902));
		admin.sql("""
				update pinpop.place_enrichment_facts
				set fact_value = jsonb_set(
				  jsonb_set(fact_value, '{days,0,status}', '"NOT_STATED"'::jsonb),
				  '{days,0,openIntervals}', '[]'::jsonb)
				where fact_type = 'BUSINESS_HOURS'
				""").update();
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		assertInvariantFailure(detailV2, seed.cardId());
	}

	@Test
	void detailV2RejectsPartialStageFailureWithoutUsableOrConflictedData() {
		Seed seed = seedCard(16, OWNER, "Invalid partial place", "서울특별시 마포구 도로 6",
				"서울 마포구 지번 6", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		seedPartialWithoutUsableData(seed);
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		assertInvariantFailure(detailV2, seed.cardId());
	}

	@Test
	void detailV2RejectsMismatchedJobAndSnapshotPartialReasons() {
		Seed seed = seedCard(17, OWNER, "Mismatched reason place", "서울특별시 마포구 도로 7",
				"서울 마포구 지번 7", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		seedConflictedHoursEnrichment(seed, uuid(17_901), uuid(17_902));
		admin.sql("""
				update pinpop.place_enrichment_jobs
				set terminal_reason = 'STAGE_FAILED'
				where provider_place_fk = :place_id
				""").param("place_id", seed.placeId()).update();
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		assertInvariantFailure(detailV2, seed.cardId());
	}

	@Test
	void detailV2RejectsEveryPersistedOrdinalGap() {
		Seed seed = seedCard(18, OWNER, "Ordinal gap place", "서울특별시 마포구 도로 8",
				"서울 마포구 지번 8", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		seedReadyEnrichment(seed, uuid(18_901), uuid(18_902));
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);
		for (OrdinalMutation mutation : List.of(
				new OrdinalMutation("place_enrichment_facts", "fact_ordinal"),
				new OrdinalMutation("place_enrichment_citations", "citation_ordinal"),
				new OrdinalMutation("place_enrichment_fact_sources", "citation_ordinal"),
				new OrdinalMutation("place_enrichment_summary_items", "item_ordinal"),
				new OrdinalMutation("place_enrichment_summary_item_facts", "fact_ordinal"),
				new OrdinalMutation(
						"place_enrichment_summary_item_citations", "citation_ordinal"))) {
			admin.sql("update pinpop." + mutation.table()
					+ " set " + mutation.column() + " = 1").update();
			assertInvariantFailure(detailV2, seed.cardId());
			admin.sql("update pinpop." + mutation.table()
					+ " set " + mutation.column() + " = 0").update();
		}
	}

	@Test
	void detailV2KeepsV5ContextsAndClaimsInExposedSourceOrderAndOwnerScope() {
		Seed seed = seedCard(19, OWNER, "Context place", "서울특별시 마포구 도로 9",
				"서울 마포구 지번 9", "CE7", "카페", 3, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		UUID representative = uuid(19 * 100L + 10);
		UUID nextSource = uuid(19 * 100L + 11);
		seedSourceContext(representative, uuid(19_901), 19_901, "대표 분위기");
		seedSourceContext(nextSource, uuid(19_902), 19_902, "후속 분위기");
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		var result = detailV2.findDetailV2(OWNER, seed.cardId()).orElseThrow();

		assertThat(this.counting.statements()).isEqualTo(4);
		assertThat(result.sourceContexts())
				.extracting(context -> context.sourceId())
				.containsExactly(representative, nextSource);
		assertThat(result.sourceContexts())
				.extracting(context -> context.sourceContextId())
				.containsExactly("pc-1", "pc-1");
		assertThat(result.sharedPlaceClaims())
				.extracting(claim -> claim.sourceId() + ":" + claim.text())
				.containsExactly(
						representative + ":대표 분위기", nextSource + ":후속 분위기");

		this.counting.reset();
		assertThat(detailV2.findDetailV2(OTHER_OWNER, seed.cardId())).isEmpty();
		assertThat(this.counting.statements()).isEqualTo(1);
	}

	@Test
	void storedCaptionHoursWithLfRemainOwnerScopedInDetailRecord() {
		Seed seed = seedCard(26, OWNER, "Caption hours place", "대구광역시 중구 도로 26",
				"대구 중구 지번 26", "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		UUID source = uuid(26 * 100L + 10);
		UUID snapshot = uuid(26_901);
		String hours = "평일 12:00 - 21:00\n화요일 휴무";
		admin.sql("update pinpop.user_sources set normalized_url = :url where id = :source_id")
				.param("url", "https://www.instagram.com/p/Caption26/")
				.param("source_id", source).update();
		seedSourceContext(source, snapshot, 26_901, "차분한 분위기");
		admin.sql("""
				update pinpop.source_place_contexts
				set place_context = jsonb_set(place_context, '{businessHours}',
				  jsonb_build_array(jsonb_build_object(
				    'text', :hours,
				    'evidenceRef', jsonb_build_object(
				      'channel', 'CAPTION', 'startCodePoint', 0, 'endCodePoint', 1))))
				where source_context_snapshot_id = :snapshot_id
				""").param("hours", hours).param("snapshot_id", snapshot).update();
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);
		var stored = detailV2.findDetailV2(OWNER, seed.cardId()).orElseThrow();
		assertThat(stored.sourceContexts().getFirst().businessHours().getFirst().text())
				.isEqualTo(hours);
		assertThat(stored.inherited().cardId()).isEqualTo(seed.cardId());
		assertThat(detailV2.findDetailV2(OTHER_OWNER, seed.cardId())).isEmpty();
	}

	@Test
	void detailV2ProjectsActiveAndFailedJobsWithoutSnapshotPayloads() {
		Seed preparing = seedCard(24, OWNER, "Preparing place", "서울특별시 마포구 도로 10",
				null, "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:00Z"));
		Seed failed = seedCard(25, OWNER, "Failed place", "서울특별시 마포구 도로 11",
				null, "CE7", "카페", 1, false,
				Instant.parse("2026-08-26T10:00:01Z"));
		seedEnrichmentJob(preparing, "PENDING");
		seedEnrichmentJob(failed, "FAILED");
		JdbcSavedPlaceCardDetailV2QueryAdapter detailV2 =
				new JdbcSavedPlaceCardDetailV2QueryAdapter(
						JdbcClient.create(this.counting), this.adapter);

		var preparingResult = detailV2.findDetailV2(OWNER, preparing.cardId()).orElseThrow();
		assertThat(preparingResult.placeEnrichment()).satisfies(enrichment -> {
			assertThat(enrichment.status()).isEqualTo("PREPARING");
			assertThat(enrichment.researchedAt()).isNull();
			assertThat(enrichment.facts()).isEmpty();
			assertThat(enrichment.businessHours().status()).isEqualTo("NOT_READY");
		});
		assertThat(this.counting.statements()).isEqualTo(4);

		this.counting.reset();
		var failedResult = detailV2.findDetailV2(OWNER, failed.cardId()).orElseThrow();
		assertThat(failedResult.placeEnrichment()).satisfies(enrichment -> {
			assertThat(enrichment.status()).isEqualTo("FAILED");
			assertThat(enrichment.researchedAt()).isNull();
			assertThat(enrichment.facts()).isEmpty();
			assertThat(enrichment.businessHours().status()).isEqualTo("FAILED");
		});
		assertThat(this.counting.statements()).isEqualTo(4);
	}

	@Test
	void listUsesOneStatementForCurrentCategoryRegionKeysetAndRepresentativePreview() {
		Seed daeguCafe = seedCard(20, OWNER, "대구 카페", "대구광역시 중구 도로 2",
				"대구 중구 지번 2", "CE7", "카페", 1, true,
				Instant.parse("2026-08-26T10:00:03.000000Z"));
		seedCard(21, OWNER, "서울 카페", "서울특별시 마포구 도로 1",
				"서울 마포구 지번 1", "CE7", "카페", 1, true,
				Instant.parse("2026-08-26T10:00:02.000000Z"));
		seedCard(22, OWNER, "대구 식당", "대구광역시 중구 도로 3",
				"대구 중구 지번 3", "FD6", "음식점", 1, false,
				Instant.parse("2026-08-26T10:00:01.000000Z"));
		seedCard(23, OTHER_OWNER, "다른 사용자", "대구광역시 중구 도로 4",
				"대구 중구 지번 4", "CE7", "카페", 1, true,
				Instant.parse("2026-08-26T10:00:04.000000Z"));

		List<ListRecord> rows = this.adapter.list(new ListRequest(
				OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, null, 21));

		assertThat(this.counting.statements()).isEqualTo(1);
		assertThat(rows).singleElement().satisfies(row -> {
			assertThat(row.cardId()).isEqualTo(daeguCafe.cardId());
			assertThat(row.placeName()).isEqualTo("대구 카페");
			assertThat(row.region().code()).isEqualTo(SavedPlaceCardRegion.Code.DAEGU);
			assertThat(row.categoryGroupCode()).isEqualTo("CE7");
			assertThat(row.representativePreviewUrl())
					.isEqualTo("https://fixture.example/20/0.jpg");
		});

		this.counting.reset();
		assertThat(this.adapter.list(new ListRequest(
				OWNER, null, null,
				new CursorPosition(daeguCafe.lastSavedAt(), daeguCafe.cardId()), 51)))
				.extracting(ListRecord::placeName)
				.containsExactly("서울 카페", "대구 식당");
		assertThat(this.counting.statements()).isEqualTo(1);
	}

	@Test
	void sqlRegionProjectionMatchesJavaForEveryAliasConflictAndUnknownCase() {
		List<String> aliases = List.of(
				"서울", "서울특별시", "부산", "부산광역시", "대구", "대구광역시",
				"인천", "인천광역시", "광주", "광주광역시", "대전", "대전광역시",
				"울산", "울산광역시", "세종", "세종특별자치시", "경기", "경기도",
				"강원", "강원도", "강원특별자치도", "충북", "충청북도", "충남",
				"충청남도", "전북", "전라북도", "전북특별자치도", "전남", "전라남도",
				"경북", "경상북도", "경남", "경상남도", "제주", "제주도",
				"제주특별자치도");
		int index = 100;
		for (String alias : aliases) {
			seedCard(index++, OWNER, alias, alias + " 도로", null, null, null,
					1, false, Instant.parse("2026-08-26T09:00:00Z").plusSeconds(index));
		}
		seedCard(index++, OWNER, "Conflict", "서울 도로", "대구 지번",
				null, null, 1, false, Instant.parse("2026-08-26T09:10:00Z"));
		seedCard(index, OWNER, "Unknown", "알수없음", null,
				null, null, 1, false, Instant.parse("2026-08-26T09:11:00Z"));

		List<ListRecord> rows = this.adapter.list(new ListRequest(
				OWNER, null, null, null, 51));

		assertThat(this.counting.statements()).isEqualTo(1);
		assertThat(rows).hasSize(aliases.size() + 2)
				.allSatisfy(row -> assertThat(row.region()).isEqualTo(
						SavedPlaceCardRegion.resolve(row.roadAddress(), row.lotAddress())));
	}

	@Test
	void stableKeysetHasNoDuplicateOrOmissionAndMovedRowsRequireFreshTraversal() {
		List<Seed> seeds = new ArrayList<>();
		Instant newest = Instant.parse("2026-08-26T11:00:00Z");
		for (int index = 0; index < 5; index++) {
			seeds.add(seedCard(300 + index, OWNER, "Place " + index,
					"대구광역시 중구 도로 " + index, null, "CE7", "카페", 1,
					false, newest.minusSeconds(index)));
		}

		List<ListRecord> first = this.adapter.list(new ListRequest(
				OWNER, null, null, null, 3));
		ListRecord boundary = first.get(1);
		List<ListRecord> second = this.adapter.list(new ListRequest(
				OWNER, null, null,
				new CursorPosition(boundary.lastSavedAt(), boundary.cardId()), 3));
		ListRecord nextBoundary = second.get(1);
		List<ListRecord> third = this.adapter.list(new ListRequest(
				OWNER, null, null,
				new CursorPosition(nextBoundary.lastSavedAt(), nextBoundary.cardId()), 3));
		List<UUID> stable = new ArrayList<>();
		stable.addAll(first.subList(0, 2).stream().map(ListRecord::cardId).toList());
		stable.addAll(second.subList(0, 2).stream().map(ListRecord::cardId).toList());
		stable.addAll(third.stream().map(ListRecord::cardId).toList());
		assertThat(stable).hasSize(5);
		assertThat(new HashSet<>(stable)).hasSize(5);

		Seed moved = seeds.getLast();
		admin.sql("""
				update pinpop.user_place_cards
				set last_saved_at = :moved_at, updated_at = :moved_at
				where id = :card_id and user_id = :owner_id
				""")
				.param("moved_at", timestamp(newest.plusSeconds(10)))
				.param("card_id", moved.cardId())
				.param("owner_id", OWNER)
				.update();
		List<ListRecord> later = this.adapter.list(new ListRequest(
				OWNER, null, null,
				new CursorPosition(boundary.lastSavedAt(), boundary.cardId()), 51));
		assertThat(later).extracting(ListRecord::cardId).doesNotContain(moved.cardId());
		assertThat(later).extracting(ListRecord::cardId)
				.doesNotContainAnyElementsOf(first.subList(0, 2).stream()
						.map(ListRecord::cardId).toList());
		assertThat(this.adapter.list(new ListRequest(OWNER, null, null, null, 51))
				.getFirst().cardId()).isEqualTo(moved.cardId());
	}

	@Test
	void concurrentSourceAttachAndNewCardAppearOnlyInFreshTraversal() {
		Instant newest = Instant.parse("2026-08-26T11:30:00Z");
		List<Seed> seeds = new ArrayList<>();
		for (int index = 0; index < 4; index++) {
			seeds.add(seedCard(350 + index, OWNER, "Existing " + index,
					"대구광역시 중구 도로 " + index, null, "CE7", "카페", 1,
					false, newest.minusSeconds(index)));
		}

		List<ListRecord> first = this.adapter.list(new ListRequest(
				OWNER, null, null, null, 3));
		ListRecord boundary = first.get(1);
		Seed attached = seeds.getLast();
		attachSource(attached, uuid(95_001), newest.plusSeconds(5));
		Seed created = seedCard(354, OWNER, "Created between pages",
				"대구광역시 중구 새 도로", null, "CE7", "카페", 1,
				false, newest.plusSeconds(6));

		List<ListRecord> later = this.adapter.list(new ListRequest(
				OWNER, null, null,
				new CursorPosition(boundary.lastSavedAt(), boundary.cardId()), 51));
		assertThat(later).extracting(ListRecord::cardId)
				.doesNotContain(attached.cardId(), created.cardId())
				.doesNotContainAnyElementsOf(first.subList(0, 2).stream()
						.map(ListRecord::cardId).toList());

		List<ListRecord> fresh = this.adapter.list(new ListRequest(
				OWNER, null, null, null, 51));
		assertThat(fresh).extracting(ListRecord::cardId)
				.startsWith(created.cardId(), attached.cardId());
		assertThat(this.adapter.findDetail(OWNER, attached.cardId(), 21).orElseThrow()
				.cardRevision()).isEqualTo(2);
	}

	@Test
	void currentMembershipChangesCanOmitRowsAndFreshTraversalSeesMovedNewMatches() {
		Instant newest = Instant.parse("2026-08-26T12:00:00Z");
		Seed first = seedCard(400, OWNER, "First", "대구광역시 중구 도로", null,
				"CE7", "카페", 1, false, newest);
		Seed leavesFilter = seedCard(401, OWNER, "Leaves", "대구광역시 중구 도로", null,
				"CE7", "카페", 1, false, newest.minusSeconds(1));
		Seed joinsAndMoves = seedCard(402, OWNER, "Joins", "서울특별시 마포구 도로", null,
				"CE7", "카페", 1, false, newest.minusSeconds(2));
		ListRecord boundary = this.adapter.list(new ListRequest(
				OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, null, 2)).getFirst();
		assertThat(boundary.cardId()).isEqualTo(first.cardId());

		moveCurrent(leavesFilter, 90_001, "서울특별시 마포구 새 도로", "CE7");
		moveCurrent(joinsAndMoves, 90_002, "대구광역시 중구 새 도로", "CE7");
		admin.sql("""
				update pinpop.user_place_cards
				set last_saved_at = :moved_at, updated_at = :moved_at
				where id = :card_id and user_id = :owner_id
				""")
				.param("moved_at", timestamp(newest.plusSeconds(5)))
				.param("card_id", joinsAndMoves.cardId())
				.param("owner_id", OWNER)
				.update();

		List<ListRecord> later = this.adapter.list(new ListRequest(
				OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU,
				new CursorPosition(boundary.lastSavedAt(), boundary.cardId()), 51));
		assertThat(later).isEmpty();
		assertThat(this.adapter.list(new ListRequest(
				OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, null, 51)))
				.extracting(ListRecord::cardId)
				.containsExactly(joinsAndMoves.cardId(), first.cardId())
				.doesNotContain(leavesFilter.cardId());
	}

	private static Seed seedCard(
			int seed,
			UUID owner,
			String currentName,
			String currentRoad,
			String currentLot,
			String categoryCode,
			String categoryGroupName,
			int sourceCount,
			boolean representativePreview,
			Instant lastSavedAt) {
		UUID placeId = uuid(seed * 100L + 1);
		UUID savedSnapshotId = uuid(seed * 100L + 2);
		UUID currentSnapshotId = uuid(seed * 100L + 3);
		UUID cardId = uuid(seed * 100L + 4);
		Instant currentObservedAt = Instant.ofEpochSecond(1_700_000_000L + seed);
		transactions.executeWithoutResult(status -> {
			admin.sql("set constraints all deferred").update();
			admin.sql("""
					insert into pinpop.provider_places
					  (id, provider, provider_place_id, current_snapshot_id, created_at, updated_at)
					values (:id, 'KAKAO', :provider_place_id, :current_snapshot_id, :now, :now)
					""")
					.param("id", placeId)
					.param("provider_place_id", Integer.toString(seed + 1))
					.param("current_snapshot_id", currentSnapshotId)
					.param("now", timestamp(lastSavedAt.minusSeconds(30)))
					.update();
			insertSnapshot(savedSnapshotId, placeId,
					Instant.ofEpochSecond(1_600_000_000L + seed), "Saved place",
					"서울특별시 과거 도로", "서울 과거 지번", "OLD", "과거");
			insertSnapshot(currentSnapshotId, placeId, currentObservedAt, currentName,
					currentRoad, currentLot, categoryCode, categoryGroupName);

			UUID representative = uuid(seed * 100L + 10);
			admin.sql("""
					insert into pinpop.user_place_cards
					  (id, user_id, provider_place_fk, storage_state, representative_source_id,
					   saved_at, last_saved_at, updated_at, revision)
					values (:id, :owner_id, :place_id, 'ACTIVE', :representative,
					        :saved_at, :last_saved_at, :last_saved_at, :revision)
					""")
					.param("id", cardId)
					.param("owner_id", owner)
					.param("place_id", placeId)
					.param("representative", representative)
					.param("saved_at", timestamp(lastSavedAt.minusSeconds(20)))
					.param("last_saved_at", timestamp(lastSavedAt))
					.param("revision", (long) sourceCount)
					.update();
			for (int sourceIndex = 0; sourceIndex < sourceCount; sourceIndex++) {
				UUID sourceId = uuid(seed * 100L + 10 + sourceIndex);
				boolean preview = sourceIndex == 0 && representativePreview;
				admin.sql("""
						insert into pinpop.user_sources
						  (id, user_id, platform, normalized_url, resolved_content_type,
						   preview_url, preview_observed_at, retention_class)
						values (:id, :owner_id, 'INSTAGRAM', :url, 'POST',
						        :preview_url, :preview_observed_at, :retention_class)
						""")
						.param("id", sourceId)
						.param("owner_id", owner)
						.param("url", "https://www.instagram.com/p/" + seed + "-" + sourceIndex + "/")
						.param("preview_url", preview
								? "https://fixture.example/" + seed + "/0.jpg" : null,
								Types.VARCHAR)
						.param("preview_observed_at", preview
								? timestamp(Instant.ofEpochSecond(lastSavedAt.getEpochSecond() - 10))
								: null,
								Types.TIMESTAMP_WITH_TIMEZONE)
						.param("retention_class", preview
								? "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1" : null,
								Types.VARCHAR)
						.update();
				admin.sql("""
						insert into pinpop.user_place_card_sources
						  (card_id, source_id, user_id, provider_place_fk,
						   provider_snapshot_id, linked_at, ai_annotation)
						values (:card_id, :source_id, :owner_id, :place_id,
						        :saved_snapshot_id, :linked_at,
						        cast(:annotation as jsonb))
						""")
						.param("card_id", cardId)
						.param("source_id", sourceId)
						.param("owner_id", owner)
						.param("place_id", placeId)
						.param("saved_snapshot_id", savedSnapshotId)
						.param("linked_at", timestamp(lastSavedAt.minusSeconds(sourceIndex)))
						.param("annotation", "{\"schemaVersion\":\"saved-place-card-source-annotation.v1\",\"captionPlaceName\":\"Private name\"}")
						.update();
			}
		});
		return new Seed(cardId, placeId, Integer.toString(seed + 1),
				currentObservedAt, lastSavedAt);
	}

	private static void moveCurrent(
			Seed seed, long snapshotSeed, String road, String categoryCode) {
		UUID snapshotId = uuid(snapshotSeed);
		transactions.executeWithoutResult(status -> {
			insertSnapshot(snapshotId, seed.placeId(),
					seed.currentObservedAt().plusSeconds(1), "Changed current",
					road, null, categoryCode, "카페");
			admin.sql("""
					update pinpop.provider_places
					set current_snapshot_id = :snapshot_id, updated_at = :updated_at
					where id = :place_id
					""")
					.param("snapshot_id", snapshotId)
					.param("updated_at", timestamp(seed.lastSavedAt().plusSeconds(10)))
					.param("place_id", seed.placeId())
					.update();
		});
	}

	private static void attachSource(Seed seed, UUID sourceId, Instant linkedAt) {
		transactions.executeWithoutResult(status -> {
			UUID savedSnapshotId = admin.sql("""
					select provider_snapshot_id
					from pinpop.user_place_card_sources
					where card_id = :card_id and user_id = :owner_id
					order by linked_at, source_id
					limit 1
					""")
					.param("card_id", seed.cardId())
					.param("owner_id", OWNER)
					.query(UUID.class)
					.single();
			admin.sql("""
					insert into pinpop.user_sources
					  (id, user_id, platform, normalized_url, resolved_content_type,
					   preview_url, preview_observed_at, retention_class)
					values (:id, :owner_id, 'INSTAGRAM', :url, 'POST', null, null, null)
					""")
					.param("id", sourceId)
					.param("owner_id", OWNER)
					.param("url", "https://www.instagram.com/p/attached-" + sourceId + "/")
					.update();
			admin.sql("""
					insert into pinpop.user_place_card_sources
					  (card_id, source_id, user_id, provider_place_fk,
					   provider_snapshot_id, linked_at, ai_annotation)
					values (:card_id, :source_id, :owner_id, :place_id,
					        :snapshot_id, :linked_at, jsonb_build_object(
					          'schemaVersion', 'saved-place-card-source-annotation.v1',
					          'captionPlaceName', 'Attached source'))
					""")
					.param("card_id", seed.cardId())
					.param("source_id", sourceId)
					.param("owner_id", OWNER)
					.param("place_id", seed.placeId())
					.param("snapshot_id", savedSnapshotId)
					.param("linked_at", timestamp(linkedAt))
					.update();
			admin.sql("""
					update pinpop.user_place_cards
					set last_saved_at = :linked_at,
					    updated_at = :linked_at,
					    revision = revision + 1
					where id = :card_id and user_id = :owner_id
					""")
					.param("linked_at", timestamp(linkedAt))
					.param("card_id", seed.cardId())
					.param("owner_id", OWNER)
					.update();
		});
	}

	private static void insertSnapshot(
			UUID snapshotId, UUID placeId, Instant observedAt, String placeName,
			String road, String lot, String categoryCode, String categoryGroupName) {
		admin.sql("""
				insert into pinpop.provider_place_snapshots
				  (id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				   observation_digest, recorded_at, place_name, category_name,
				   category_group_code, category_group_name, phone, address_name,
				   road_address_name, longitude, latitude, place_url)
				values (:id, :place_id, :observed_at, 1,
				        decode(repeat('00', 32), 'hex'), :recorded_at, :place_name,
				        :category_name, :category_code, :category_group_name,
				        '010-1234-5678', :lot, :road,
				        128.123456789012345, 35.123456789012345, :place_url)
				""")
				.param("id", snapshotId)
				.param("place_id", placeId)
				.param("observed_at", timestamp(observedAt))
				.param("recorded_at", timestamp(observedAt.plusSeconds(1)))
				.param("place_name", placeName)
				.param("category_name", categoryCode == null ? null : "상세 " + categoryCode,
						Types.VARCHAR)
				.param("category_code", categoryCode, Types.VARCHAR)
				.param("category_group_name", categoryGroupName, Types.VARCHAR)
				.param("lot", lot, Types.VARCHAR)
				.param("road", road, Types.VARCHAR)
				.param("place_url", "https://place.map.kakao.com/" + snapshotId.getLeastSignificantBits())
				.update();
	}

	private static void seedReadyEnrichment(Seed seed, UUID factId, UUID citationId) {
		UUID jobId = uuid(12_900);
		UUID enrichmentSnapshotId = uuid(12_903);
		UUID summaryId = uuid(12_904);
		Instant requested = Instant.parse("2026-09-01T00:00:00Z");
		Instant researched = requested.plusSeconds(1);
		Instant created = requested.plusSeconds(2);
		admin.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, enrichment_version, status, requested_at,
				  attempt_count, processing_fence, terminal_at, created_at, updated_at
				) values (
				  :id, :place_id, 1, 'READY', :requested_at,
				  1, 1, :terminal_at, :created_at, :updated_at)
				""").param("id", jobId).param("place_id", seed.placeId())
				.param("requested_at", timestamp(requested))
				.param("terminal_at", timestamp(created))
				.param("created_at", timestamp(requested))
				.param("updated_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at, created_at
				) values (
				  :id, :job_id, :place_id, 1, 'READY',
				  'AVAILABLE', 'NOT_FOUND', :researched_at, :created_at)
				""").param("id", enrichmentSnapshotId).param("job_id", jobId)
				.param("place_id", seed.placeId())
				.param("researched_at", timestamp(researched))
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_facts (
				  id, snapshot_id, fact_type, fact_ordinal, fact_value, fact_digest, created_at
				) values (
				  :id, :snapshot_id, 'REPRESENTATIVE_MENU', 0,
				  jsonb_build_object('name', '말차라떼'), decode(repeat('01', 32), 'hex'),
				  :created_at)
				""").param("id", factId).param("snapshot_id", enrichmentSnapshotId)
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_citations (
				  id, snapshot_id, citation_ordinal, source_kind, retrieval_method,
				  source_url, source_title, observed_at, citation_digest, created_at
				) values (
				  :id, :snapshot_id, 0, 'GENERAL_WEB_PAGE', 'TAVILY_SEARCH',
				  'https://public.pinpop.example/menu', '핀팝 카페 안내', :observed_at,
				  decode(repeat('02', 32), 'hex'), :created_at)
				""").param("id", citationId).param("snapshot_id", enrichmentSnapshotId)
				.param("observed_at", timestamp(researched))
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_fact_sources (
				  snapshot_id, fact_id, citation_id, citation_ordinal
				) values (:snapshot_id, :fact_id, :citation_id, 0)
				""").param("snapshot_id", enrichmentSnapshotId).param("fact_id", factId)
				.param("citation_id", citationId).update();
		admin.sql("""
				insert into pinpop.place_enrichment_summary_items (
				  id, snapshot_id, item_ordinal, topic, template_key,
				  summary_text, keyword_values, created_at
				) values (
				  :id, :snapshot_id, 0, 'REPRESENTATIVE_MENU',
				  'place-summary.representative-menu/v1', '말차라떼가 대표 메뉴예요.',
				  :keywords, :created_at)
				""").param("id", summaryId).param("snapshot_id", enrichmentSnapshotId)
				.param("keywords", new String[] { "말차라떼" })
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_summary_item_facts (
				  snapshot_id, summary_item_id, fact_id, fact_ordinal
				) values (:snapshot_id, :summary_id, :fact_id, 0)
				""").param("snapshot_id", enrichmentSnapshotId)
				.param("summary_id", summaryId).param("fact_id", factId).update();
		admin.sql("""
				insert into pinpop.place_enrichment_summary_item_citations (
				  snapshot_id, summary_item_id, citation_id, citation_ordinal
				) values (:snapshot_id, :summary_id, :citation_id, 0)
				""").param("snapshot_id", enrichmentSnapshotId)
				.param("summary_id", summaryId).param("citation_id", citationId).update();
	}

	private static void seedConflictedHoursEnrichment(
			Seed seed, UUID factId, UUID citationId) {
		UUID jobId = uuid(13_900);
		UUID enrichmentSnapshotId = uuid(13_903);
		Instant requested = Instant.parse("2026-09-01T01:00:00Z");
		Instant researched = requested.plusSeconds(1);
		Instant created = requested.plusSeconds(2);
		admin.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, enrichment_version, status, requested_at,
				  attempt_count, processing_fence, terminal_reason, terminal_at,
				  created_at, updated_at
				) values (
				  :id, :place_id, 1, 'PARTIAL', :requested_at,
				  1, 1, 'BUSINESS_HOURS_CONFLICT', :terminal_at, :created_at, :updated_at)
				""").param("id", jobId).param("place_id", seed.placeId())
				.param("requested_at", timestamp(requested))
				.param("terminal_at", timestamp(created))
				.param("created_at", timestamp(requested))
				.param("updated_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at,
				  partial_reason, created_at
				) values (
				  :id, :job_id, :place_id, 1, 'PARTIAL',
				  'NOT_FOUND', 'CONFLICTED', :researched_at,
				  'BUSINESS_HOURS_CONFLICT', :created_at)
				""").param("id", enrichmentSnapshotId).param("job_id", jobId)
				.param("place_id", seed.placeId())
				.param("researched_at", timestamp(researched))
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_facts (
				  id, snapshot_id, fact_type, fact_ordinal, fact_value, fact_digest, created_at
				) values (
				  :id, :snapshot_id, 'BUSINESS_HOURS', 0, cast(:fact_value as jsonb),
				  decode(repeat('03', 32), 'hex'), :created_at)
				""").param("id", factId).param("snapshot_id", enrichmentSnapshotId)
				.param("fact_value", """
						{"timeZone":"Asia/Seoul","days":[
						{"day":"MON","status":"OPEN","openIntervals":[{"start":"10:00","end":"18:00","endsNextDay":false}],"breakIntervals":[]},
						{"day":"TUE","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
						{"day":"WED","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
						{"day":"THU","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
						{"day":"FRI","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
						{"day":"SAT","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
						{"day":"SUN","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]}],
						"exceptions":[]}
						""")
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_citations (
				  id, snapshot_id, citation_ordinal, source_kind, retrieval_method,
				  source_url, source_title, observed_at, citation_digest, created_at
				) values (
				  :id, :snapshot_id, 0, 'KAKAO_MAP_PLACE_PAGE', 'TAVILY_EXTRACT',
				  :source_url, null, :observed_at,
				  decode(repeat('04', 32), 'hex'), :created_at)
				""").param("id", citationId).param("snapshot_id", enrichmentSnapshotId)
				.param("source_url", "https://place.map.kakao.com/" + seed.providerPlaceId())
				.param("observed_at", timestamp(researched))
				.param("created_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_fact_sources (
				  snapshot_id, fact_id, citation_id, citation_ordinal
				) values (:snapshot_id, :fact_id, :citation_id, 0)
				""").param("snapshot_id", enrichmentSnapshotId).param("fact_id", factId)
				.param("citation_id", citationId).update();
	}

	private static void seedPartialWithoutUsableData(Seed seed) {
		UUID jobId = uuid(16_900);
		Instant requested = Instant.parse("2026-09-01T02:00:00Z");
		Instant researched = requested.plusSeconds(1);
		Instant created = requested.plusSeconds(2);
		admin.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, enrichment_version, status, requested_at,
				  attempt_count, processing_fence, terminal_reason, terminal_at,
				  created_at, updated_at
				) values (
				  :id, :place_id, 1, 'PARTIAL', :requested_at,
				  1, 1, 'STAGE_FAILED', :terminal_at, :created_at, :updated_at)
				""").param("id", jobId).param("place_id", seed.placeId())
				.param("requested_at", timestamp(requested))
				.param("terminal_at", timestamp(created))
				.param("created_at", timestamp(requested))
				.param("updated_at", timestamp(created)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at,
				  partial_reason, created_at
				) values (
				  :id, :job_id, :place_id, 1, 'PARTIAL',
				  'FAILED', 'NOT_FOUND', :researched_at, 'STAGE_FAILED', :created_at)
				""").param("id", uuid(16_903)).param("job_id", jobId)
				.param("place_id", seed.placeId())
				.param("researched_at", timestamp(researched))
				.param("created_at", timestamp(created)).update();
	}

	private static void seedSourceContext(
			UUID sourceId, UUID snapshotId, int digestSeed, String claimText) {
		admin.sql("""
				insert into pinpop.source_context_snapshots (
				  id, source_content_sha256, extraction_contract_sha256,
				  extraction_output_sha256, schema_version, model_id, profile_version,
				  policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
				  context_extraction, collection_context, source_presentation,
				  shared_place_claims, recorded_at
				) values (
				  :id, :content, :contract, :output, 'source-context-snapshot.v1',
				  'query-fixture', 'query-fixture-v1', 'query-fixture-policy-v1',
				  :prompt, :schema, 'query-fixture-mapper-v1',
				  cast('{"status":"SUCCEEDED","reasonCode":null,"retryable":false,' ||
				    '"warningCodes":[],"counts":{"rawPlaceItemCount":1,' ||
				    '"namedPlaceCount":1,"duplicatePlaceCount":0,' ||
				    '"evidenceMismatchFieldCount":0}}' as jsonb),
				  cast('{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'
				    as jsonb),
				  cast('{"status":"NOT_STATED",' ||
				    '"title":{"value":null,"evidenceRefs":[]},"tags":[]}' as jsonb),
				  cast(:claims as jsonb), :recorded_at
				)
				""")
				.param("id", snapshotId)
				.param("content", digest(digestSeed))
				.param("contract", digest(digestSeed + 32))
				.param("output", digest(digestSeed + 64))
				.param("prompt", digest(digestSeed + 96))
				.param("schema", digest(digestSeed + 128))
				.param("claims", "[{\"attributeType\":\"ATMOSPHERE\","
						+ "\"text\":\"" + claimText + "\",\"evidenceRef\":{"
						+ "\"channel\":\"CAPTION\",\"startCodePoint\":0,"
						+ "\"endCodePoint\":1}}]")
				.param("recorded_at", timestamp(Instant.parse("2026-09-01T03:00:00Z")))
				.update();
		admin.sql("""
				insert into pinpop.source_place_contexts (
				  source_context_snapshot_id, place_context_id, place_ordinal,
				  identity_context, place_context
				) values (
				  :id, 'pc-1', 1,
				  cast('{"placeName":{"value":"Context place",' ||
				    '"evidenceRef":{"channel":"CAPTION",' ||
				    '"startCodePoint":0,"endCodePoint":1},"warningCodes":[]},' ||
				    '"branchHint":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"regionHint":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"addressHint":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"contextHint":{"value":null,"evidenceRef":null,"warningCodes":[]}}'
				    as jsonb),
				  cast('{"status":"NOT_STATED_FOR_PLACE","summary":null,"keywords":[],' ||
				    '"mentionedItems":[],"businessHours":[]}' as jsonb)
				)
				""").param("id", snapshotId).update();
		admin.sql("""
				update pinpop.user_place_card_sources
				set ai_annotation = null,
				    source_context_snapshot_id = :snapshot_id,
				    source_place_context_id = 'pc-1'
				where source_id = :source_id and user_id = :owner_id
				""").param("snapshot_id", snapshotId).param("source_id", sourceId)
				.param("owner_id", OWNER).update();
	}

	private static void seedEnrichmentJob(Seed seed, String status) {
		Instant requested = Instant.parse("2026-09-01T04:00:00Z");
		boolean failed = "FAILED".equals(status);
		admin.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, enrichment_version, status, requested_at,
				  attempt_count, processing_fence, terminal_reason, terminal_at,
				  created_at, updated_at
				) values (
				  :id, :place_id, 1, :status, :requested_at,
				  :attempt_count, :processing_fence, :terminal_reason, :terminal_at,
				  :created_at, :updated_at)
				""")
				.param("id", uuid(failed ? 25_900 : 24_900))
				.param("place_id", seed.placeId())
				.param("status", status)
				.param("requested_at", timestamp(requested))
				.param("attempt_count", failed ? 1 : 0)
				.param("processing_fence", failed ? 1L : 0L)
				.param("terminal_reason", failed ? "ATTEMPT_EXHAUSTED" : null, Types.VARCHAR)
				.param("terminal_at", failed ? timestamp(requested.plusSeconds(1)) : null,
						Types.TIMESTAMP_WITH_TIMEZONE)
				.param("created_at", timestamp(requested))
				.param("updated_at", timestamp(failed ? requested.plusSeconds(1) : requested))
				.update();
	}

	private static byte[] digest(int seed) {
		byte[] value = new byte[32];
		for (int index = 0; index < value.length; index++) {
			value[index] = (byte) (seed + index);
		}
		return value;
	}

	private static void assertInvariantFailure(
			JdbcSavedPlaceCardDetailV2QueryAdapter adapter, UUID cardId) {
		assertThatThrownBy(() -> adapter.findDetailV2(OWNER, cardId))
				.isInstanceOfSatisfying(SavedPlaceCardQueryFailure.class,
						failure -> assertThat(failure.kind())
								.isEqualTo(SavedPlaceCardQueryFailure.Kind.INVARIANT));
	}

	private static void insertOwner(UUID owner) {
		admin.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', :now, :now)
				""")
				.param("id", owner)
				.param("now", timestamp(Instant.parse("2026-08-26T00:00:00Z")))
				.update();
	}

	private static long privateRowCount() {
		return admin.sql("""
				select (select count(*) from pinpop.user_place_cards)
				     + (select count(*) from pinpop.user_sources)
				     + (select count(*) from pinpop.user_place_card_sources)
				""").query(Long.class).single();
	}

	private static OffsetDateTime timestamp(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	private static UUID uuid(long value) {
		return new UUID(0L, value);
	}

	private record Seed(
			UUID cardId, UUID placeId, String providerPlaceId,
			Instant currentObservedAt, Instant lastSavedAt) {
	}

	private record OrdinalMutation(String table, String column) {
	}

	private static final class CountingDataSource extends DelegatingDataSource {

		private final AtomicInteger statements = new AtomicInteger();

		private CountingDataSource(DataSource targetDataSource) {
			super(targetDataSource);
		}

		@Override
		public Connection getConnection() throws java.sql.SQLException {
			return counted(super.getConnection());
		}

		@Override
		public Connection getConnection(String username, String password)
				throws java.sql.SQLException {
			return counted(super.getConnection(username, password));
		}

		int statements() {
			return this.statements.get();
		}

		void reset() {
			this.statements.set(0);
		}

		private Connection counted(Connection connection) {
			return (Connection) Proxy.newProxyInstance(
					Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, method, arguments) -> {
						if (method.getName().equals("prepareStatement")
								|| method.getName().equals("createStatement")) {
							this.statements.incrementAndGet();
						}
						try {
							return method.invoke(connection, arguments);
						}
						catch (InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
		}
	}
}
