package com.pinpop.auth.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcAuthOperationsSnapshotReaderIntegrationTest {

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
			.withDatabaseName("pinpop")
			.withUsername("pinpop_migrator")
			.withPassword(UUID.randomUUID().toString());
		postgres.start();

		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V1__initialize_pinpop_schema.sql")));
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V2__create_auth_session_lifecycle.sql")));
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(
                    Path.of("..", "infra", "postgresql", "sql", "V22__add_native_apple_auth.sql")));
		}
		jdbc = JdbcClient.create(dataSource);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void resetBusinessState() {
		jdbc.sql("truncate table pinpop.auth_users cascade").update();
	}

	@Test
	void migratedDatabaseCountsEveryNonActivePiiKeyIncludingRemovedInventory() {
		JdbcAuthOperationsSnapshotReader reader = new JdbcAuthOperationsSnapshotReader(
				jdbc, "pii-active");
		assertThat(reader.read()).isEqualTo(AuthOperationsSnapshot.EMPTY);

		UUID userId = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', statement_timestamp(), statement_timestamp())
				""").param("id", userId).update();
		jdbc.sql("""
				insert into pinpop.auth_oauth_identities (
				  id, user_id, provider, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce, created_at)
				values (:id, :user_id, 'kakao', decode(repeat('01', 32), 'hex'),
				  'subject-lookup-v1', decode(repeat('02', 16), 'hex'), 'pii-removed',
				  decode(repeat('03', 12), 'hex'), statement_timestamp())
				""").param("id", UUID.randomUUID()).param("user_id", userId).update();

		assertThat(reader.read().stalePiiReferences()).isEqualTo(1);
		jdbc.sql("update pinpop.auth_oauth_identities set subject_key_id = 'pii-active'")
				.update();
		assertThat(reader.read()).isEqualTo(AuthOperationsSnapshot.EMPTY);
	}

	@Test
	void retiringKeyIdsAreClosedLowCardinalityConfiguration() {
		assertThat(org.assertj.core.api.Assertions.catchIllegalArgumentException(() ->
				new JdbcAuthOperationsSnapshotReader(jdbc, "not a key")))
				.hasMessage("invalid active PII key ID");
	}
}
