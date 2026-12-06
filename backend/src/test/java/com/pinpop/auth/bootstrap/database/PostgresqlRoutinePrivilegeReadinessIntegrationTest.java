package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentRuntimeReadiness;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2DatabaseConfiguration;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeRequirement;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeConfiguration;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2SchemaRequirement;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class PostgresqlRoutinePrivilegeReadinessIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static PostgreSQLContainer postgres;

	private static DataSource migratorDataSource;

	private static DataSource runtimeDataSource;

	private static JdbcClient migratorJdbc;

	private static JdbcClient bootstrapJdbc;

	@BeforeAll
	static void startV6BusinessFixtureWithCurrentAuthSchema() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("postgres")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();

		bootstrapJdbc = JdbcClient.create(new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
		String migratorPassword = UUID.randomUUID().toString();
		bootstrapJdbc.sql("create role pinpop_migrator login nosuperuser createdb createrole noinherit password '"
				+ migratorPassword + "'").update();
		bootstrapJdbc.sql("alter database pinpop owner to pinpop_migrator").update();
		migratorDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_migrator", migratorPassword);
		applyMigrations(List.of(
				"V1__initialize_pinpop_schema.sql",
				"V2__create_auth_session_lifecycle.sql",
				"V3__create_saved_place_card_persistence.sql",
				"V4__add_saved_place_card_query_indexes.sql",
				"V5__add_source_context_snapshot_cache.sql",
				"V6__add_place_enrichment_pipeline.sql", "V22__add_native_apple_auth.sql"));
		try (var connection = migratorDataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true),
					  ('4', true), ('5', true), ('6', true), ('22', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		migratorJdbc = JdbcClient.create(migratorDataSource);
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provisionTwice();
		// Focused current-auth catalog fixture; the contiguous V22 upgrade has its own guarded runner.
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "tests", "apple-auth-v22-catalog.sql")),
				"/tmp/apple-auth-v22-catalog.sql");
		var catalog = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1",
				"-U", "postgres", "-d", "pinpop", "-f", "/tmp/apple-auth-v22-catalog.sql");
		assertThat(catalog.getExitCode()).as(catalog.getStderr()).isZero();
		runtimeDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", RUNTIME_PASSWORD);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		runtimeDataSource = null;
		migratorDataSource = null;
		migratorJdbc = null;
		postgres = null;
	}

	@Test
	void nonSuperuserMigrationGatedAclStopsOnDriftAndRecoversAfterProvisioning()
			throws Exception {
		var empty = new PostgresqlRoutinePrivilegeReadiness(runtimeDataSource, List.of());
		assertUp(empty, List.of());

		var contribution = new SavedPlaceLibraryV2RoutinePrivilegeRequirement();
		var requirements = List.<AuthSchemaRequirement>of(contribution);
		var readiness = new PostgresqlRoutinePrivilegeReadiness(
				runtimeDataSource, requirements);
		assertUp(readiness, requirements);

		applyMigrations(List.of(
				"V7__add_user_place_visit_plan_and_records.sql",
				"V8__add_saved_place_library_search_terms.sql"));
		assertProvisionRefused();
		assertDown(readiness, requirements);

		migratorJdbc.sql("""
				grant execute on function
				pinpop.saved_place_library_normalize_v1(text) to pinpop_auth_runtime
				""").update();
		assertDown(readiness, requirements);
		assertProvisionRefused();
		assertDown(readiness, requirements);

		migratorJdbc.sql("""
				insert into public.flyway_schema_history (version, success)
				values ('7', true), ('8', true)
				""").update();
		provisionTwice();
		assertUp(readiness, requirements);
		assertEnabledApiContributionUnion();

		assertThat(bootstrapJdbc.sql("""
				select count(*) from pg_catalog.pg_proc p
				join pg_catalog.pg_depend d on d.objid = p.oid
				join pg_catalog.pg_extension e on e.oid = d.refobjid
				where e.extname = 'pg_trgm' and d.classid = 'pg_proc'::regclass
				  and d.refclassid = 'pg_extension'::regclass and d.deptype = 'e'
				  and pg_get_userbyid(p.proowner) = 'postgres'
				  and has_function_privilege('pinpop_auth_runtime', p.oid, 'EXECUTE')
				""").query(Long.class).single()).isPositive();
		bootstrapJdbc.sql("grant execute on function public.similarity(text,text) to pinpop_auth_runtime with grant option").update();
		assertDown(readiness, requirements);
		assertProvisionRefused();
		bootstrapJdbc.sql("revoke execute on function public.similarity(text,text) from pinpop_auth_runtime").update();
		assertUp(readiness, requirements);

		bootstrapJdbc.sql("update pg_catalog.pg_extension set extversion = '1.5' where extname = 'pg_trgm'").update();
		assertDown(readiness, requirements);
		assertProvisionRefused();
		bootstrapJdbc.sql("update pg_catalog.pg_extension set extversion = '1.6' where extname = 'pg_trgm'").update();
		assertUp(readiness, requirements);

		// The exception follows membership, not the function name or public schema.
		bootstrapJdbc.sql("alter extension pg_trgm drop function public.similarity(text,text)").update();
		assertDown(readiness, requirements);
		bootstrapJdbc.sql("alter extension pg_trgm add function public.similarity(text,text)").update();
		assertUp(readiness, requirements);

		bootstrapJdbc.sql("revoke execute on function public.similarity(text,text) from public").update();
		provisionTwice();
		assertUp(readiness, requirements);
		assertThat(bootstrapJdbc.sql("select has_function_privilege('pinpop_auth_runtime', 'public.similarity(text,text)', 'EXECUTE')")
				.query(Boolean.class).single()).isFalse();


		migratorJdbc.sql("""
				revoke execute on function
				pinpop.saved_place_library_normalize_v1(text) from pinpop_auth_runtime
				""").update();
		assertDown(readiness, requirements);
		provisionTwice();
		assertUp(readiness, requirements);

		migratorJdbc.sql("""
				create function pinpop.pp191_extra_routine()
				returns integer language sql as 'select 1'
				""").update();
		migratorJdbc.sql("""
				grant execute on function pinpop.pp191_extra_routine()
				to pinpop_auth_runtime
				""").update();
		assertDown(readiness, requirements);
		provisionTwice();
		assertUp(readiness, requirements);
		migratorJdbc.sql("drop function pinpop.pp191_extra_routine()").update();

		migratorJdbc.sql("""
				create function pinpop.saved_place_library_normalize_v1(integer)
				returns integer language sql immutable strict as 'select $1'
				""").update();
		migratorJdbc.sql("""
				grant execute on function
				pinpop.saved_place_library_normalize_v1(integer) to pinpop_auth_runtime
				""").update();
		assertDown(readiness, requirements);
		provisionTwice();
		assertUp(readiness, requirements);
		migratorJdbc.sql("drop function pinpop.saved_place_library_normalize_v1(integer)")
				.update();

		migratorJdbc.sql("""
				grant execute on function
				pinpop.saved_place_library_normalize_v1(text) to public
				""").update();
		assertDown(readiness, requirements);
		provisionTwice();
		assertUp(readiness, requirements);

		migratorJdbc.sql("""
				grant execute on function
				pinpop.saved_place_library_normalize_v1(text)
				to pinpop_auth_runtime with grant option
				""").update();
		assertDown(readiness, requirements);
		provisionTwice();
		assertUp(readiness, requirements);

		migratorJdbc.sql("""
				alter default privileges in schema pinpop
				grant execute on functions to public
				""").update();
		migratorJdbc.sql("""
				create function pinpop.pp191_implicit_public()
				returns integer language sql as 'select 1'
				""").update();
		migratorJdbc.sql("""
				alter default privileges in schema pinpop
				revoke execute on functions from public
				""").update();
		assertDown(readiness, requirements);
		provisionTwice();
		assertUp(readiness, requirements);
		migratorJdbc.sql("drop function pinpop.pp191_implicit_public()").update();

		applyMigrations(List.of("V9__add_saved_place_library_user_state.sql",
				"V10__add_tavily_research_checkpoint_and_provenance.sql"));
		migratorJdbc.sql("insert into public.flyway_schema_history(version, success) "
				+ "values ('9', true), ('10', true)").update();
		provisionTwice();
		var fullAuth = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, authRequirements(List.of(contribution,
						new SavedPlaceLibraryV2SchemaRequirement())), readiness);
		var enrichment = PlaceEnrichmentRuntimeReadiness.requiringResearchCheckpoint(
				JdbcClient.create(runtimeDataSource), readiness);
		assertThat(fullAuth.health().getStatus()).isEqualTo(Status.UP);
		assertThat(enrichment.isReady()).isTrue();
		assertThat(bootstrapJdbc.sql("select count(*) from pg_auth_members "
				+ "where roleid = 'pinpop_auth_runtime'::regrole "
				+ "and member = 'pinpop_migrator'::regrole "
				+ "and admin_option and not inherit_option and not set_option")
				.query(Long.class).single()).isEqualTo(1L);
		for (String option : List.of("admin false", "inherit true", "set true")) {
			try {
				bootstrapJdbc.sql("grant pinpop_auth_runtime to pinpop_migrator with " + option).update();
				assertThat(fullAuth.health().getStatus()).as(option).isEqualTo(Status.DOWN);
				assertThat(enrichment.isReady()).as(option).isFalse();
			}
			finally {
				bootstrapJdbc.sql("grant pinpop_auth_runtime to pinpop_migrator "
						+ "with admin true, inherit false, set false").update();
			}
		}
		bootstrapJdbc.sql("create role unrelated").update();
		for (String relation : List.of("unrelated to pinpop_auth_runtime", "pinpop_auth_runtime to unrelated")) {
			try {
				bootstrapJdbc.sql("grant " + relation + " with admin true, inherit false, set false").update();
				assertThat(fullAuth.health().getStatus()).as(relation).isEqualTo(Status.DOWN);
				assertThat(enrichment.isReady()).as(relation).isFalse();
			}
			finally {
				bootstrapJdbc.sql("revoke " + relation.replace(" to ", " from ")).update();
			}
		}
		// Also retain compatibility with local provisioning that has no creator membership.
		bootstrapJdbc.sql("revoke pinpop_auth_runtime from pinpop_migrator").update();
		assertThat(fullAuth.health().getStatus()).isEqualTo(Status.UP);
		assertThat(enrichment.isReady()).isTrue();

		// Simulate only the managed extension catalog; the real RDS migration is
		// outside this disposable local fixture.
		bootstrapJdbc.sql("create role rdsadmin noinherit").update();
		bootstrapJdbc.sql("grant create on database pinpop to rdsadmin").update();
		bootstrapJdbc.sql("grant create on schema public to rdsadmin").update();
		bootstrapJdbc.sql("drop extension pg_trgm cascade").update();
		try (var connection = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).getConnection();
				var statement = connection.createStatement()) {
			statement.execute("set role rdsadmin");
			statement.execute("create extension pg_trgm with schema public version '1.6'");
			statement.execute("create function public.rdsadmin_unrelated() returns integer language sql as 'select 1'");
		}
		bootstrapJdbc.sql("revoke create on database pinpop from rdsadmin").update();
		bootstrapJdbc.sql("revoke create on schema public from rdsadmin").update();
		assertThat(bootstrapJdbc.sql("select pg_get_userbyid(extowner) from pg_catalog.pg_extension where extname = 'pg_trgm'")
				.query(String.class).single()).isEqualTo("rdsadmin");
		assertDown(readiness, requirements);
		bootstrapJdbc.sql("drop function public.rdsadmin_unrelated()").update();
		bootstrapJdbc.sql("grant pinpop_auth_runtime to pinpop_migrator with admin true, inherit false, set false").update();
		provisionTwice();
		assertUp(readiness, requirements);
		bootstrapJdbc.sql("create role unexpected_owner noinherit").update();
		bootstrapJdbc.sql("grant create on database pinpop to unexpected_owner").update();
		bootstrapJdbc.sql("grant create on schema public to unexpected_owner").update();
		bootstrapJdbc.sql("drop extension pg_trgm cascade").update();
		try (var connection = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).getConnection();
				var statement = connection.createStatement()) {
			statement.execute("set role unexpected_owner");
			statement.execute("create extension pg_trgm with schema public version '1.6'");
		}
		assertDown(readiness, requirements);
		assertProvisionRefused();

	}


	private static List<AuthSchemaRequirement> authRequirements(List<AuthSchemaRequirement> requirements) {
		try {
			// Reuse the actual package-private Auth contribution without changing its visibility.
			var constructor = Class.forName(
					"com.pinpop.auth.bootstrap.persistence.AuthPersistenceSchemaRequirement")
					.getDeclaredConstructor();
			constructor.setAccessible(true);
			var all = new ArrayList<AuthSchemaRequirement>(requirements);
			all.add((AuthSchemaRequirement) constructor.newInstance());
			return List.copyOf(all);
		}
		catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		}
	}

	private static void assertUp(
			PostgresqlRoutinePrivilegeReadiness readiness,
			List<AuthSchemaRequirement> requirements
	) throws Exception {
		try (var connection = runtimeDataSource.getConnection()) {
			assertThat(readiness.failure(connection, System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos())).isNull();
		}
		var health = new PostgresqlAuthHealthIndicator(runtimeDataSource, authRequirements(requirements), readiness).health();
        assertThat(health.getStatus()).as(health.toString()).isEqualTo(Status.UP);
		assertThat(new PlaceEnrichmentRuntimeReadiness(
				JdbcClient.create(runtimeDataSource), readiness).isReady()).isTrue();
	}

	private static void assertDown(
			PostgresqlRoutinePrivilegeReadiness readiness,
			List<AuthSchemaRequirement> requirements
	) {
		assertThat(readiness.isReady()).isFalse();
		var health = new PostgresqlAuthHealthIndicator(
				runtimeDataSource, authRequirements(requirements), readiness).health();
		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "routine-grant-mismatch");
		assertThat(new PlaceEnrichmentRuntimeReadiness(
				JdbcClient.create(runtimeDataSource), readiness).isReady()).isFalse();
	}

	private static void assertEnabledApiContributionUnion() {
		new ApplicationContextRunner()
				.withBean(DataSource.class, () -> runtimeDataSource)
				.withBean(JdbcClient.class, () -> JdbcClient.create(runtimeDataSource))
				.withUserConfiguration(
						SavedPlaceLibraryV2RoutinePrivilegeConfiguration.class,
						SavedPlaceLibraryV2DatabaseConfiguration.class)
				.withPropertyValues(
						"spring.profiles.active=api",
						"pinpop.saved-place-card-library-v2.enabled=true")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(
							SavedPlaceLibraryV2RoutinePrivilegeRequirement.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(
							SavedPlaceLibraryV2SchemaRequirement.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(AuthSchemaRequirement.class)).hasSize(2);
				});
	}

	private static void applyMigrations(List<String> migrations) throws Exception {
		try (var connection = migratorDataSource.getConnection()) {
			for (String migration : migrations) {
				Path path = Path.of("..", "infra", "postgresql", "sql", migration);
				if (migration.startsWith("V8__")) {
					connection.setAutoCommit(false);
					try (var statement = connection.createStatement()) {
						statement.execute(Files.readString(path));
						connection.commit();
					}
					catch (Exception failure) {
						connection.rollback();
						throw failure;
					}
					finally {
						connection.setAutoCommit(true);
					}
				}
				else {
					ScriptUtils.executeSqlScript(connection, new FileSystemResource(path));
				}
			}
		}
	}

	private static void provisionTwice() throws Exception {
		provision();
		provision();
	}

	private static void assertProvisionRefused() throws Exception {
		var result = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision-auth-runtime.sql");
		assertThat(result.getExitCode()).isNotZero();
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
