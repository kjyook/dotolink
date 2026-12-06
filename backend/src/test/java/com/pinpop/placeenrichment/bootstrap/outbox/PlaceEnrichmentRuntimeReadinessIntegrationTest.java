package com.pinpop.placeenrichment.bootstrap.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class PlaceEnrichmentRuntimeReadinessIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static PostgreSQLContainer postgres;

	private static JdbcClient adminJdbc;

	private static JdbcClient runtimeJdbc;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		DataSource adminDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = adminDataSource.getConnection()) {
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
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true),
					  ('4', true), ('5', true), ('6', true), ('10', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		adminJdbc = JdbcClient.create(adminDataSource);
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provision();
		DataSource runtimeDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", RUNTIME_PASSWORD);
		runtimeJdbc = JdbcClient.create(runtimeDataSource);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		runtimeJdbc = null;
		adminJdbc = null;
		postgres = null;
	}

	@BeforeEach
	void exactValidBaselineExistsBeforeEveryScenario() {
		assertRuntimeReady();
	}

	@Test
	void exactProvisionedRuntimeIsReadyButSchemaOwnerIsNotTheRuntime() {
		assertRuntimeReady();
		assertThat(readiness(adminJdbc).isReady()).isFalse();
	}

	@Test
	void researchCheckpointAcceptsRuntimeSearchPathAndPostgresqlBetweenRendering() {
		assertThat(runtimeJdbc.sql("select current_setting('search_path')")
				.query(String.class).single()).isEqualTo("pinpop, public");
		assertThat(runtimeJdbc.sql("""
				select pg_catalog.pg_get_constraintdef(oid, false)
				from pg_catalog.pg_constraint
				where conrelid = 'pinpop.place_enrichment_research_requests'::regclass
				  and conname in (
				    'place_enrichment_research_requests_job_fk',
				    'place_enrichment_research_requests_policy_check')
				order by conname
				""").query(String.class).list())
				.containsExactly(
						"FOREIGN KEY (job_id) REFERENCES place_enrichment_jobs(id)",
						"CHECK (((policy_version = 'tavily-research-mini.v1'::text)"
								+ " AND (octet_length(identity_digest) = 32)"
								+ " AND ((poll_count >= 0) AND (poll_count <= 36))))");
		assertThat(new PlaceEnrichmentRuntimeReadiness(runtimeJdbc, () -> true).isReady())
				.as("V6-only API and relay composition remains valid after V10")
				.isTrue();
		assertRuntimeReady();
	}

	@Test
	void apiSchedulingStartupUsesTheInjectedRoutineReadiness() {
		var configuration = new PlaceEnrichmentSchedulingBootstrapConfiguration();
		assertThatThrownBy(() -> configuration.apiPlaceEnrichmentRuntimeReadiness(
				runtimeJdbc, () -> false, new org.springframework.mock.env.MockEnvironment()))
				.isInstanceOf(IllegalStateException.class);
		assertThat(configuration.apiPlaceEnrichmentRuntimeReadiness(
				runtimeJdbc, () -> true, new org.springframework.mock.env.MockEnvironment()).isReady()).isTrue();
	}

	@Test
	void constraintSignatureIsIndependentFromTheSessionTimezone() throws Exception {
		for (String timezone : List.of("UTC", "Asia/Seoul")) {
			try (var connection = java.sql.DriverManager.getConnection(
					postgres.getJdbcUrl(), "pinpop_auth_runtime", RUNTIME_PASSWORD)) {
				connection.setAutoCommit(false);
				try (var statement = connection.createStatement()) {
					statement.execute("set time zone '" + timezone + "'");
				}
				var timezoneJdbc = JdbcClient.create(
						new SingleConnectionDataSource(connection, true));
				assertThat(readiness(timezoneJdbc).isReady())
						.isTrue();
				assertThat(timezoneJdbc.sql("select current_setting('TimeZone')")
						.query(String.class).single()).isEqualTo(timezone);
				connection.rollback();
			}
		}
	}

	@Test
	void missingRequiredFlywayMigrationOrClaimIndexFailsClosed() {
		try {
			adminJdbc.sql("delete from public.flyway_schema_history where version = '10'")
					.update();
			assertThat(new PlaceEnrichmentRuntimeReadiness(runtimeJdbc, () -> true).isReady())
					.isTrue();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("delete from public.flyway_schema_history where version = '10'")
					.update();
			adminJdbc.sql("""
					insert into public.flyway_schema_history (version, success)
					values ('10', true)
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					delete from public.flyway_schema_history where version = '6'
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					delete from public.flyway_schema_history where version = '6'
					""").update();
			adminJdbc.sql("""
					insert into public.flyway_schema_history (version, success)
					values ('6', true)
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("drop index pinpop.place_enrichment_outbox_claim_index").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("drop index if exists pinpop.place_enrichment_outbox_claim_index").update();
			adminJdbc.sql("""
					create index place_enrichment_outbox_claim_index
					on pinpop.place_enrichment_outbox
						(status, claim_until, created_at, id)
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("drop index pinpop.place_enrichment_outbox_claim_index").update();
			adminJdbc.sql("""
					create index place_enrichment_outbox_claim_index
					on pinpop.place_enrichment_outbox
					  (status, created_at, claim_until, id)
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("drop index if exists pinpop.place_enrichment_outbox_claim_index").update();
			adminJdbc.sql("""
					create index place_enrichment_outbox_claim_index
					on pinpop.place_enrichment_outbox
					  (status, claim_until, created_at, id)
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("drop index pinpop.place_enrichment_outbox_claim_index").update();
			adminJdbc.sql("""
					create index place_enrichment_outbox_claim_index
					on pinpop.place_enrichment_outbox
					  (status desc, claim_until, created_at, id)
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("drop index if exists pinpop.place_enrichment_outbox_claim_index").update();
			adminJdbc.sql("""
					create index place_enrichment_outbox_claim_index
					on pinpop.place_enrichment_outbox
					  (status, claim_until, created_at, id)
					""").update();
		}
		assertRuntimeReady();
	}

	@Test
	void sameNameWeakenedCheckOrAlteredForeignKeyFailsClosed() {
		try {
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					drop constraint place_enrichment_outbox_status_check
					""").update();
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					add constraint place_enrichment_outbox_status_check check (true)
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					drop constraint if exists place_enrichment_outbox_status_check
					""").update();
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					add constraint place_enrichment_outbox_status_check check (
					  status in ('PENDING', 'CLAIMED', 'PUBLISHED'))
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					drop constraint place_enrichment_outbox_job_fk
					""").update();
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					add constraint place_enrichment_outbox_job_fk
					foreign key (job_id) references pinpop.place_enrichment_jobs (id)
					on delete cascade
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					drop constraint if exists place_enrichment_outbox_job_fk
					""").update();
			adminJdbc.sql("""
					alter table pinpop.place_enrichment_outbox
					add constraint place_enrichment_outbox_job_fk
					foreign key (job_id) references pinpop.place_enrichment_jobs (id)
					""").update();
		}
		assertRuntimeReady();
	}

	@Test
	void missingRequiredOrAdditionalForbiddenPrivilegeFailsClosed() {
		try {
			adminJdbc.sql("""
					revoke select on table pinpop.provider_places
					from pinpop_auth_runtime
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					grant select on table pinpop.provider_places
					to pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					revoke update (claim_until)
					on table pinpop.place_enrichment_outbox
					from pinpop_auth_runtime
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					grant update (claim_until)
					on table pinpop.place_enrichment_outbox
					to pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					grant update (requested_at)
					on table pinpop.place_enrichment_jobs
					to pinpop_auth_runtime
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					revoke update (requested_at)
					on table pinpop.place_enrichment_jobs
					from pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					grant delete on table pinpop.place_enrichment_outbox
					to pinpop_auth_runtime
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					revoke delete on table pinpop.place_enrichment_outbox
					from pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();
	}

	@Test
	void publicAndGrantOptionPrivilegeDriftFailsClosed() {
		try {
			adminJdbc.sql("""
					grant select on table pinpop.provider_places to public
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					revoke select on table pinpop.provider_places from public
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("create role unexpected_enrichment_reader nologin").update();
			adminJdbc.sql("""
					grant select on table pinpop.place_enrichment_outbox
					to unexpected_enrichment_reader
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					do $$
					begin
					  if exists (
					    select from pg_roles where rolname = 'unexpected_enrichment_reader'
					  ) then
					    execute 'revoke select on table pinpop.place_enrichment_outbox '
					      || 'from unexpected_enrichment_reader';
					    execute 'drop role unexpected_enrichment_reader';
					  end if;
					end;
					$$
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					grant select on table pinpop.place_enrichment_outbox
					to pinpop_auth_runtime with grant option
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					revoke grant option for select
					on table pinpop.place_enrichment_outbox
					from pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					grant update (claim_until)
					on table pinpop.place_enrichment_outbox to public
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					revoke update (claim_until)
					on table pinpop.place_enrichment_outbox from public
					""").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					grant update (claim_until)
					on table pinpop.place_enrichment_outbox
					to pinpop_auth_runtime with grant option
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					revoke grant option for update (claim_until)
					on table pinpop.place_enrichment_outbox
					from pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();
	}

	@Test
	void roleDdlAndDefaultPrivilegeDriftFailsClosed() {
		try {
			adminJdbc.sql("alter role pinpop_auth_runtime inherit").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("alter role pinpop_auth_runtime noinherit").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("grant create on schema pinpop to pinpop_auth_runtime").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("revoke create on schema pinpop from pinpop_auth_runtime").update();
		}
		assertRuntimeReady();

		try {
			adminJdbc.sql("""
					alter default privileges in schema pinpop
					grant select on tables to pinpop_auth_runtime
					""").update();
			assertThat(readiness(runtimeJdbc).isReady()).isFalse();
		}
		finally {
			adminJdbc.sql("""
					alter default privileges in schema pinpop
					revoke select on tables from pinpop_auth_runtime
					""").update();
		}
		assertRuntimeReady();
	}

	private static void assertRuntimeReady() {
		var result = readiness(runtimeJdbc).check();
		if (result.ready()) {
			assertThat(result.stage()).isEqualTo(PlaceEnrichmentRuntimeReadiness.Stage.READY);
			return;
		}
		switch (result.stage()) {
			case CATALOG ->
				throw new AssertionError("runtime readiness failed at stage: catalog");
			case RUNTIME_ROLE ->
				throw new AssertionError("runtime readiness failed at stage: runtime-role");
			case ROLE_DDL ->
				throw new AssertionError("runtime readiness failed at stage: role-ddl");
			case DEFAULT_PRIVILEGES ->
				throw new AssertionError("runtime readiness failed at stage: default-privileges");
			case MIGRATIONS ->
				throw new AssertionError("runtime readiness failed at stage: migrations");
			case CONSTRAINTS ->
				throw new AssertionError("runtime readiness failed at stage: constraints");
			case INDEXES ->
				throw new AssertionError("runtime readiness failed at stage: indexes");
			case PROVIDER_PRIVILEGES ->
				throw new AssertionError("runtime readiness failed at stage: provider-privileges");
			case RUNTIME_PRIVILEGES ->
				throw new AssertionError("runtime readiness failed at stage: runtime-privileges");
			case UNAVAILABLE ->
				throw new AssertionError("runtime readiness failed at stage: unavailable");
			case READY ->
				throw new AssertionError("runtime readiness returned an inconsistent ready stage");
		}
	}

	private static PlaceEnrichmentRuntimeReadiness readiness(JdbcClient jdbc) {
		return PlaceEnrichmentRuntimeReadiness.requiringResearchCheckpoint(
				jdbc, () -> true);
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
}
