package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.infrastructure.persistence.HmacSavedPlaceCardV3ReplayVerifier;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardCommittedReplayAdapter;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class CommittedV3SavedPlaceReplayDatabaseIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
	private static final SavePlaceCardBatchCommand COMMAND = new SavePlaceCardBatchCommand(
			OWNER, "owner-bound-v3-proof", List.of("kc-1-1"),
			"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static PostgreSQLContainer postgres;
	private static JdbcClient jdbc;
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
					"V7__add_user_place_visit_plan_and_records.sql",
					"V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql",
					"V11__create_native_async_extraction_jobs.sql")) {
				try (var statement = connection.createStatement()) {
					statement.execute(Files.readString(Path.of(
							"..", "infra", "postgresql", "sql", migration)));
				}
			}
		}
		jdbc = JdbcClient.create(dataSource);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) postgres.stop();
		transactions = null;
		jdbc = null;
		postgres = null;
	}

	@BeforeEach
	void resetDatabase() {
		jdbc.sql("truncate table pinpop.auth_users cascade").update();
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', transaction_timestamp(), transaction_timestamp())
				""").param("id", OWNER).update();
	}

	@Test
	void responseUnknownReplayComesFromCommittedRowsBeforeProofRightsAndWrites() {
		var verifier = replayVerifier();
		var persistence = new JdbcSavedPlaceCardPersistenceAdapter(jdbc);
		var committed = new JdbcSavedPlaceCardCommittedReplayAdapter(jdbc);
		var first = new TransactionalSavedPlaceCardBatchUseCase(
				new SavedPlaceCardVerificationService(command -> handoff()),
				persistence, transactions,
				ignored -> com.pinpop.placeenrichment.application.port.in.scheduling
						.SchedulePlaceEnrichmentUseCase.ScheduleResult.none(),
				committed, verifier, () -> true);

		SavePlaceCardBatchResult recorded = first.save(COMMAND);
		long requestCount = count("saved_place_card_batch_requests");
		long resultCount = count("saved_place_card_batch_results");
		long cardCount = count("user_place_cards");

		AtomicInteger proofCalls = new AtomicInteger();
		AtomicInteger writeCalls = new AtomicInteger();
		AtomicInteger enrichmentCalls = new AtomicInteger();
		var replay = new TransactionalSavedPlaceCardBatchUseCase(
				new SavedPlaceCardVerificationService(command -> {
					proofCalls.incrementAndGet();
					throw new AssertionError("committed replay must not reopen proof");
				}),
				(batch, ids) -> {
					writeCalls.incrementAndGet();
					throw new AssertionError("committed replay must not write");
				},
				transactions,
				ignored -> {
					enrichmentCalls.incrementAndGet();
					throw new AssertionError("committed replay must not schedule enrichment");
				},
				committed, verifier, () -> false);

		assertThat(replay.save(COMMAND)).isEqualTo(recorded);
		assertThat(proofCalls).hasValue(0);
		assertThat(writeCalls).hasValue(0);
		assertThat(enrichmentCalls).hasValue(0);
		assertThat(count("saved_place_card_batch_requests")).isEqualTo(requestCount);
		assertThat(count("saved_place_card_batch_results")).isEqualTo(resultCount);
		assertThat(count("user_place_cards")).isEqualTo(cardCount);
		assertThat(jdbc.sql("""
				select v3_replay_key_id is not null
				  and octet_length(v3_replay_verifier) = 32
				  and completed_at is not null
				from pinpop.saved_place_card_batch_requests
				""").query(Boolean.class).single()).isTrue();
	}

	private static HmacSavedPlaceCardV3ReplayVerifier replayVerifier() {
		byte[] key = "0123456789abcdef0123456789abcdef"
				.getBytes(StandardCharsets.US_ASCII);
		return new HmacSavedPlaceCardV3ReplayVerifier(
				"active=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key));
	}

	private static long count(String table) {
		if (!List.of("saved_place_card_batch_requests", "saved_place_card_batch_results",
				"user_place_cards").contains(table)) throw new IllegalArgumentException();
		return jdbc.sql("select count(*) from pinpop." + table).query(Long.class).single();
	}

	private static VerifiedPlaceSaveHandoff handoff() {
		return new VerifiedPlaceSaveHandoff(
				"request-1", 1_700_000_000L, 1_700_000_900L, 1_700_000_000L, 1,
				new VerifiedPlaceSaveHandoff.Source(
						"https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST", null),
				List.of(new VerifiedPlaceSaveHandoff.SelectedCandidate(
						"place-context-1", "Caption", "kc-1-1", "KAKAO", "987654321",
						"PinPop Cafe", "Cafe", "CE7", "Cafe", null, "Seoul 1", "Road 1",
						new BigDecimal("127.000000000000000"),
						new BigDecimal("37.500000000000000"),
						"https://place.map.kakao.com/987654321", 1, "VERIFIED")),
				null, 3);
	}
}
