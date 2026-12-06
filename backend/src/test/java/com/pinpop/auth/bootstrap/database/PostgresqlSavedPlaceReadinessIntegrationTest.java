package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryUxSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeRequirement;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class PostgresqlSavedPlaceReadinessIntegrationTest {

	private static final List<String> RELATIONS = List.of(
			"pinpop.provider_places",
			"pinpop.provider_place_snapshots",
			"pinpop.user_sources",
			"pinpop.user_place_cards",
			"pinpop.user_place_card_sources",
			"pinpop.saved_place_card_batch_requests",
			"pinpop.saved_place_card_batch_results");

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
					"V6__add_place_enrichment_pipeline.sql",
					"V7__add_user_place_visit_plan_and_records.sql",
					"V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql")) {
				applyMigration(connection, migration);
			}
			ScriptUtils.executeSqlScript(connection, new org.springframework.core.io.ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true), ('4', true),
					       ('5', true), ('6', true), ('7', true), ('8', true), ('9', true);
					""".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}

		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provisionRuntime();
		runtimeDataSource = new DriverManagerDataSource(
				"jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432)
						+ "/pinpop",
				"pinpop_auth_runtime", RUNTIME_PASSWORD);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@Test
	void exactV3RelationsAndGrantsAreRequiredAndRepairable() throws Exception {
		PostgresqlAuthHealthIndicator healthIndicator = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, requirements(savedPlaceRequirement()));
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("grant delete on pinpop.provider_place_snapshots "
					+ "to pinpop_auth_runtime");
		}
		assertThat(healthIndicator.health().getDetails())
			.containsEntry("reason", "runtime-grant-mismatch");

		provisionRuntime();
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("grant select (place_name) "
					+ "on pinpop.provider_place_snapshots to pinpop_auth_runtime");
		}
		assertThat(healthIndicator.health().getDetails())
			.containsEntry("reason", "runtime-grant-mismatch");

		provisionRuntime();
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("grant select on pinpop.provider_places "
					+ "to pinpop_auth_runtime with grant option");
		}
		assertThat(healthIndicator.health().getDetails())
			.containsEntry("reason", "runtime-grant-mismatch");

		provisionRuntime();
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");
	}

	@Test
	void roleMembershipEscalationFailsReadinessAndIsRepairable() throws Exception {
		PostgresqlAuthHealthIndicator healthIndicator = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, requirements(savedPlaceRequirement()));
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");

		try {
			try (var connection = migratorDataSource.getConnection();
					var statement = connection.createStatement()) {
				statement.execute("grant pinpop_migrator to pinpop_auth_runtime");
			}

			try (var connection = runtimeDataSource.getConnection();
					var statement = connection.createStatement()) {
				try (var rows = statement.executeQuery("""
						select has_table_privilege(
						  current_user, 'pinpop.provider_place_snapshots', 'UPDATE')
						""")) {
					assertThat(rows.next()).isTrue();
					assertThat(rows.getBoolean(1)).isFalse();
				}
				statement.execute("set role pinpop_migrator");
				try (var rows = statement.executeQuery("select current_user")) {
					assertThat(rows.next()).isTrue();
					assertThat(rows.getString(1)).isEqualTo("pinpop_migrator");
				}
			}

			assertThat(healthIndicator.health().getDetails())
				.containsEntry("reason", "runtime-grant-mismatch");
		}
		finally {
			provisionRuntime();
		}

		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");
		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("""
						select count(*) from pg_catalog.pg_auth_members membership
						join pg_catalog.pg_roles runtime_role
						  on runtime_role.oid = membership.member
						where runtime_role.rolname = 'pinpop_auth_runtime'
						""")) {
			assertThat(rows.next()).isTrue();
			assertThat(rows.getLong(1)).isZero();
		}
	}

	@Test
	void exactV9ReceiptAndCardAclRejectsMissingAndProhibitedRightsAndProvisionerRepairs()
			throws Exception {
		PostgresqlAuthHealthIndicator healthIndicator = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, requirements(new SavedPlaceLibraryUxSchemaRequirement()));
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("grant update on "
					+ "pinpop.saved_place_library_mutation_requests to pinpop_auth_runtime");
		}
		assertThat(healthIndicator.health().getDetails())
				.containsEntry("reason", "runtime-grant-mismatch");
		provisionRuntime();
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("revoke insert on "
					+ "pinpop.saved_place_library_mutation_results from pinpop_auth_runtime");
		}
		assertThat(healthIndicator.health().getDetails())
				.containsEntry("reason", "runtime-grant-mismatch");
		provisionRuntime();
		assertThat(healthIndicator.health().getStatus().getCode()).isEqualTo("UP");
	}

	@Test
	void queryReadinessRequiresBothV4IndexesWhileWriteReadinessRemainsV3Only()
			throws Exception {
		PostgresqlAuthHealthIndicator queryHealth = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, requirements(queryRequirement()));
		PostgresqlAuthHealthIndicator writeHealth = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, requirements(savedPlaceRequirement()));
		assertThat(queryHealth.health().getStatus().getCode()).isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute("drop index pinpop.user_place_cards_owner_active_cursor_idx");
			statement.execute("drop index pinpop.user_place_card_sources_card_recent_idx");
		}

		assertThat(queryHealth.health().getDetails())
			.containsEntry("reason", "required-index-unavailable");
		assertThat(writeHealth.health().getStatus().getCode())
			.describedAs("write-only readiness started requiring query-owned V4 indexes")
			.isEqualTo("UP");

		try (var connection = migratorDataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(Path.of(
					"..", "infra", "postgresql", "sql",
					"V4__add_saved_place_card_query_indexes.sql")));
		}
		assertThat(queryHealth.health().getStatus().getCode()).isEqualTo("UP");
	}

	private static AuthSchemaRequirement savedPlaceRequirement() {
		List<AuthSchemaRequirement.TablePrivilege> tablePrivileges = new ArrayList<>();
		for (String relation : RELATIONS) {
			tablePrivileges.add(new AuthSchemaRequirement.TablePrivilege(relation, "SELECT"));
			tablePrivileges.add(new AuthSchemaRequirement.TablePrivilege(relation, "INSERT"));
		}
		return new AuthSchemaRequirement() {
			@Override
			public List<String> requiredRelations() {
				return RELATIONS;
			}

			@Override
			public List<String> requiredMigrationVersions() {
				return List.of("3");
			}

			@Override
			public List<TablePrivilege> requiredTablePrivileges() {
				return List.copyOf(tablePrivileges);
			}

			@Override
			public List<ColumnPrivilege> requiredColumnPrivileges() {
				return List.of(
						new ColumnPrivilege("pinpop.provider_places", "current_snapshot_id", "UPDATE"),
						new ColumnPrivilege("pinpop.provider_places", "updated_at", "UPDATE"),
						new ColumnPrivilege("pinpop.user_place_cards", "last_saved_at", "UPDATE"),
						new ColumnPrivilege("pinpop.user_place_cards", "updated_at", "UPDATE"),
						new ColumnPrivilege("pinpop.user_place_cards", "revision", "UPDATE"));
			}

			@Override
			public List<MigrationVersionedColumnPrivilege>
					requiredMigrationVersionedColumnPrivileges() {
				return List.of(
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards", "storage_state", "UPDATE"), "9"),
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards", "is_favorite", "UPDATE"), "9"),
						new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
								"pinpop.user_place_cards", "removed_at", "UPDATE"), "9"));
			}
		};
	}

	private static AuthSchemaRequirement queryRequirement() {
		AuthSchemaRequirement persistence = savedPlaceRequirement();
		return new AuthSchemaRequirement() {
			@Override
			public List<String> requiredRelations() {
				return persistence.requiredRelations();
			}

			@Override
			public List<String> requiredMigrationVersions() {
				return List.of("3", "4");
			}

			@Override
			public List<TablePrivilege> requiredTablePrivileges() {
				return persistence.requiredTablePrivileges();
			}

			@Override
			public List<ColumnPrivilege> requiredColumnPrivileges() {
				return persistence.requiredColumnPrivileges();
			}

			@Override
			public List<MigrationVersionedColumnPrivilege>
					requiredMigrationVersionedColumnPrivileges() {
				return persistence.requiredMigrationVersionedColumnPrivileges();
			}

			@Override
			public List<IndexRequirement> requiredIndexes() {
				return List.of(
						new IndexRequirement(
								"pinpop.user_place_cards_owner_active_cursor_idx",
								"pinpop.user_place_cards"),
						new IndexRequirement(
								"pinpop.user_place_card_sources_card_recent_idx",
								"pinpop.user_place_card_sources"));
			}
		};
	}

	private static List<AuthSchemaRequirement> requirements(
			AuthSchemaRequirement requirement) {
		return List.of(requirement, new SavedPlaceLibraryV2RoutinePrivilegeRequirement());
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
