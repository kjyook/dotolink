package com.pinpop.savedplacecard.bootstrap.database.visitv1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class SavedPlaceVisitMigrationIntegrationTest {

	private static final OffsetDateTime NOW =
			OffsetDateTime.parse("2026-09-05T06:30:43Z");

	private static PostgreSQLContainer postgres;

	private static DataSource dataSource;

	private static JdbcClient jdbc;

	private static TransactionTemplate transactions;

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
					"V7__add_user_place_visit_plan_and_records.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
		jdbc = JdbcClient.create(dataSource);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		transactions = null;
		jdbc = null;
		dataSource = null;
		postgres = null;
	}

	@BeforeEach
	void clearFixtureRows() {
		jdbc.sql("truncate table pinpop.auth_users, pinpop.provider_places cascade").update();
	}

	@Test
	void catalogIsExactAndReadinessFailsClosedOnDrift() {
		SavedPlaceVisitCatalogReadiness readiness =
				new SavedPlaceVisitCatalogReadiness(jdbc);
		assertThat(readiness.isReady()).isTrue();
		assertThat(jdbc.sql("""
				select tablename from pg_catalog.pg_tables
				where schemaname = 'pinpop' and tablename like 'user_place_visit\\_%' escape '\\'
				order by tablename
				""").query(String.class).list()).containsExactly(
				"user_place_visit_mutation_requests",
				"user_place_visit_mutation_results",
				"user_place_visit_plans",
				"user_place_visit_records");
		assertThat(jdbc.sql("""
				select count(*) from information_schema.columns
				where table_schema = 'pinpop' and table_name = 'user_place_cards'
				  and column_name in (
				    'is_visited', 'visit_count', 'planned_for_date', 'execution_status')
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_trigger trigger_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = trigger_entry.tgrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname like 'user_place_visit\\_%' escape '\\'
				  and not trigger_entry.tgisinternal
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname like 'user_place_visit\\_%' escape '\\'
				  and relation_entry.relkind = 'S'
				""").query(Long.class).single()).isZero();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.user_place_visit_plans
					add constraint user_place_visit_plans_unapproved_probe check (revision > 0)
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.user_place_visit_plans
					add constraint user_place_visit_plans_duplicate_status_probe
					check (status in ('SCHEDULED', 'COMPLETED', 'CANCELLED'))
					""").update();
			assertThat(jdbc.sql("""
					select pg_catalog.pg_get_constraintdef(constraint_entry.oid, true)
					from pg_catalog.pg_constraint constraint_entry
					where constraint_entry.conrelid =
					  'pinpop.user_place_visit_plans'::pg_catalog.regclass
					  and constraint_entry.conname in (
					    'user_place_visit_plans_status_check',
					    'user_place_visit_plans_duplicate_status_probe')
					order by constraint_entry.conname
					""").query(String.class).list()).containsExactly(
					"CHECK (status = ANY (ARRAY['SCHEDULED'::text, 'COMPLETED'::text, 'CANCELLED'::text]))",
					"CHECK (status = ANY (ARRAY['SCHEDULED'::text, 'COMPLETED'::text, 'CANCELLED'::text]))");
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("drop index pinpop.user_place_visit_plans_owner_week_idx").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					create index user_place_visit_plans_unapproved_probe_idx
					on pinpop.user_place_visit_plans (revision)
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.user_place_visit_records
					alter column created_at set default transaction_timestamp()
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();
	}

	@Test
	void hostileRowsFailClosedAcrossBoundsShapesAndCompositeOwnership() {
		UUID userOne = insertUser(1);
		UUID userTwo = insertUser(2);
		UUID cardOne = insertCard(userOne, 10);
		UUID cardTwo = insertCard(userTwo, 20);

		assertThatThrownBy(() -> insertRequest(
				uuid(100), userOne, cardOne, "UPSERT_PLAN", new byte[31], digest(100)))
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_requests (
				  id, user_id, card_id, action, idempotency_key_digest,
				  request_digest, created_at
				) values (
				  :id, :user, :card, 'UPSERT_PLAN', :key, :request, 'infinity'
				)
				""").param("id", uuid(101)).param("user", userOne).param("card", cardOne)
					.param("key", digest(101)).param("request", digest(102)).update())
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> insertRequest(
				uuid(102), userOne, cardTwo, "UPSERT_PLAN", digest(103), digest(104)))
				.isInstanceOf(DataAccessException.class);

		UUID request = uuid(110);
		insertRequest(request, userOne, cardOne, "UPSERT_PLAN", digest(110), digest(111));
		UUID plan = uuid(112);
		insertPlan(plan, userOne, cardOne, "SCHEDULED", LocalDate.parse("2026-09-06"), 1);
		assertThatThrownBy(() -> insertPlan(
				uuid(113), userOne, cardOne, "SCHEDULED", LocalDate.parse("2026-09-07"), 1))
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> insertPlan(
				uuid(114), userOne, cardOne, "CANCELLED", LocalDate.parse("2026-09-07"), 1))
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.user_place_visit_plans (
				  id, user_id, card_id, status, planned_for_date,
				  revision, created_at, updated_at
				) values (:id, :user, :card, 'COMPLETED', 'infinity', 2, :now, :now)
				""").param("id", uuid(115)).param("user", userOne).param("card", cardOne)
					.param("now", NOW).update()).isInstanceOf(DataAccessException.class);

		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.user_place_visit_records (
				  id, user_id, card_id, visited_at, completion_method,
				  mutation_request_id, mutation_action, created_at
				) values (
				  :id, :user, :card, :now, 'USER_CONFIRMED',
				  :request, 'MARK_VISITED', :now
				)
				""").param("id", uuid(116)).param("user", userOne).param("card", cardOne)
					.param("request", request).param("now", NOW).update())
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_results (
				  request_id, user_id, card_id, request_action, response_schema_version,
				  result_kind, plan_id, plan_status, planned_for_date, plan_revision, created_at
				) values (
				  :request, :user, :card, 'UPSERT_PLAN',
				  'pinpop-saved-place-visit-plan.v1', 'PLAN_SAVED',
				  :plan, 'CANCELLED', '2026-09-06', 1, :now
				)
				""").param("request", request).param("user", userOne).param("card", cardOne)
					.param("plan", plan).param("now", NOW).update())
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_results (
				  request_id, user_id, card_id, request_action, response_schema_version,
				  result_kind, plan_id, plan_status, planned_for_date, plan_revision, created_at
				) values (
				  :request, :user, :card, 'UPSERT_PLAN',
				  'pinpop-saved-place-visit-plan.v1', 'PLAN_SAVED',
				  :plan, null, '2026-09-06', 1, :now
				)
				""").param("request", request).param("user", userOne).param("card", cardOne)
					.param("plan", plan).param("now", NOW).update())
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_results (
				  request_id, user_id, card_id, request_action, response_schema_version,
				  result_kind, plan_id, plan_status, planned_for_date, plan_revision, created_at
				) values (
				  :request, :user, :card, 'UPSERT_PLAN',
				  'pinpop-saved-place-visit-plan.v1', 'PLAN_SAVED',
				  :plan, 'SCHEDULED', '2026-09-06', null, :now
				)
				""").param("request", request).param("user", userOne).param("card", cardOne)
					.param("plan", plan).param("now", NOW).update())
				.isInstanceOf(DataAccessException.class);

		UUID visitRequest = uuid(117);
		insertRequest(visitRequest, userOne, cardOne, "MARK_VISITED", digest(117), digest(118));
		UUID visitRecord = uuid(119);
		jdbc.sql("""
				insert into pinpop.user_place_visit_records (
				  id, user_id, card_id, visited_at, completion_method,
				  mutation_request_id, mutation_action, created_at
				) values (
				  :id, :user, :card, :now, 'USER_CONFIRMED',
				  :request, 'MARK_VISITED', :now
				)
				""").param("id", visitRecord).param("user", userOne).param("card", cardOne)
				.param("request", visitRequest).param("now", NOW).update();
		assertThatThrownBy(() -> insertVisitResult(
				visitRequest, userOne, cardOne, visitRecord, null, "VISITED", null, null))
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> insertVisitResult(
				visitRequest, userOne, cardOne, visitRecord, 1L, null, null, null))
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> insertVisitResult(
				visitRequest, userOne, cardOne, visitRecord, 1L, "VISITED", plan, null))
				.isInstanceOf(DataAccessException.class);
	}

	@Test
	void immutableRequestRecordResultCascadeOnlyWithOwningCardOrAccount() {
		UUID user = insertUser(3);
		UUID card = insertCard(user, 30);
		insertVisitSnapshot(user, card, 300);
		assertThat(visitRowCount()).isEqualTo(3);

		jdbc.sql("delete from pinpop.user_place_cards where id = :card")
				.param("card", card).update();
		assertThat(visitRowCount()).isZero();

		UUID anotherCard = insertCard(user, 31);
		insertVisitSnapshot(user, anotherCard, 310);
		jdbc.sql("delete from pinpop.auth_users where id = :user").param("user", user).update();
		assertThat(visitRowCount()).isZero();
	}

	@Test
	void countMaxWeekAndHistoryQueriesUseTheApprovedIndexes() throws Exception {
		UUID user = insertUser(4);
		UUID card = insertCard(user, 40);
		assertThat(recordProjection(user, card)).isEqualTo("0|");
		for (int marker = 400; marker < 403; marker++) {
			insertVisitSnapshot(user, card, marker);
		}
		assertThat(recordProjection(user, card))
				.isEqualTo("3|2026-09-05T06:30:43.000000Z");
		insertPlan(uuid(410), user, card, "SCHEDULED", LocalDate.parse("2026-09-06"), 1);

		try (var connection = dataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("set enable_seqscan = off");
			assertThat(explain(statement, """
					explain (costs off)
					select count(*), max(visited_at)
					from pinpop.user_place_visit_records
					where user_id = '%s'::uuid and card_id = '%s'::uuid
					""".formatted(user, card)))
					.contains("user_place_visit_records_owner_card_recent_idx");
			assertThat(explain(statement, """
					explain (costs off)
					select id from pinpop.user_place_visit_plans
					where user_id = '%s'::uuid and status = 'SCHEDULED'
					  and planned_for_date >= date '2026-09-01'
					  and planned_for_date < date '2026-09-08'
					order by planned_for_date, card_id, id
					""".formatted(user)))
					.contains("user_place_visit_plans_owner_week_idx");
			assertThat(explain(statement, """
					explain (costs off)
					select id from pinpop.user_place_visit_plans
					where user_id = '%s'::uuid and card_id = '%s'::uuid
					order by created_at desc, id desc
					""".formatted(user, card)))
					.contains("user_place_visit_plans_owner_card_history_idx");
		}
	}

	@Test
	void concurrentScheduledPlanInsertsHaveExactlyOneWinner() throws Exception {
		UUID user = insertUser(5);
		UUID card = insertCard(user, 50);
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<Boolean> first = callers.submit(
					() -> insertConcurrentPlan(start, uuid(501), user, card));
			Future<Boolean> second = callers.submit(
					() -> insertConcurrentPlan(start, uuid(502), user, card));
			start.countDown();
			assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
		}
		assertThat(jdbc.sql("""
				select count(*) from pinpop.user_place_visit_plans
				where user_id = :user and card_id = :card and status = 'SCHEDULED'
				""").param("user", user).param("card", card)
				.query(Long.class).single()).isOne();
	}

	private static boolean insertConcurrentPlan(
			CountDownLatch start, UUID plan, UUID user, UUID card) throws InterruptedException {
		start.await();
		try {
			insertPlan(plan, user, card, "SCHEDULED", LocalDate.parse("2026-09-07"), 1);
			return true;
		}
		catch (DataAccessException conflict) {
			return false;
		}
	}

	private static UUID insertUser(int marker) {
		UUID user = uuid(marker);
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', :now, :now)
				""").param("id", user).param("now", NOW).update();
		return user;
	}

	private static UUID insertCard(UUID user, int marker) {
		UUID place = uuid(marker + 1);
		UUID snapshot = uuid(marker + 2);
		UUID source = uuid(marker + 3);
		UUID card = uuid(marker + 4);
		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (:id, 'KAKAO', :provider_id, :snapshot, :now, :now)
					""").param("id", place).param("provider_id", Integer.toString(marker))
					.param("snapshot", snapshot).param("now", NOW).update();
			jdbc.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
					  observation_digest, recorded_at, place_name, longitude, latitude, place_url
					) values (
					  :id, :place, :now, 1, :digest, :now, 'PinPop Cafe',
					  :longitude, :latitude, :url
					)
					""").param("id", snapshot).param("place", place).param("now", NOW)
					.param("digest", digest(marker))
					.param("longitude", new BigDecimal("126.978000000000000"))
					.param("latitude", new BigDecimal("37.566500000000000"))
					.param("url", "https://place.map.kakao.com/" + marker).update();
			jdbc.sql("""
					insert into pinpop.user_sources (
					  id, user_id, platform, normalized_url, resolved_content_type
					) values (:id, :user, 'INSTAGRAM', :url, 'REEL')
					""").param("id", source).param("user", user)
					.param("url", "https://www.instagram.com/reel/" + source + "/").update();
			jdbc.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state, representative_source_id,
					  saved_at, last_saved_at, updated_at, revision
					) values (:id, :user, :place, 'ACTIVE', :source, :now, :now, :now, 1)
					""").param("id", card).param("user", user).param("place", place)
					.param("source", source).param("now", NOW).update();
			jdbc.sql("""
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
					  linked_at, ai_annotation
					) values (
					  :card, :source, :user, :place, :snapshot, :now,
					  '{"schemaVersion":"saved-place-card-source-annotation.v1",'
					    '"captionPlaceName":"PinPop Cafe"}'::jsonb
					)
					""").param("card", card).param("source", source).param("user", user)
					.param("place", place).param("snapshot", snapshot).param("now", NOW).update();
		});
		return card;
	}

	private static void insertRequest(
			UUID request, UUID user, UUID card, String action, byte[] key, byte[] digest) {
		jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_requests (
				  id, user_id, card_id, action, idempotency_key_digest,
				  request_digest, created_at
				) values (:id, :user, :card, :action, :key, :digest, :now)
				""").param("id", request).param("user", user).param("card", card)
				.param("action", action).param("key", key).param("digest", digest)
				.param("now", NOW).update();
	}

	private static void insertPlan(
			UUID plan, UUID user, UUID card, String status, LocalDate date, long revision) {
		jdbc.sql("""
				insert into pinpop.user_place_visit_plans (
				  id, user_id, card_id, status, planned_for_date,
				  revision, created_at, updated_at
				) values (:id, :user, :card, :status, :date, :revision, :now, :now)
				""").param("id", plan).param("user", user).param("card", card)
				.param("status", status).param("date", date).param("revision", revision)
				.param("now", NOW).update();
	}

	private static void insertVisitResult(
			UUID request, UUID user, UUID card, UUID record, Long visitCount,
			String executionStatus, UUID completedPlan, Long completedPlanRevision) {
		jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_results (
				  request_id, user_id, card_id, request_action, response_schema_version,
				  result_kind, visit_record_id, visit_count, last_visited_at,
				  execution_status, completed_plan_id, completed_plan_revision, created_at
				) values (
				  :request, :user, :card, 'MARK_VISITED',
				  'pinpop-saved-place-visit-record.v1', 'VISIT_RECORDED',
				  :record, :count, :now, :executionStatus,
				  :completedPlan, :completedPlanRevision, :now
				)
				""").param("request", request).param("user", user).param("card", card)
				.param("record", record).param("count", visitCount).param("now", NOW)
				.param("executionStatus", executionStatus).param("completedPlan", completedPlan)
				.param("completedPlanRevision", completedPlanRevision).update();
	}

	private static void insertVisitSnapshot(UUID user, UUID card, int marker) {
		UUID request = uuid(marker);
		UUID record = uuid(marker + 1);
		insertRequest(request, user, card, "MARK_VISITED", digest(marker), digest(marker + 1));
		jdbc.sql("""
				insert into pinpop.user_place_visit_records (
				  id, user_id, card_id, visited_at, completion_method,
				  mutation_request_id, mutation_action, created_at
				) values (
				  :id, :user, :card, :now, 'USER_CONFIRMED',
				  :request, 'MARK_VISITED', :now
				)
				""").param("id", record).param("user", user).param("card", card)
				.param("request", request).param("now", NOW).update();
		long count = jdbc.sql("""
				select count(*) from pinpop.user_place_visit_records
				where user_id = :user and card_id = :card
				""").param("user", user).param("card", card).query(Long.class).single();
		jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_results (
				  request_id, user_id, card_id, request_action, response_schema_version,
				  result_kind, visit_record_id, visit_count, last_visited_at,
				  execution_status, created_at
				) values (
				  :request, :user, :card, 'MARK_VISITED',
				  'pinpop-saved-place-visit-record.v1', 'VISIT_RECORDED',
				  :record, :count, :now, 'VISITED', :now
				)
				""").param("request", request).param("user", user).param("card", card)
				.param("record", record).param("count", count).param("now", NOW).update();
	}

	private static long visitRowCount() {
		return jdbc.sql("""
				select
				  (select count(*) from pinpop.user_place_visit_mutation_requests)
				  + (select count(*) from pinpop.user_place_visit_records)
				  + (select count(*) from pinpop.user_place_visit_mutation_results)
				""").query(Long.class).single();
	}

	private static String recordProjection(UUID user, UUID card) {
		return jdbc.sql("""
				select count(*)::text || '|' || coalesce(
				  to_char(max(visited_at) at time zone 'UTC',
				    'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), '')
				from pinpop.user_place_visit_records
				where user_id = :user and card_id = :card
				""").param("user", user).param("card", card).query(String.class).single();
	}

	private static String explain(java.sql.Statement statement, String sql) throws SQLException {
		StringBuilder plan = new StringBuilder();
		try (var rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				plan.append(rows.getString(1)).append('\n');
			}
		}
		return plan.toString();
	}

	private static byte[] digest(int marker) {
		byte[] digest = new byte[32];
		Arrays.fill(digest, (byte) marker);
		return digest;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}

}
