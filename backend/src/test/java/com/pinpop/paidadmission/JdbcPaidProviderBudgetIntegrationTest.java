package com.pinpop.paidadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget;
import com.pinpop.paidadmission.infrastructure.persistence.TransactionalPaidProviderBudget;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcPaidProviderBudgetIntegrationTest {
	private static final PaidProviderBudget.Vector PREVIEW =
			new PaidProviderBudget.Vector(1, 1, 0);
	private static final PaidProviderBudget.Vector RESOLUTION =
			new PaidProviderBudget.Vector(1, 1, 10);

	private static PostgreSQLContainer postgres;
	private static DataSource dataSource;
	private static JdbcClient jdbc;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword("pinpop-test-password");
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
					"V7__add_user_place_visit_plan_and_records.sql",
					"V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql",
					"V11__create_native_async_extraction_jobs.sql",
					"V12__add_paid_extraction_budget.sql")) {
				try (var statement = connection.createStatement()) {
					statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql",
							migration)));
				}
			}
		}
		jdbc = JdbcClient.create(dataSource);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) postgres.stop();
		jdbc = null;
		dataSource = null;
		postgres = null;
	}

	@BeforeEach
	void clearBudgets() {
		jdbc.sql("truncate table pinpop.paid_extraction_budget_windows").update();
	}

	@Test
	void concurrentConnectionsReserveTheAllProviderVectorExactlyOnce() throws Exception {
		PaidProviderBudget budget = budget(new PaidAdmissionPolicy(
				true, 10, 1, 10_000, 1, 1, 10));
		CountDownLatch start = new CountDownLatch(1);
		AtomicInteger accepted = new AtomicInteger();
		AtomicInteger rejected = new AtomicInteger();
		Runnable reserve = () -> {
			try {
				if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("start latch timed out");
				if (budget.reserve(RESOLUTION).accepted()) accepted.incrementAndGet();
				else rejected.incrementAndGet();
			}
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				throw new AssertionError(failure);
			}
		};
		Thread one = Thread.ofPlatform().start(reserve);
		Thread two = Thread.ofPlatform().start(reserve);
		start.countDown();
		one.join(10_000);
		two.join(10_000);

		assertThat(one.isAlive() || two.isAlive()).isFalse();
		assertThat(accepted.get()).isEqualTo(1);
		assertThat(rejected.get()).isEqualTo(1);
		assertThat(jdbc.sql("""
				select apify_used || ':' || gemini_used || ':' || kakao_used
				from pinpop.paid_extraction_budget_windows
				""").query(String.class).single()).isEqualTo("1:1:10");
	}

	@Test
	void activeWindowCapsAreFrozenAndMismatchFailsClosedWithoutMutation() {
		PaidProviderBudget first = budget(new PaidAdmissionPolicy(
				true, 10, 1, 10_000, 2, 2, 20));
		PaidProviderBudget changed = budget(new PaidAdmissionPolicy(
				true, 10, 1, 10_000, 3, 2, 20));
		assertThat(first.reserve(PREVIEW).accepted()).isTrue();

		assertThatThrownBy(() -> changed.reserve(PREVIEW))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("cap changed");
		assertThat(jdbc.sql("select apify_cap || ':' || apify_used from pinpop.paid_extraction_budget_windows")
				.query(String.class).single()).isEqualTo("2:1");
	}

	@Test
	void outerTransactionRollbackRemovesAReservationAndNewReservationPurgesOldWindows() {
		PaidAdmissionPolicy policy = new PaidAdmissionPolicy(
				true, 10, 1, 10_000, 2, 2, 20);
		PaidProviderBudget budget = budget(policy);
		TransactionTemplate transaction = new TransactionTemplate(
				new JdbcTransactionManager(dataSource));
		transaction.executeWithoutResult(status -> {
			assertThat(new JdbcPaidProviderBudget(jdbc, policy).reserve(PREVIEW).accepted())
					.isTrue();
			status.setRollbackOnly();
		});
		assertThat(jdbc.sql("select count(*) from pinpop.paid_extraction_budget_windows")
				.query(Long.class).single()).isZero();

		Instant old = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(49, ChronoUnit.HOURS);
		jdbc.sql("""
				insert into pinpop.paid_extraction_budget_windows (
				 window_started_at, apify_cap, gemini_cap, kakao_cap,
				 apify_used, gemini_used, kakao_used, created_at, updated_at
				) values (:window, 2, 2, 20, 0, 0, 0, :window, :window)
				""").param("window", Timestamp.from(old)).update();
		assertThat(budget.reserve(PREVIEW).accepted()).isTrue();
		assertThat(jdbc.sql("""
				select count(*) from pinpop.paid_extraction_budget_windows
				where window_started_at = :window
				""").param("window", Timestamp.from(old)).query(Long.class).single()).isZero();
	}

	@Test
	void translatedCommitFailureRemainsCommitUnknownAfterTheDebitCommitted() {
		PaidAdmissionPolicy policy = new PaidAdmissionPolicy(
				true, 10, 1, 10_000, 2, 2, 20);
		JdbcTransactionManager manager = new JdbcTransactionManager(dataSource) {
			@Override
			protected void doCommit(DefaultTransactionStatus status) {
				super.doCommit(status);
				throw new DataAccessResourceFailureException("test translated commit failure");
			}
		};
		TransactionTemplate transaction = new TransactionTemplate(manager);
		PaidProviderBudget budget = new TransactionalPaidProviderBudget(
				new JdbcPaidProviderBudget(jdbc, policy), transaction);

		assertThatThrownBy(() -> budget.reserve(PREVIEW))
				.isInstanceOf(PaidProviderBudget.CommitUnknownException.class)
				.hasCauseInstanceOf(DataAccessResourceFailureException.class);
		assertThat(jdbc.sql("select apify_used || ':' || gemini_used from pinpop.paid_extraction_budget_windows")
				.query(String.class).single()).isEqualTo("1:1");
	}

	private static PaidProviderBudget budget(PaidAdmissionPolicy policy) {
		TransactionTemplate transaction = new TransactionTemplate(
				new JdbcTransactionManager(dataSource));
		transaction.setTimeout(5);
		return new TransactionalPaidProviderBudget(
				new JdbcPaidProviderBudget(jdbc, policy), transaction);
	}
}
