package com.pinpop.placeenrichment.bootstrap.outbox;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentSchemaRequirement;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Real PostgreSQL catalog and least-privilege checks, with no provider credentials. */
class MapFirstRuntimeReadinessIntegrationTest {
	static PostgreSQLContainer postgres;
	static JdbcClient admin, runtime;
	static final String PASSWORD = UUID.randomUUID().toString();
	@BeforeAll static void setup() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
				.withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", PASSWORD);
		postgres.start();
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			for (String file : List.of("V1__initialize_pinpop_schema.sql", "V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql", "V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql", "V6__add_place_enrichment_pipeline.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql", "V18__add_map_first_enrichment_profile.sql"))
				statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", file)));
			statement.execute("create table public.flyway_schema_history (version varchar(50), success boolean not null);"
					+ "insert into public.flyway_schema_history values ('1',true),('2',true),('3',true),('4',true),('5',true),('6',true),('10',true),('18',true)");
		}
		admin = JdbcClient.create(dataSource);
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")), "/tmp/provision.sql");
		var provision = postgres.execInContainer("psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
		assertThat(provision.getExitCode()).withFailMessage("provision: %s", provision.getStderr()).isZero();
		runtime = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_auth_runtime", PASSWORD));
	}
	@AfterAll static void stop() { if (postgres != null) postgres.stop(); }
	@Test void exactRuntimeSignatureAndPrivilegesAreReady() throws Exception {
		List<String> signatures = PlaceEnrichmentRuntimeReadiness.constraintSignatures(runtime, PlaceEnrichmentSchemaRequirement.mapFirst());
		String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\n", signatures).getBytes(StandardCharsets.UTF_8)));
		assertThat(signatures.size() + ":" + hash).isEqualTo("88:293a0ef1505c2e8710c95c556c153930032c716e6f18dfcba245b589f7e6760c");
		assertThat(new PlaceEnrichmentRuntimeReadiness(runtime, () -> true).check()).isEqualTo(new PlaceEnrichmentRuntimeReadiness.CheckResult(true, PlaceEnrichmentRuntimeReadiness.Stage.READY));
		assertThat(new PlaceEnrichmentRuntimeReadiness(runtime, () -> true).mapFirstReady()).isTrue();
		assertThat(new PlaceEnrichmentRuntimeReadiness(admin, () -> true).isReady()).isFalse();
		assertThat(runtime.sql("select has_column_privilege(current_user,'pinpop.place_enrichment_jobs','provider_call_count','UPDATE')").query(Boolean.class).single()).isTrue();
		assertThat(runtime.sql("select has_column_privilege(current_user,'pinpop.place_enrichment_jobs','enrichment_version','UPDATE')").query(Boolean.class).single()).isFalse();
		assertThat(runtime.sql("select has_table_privilege(current_user,'pinpop.place_enrichment_snapshots','DELETE')").query(Boolean.class).single()).isFalse();
	}
	@Test void missingHistoryAndConstraintDriftFailClosed() {
		try {
			admin.sql("delete from public.flyway_schema_history where version='18'").update();
			assertThat(new PlaceEnrichmentRuntimeReadiness(runtime, () -> true).isReady()).isFalse();
		}
		finally { admin.sql("insert into public.flyway_schema_history values ('18',true)").update(); }
		try {
			admin.sql("alter table pinpop.place_enrichment_jobs add constraint unexpected_call_policy check (provider_call_count >= 0)").update();
			assertThat(new PlaceEnrichmentRuntimeReadiness(runtime, () -> true).isReady()).isFalse();
		}
		finally { admin.sql("alter table pinpop.place_enrichment_jobs drop constraint unexpected_call_policy").update(); }
	}
}
