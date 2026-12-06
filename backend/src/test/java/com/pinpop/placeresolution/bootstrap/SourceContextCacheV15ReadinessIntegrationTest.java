package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Comparator;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SourceContextCacheV15ReadinessIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static PostgreSQLContainer postgres;

	private static JdbcClient admin;

	private static DataSource runtimeDataSource;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		DataSource migratorDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (Connection connection = migratorDataSource.getConnection();
				var migrations = Files.list(Path.of("..", "infra", "postgresql", "sql"))) {
			for (Path migration : migrations
					.filter(path -> path.getFileName().toString()
							.matches("V(?:[1-9]|1[0-5])__.*\\.sql"))
					.sorted(Comparator.comparingInt(path -> Integer.parseInt(
							path.getFileName().toString().split("__")[0].substring(1))))
					.toList()) {
				applyMigration(connection, migration);
			}
		}
		admin = JdbcClient.create(migratorDataSource);
		admin.sql("""
				create table public.flyway_schema_history (
				  version varchar(50), success boolean not null
				)
				""").update();
		admin.sql("""
				insert into public.flyway_schema_history (version, success)
				select generate_series(1, 15)::text, true
				""").update();
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		var provisioned = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(provisioned.getExitCode())
				.withFailMessage("runtime provisioner failed: %s", provisioned.getStderr())
				.isZero();
		runtimeDataSource = new DriverManagerDataSource(
				"jdbc:postgresql://" + postgres.getHost() + ":"
						+ postgres.getMappedPort(5432) + "/pinpop",
				"pinpop_auth_runtime", RUNTIME_PASSWORD);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) postgres.stop();
		admin = null;
		runtimeDataSource = null;
		postgres = null;
	}

	@Test
	void v15SelectionPrivilegeIsReadyAndAnUnapprovedUpdateStillFailsClosed() {
		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(runtimeDataSource)).isTrue();

		admin.sql("""
				grant update (user_confirmed_note)
				on pinpop.user_place_cards to pinpop_auth_runtime
				""").update();

		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(runtimeDataSource)).isFalse();
	}

	private static void applyMigration(Connection connection, Path migration) throws Exception {
		boolean autoCommit = connection.getAutoCommit();
		connection.setAutoCommit(false);
		try {
			try (var statement = connection.createStatement()) {
				statement.execute(Files.readString(migration));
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
