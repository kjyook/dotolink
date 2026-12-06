package com.pinpop.placeresolution.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SourceContextCacheProvisioningIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static long v4GrantedRelationCount;
	private static long v5CardUpdatePrivilegeCount;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		var dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql")) {
				applyMigration(connection, migration);
			}
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true), ('4', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		jdbc = JdbcClient.create(dataSource);
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		var v4Provision = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(v4Provision.getExitCode())
				.withFailMessage("V4 runtime provisioner failed: %s", v4Provision.getStderr())
				.isZero();
		v4GrantedRelationCount = grantedSavedPlaceRelations();

		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V5__add_source_context_snapshot_cache.sql")));
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					insert into public.flyway_schema_history (version, success)
					values ('5', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		var v5Provision = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(v5Provision.getExitCode())
				.withFailMessage("V5 runtime provisioner failed: %s", v5Provision.getStderr())
				.isZero();
		v5CardUpdatePrivilegeCount = cardUpdatePrivilegeCount();

		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V6__add_place_enrichment_pipeline.sql",
					"V7__add_user_place_visit_plan_and_records.sql",
					"V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql")) {
				applyMigration(connection, migration);
			}
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					insert into public.flyway_schema_history (version, success)
					values ('6', true), ('7', true), ('8', true), ('9', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		var v9Provision = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(v9Provision.getExitCode())
				.withFailMessage("V9 runtime provisioner failed: %s", v9Provision.getStderr())
				.isZero();
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@Test
	void v4ProvisionerStillSucceedsWithExactlyTheLegacySevenRelations() {
		assertThat(v4GrantedRelationCount).isEqualTo(7);
	}

	@Test
	void v5ReconcilesExactNineRelationReadInsertOnlyRuntimeGrants() {
		assertThat(jdbc.sql("""
				select count(*)
				from pg_tables
				where schemaname = 'pinpop'
				  and tablename in (
				    'provider_places', 'provider_place_snapshots', 'user_sources',
				    'user_place_cards', 'user_place_card_sources',
				    'saved_place_card_batch_requests', 'saved_place_card_batch_results',
				    'source_context_snapshots', 'source_place_contexts'
				  )
				  and has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'SELECT')
				  and has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'INSERT')
				""").query(Long.class).single()).isEqualTo(9);
		assertThat(jdbc.sql("""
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
				from pg_tables
				where schemaname = 'pinpop'
				  and tablename in ('source_context_snapshots', 'source_place_contexts')
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void v9AddsOnlyTheThreeSourceContextCardUpdateContributions() {
		assertThat(v5CardUpdatePrivilegeCount).isEqualTo(3);
		assertThat(cardUpdatePrivilegeCount()).isEqualTo(6);
		assertThat(jdbc.sql("""
				select count(*) from information_schema.role_column_grants
				where grantee = 'pinpop_auth_runtime'
				  and table_schema = 'pinpop' and table_name = 'user_place_cards'
				  and privilege_type = 'UPDATE'
				  and column_name in ('storage_state', 'is_favorite', 'removed_at')
				""").query(Long.class).single()).isEqualTo(3);
	}

	private static long grantedSavedPlaceRelations() {
		return jdbc.sql("""
				select count(*)
				from pg_tables
				where schemaname = 'pinpop'
				  and tablename in (
				    'provider_places', 'provider_place_snapshots', 'user_sources',
				    'user_place_cards', 'user_place_card_sources',
				    'saved_place_card_batch_requests', 'saved_place_card_batch_results',
				    'source_context_snapshots', 'source_place_contexts'
				  )
				  and has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'SELECT')
				  and has_table_privilege(
				    'pinpop_auth_runtime', format('%I.%I', schemaname, tablename), 'INSERT')
				""").query(Long.class).single();
	}

	private static long cardUpdatePrivilegeCount() {
		return jdbc.sql("""
				select count(*) from information_schema.role_column_grants
				where grantee = 'pinpop_auth_runtime'
				  and table_schema = 'pinpop' and table_name = 'user_place_cards'
				  and privilege_type = 'UPDATE'
				""").query(Long.class).single();
	}

	private static void applyMigration(Connection connection, String migration) throws Exception {
		boolean autoCommit = connection.getAutoCommit();
		connection.setAutoCommit(false);
		try {
			try (var statement = connection.createStatement()) {
				statement.execute(Files.readString(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
			connection.commit();
		}
		catch (Exception failure) {
			connection.rollback();
			throw failure;
		}
		finally {
			connection.setAutoCommit(autoCommit);
		}
	}
}
