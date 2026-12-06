package com.pinpop.savedplacecard.bootstrap.database.visitv1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SavedPlaceVisitRuntimeProvisioningIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-09-05T06:30:43Z");

	private static PostgreSQLContainer postgres;

	private static JdbcClient adminJdbc;

	private static JdbcClient runtimeJdbc;

	private static TransactionTemplate adminTransactions;

	@BeforeAll
	static void startPostgresqlAndProveVersionGates() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		DataSource adminDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		adminJdbc = JdbcClient.create(adminDataSource);
		adminTransactions = new TransactionTemplate(new JdbcTransactionManager(adminDataSource));
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");

		apply(adminDataSource, List.of(
				"V1__initialize_pinpop_schema.sql",
				"V2__create_auth_session_lifecycle.sql",
				"V3__create_saved_place_card_persistence.sql",
				"V4__add_saved_place_card_query_indexes.sql"));
		try (var connection = adminDataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true), ('4', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		provisionTwice();
		assertNoVisitGrant("V1..V4");

		apply(adminDataSource, List.of(
				"V5__add_source_context_snapshot_cache.sql",
				"V6__add_place_enrichment_pipeline.sql"));
		adminJdbc.sql("""
				insert into public.flyway_schema_history (version, success)
				values ('5', true), ('6', true)
				""").update();
		provisionTwice();
		assertNoVisitGrant("V1..V6");

		apply(adminDataSource, List.of("V7__add_user_place_visit_plan_and_records.sql"));
		adminJdbc.sql("""
				insert into public.flyway_schema_history (version, success) values ('7', true)
				""").update();
		provisionTwice();

		DataSource runtimeDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", RUNTIME_PASSWORD);
		runtimeJdbc = JdbcClient.create(runtimeDataSource);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		adminTransactions = null;
		runtimeJdbc = null;
		adminJdbc = null;
		postgres = null;
	}

	@BeforeEach
	void clearFixtureRows() {
		adminJdbc.sql("truncate table pinpop.auth_users, pinpop.provider_places cascade").update();
	}

	@Test
	void v7HasExactTableAndColumnPrivilegesWithNoAdditionalRuntimeResource() {
		assertThat(new SavedPlaceVisitCatalogReadiness(runtimeJdbc).isReady()).isTrue();
		assertThat(adminJdbc.sql("""
				select table_name || ':' || privilege_type
				from information_schema.role_table_grants
				where grantee = 'pinpop_auth_runtime' and table_schema = 'pinpop'
				  and table_name like 'user_place_visit\\_%' escape '\\'
				order by table_name, privilege_type
				""").query(String.class).list()).containsExactly(
				"user_place_visit_mutation_requests:INSERT",
				"user_place_visit_mutation_requests:SELECT",
				"user_place_visit_mutation_results:INSERT",
				"user_place_visit_mutation_results:SELECT",
				"user_place_visit_plans:INSERT",
				"user_place_visit_plans:SELECT",
				"user_place_visit_records:INSERT",
				"user_place_visit_records:SELECT");
		assertThat(adminJdbc.sql("""
				select table_name || ':' || column_name || ':' || privilege_type
				from information_schema.column_privileges
				where grantee = 'pinpop_auth_runtime' and table_schema = 'pinpop'
				  and table_name like 'user_place_visit\\_%' escape '\\'
				  and privilege_type = 'UPDATE'
				order by table_name, column_name
				""").query(String.class).list()).containsExactly(
				"user_place_visit_plans:planned_for_date:UPDATE",
				"user_place_visit_plans:revision:UPDATE",
				"user_place_visit_plans:status:UPDATE",
				"user_place_visit_plans:updated_at:UPDATE");
		assertThat(adminJdbc.sql("""
				select bool_and(
				  not has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'UPDATE')
				  and not has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'DELETE')
				  and not has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'TRUNCATE')
				  and not has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'REFERENCES')
				  and not has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'TRIGGER')
				  and not has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'MAINTAIN'))
				from pg_catalog.pg_tables
				where schemaname = 'pinpop'
				  and tablename like 'user_place_visit\\_%' escape '\\'
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void runtimeCanUseExactDmlAndCannotMutateImmutableOrProtectedColumns() {
		UUID user = insertUser(1);
		UUID card = insertCard(user, 10);
		UUID request = uuid(100);
		UUID plan = uuid(101);
		runtimeJdbc.sql("""
				insert into pinpop.user_place_visit_mutation_requests (
				  id, user_id, card_id, action, idempotency_key_digest,
				  request_digest, created_at
				) values (:id, :user, :card, 'UPSERT_PLAN', :key, :digest, :now)
				""").param("id", request).param("user", user).param("card", card)
				.param("key", digest(1)).param("digest", digest(2)).param("now", NOW).update();
		runtimeJdbc.sql("""
				insert into pinpop.user_place_visit_plans (
				  id, user_id, card_id, status, planned_for_date,
				  revision, created_at, updated_at
				) values (:id, :user, :card, 'SCHEDULED', :date, 1, :now, :now)
				""").param("id", plan).param("user", user).param("card", card)
				.param("date", LocalDate.parse("2026-09-06")).param("now", NOW).update();
		runtimeJdbc.sql("""
				update pinpop.user_place_visit_plans
				set planned_for_date = :date, revision = 2, updated_at = :updated
				where id = :id and status = 'SCHEDULED' and revision = 1
				""").param("date", LocalDate.parse("2026-09-07"))
				.param("updated", NOW.plusSeconds(1)).param("id", plan).update();
		assertThat(runtimeJdbc.sql("""
				select status || ':' || planned_for_date || ':' || revision
				from pinpop.user_place_visit_plans where id = :id
				""").param("id", plan).query(String.class).single())
				.isEqualTo("SCHEDULED:2026-09-07:2");

		assertThatThrownBy(() -> runtimeJdbc.sql("""
				update pinpop.user_place_visit_mutation_requests set action = action
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				update pinpop.user_place_visit_plans set created_at = created_at
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				update pinpop.user_place_visit_records set visited_at = visited_at
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				update pinpop.user_place_visit_mutation_results set result_kind = result_kind
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				delete from pinpop.user_place_visit_plans
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				truncate pinpop.user_place_visit_mutation_requests
				""").update()).isInstanceOf(DataAccessException.class);
	}

	private static void apply(DataSource dataSource, List<String> migrations) throws Exception {
		try (var connection = dataSource.getConnection()) {
			for (String migration : migrations) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
	}

	private static void provisionTwice() throws Exception {
		provision();
		provision();
	}

	private static void provision() throws Exception {
		var result = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(result.getExitCode())
				.withFailMessage("runtime provisioner failed: %s", result.getStderr())
				.isZero();
	}

	private static void assertNoVisitGrant(String history) {
		assertThat(adminJdbc.sql("""
				select count(*) from information_schema.role_table_grants
				where grantee = 'pinpop_auth_runtime' and table_schema = 'pinpop'
				  and table_name like 'user_place_visit\\_%' escape '\\'
				""").query(Long.class).single()).as(history).isZero();
		assertThat(adminJdbc.sql("""
				select count(*) from information_schema.column_privileges
				where grantee = 'pinpop_auth_runtime' and table_schema = 'pinpop'
				  and table_name like 'user_place_visit\\_%' escape '\\'
				""").query(Long.class).single()).as(history).isZero();
	}

	private static UUID insertUser(int marker) {
		UUID user = uuid(marker);
		adminJdbc.sql("""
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
		adminTransactions.executeWithoutResult(status -> {
			adminJdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (:id, 'KAKAO', :provider_id, :snapshot, :now, :now)
					""").param("id", place).param("provider_id", Integer.toString(marker))
					.param("snapshot", snapshot).param("now", NOW).update();
			adminJdbc.sql("""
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
			adminJdbc.sql("""
					insert into pinpop.user_sources (
					  id, user_id, platform, normalized_url, resolved_content_type
					) values (:id, :user, 'INSTAGRAM', :url, 'REEL')
					""").param("id", source).param("user", user)
					.param("url", "https://www.instagram.com/reel/" + source + "/").update();
			adminJdbc.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state, representative_source_id,
					  saved_at, last_saved_at, updated_at, revision
					) values (:id, :user, :place, 'ACTIVE', :source, :now, :now, :now, 1)
					""").param("id", card).param("user", user).param("place", place)
					.param("source", source).param("now", NOW).update();
			adminJdbc.sql("""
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

	private static byte[] digest(int marker) {
		byte[] digest = new byte[32];
		Arrays.fill(digest, (byte) marker);
		return digest;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}

}
