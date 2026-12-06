package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SavedPlaceCardDetailV2ReadinessIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static PostgreSQLContainer postgres;

	private static DataSource migratorDataSource;

	private static DataSource runtimeDataSource;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();

		migratorDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = migratorDataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql",
					"V6__add_place_enrichment_pipeline.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true), ('4', true),
					       ('5', true), ('6', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}

		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provisionRuntime();
		runtimeDataSource = new DriverManagerDataSource(
				"jdbc:postgresql://" + postgres.getHost() + ":"
						+ postgres.getMappedPort(5432) + "/pinpop",
				"pinpop_auth_runtime", RUNTIME_PASSWORD);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@Test
	void provisionedDetailV2AclMatchesTheReadinessInventoryAndRepairsDrift() throws Exception {
		assertProvisionedAcl();

		mutate("revoke insert on pinpop.source_context_snapshots from pinpop_auth_runtime");
		assertThat(tablePrivilege("pinpop.source_context_snapshots", "INSERT")).isFalse();
		provisionRuntime();
		assertProvisionedAcl();

		mutate("revoke update (status) on pinpop.place_enrichment_jobs "
				+ "from pinpop_auth_runtime");
		assertThat(columnPrivilege("pinpop.place_enrichment_jobs", "status", "UPDATE"))
				.isFalse();
		provisionRuntime();
		assertProvisionedAcl();

		mutate("grant delete on pinpop.place_enrichment_facts to pinpop_auth_runtime");
		assertThat(tablePrivilege("pinpop.place_enrichment_facts", "DELETE")).isTrue();
		provisionRuntime();
		assertProvisionedAcl();
	}

	private static void assertProvisionedAcl() throws Exception {
		SavedPlaceCardQuerySchemaRequirement.DetailV2 requirement =
				new SavedPlaceCardQuerySchemaRequirement.DetailV2();
		for (String relation : requirement.requiredRelations()) {
			assertThat(tablePrivilege(relation, "SELECT")).as(relation).isTrue();
			assertThat(tablePrivilege(relation, "INSERT")).as(relation).isTrue();
			assertThat(tablePrivilege(relation, "DELETE")).as(relation).isFalse();
		}
		for (var privilege : requirement.requiredColumnPrivileges()) {
			assertThat(columnPrivilege(
					privilege.relation(), privilege.column(), privilege.privilege()))
					.as(privilege.relation() + "." + privilege.column()).isTrue();
		}
		assertThat(columnPrivilege(
				"pinpop.place_enrichment_jobs", "requested_at", "UPDATE")).isFalse();
	}

	private static boolean tablePrivilege(String relation, String privilege) throws Exception {
		try (var connection = runtimeDataSource.getConnection();
				var statement = connection.prepareStatement(
						"select has_table_privilege(current_user, ?, ?)")) {
			statement.setString(1, relation);
			statement.setString(2, privilege);
			try (var rows = statement.executeQuery()) {
				assertThat(rows.next()).isTrue();
				return rows.getBoolean(1);
			}
		}
	}

	private static boolean columnPrivilege(
			String relation, String column, String privilege) throws Exception {
		try (var connection = runtimeDataSource.getConnection();
				var statement = connection.prepareStatement(
						"select has_column_privilege(current_user, ?, ?, ?)")) {
			statement.setString(1, relation);
			statement.setString(2, column);
			statement.setString(3, privilege);
			try (var rows = statement.executeQuery()) {
				assertThat(rows.next()).isTrue();
				return rows.getBoolean(1);
			}
		}
	}

	private static void mutate(String sql) throws Exception {
		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static void provisionRuntime() throws Exception {
		var result = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(result.getExitCode())
				.withFailMessage("runtime provisioner failed: %s", result.getStderr())
				.isZero();
	}
}
