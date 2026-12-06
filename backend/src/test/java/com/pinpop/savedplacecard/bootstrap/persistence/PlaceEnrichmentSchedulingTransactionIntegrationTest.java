package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;
import com.pinpop.placeenrichment.application.service.scheduling.PlaceEnrichmentSchedulingService;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Failed;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Reason;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Saved;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;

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

class PlaceEnrichmentSchedulingTransactionIntegrationTest {

	private static final UUID OWNER_ONE = UUID.fromString(
			"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final UUID OWNER_TWO = UUID.fromString(
			"11890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static DataSource dataSource;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		dataSource = new DriverManagerDataSource(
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
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		jdbc = null;
		dataSource = null;
		postgres = null;
	}

	@BeforeEach
	void reset() {
		jdbc.sql("""
				truncate table
				  pinpop.place_enrichment_outbox,
				  pinpop.place_enrichment_jobs,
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
		for (UUID owner : List.of(OWNER_ONE, OWNER_TWO)) {
			jdbc.sql("""
					insert into pinpop.auth_users (id, status, created_at, updated_at)
					values (:id, 'ACTIVE', transaction_timestamp(), transaction_timestamp())
					""").param("id", owner).update();
		}
	}

	@Test
	void savedCardJobAndOutboxCommitTogetherAndReplayMutatesNothing() {
		TransactionalSavedPlaceCardBatchUseCase useCase = useCase(false);
		SavePlaceCardBatchCommand command = command(
				OWNER_ONE, "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

		assertThat(useCase.save(command)).isInstanceOf(Saved.class);
		long[] committed = counts();
		assertThat(useCase.save(command)).isInstanceOf(Saved.class);

		assertThat(committed).containsExactly(1, 1, 1, 1);
		assertThat(counts()).containsExactly(committed);
		assertThat(jdbc.sql("""
				select job.requested_at = outbox.requested_at
				  and date_trunc('second', job.requested_at) = job.requested_at
				from pinpop.place_enrichment_jobs job
				join pinpop.place_enrichment_outbox outbox on outbox.job_id = job.id
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void schedulingFailureRollsBackTheSavedCardAndTwoOwnersConvergeOnOneWinner() {
		assertThat(useCase(true).save(command(
				OWNER_ONE, "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b")))
				.isEqualTo(new Failed(Reason.INTERNAL_RETRYABLE));
		assertThat(counts()).containsExactly(0, 0, 0, 0);

		assertThat(useCase(false).save(command(
				OWNER_ONE, "12890f2e-b844-4e9f-a4d2-2f9a1a79c03b")))
				.isInstanceOf(Saved.class);
		assertThat(useCase(false).save(command(
				OWNER_TWO, "22890f2e-b844-4e9f-a4d2-2f9a1a79c03b")))
				.isInstanceOf(Saved.class);
		assertThat(counts()).containsExactly(2, 1, 1, 1);
	}

	private static TransactionalSavedPlaceCardBatchUseCase useCase(boolean failScheduling) {
		JdbcSavedPlaceCardPersistenceAdapter cards =
				new JdbcSavedPlaceCardPersistenceAdapter(jdbc);
		JdbcPlaceEnrichmentPersistenceAdapter enrichment =
				new JdbcPlaceEnrichmentPersistenceAdapter(jdbc);
		PlaceEnrichmentSchedulingService scheduling =
				new PlaceEnrichmentSchedulingService(enrichment, PlaceEnrichmentObservation.noop());
		return new TransactionalSavedPlaceCardBatchUseCase(
				new SavedPlaceCardVerificationService(ignored -> handoff()), cards,
				new TransactionTemplate(new JdbcTransactionManager(dataSource)),
				command -> {
					var result = scheduling.schedule(command);
					if (failScheduling) {
						throw new RuntimeException("rollback sentinel");
					}
					return result;
				});
	}

	private static SavePlaceCardBatchCommand command(UUID owner, String idempotencyKey) {
		return new SavePlaceCardBatchCommand(
				owner, "proof", List.of("kc-1-1"), idempotencyKey);
	}

	private static long[] counts() {
		return new long[] {
				count("user_place_cards"), count("provider_places"),
				count("place_enrichment_jobs"), count("place_enrichment_outbox")
		};
	}

	private static long count(String relation) {
		return jdbc.sql("select count(*) from pinpop." + relation)
				.query(Long.class).single();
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
						"https://place.map.kakao.com/987654321", 1, "VERIFIED")));
	}
}
