package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

class SourceContextV5MigrationCompatibilityIntegrationTest {

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static String legacyBytes;

	@BeforeAll
	static void migrateLegacyRowThroughV5() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		var dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
			connection.setAutoCommit(false);
			try (var statement = connection.createStatement()) {
				statement.execute("""
						insert into pinpop.auth_users values (
						  '00000000-0000-4000-8000-000000000001', 'ACTIVE',
						  timestamptz '2026-01-01 00:00:00+00', timestamptz '2026-01-01 00:00:00+00');
						insert into pinpop.provider_places values (
						  '00000000-0000-4000-8000-000000000002', 'KAKAO', '172',
						  '00000000-0000-4000-8000-000000000003',
						  timestamptz '2026-01-01 00:00:00+00', timestamptz '2026-01-01 00:00:00+00');
						insert into pinpop.provider_place_snapshots values (
						  '00000000-0000-4000-8000-000000000003',
						  '00000000-0000-4000-8000-000000000002',
						  timestamptz '2026-01-01 00:00:00+00', 1,
						  decode(repeat('11', 32), 'hex'), timestamptz '2026-01-01 00:00:00+00',
						  '오브젝트 성수', null, null, null, null, '서울 성동구', null,
						  127.055000000000000, 37.544000000000000,
						  'https://place.map.kakao.com/172');
						insert into pinpop.user_sources values (
						  '00000000-0000-4000-8000-000000000004',
						  '00000000-0000-4000-8000-000000000001', 'INSTAGRAM',
						  'https://www.instagram.com/p/FIXTURE/', 'POST', null, null, null);
						insert into pinpop.user_place_cards values (
						  '00000000-0000-4000-8000-000000000005',
						  '00000000-0000-4000-8000-000000000001',
						  '00000000-0000-4000-8000-000000000002', 'ACTIVE',
						  '00000000-0000-4000-8000-000000000004',
						  timestamptz '2026-01-01 00:00:00+00', timestamptz '2026-01-01 00:00:00+00',
						  timestamptz '2026-01-01 00:00:00+00', 1);
						insert into pinpop.user_place_card_sources values (
						  '00000000-0000-4000-8000-000000000005',
						  '00000000-0000-4000-8000-000000000004',
						  '00000000-0000-4000-8000-000000000001',
						  '00000000-0000-4000-8000-000000000002',
						  '00000000-0000-4000-8000-000000000003',
						  timestamptz '2026-01-01 00:00:00+00',
						  '{"schemaVersion":"saved-place-card-source-annotation.v1",'
						    '"captionPlaceName":"오브젝트 성수"}'::jsonb);
						""");
			}
			connection.commit();
		}
		jdbc = JdbcClient.create(dataSource);
		legacyBytes = legacyProjection();
		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V5__add_source_context_snapshot_cache.sql")));
		}
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@Test
	void v5KeepsAnExistingV1AnnotationRowByteSemanticAndEntersOnlyV1Mode() {
		assertThat(legacyProjection()).isEqualTo(legacyBytes);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.user_place_card_sources
				where ai_annotation is not null
				  and source_context_snapshot_id is null
				  and source_place_context_id is null
				""").query(Long.class).single()).isEqualTo(1);
	}

	private static String legacyProjection() {
		return jdbc.sql("""
				select card_id::text || '|' || source_id::text || '|' || user_id::text || '|'
				  || provider_place_fk::text || '|' || provider_snapshot_id::text || '|'
				  || linked_at::text || '|' || ai_annotation::text
				from pinpop.user_place_card_sources
				""").query(String.class).single();
	}
}
