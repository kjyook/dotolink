package com.pinpop.placeenrichment.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleResult;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

class PlaceEnrichmentRuntimeProvisioningIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static final UUID PLACE_ID = uuid(1);

	private static PostgreSQLContainer postgres;

	private static JdbcClient adminJdbc;

	private static JdbcClient runtimeJdbc;

	private static TransactionTemplate adminTransactions;

	private static TransactionTemplate runtimeTransactions;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		var adminDataSource = new DriverManagerDataSource(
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
		adminTransactions = new TransactionTemplate(new JdbcTransactionManager(adminDataSource));
		insertProviderPlace();

		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provision();
		provision();

		var runtimeDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", RUNTIME_PASSWORD);
		runtimeJdbc = JdbcClient.create(runtimeDataSource);
		runtimeTransactions = new TransactionTemplate(
				new JdbcTransactionManager(runtimeDataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		runtimeTransactions = null;
		adminTransactions = null;
		runtimeJdbc = null;
		adminJdbc = null;
		postgres = null;
	}

	@Test
	void grantsV6AndResearchCheckpointWithOnlyRequiredColumnUpdates() {
		assertThat(adminJdbc.sql("""
				select count(*)
				from pg_catalog.pg_tables table_entry
				where table_entry.schemaname = 'pinpop'
				  and table_entry.tablename like 'place_enrichment\\_%' escape '\\'
				  and has_table_privilege(
				    'pinpop_auth_runtime',
				    format('%I.%I', table_entry.schemaname, table_entry.tablename),
				    'SELECT')
				  and has_table_privilege(
				    'pinpop_auth_runtime',
				    format('%I.%I', table_entry.schemaname, table_entry.tablename),
				    'INSERT')
				""").query(Long.class).single()).isEqualTo(11);
		assertThat(adminJdbc.sql("""
				select count(*)
				from information_schema.column_privileges privilege
				where privilege.grantee = 'pinpop_auth_runtime'
				  and privilege.table_schema = 'pinpop'
				  and privilege.table_name like 'place_enrichment\\_%' escape '\\'
				  and privilege.privilege_type = 'UPDATE'
				""").query(Long.class).single()).isEqualTo(23);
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
				  and tablename like 'place_enrichment\\_%' escape '\\'
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void exactRuntimeCanScheduleAndClaimButCannotMutateIdentityOrResults() {
		assertThat(new PlaceEnrichmentCatalogReadiness(runtimeJdbc).isReady()).isTrue();
		assertThat(PlaceEnrichmentCatalogReadiness.baselinePipeline(runtimeJdbc).isReady())
				.isTrue();
		JdbcPlaceEnrichmentPersistenceAdapter adapter =
				new JdbcPlaceEnrichmentPersistenceAdapter(runtimeJdbc);
		ScheduleResult scheduled = runtimeTransactions.execute(status -> adapter.schedule(
				new ScheduleCommand(PLACE_ID, uuid(20), uuid(21))));
		var claimed = runtimeTransactions.execute(
				status -> adapter.claimBatch(uuid(22)).getFirst());
		var renewed = runtimeTransactions.execute(
				status -> adapter.renewForPublish(claimed.outboxId(), uuid(22)));
		assertThat(scheduled.requestedAt()).isEqualTo(claimed.requestedAt());
		assertThat(renewed.claim().publishAttemptCount()).isEqualTo(1);

		assertThatThrownBy(() -> runtimeJdbc.sql("""
				update pinpop.place_enrichment_jobs
				set requested_at = requested_at where id = :id
				""").param("id", scheduled.jobId()).update())
				.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				update pinpop.place_enrichment_snapshots set status = status
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				delete from pinpop.place_enrichment_outbox
				""").update()).isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> runtimeJdbc.sql("""
				truncate pinpop.place_enrichment_jobs
				""").update()).isInstanceOf(DataAccessException.class);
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

	private static void insertProviderPlace() {
		adminTransactions.executeWithoutResult(status -> {
			adminJdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (
					  :id, 'KAKAO', '123', :snapshot_id,
					  date_trunc('second', transaction_timestamp()),
					  date_trunc('second', transaction_timestamp()))
					""").param("id", PLACE_ID).param("snapshot_id", uuid(2)).update();
			adminJdbc.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
					  observation_digest, recorded_at, place_name, longitude, latitude, place_url
					) values (
					  :id, :place_id, date_trunc('second', transaction_timestamp()), 1,
					  :digest, date_trunc('second', transaction_timestamp()), 'PinPop Cafe',
					  126.978000000000000, 37.566500000000000,
					  'https://place.map.kakao.com/123')
					""").param("id", uuid(2)).param("place_id", PLACE_ID)
					.param("digest", new byte[32]).update();
		});
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}
}
