package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.SavedPlaceCardQuerySchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryUxSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewReadiness;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewSchemaRequirement;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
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

class SavedPlaceLibraryV2MigrationIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static final List<String> V1_TO_V7 = List.of(
			"V1__initialize_pinpop_schema.sql",
			"V2__create_auth_session_lifecycle.sql",
			"V3__create_saved_place_card_persistence.sql",
			"V4__add_saved_place_card_query_indexes.sql",
			"V5__add_source_context_snapshot_cache.sql",
			"V6__add_place_enrichment_pipeline.sql",
			"V7__add_user_place_visit_plan_and_records.sql");

	private static PostgreSQLContainer postgres;

	private static DataSource adminDataSource;

	private static JdbcClient admin;

	private static JdbcClient runtime;

	private static TransactionTemplate adminTransactions;

	@BeforeAll
	static void migratePopulatedV7ToV8AndProvisionTwice() throws Exception {
		postgres = container();
		postgres.start();
		adminDataSource = dataSource(postgres, postgres.getUsername(), postgres.getPassword());
		admin = JdbcClient.create(adminDataSource);
		adminTransactions = new TransactionTemplate(
				new JdbcTransactionManager(adminDataSource));

		applyMigrations(adminDataSource, V1_TO_V7);
		execute(adminDataSource, resource("populated-v7.sql"));
		applyMigration(adminDataSource, "V8__add_saved_place_library_search_terms.sql");
		createHistory(adminDataSource, 8);

		copyProvisioner(postgres);
		provision(postgres);
		provision(postgres);
		runtime = JdbcClient.create(dataSource(
				postgres, "pinpop_auth_runtime", RUNTIME_PASSWORD));
		execute(adminDataSource, resource("scaled-plan-fixture.sql"));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		adminTransactions = null;
		runtime = null;
		admin = null;
		adminDataSource = null;
		postgres = null;
	}

	@Test
	void v18JobColumnGrantsPreserveLegacyReadGraphsWithoutAcceptingAclDrift() throws Exception {
		try (PostgreSQLContainer upgraded = container()) {
			upgraded.start();
			DataSource migrator = dataSource(
					upgraded, upgraded.getUsername(), upgraded.getPassword());
			applyMigrations(migrator, V1_TO_V7);
			execute(migrator, resource("populated-v7.sql"));
			applyMigrations(migrator, List.of(
					"V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql",
					"V11__create_native_async_extraction_jobs.sql",
					"V12__add_paid_extraction_budget.sql",
					"V13__add_place_candidate_recovery.sql",
					"V14__add_user_confirmed_saved_places.sql",
					"V15__add_saved_place_source_information_selection.sql",
					"V16__create_my_home_customization_and_economy.sql",
					"V17__create_saved_place_courses_and_schedules.sql"));
			createHistory(migrator, 17);
			copyProvisioner(upgraded);
			provision(upgraded);
			DataSource application = dataSource(upgraded, "pinpop_auth_runtime", RUNTIME_PASSWORD);
			assertReadGraphsReady(application, true);

			applyMigration(migrator, "V18__add_map_first_enrichment_profile.sql");
			JdbcClient owner = JdbcClient.create(migrator);
			owner.sql("insert into public.flyway_schema_history (version, success) values ('18', true)")
					.update();
			provision(upgraded);
			assertReadGraphsReady(application, true);

			for (String column : List.of("provider_call_count", "provider_call_observations")) {
				owner.sql("revoke update (" + column + ") on pinpop.place_enrichment_jobs "
						+ "from pinpop_auth_runtime").update();
				assertReadGraphsReady(application, false);
				provision(upgraded);
				assertReadGraphsReady(application, true);
			}
			owner.sql("grant update (requested_at) on pinpop.place_enrichment_jobs "
					+ "to pinpop_auth_runtime").update();
			assertReadGraphsReady(application, false);
			provision(upgraded);
			assertReadGraphsReady(application, true);
			owner.sql("grant update (provider_call_count) on pinpop.place_enrichment_jobs "
					+ "to pinpop_auth_runtime with grant option").update();
			assertReadGraphsReady(application, false);
			provision(upgraded);
			assertReadGraphsReady(application, true);

			// Physical columns alone do not activate the additional expected ACL.
			owner.sql("delete from public.flyway_schema_history where version = '18'").update();
			assertReadGraphsReady(application, false);
		}
	}

	private static void assertReadGraphsReady(DataSource dataSource, boolean expected) throws Exception {
		var constructor = Class.forName("com.pinpop.auth.bootstrap.database.PostgresqlAuthHealthIndicator")
				.getDeclaredConstructor(DataSource.class, List.class);
		constructor.setAccessible(true);
		for (AuthSchemaRequirement requirement : List.of(
				new SavedPlaceCardQuerySchemaRequirement.DetailV2(),
				new SavedPlaceLibraryV2SchemaRequirement(),
				new SavedPlaceLibraryUxSchemaRequirement())) {
			HealthIndicator indicator = (HealthIndicator) constructor.newInstance(dataSource, List.of(
					new SavedPlaceCardQuerySchemaRequirement(), requirement,
					new SavedPlaceLibraryV2RoutinePrivilegeRequirement()));
			var health = indicator.health();
			assertThat(health.getStatus()).as("%s: %s", requirement.getClass().getSimpleName(),
					health.getDetails()).isEqualTo(expected ? Status.UP : Status.DOWN);
			if (!expected) {
				assertThat(health.getDetails()).containsEntry("reason", "runtime-grant-mismatch");
			}
		}
		HealthIndicator base = (HealthIndicator) constructor.newInstance(dataSource,
				List.of(new SavedPlaceCardQuerySchemaRequirement(),
						new SavedPlaceLibraryV2RoutinePrivilegeRequirement()));
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		beans.addBean("auth", base);
		beans.addBean("database", dataSource);
		assertThat(new SavedPlaceMapPreviewReadiness(beans.getBeanProvider(HealthIndicator.class),
				beans.getBeanProvider(DataSource.class), new SavedPlaceMapPreviewSchemaRequirement())
				.isReady()).as("map preview V18 ACL").isEqualTo(expected);
		assertThat(new SavedPlaceLibraryV2CatalogReadiness(JdbcClient.create(dataSource)).isReady())
				.as("V8 library catalog remains valid").isTrue();
	}

	@Test
	void nonSuperuserExtensionDefaultsPassCatalogWithoutAcceptingDirectRuntimeGrants() throws Exception {
		try (PostgreSQLContainer managed = container().withUsername("postgres")) {
			managed.start();
			JdbcClient bootstrap = JdbcClient.create(dataSource(managed, "postgres", managed.getPassword()));
			String password = UUID.randomUUID().toString();
			bootstrap.sql("create role pinpop_migrator login nosuperuser createdb createrole noinherit password '"
					+ password + "'").update();
			bootstrap.sql("alter database pinpop owner to pinpop_migrator").update();
			DataSource migrator = dataSource(managed, "pinpop_migrator", password);
			applyMigrations(migrator, V1_TO_V7);
			execute(migrator, resource("populated-v7.sql"));
			applyMigration(migrator, "V8__add_saved_place_library_search_terms.sql");
			createHistory(migrator, 8);
			copyProvisioner(managed);
			provision(managed);
			provision(managed);
			JdbcClient application = JdbcClient.create(dataSource(managed, "pinpop_auth_runtime", RUNTIME_PASSWORD));
			var catalog = new SavedPlaceLibraryV2CatalogReadiness(application);
			assertThat(catalog.failureReason()).isNull();
			assertThat(application.sql("select count(*) from pinpop.source_context_search_terms")
					.query(Long.class).single()).isPositive();
			bootstrap.sql("grant execute on function public.similarity(text,text) to pinpop_auth_runtime").update();
			assertThat(catalog.failureReason()).isEqualTo("privileges");
			bootstrap.sql("revoke execute on function public.similarity(text,text) from pinpop_auth_runtime").update();
			assertThat(catalog.failureReason()).isNull();
			bootstrap.sql("revoke execute on function public.similarity(text,text) from public").update();
			provision(managed);
			assertThat(catalog.failureReason()).isNull();
			assertThat(application.sql("select has_function_privilege(current_user, 'public.similarity(text,text)', 'EXECUTE')")
					.query(Boolean.class).single()).isFalse();

			// Disposable catalog simulation only: local PostgreSQL does not reproduce RDS's
			// rdsadmin ownership when the migrator creates this trusted extension.
			bootstrap.sql("create role rdsadmin noinherit").update();
			bootstrap.sql("grant create on database pinpop to rdsadmin").update();
			bootstrap.sql("grant create on schema public to rdsadmin").update();
			bootstrap.sql("drop extension pg_trgm cascade").update();
			try (Connection connection = adminDataSourceFor(managed).getConnection();
					var statement = connection.createStatement()) {
				statement.execute("set role rdsadmin");
				statement.execute("create extension pg_trgm with schema public version '1.6'");
			}
			bootstrap.sql("revoke create on database pinpop from rdsadmin").update();
			bootstrap.sql("revoke create on schema public from rdsadmin").update();
			assertThat(bootstrap.sql("select pg_get_userbyid(extowner) from pg_catalog.pg_extension where extname = 'pg_trgm'")
					.query(String.class).single()).isEqualTo("rdsadmin");
			execute(migrator, new ByteArrayResource("""
					create index source_context_search_terms_normalized_trgm_idx
					  on pinpop.source_context_search_terms using gin (normalized_term public.gin_trgm_ops);
					create index place_enrichment_summary_search_terms_normalized_trgm_idx
					  on pinpop.place_enrichment_summary_search_terms using gin (normalized_term public.gin_trgm_ops);
					create index provider_place_snapshots_library_place_name_trgm_idx
					  on pinpop.provider_place_snapshots using gin
					  (((pinpop.saved_place_library_normalize_v1(place_name)) collate "C") public.gin_trgm_ops);
					""".getBytes(StandardCharsets.UTF_8)));
			provision(managed);
			assertThat(catalog.failureReason()).isNull();
			assertThat(application.sql("select has_function_privilege(current_user, 'public.similarity(text,text)', 'EXECUTE')")
					.query(Boolean.class).single()).isTrue();
			bootstrap.sql("grant execute on function public.similarity(text,text) to pinpop_auth_runtime").update();
			assertThat(catalog.failureReason()).isEqualTo("privileges");
			bootstrap.sql("revoke execute on function public.similarity(text,text) from pinpop_auth_runtime").update();
			assertThat(catalog.failureReason()).isNull();
			bootstrap.sql("create role unexpected_owner noinherit").update();
			bootstrap.sql("grant create on database pinpop to unexpected_owner").update();
			bootstrap.sql("grant create on schema public to unexpected_owner").update();
			bootstrap.sql("drop extension pg_trgm cascade").update();
			try (Connection connection = adminDataSourceFor(managed).getConnection();
					var statement = connection.createStatement()) {
				statement.execute("set role unexpected_owner");
				statement.execute("create extension pg_trgm with schema public version '1.6'");
			}
			assertThat(catalog.failureReason()).isEqualTo("extension");
		}
	}

	@Test
	void populatedBackfillPreservesOriginsDuplicatesAndEmptyOrdinalGaps() {
		assertThat(admin.sql("""
				select scope || '|' || term_type || '|' || ordinal || '|' || normalized_term
				from pinpop.source_context_search_terms
				where source_context_snapshot_id =
				  '19100000-0000-4000-8000-000000000001'::uuid
				order by place_context_key, term_type, ordinal
				""").query(String.class).list()).containsExactly(
				"SOURCE|SOURCE_TAG|2|same",
				"SOURCE|SOURCE_TAG|3|same",
				"SOURCE|SOURCE_TITLE|0|abc 카페",
				"PLACE|PLACE_KEYWORD|2|same");
		assertThat(admin.sql("""
				select keyword_ordinal || '|' || normalized_term
				from pinpop.place_enrichment_summary_search_terms
				where snapshot_id = '19100000-0000-4000-8000-000000000013'::uuid
				order by keyword_ordinal
				""").query(String.class).list()).containsExactly("2|menu", "3|menu");
		assertThat(admin.sql("""
				select count(*) from pinpop.source_context_search_terms
				where source_context_snapshot_id =
				  '19100000-0000-4000-8000-000000000050'::uuid
				""").query(Long.class).single()).isEqualTo(65L);
		assertThat(admin.sql("""
				select count(*) from pinpop.place_enrichment_summary_search_terms
				where snapshot_id = '19100000-0000-4000-8000-000000000063'::uuid
				""").query(Long.class).single()).isEqualTo(45L);
	}

	@Test
	void v5MaxShapeAndConflictLoserStayInsideTheExistingStatementBudget() {
		UUID snapshotId = UUID.fromString("19100000-0000-4000-8000-000000000150");
		UUID loserId = UUID.fromString("19100000-0000-4000-8000-000000000151");
		try {
			adminTransactions.executeWithoutResult(status -> {
				admin.sql("set local statement_timeout = '750ms'").update();
				assertThat(admin.sql("""
						insert into pinpop.source_context_snapshots (
						  id, source_content_sha256, extraction_contract_sha256,
						  extraction_output_sha256, schema_version, model_id, profile_version,
						  policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
						  context_extraction, collection_context, source_presentation,
						  shared_place_claims, recorded_at)
						select :id, decode(repeat('91', 32), 'hex'),
						  decode(repeat('92', 32), 'hex'), decode(repeat('93', 32), 'hex'),
						  schema_version, model_id, profile_version, policy_version,
						  prompt_sha256, schema_sha256, mapper_contract_version,
						  context_extraction, collection_context, source_presentation,
						  shared_place_claims, recorded_at
						from pinpop.source_context_snapshots
						where id = '19100000-0000-4000-8000-000000000050'::uuid
						""").param("id", snapshotId).update()).isOne();
				assertThat(admin.sql("""
						insert into pinpop.source_place_contexts (
						  source_context_snapshot_id, place_context_id, place_ordinal,
						  identity_context, place_context)
						select :id, place_context_id, place_ordinal,
						  identity_context, place_context
						from pinpop.source_place_contexts
						where source_context_snapshot_id =
						  '19100000-0000-4000-8000-000000000050'::uuid
						""").param("id", snapshotId).update()).isEqualTo(10);
				assertThat(admin.sql("""
						insert into pinpop.source_context_snapshots (
						  id, source_content_sha256, extraction_contract_sha256,
						  extraction_output_sha256, schema_version, model_id, profile_version,
						  policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
						  context_extraction, collection_context, source_presentation,
						  shared_place_claims, recorded_at)
						select :loser_id, source_content_sha256, extraction_contract_sha256,
						  decode(repeat('94', 32), 'hex'), schema_version, model_id,
						  profile_version, policy_version, prompt_sha256, schema_sha256,
						  mapper_contract_version, context_extraction, collection_context,
						  source_presentation, shared_place_claims, recorded_at
						from pinpop.source_context_snapshots where id = :winner_id
						on conflict (source_content_sha256, extraction_contract_sha256)
						do nothing
						""").param("loser_id", loserId).param("winner_id", snapshotId)
						.update()).isZero();
				assertThat(admin.sql("""
						select count(*) from pinpop.source_context_search_terms
						where source_context_snapshot_id = :id
						""").param("id", snapshotId).query(Long.class).single())
						.isEqualTo(65L);
				assertThat(admin.sql("""
						select count(*) from pinpop.source_context_search_terms
						where source_context_snapshot_id = :id
						""").param("id", loserId).query(Long.class).single()).isZero();
			});
		}
		finally {
			admin.sql("delete from pinpop.source_context_snapshots where id = :id")
					.param("id", snapshotId).update();
		}
	}

	@Test
	void sqlNormalizerMatchesTheFrozenUnicodeAndWhitespacePolicy() {
		assertThat(runtime.sql("""
				select pinpop.saved_place_library_normalize_v1(
				  'ＡＢＣ　카페') || '|' ||
				  pinpop.saved_place_library_normalize_v1('Straße') || '|' ||
				  pinpop.saved_place_library_normalize_v1(
				    ' A' || chr(9) || 'B' || chr(10) || 'C' || chr(11) || 'D' ||
				    chr(12) || 'E' || chr(13) || 'F' || chr(28) || 'G' || chr(29) ||
				    'H' || chr(30) || 'I' || chr(31) || 'J K' || chr(133) || 'L' ||
				    chr(160) || 'M' || chr(5760) || 'N' || chr(8192) || 'O' ||
				    chr(8202) || 'P' || chr(8232) || 'Q' || chr(8233) || 'R' ||
				    chr(8239) || 'S' || chr(8287) || 'T' || chr(12288) || 'U' ||
				    chr(65279) || ' ')
				""").query(String.class).single()).isEqualTo(
				"abc 카페|straße|a b c d e f g h i j k l m n o p q r s t u");
		assertThat(runtime.sql("""
				select pinpop.saved_place_library_normalize_v1('e' || chr(769)) =
				  pinpop.saved_place_library_normalize_v1(chr(233))
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void runtimeParentWritesUseDefinerTriggersButDerivedWritesAndTriggerCallsFail() {
		UUID copiedSnapshot = UUID.fromString("19100000-0000-4000-8000-000000000101");
		UUID summaryItem = UUID.fromString("19100000-0000-4000-8000-000000000102");
		try {
			runtime.sql("""
					insert into pinpop.source_context_snapshots (
					  id, source_content_sha256, extraction_contract_sha256,
					  extraction_output_sha256, schema_version, model_id, profile_version,
					  policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
					  context_extraction, collection_context, source_presentation,
					  shared_place_claims, recorded_at)
					select :new_id, decode(repeat('31', 32), 'hex'),
					  decode(repeat('32', 32), 'hex'), decode(repeat('33', 32), 'hex'),
					  schema_version, model_id, profile_version, policy_version,
					  decode(repeat('34', 32), 'hex'), decode(repeat('35', 32), 'hex'),
					  mapper_contract_version, context_extraction, collection_context,
					  source_presentation, shared_place_claims, recorded_at
					from pinpop.source_context_snapshots
					where id = '19100000-0000-4000-8000-000000000001'::uuid
					""").param("new_id", copiedSnapshot).update();
			runtime.sql("""
					insert into pinpop.source_place_contexts (
					  source_context_snapshot_id, place_context_id, place_ordinal,
					  identity_context, place_context)
					select :new_id, place_context_id, place_ordinal,
					  identity_context, place_context
					from pinpop.source_place_contexts
					where source_context_snapshot_id =
					  '19100000-0000-4000-8000-000000000001'::uuid
					""").param("new_id", copiedSnapshot).update();
			runtime.sql("""
					insert into pinpop.place_enrichment_summary_items (
					  id, snapshot_id, item_ordinal, topic, template_key,
					  summary_text, keyword_values, created_at)
					select :id, snapshot_id, 1, topic, template_key,
					  summary_text, array['Runtime Trigger'], created_at
					from pinpop.place_enrichment_summary_items
					where id = '19100000-0000-4000-8000-000000000014'::uuid
					""").param("id", summaryItem).update();

			assertThat(runtime.sql("""
					select count(*) from pinpop.source_context_search_terms
					where source_context_snapshot_id = :id
					""").param("id", copiedSnapshot).query(Long.class).single())
					.isEqualTo(4L);
			assertThat(runtime.sql("""
					select normalized_term
					from pinpop.place_enrichment_summary_search_terms
					where summary_item_id = :id
					""").param("id", summaryItem).query(String.class).single())
					.isEqualTo("runtime trigger");

			assertThatThrownBy(() -> runtime.sql("""
					insert into pinpop.source_context_search_terms (
					  source_context_snapshot_id, place_context_id, scope,
					  term_type, ordinal, normalized_term)
					values (:id, null, 'SOURCE', 'SOURCE_TAG', 4, 'forged')
					""").param("id", copiedSnapshot).update())
					.isInstanceOf(DataAccessException.class);
			assertThatThrownBy(() -> runtime.sql("""
					select pinpop.source_context_snapshots_library_search_terms_insert_v1()
					""").query(Object.class).single())
					.isInstanceOf(DataAccessException.class);
		}
		finally {
			admin.sql("delete from pinpop.source_context_snapshots where id = :id")
					.param("id", copiedSnapshot).update();
			admin.sql("delete from pinpop.place_enrichment_summary_items where id = :id")
					.param("id", summaryItem).update();
		}
	}

	@Test
	void catalogAndAclReadinessFailsClosedForRepresentativeTampering() {
		SavedPlaceLibraryV2CatalogReadiness readiness =
				new SavedPlaceLibraryV2CatalogReadiness(admin);
		assertThat(readiness.isReady()).as(readiness.failureReason()).isTrue();
		SavedPlaceLibraryV2CatalogReadiness runtimeReadiness =
				new SavedPlaceLibraryV2CatalogReadiness(runtime);
		assertThat(runtimeReadiness.isReady())
				.as(runtimeReadiness.failureReason()).isTrue();

		assertTamperFails(readiness, """
				alter table pinpop.source_context_search_terms add column probe text
				""");
		assertTamperFails(readiness, """
				alter table pinpop.source_context_search_terms enable row level security
				""");
		assertTamperFails(readiness, """
				alter table pinpop.source_context_snapshots disable trigger
				  source_context_snapshots_library_search_terms_insert
				""");
		assertTamperFails(readiness, """
				drop index pinpop.source_context_search_terms_normalized_trgm_idx
				""");
		assertTamperFails(readiness, """
				grant insert on pinpop.source_context_search_terms to pinpop_auth_runtime
				""");
		assertTamperFails(readiness, """
				grant select on pinpop.source_context_search_terms to public
				""");
		assertTamperFails(readiness, """
				grant select on pinpop.source_context_search_terms
				  to pinpop_auth_runtime with grant option
				""");
		assertTamperFails(readiness, """
				grant select (normalized_term) on pinpop.source_context_search_terms to public
				""");
		assertTamperFails(readiness, """
				grant execute on function pinpop.saved_place_library_normalize_v1(text)
				  to pinpop_auth_runtime with grant option
				""");
		assertTamperFails(readiness, """
				create trigger unexpected_library_search_trigger
				  after insert on pinpop.source_context_snapshots
				  for each row execute function
				    pinpop.source_context_snapshots_library_search_terms_insert_v1()
				""");
		assertTamperFails(readiness, """
				alter function pinpop.saved_place_library_normalize_v1(text)
				  owner to pinpop_auth_runtime
				""");
		assertThat(readiness.isReady()).isTrue();
	}

	@Test
	void exactTrueValidatesTheCatalogAtStartupOnTheExistingJdbcRuntime() {
		DataSource runtimeDataSource = dataSource(
				postgres, "pinpop_auth_runtime", RUNTIME_PASSWORD);
		new ApplicationContextRunner()
				.withBean(DataSource.class, () -> runtimeDataSource)
				.withBean(JdbcClient.class, () -> JdbcClient.create(runtimeDataSource))
				.withBean(JdbcTransactionManager.class,
						() -> new JdbcTransactionManager(runtimeDataSource))
				.withUserConfiguration(ImportedLibraryV2Configuration.class)
				.withPropertyValues("pinpop.saved-place-card-library-v2.enabled=true")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBeanNamesForType(
							SavedPlaceLibraryV2SchemaRequirement.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(
							AuthSchemaRequirement.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(
							SavedPlaceLibraryV2CatalogReadiness.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
					assertThat(context.getBeanNamesForType(
							JdbcTransactionManager.class)).hasSize(1);
				});
	}

	@Test
	void terminalSummaryAndItsDerivedTermBecomeVisibleTogether() {
		UUID snapshotId = UUID.fromString("19100000-0000-4000-8000-000000000203");
		adminTransactions.executeWithoutResult(status -> {
			admin.sql("set constraints all deferred").update();
			insertTerminalSummary(snapshotId);
			assertThat(runtime.sql("""
					select count(*) from pinpop.place_enrichment_snapshots
					where id = :id and status in ('READY', 'PARTIAL')
					""").param("id", snapshotId).query(Long.class).single()).isZero();
			assertThat(runtime.sql("""
					select count(*) from pinpop.place_enrichment_summary_search_terms
					where snapshot_id = :id
					""").param("id", snapshotId).query(Long.class).single()).isZero();
		});
		assertThat(runtime.sql("""
				select (select count(*) from pinpop.place_enrichment_snapshots
				  where id = :id and status = 'READY') || '|' ||
				  (select count(*) from pinpop.place_enrichment_summary_search_terms
				  where snapshot_id = :id)
				""").param("id", snapshotId).query(String.class).single())
				.isEqualTo("1|1");
	}

	@Test
	void maxTerminalSummaryAndZeroSummaryStayInsideTheExistingStatementBudget()
			throws Exception {
		UUID placeId = UUID.fromString("19100000-0000-4000-8000-000000000300");
		UUID providerSnapshotId =
				UUID.fromString("19100000-0000-4000-8000-000000000301");
		UUID jobId = UUID.fromString("19100000-0000-4000-8000-000000000302");
		UUID snapshotId = UUID.fromString("19100000-0000-4000-8000-000000000303");
		adminTransactions.executeWithoutResult(status -> {
			admin.sql("set local statement_timeout = '750ms'").update();
			assertThat(admin.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id,
					  created_at, updated_at)
					select :id, provider, '19300', :snapshot_id, created_at, updated_at
					from pinpop.provider_places
					where id = '19100000-0000-4000-8000-000000000060'::uuid
					""").param("id", placeId).param("snapshot_id", providerSnapshotId)
					.update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at,
					  handoff_snapshot_revision, observation_digest, recorded_at,
					  place_name, longitude, latitude, place_url)
					select :id, :place_id, provider_observed_at,
					  handoff_snapshot_revision, decode(repeat('95', 32), 'hex'), recorded_at,
					  'PP191 Runtime Max', longitude, latitude,
					  'https://place.map.kakao.com/19300'
					from pinpop.provider_place_snapshots
					where id = '19100000-0000-4000-8000-000000000061'::uuid
					""").param("id", providerSnapshotId).param("place_id", placeId)
					.update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.place_enrichment_jobs (
					  id, provider_place_fk, enrichment_version, status, requested_at,
					  attempt_count, processing_fence, terminal_at, created_at, updated_at)
					select :id, :place_id, enrichment_version, status, requested_at,
					  attempt_count, processing_fence, terminal_at, created_at, updated_at
					from pinpop.place_enrichment_jobs
					where id = '19100000-0000-4000-8000-000000000062'::uuid
					""").param("id", jobId).param("place_id", placeId).update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.place_enrichment_snapshots (
					  id, job_id, provider_place_fk, enrichment_version, status,
					  general_facts_status, business_hours_status,
					  researched_at, created_at)
					select :id, :job_id, :place_id, enrichment_version, status,
					  general_facts_status, business_hours_status,
					  researched_at, created_at
					from pinpop.place_enrichment_snapshots
					where id = '19100000-0000-4000-8000-000000000063'::uuid
					""").param("id", snapshotId).param("job_id", jobId)
					.param("place_id", placeId).update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.place_enrichment_summary_items (
					  id, snapshot_id, item_ordinal, topic, template_key,
					  summary_text, keyword_values, created_at)
					select ('19100000-0000-4000-8000-'
					    || lpad((310 + item_ordinal)::text, 12, '0'))::uuid,
					  :snapshot_id, item_ordinal, topic, template_key,
					  summary_text, keyword_values, created_at
					from pinpop.place_enrichment_summary_items
					where snapshot_id = '19100000-0000-4000-8000-000000000063'::uuid
					order by item_ordinal
					""").param("snapshot_id", snapshotId).update()).isEqualTo(15);
			assertThat(runtime.sql("""
					select count(*) from pinpop.place_enrichment_snapshots
					where id = :id
					""").param("id", snapshotId).query(Long.class).single()).isZero();
			assertThat(runtime.sql("""
					select count(*) from pinpop.place_enrichment_summary_search_terms
					where snapshot_id = :id
					""").param("id", snapshotId).query(Long.class).single()).isZero();
		});
		assertThat(runtime.sql("""
				select (select count(*) from pinpop.place_enrichment_snapshots
				  where id = :id and status = 'READY') || '|' ||
				  (select count(*) from pinpop.place_enrichment_summary_search_terms
				  where snapshot_id = :id)
				""").param("id", snapshotId).query(String.class).single())
				.isEqualTo("1|45");

		UUID zeroJobId = UUID.fromString("19100000-0000-4000-8000-000000000330");
		UUID zeroSnapshotId =
				UUID.fromString("19100000-0000-4000-8000-000000000331");
		UUID zeroPlaceId = UUID.fromString("19100000-0000-4000-8000-000000000340");
		UUID zeroProviderSnapshotId =
				UUID.fromString("19100000-0000-4000-8000-000000000341");
		adminTransactions.executeWithoutResult(status -> {
			admin.sql("set local statement_timeout = '750ms'").update();
			assertThat(admin.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id,
					  created_at, updated_at)
					select :id, provider, '19340', :snapshot_id, created_at, updated_at
					from pinpop.provider_places where id = :source_place_id
					""").param("id", zeroPlaceId)
					.param("snapshot_id", zeroProviderSnapshotId)
					.param("source_place_id", placeId).update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at,
					  handoff_snapshot_revision, observation_digest, recorded_at,
					  place_name, longitude, latitude, place_url)
					select :id, :place_id, provider_observed_at,
					  handoff_snapshot_revision, decode(repeat('96', 32), 'hex'), recorded_at,
					  'PP191 Zero Summary', longitude, latitude,
					  'https://place.map.kakao.com/19340'
					from pinpop.provider_place_snapshots where id = :source_snapshot_id
					""").param("id", zeroProviderSnapshotId).param("place_id", zeroPlaceId)
					.param("source_snapshot_id", providerSnapshotId).update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.place_enrichment_jobs (
					  id, provider_place_fk, enrichment_version, status, requested_at,
					  attempt_count, processing_fence, terminal_reason, terminal_at,
					  created_at, updated_at)
					select :id, :place_id, 1, 'PARTIAL', requested_at, 1, 1,
					  'SUMMARY_TEMPLATE_UNSUPPORTED', terminal_at, created_at, updated_at
					from pinpop.place_enrichment_jobs where id = :source_job_id
					""").param("id", zeroJobId).param("place_id", zeroPlaceId)
					.param("source_job_id", jobId).update()).isOne();
			assertThat(admin.sql("""
					insert into pinpop.place_enrichment_snapshots (
					  id, job_id, provider_place_fk, enrichment_version, status,
					  general_facts_status, business_hours_status,
					  researched_at, partial_reason, created_at)
					select :id, :job_id, :place_id, 1, 'PARTIAL',
					  'AVAILABLE', 'NOT_FOUND', researched_at,
					  'SUMMARY_TEMPLATE_UNSUPPORTED', created_at
					from pinpop.place_enrichment_snapshots where id = :source_snapshot_id
					""").param("id", zeroSnapshotId).param("job_id", zeroJobId)
					.param("place_id", zeroPlaceId).param("source_snapshot_id", snapshotId)
					.update()).isOne();
		});
		assertThat(runtime.sql("""
				select count(*) from pinpop.place_enrichment_summary_search_terms
				where snapshot_id = :id
				""").param("id", zeroSnapshotId).query(Long.class).single()).isZero();
	}

	@Test
	void scaledThreeCharacterContainsPlansAreGinEligibleWithoutDisablingSeqscan()
			throws Exception {
		try (Connection connection = adminDataSource.getConnection();
				var statement = connection.createStatement()) {
			assertThat(explain(statement, """
					explain (costs off)
					select id from pinpop.provider_place_snapshots
					where pinpop.saved_place_library_normalize_v1(place_name) collate "C"
					  like '%rareproviderneedle%' collate "C"
					""")).contains("provider_place_snapshots_library_place_name_trgm_idx");
			assertThat(explain(statement, """
					explain (costs off)
					select source_context_snapshot_id from pinpop.source_context_search_terms
					where normalized_term collate "C" like '%raresource%' collate "C"
					""")).contains("source_context_search_terms_normalized_trgm_idx");
			assertThat(explain(statement, """
					explain (costs off)
					select snapshot_id from pinpop.place_enrichment_summary_search_terms
					where normalized_term collate "C" like '%rareenrichmentneedle%' collate "C"
					""")).contains(
						"place_enrichment_summary_search_terms_normalized_trgm_idx");
		}
	}

	@Test
	void twoCodepointContainsSearchIsOwnerScopedAndTimeoutBounded() {
		UUID ownerId = UUID.fromString("19800000-0000-4000-8000-000000000191");
		UUID otherOwnerId = UUID.fromString("19800000-0000-4000-8000-000000000192");
		adminTransactions.executeWithoutResult(status -> {
			admin.sql("set local statement_timeout = '750ms'").update();
			assertThat(countOwnerMatches(ownerId, "%서울%")).isOne();
			assertThat(countOwnerMatches(otherOwnerId, "%서울%")).isZero();
		});
	}

	@Test
	void writersBlockedByMigrationResumeUnderCommittedTriggerCoverage()
			throws Exception {
		try (PostgreSQLContainer concurrent = container()) {
			concurrent.start();
			DataSource dataSource = dataSource(
					concurrent, concurrent.getUsername(), concurrent.getPassword());
			applyMigrations(dataSource, V1_TO_V7);
			execute(dataSource, resource("populated-v7.sql"));
			JdbcClient observer = JdbcClient.create(dataSource);
			CountDownLatch migrationLockedParents = new CountDownLatch(1);
			CountDownLatch writerWasObservedWaiting = new CountDownLatch(1);
			CompletableFuture<Integer> writerPid = new CompletableFuture<>();
			var executor = Executors.newFixedThreadPool(2);
			try {
				var migration = executor.submit(() -> {
					String script = Files.readString(Path.of(
							"..", "infra", "postgresql", "sql",
							"V8__add_saved_place_library_search_terms.sql"));
					try (Connection connection = dataSource.getConnection()) {
						connection.setAutoCommit(false);
						try {
							try (var statement = connection.createStatement()) {
								statement.execute("""
										lock table pinpop.source_context_snapshots,
										  pinpop.source_place_contexts,
										  pinpop.place_enrichment_summary_items
										in share row exclusive mode
										""");
								migrationLockedParents.countDown();
								if (!writerWasObservedWaiting.await(10, TimeUnit.SECONDS)) {
									throw new IllegalStateException(
											"writer wait was not observed");
								}
								statement.execute(script);
							}
							connection.commit();
						}
						catch (Exception failure) {
							connection.rollback();
							throw failure;
						}
					}
					return null;
				});

				assertThat(migrationLockedParents.await(5, TimeUnit.SECONDS)).isTrue();
				var writer = executor.submit(() -> {
					try (Connection connection = dataSource.getConnection()) {
						connection.setAutoCommit(false);
						try {
							try (var statement = connection.createStatement()) {
								statement.execute("set local statement_timeout = '10s'");
								try (var row = statement.executeQuery("select pg_backend_pid()")) {
									assertThat(row.next()).isTrue();
									writerPid.complete(row.getInt(1));
								}
								statement.execute("""
										insert into pinpop.source_context_snapshots (
										  id, source_content_sha256, extraction_contract_sha256,
										  extraction_output_sha256, schema_version, model_id,
										  profile_version, policy_version, prompt_sha256,
										  schema_sha256, mapper_contract_version, context_extraction,
										  collection_context, source_presentation,
										  shared_place_claims, recorded_at)
										select '19100000-0000-4000-8000-000000000401',
										  decode(repeat('71', 32), 'hex'),
										  decode(repeat('72', 32), 'hex'),
										  decode(repeat('73', 32), 'hex'), schema_version, model_id,
										  profile_version, policy_version,
										  decode(repeat('74', 32), 'hex'),
										  decode(repeat('75', 32), 'hex'), mapper_contract_version,
										  context_extraction, collection_context, source_presentation,
										  shared_place_claims, recorded_at
										from pinpop.source_context_snapshots
										where id = '19100000-0000-4000-8000-000000000001';
										insert into pinpop.source_place_contexts (
										  source_context_snapshot_id, place_context_id, place_ordinal,
										  identity_context, place_context)
										select '19100000-0000-4000-8000-000000000401',
										  place_context_id, place_ordinal, identity_context, place_context
										from pinpop.source_place_contexts
										where source_context_snapshot_id =
										  '19100000-0000-4000-8000-000000000001';
										insert into pinpop.place_enrichment_summary_items (
										  id, snapshot_id, item_ordinal, topic, template_key,
										  summary_text, keyword_values, created_at)
										select '19100000-0000-4000-8000-000000000402', snapshot_id, 1,
										  topic, template_key, summary_text, array['Blocked Writer'],
										  created_at
										from pinpop.place_enrichment_summary_items
										where id = '19100000-0000-4000-8000-000000000014'
										""");
							}
							connection.commit();
						}
						catch (Exception failure) {
							connection.rollback();
							throw failure;
						}
					}
					return null;
				});

				int pid = writerPid.get(5, TimeUnit.SECONDS);
				try {
					assertThat(awaitWaitingRelationLock(observer, pid)).isTrue();
				}
				finally {
					writerWasObservedWaiting.countDown();
				}
				migration.get(20, TimeUnit.SECONDS);
				writer.get(20, TimeUnit.SECONDS);

				assertThat(observer.sql("""
						select scope || '|' || term_type || '|' || ordinal || '|' ||
						  normalized_term
						from pinpop.source_context_search_terms
						where source_context_snapshot_id =
						  '19100000-0000-4000-8000-000000000401'
						order by place_context_key, term_type, ordinal
						""").query(String.class).list()).containsExactly(
						"SOURCE|SOURCE_TAG|2|same",
						"SOURCE|SOURCE_TAG|3|same",
						"SOURCE|SOURCE_TITLE|0|abc 카페",
						"PLACE|PLACE_KEYWORD|2|same");
				assertThat(observer.sql("""
						select normalized_term
						from pinpop.place_enrichment_summary_search_terms
						where summary_item_id =
						  '19100000-0000-4000-8000-000000000402'
						""").query(String.class).single()).isEqualTo("blocked writer");
			}
			finally {
				writerWasObservedWaiting.countDown();
				executor.shutdownNow();
				assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
			}
		}
	}

	@Test
	void incompatibleEncodingAnyExtensionPreexistenceAndHostileLegacyShapesRollbackAllV8Objects()
			throws Exception {
		try (PostgreSQLContainer nonUtf8 = container()) {
			nonUtf8.start();
			DataSource defaultDatabase = dataSource(
					nonUtf8, nonUtf8.getUsername(), nonUtf8.getPassword());
			applyMigrations(defaultDatabase, V1_TO_V7.subList(0, 4));
			createHistory(defaultDatabase, 4);
			copyProvisioner(nonUtf8);
			provision(nonUtf8);
			provision(nonUtf8);
			JdbcClient root = JdbcClient.create(defaultDatabase);
			root.sql("""
					create database pinpop_latin1 template template0
					  encoding 'LATIN1' lc_collate 'C' lc_ctype 'C'
					""").update();
			DataSource latin1 = new DriverManagerDataSource(
					nonUtf8.getJdbcUrl().replace("/pinpop", "/pinpop_latin1"),
					nonUtf8.getUsername(), nonUtf8.getPassword());
			assertThatThrownBy(() -> applyMigration(latin1,
					"V8__add_saved_place_library_search_terms.sql"))
					.isInstanceOf(Exception.class);
			assertNoV8Objects(JdbcClient.create(latin1));
		}

		try (PostgreSQLContainer compatible = container()) {
			compatible.start();
			DataSource dataSource = dataSource(
					compatible, compatible.getUsername(), compatible.getPassword());
			applyMigrations(dataSource, V1_TO_V7);
			createHistory(dataSource, 7);
			execute(dataSource, new ByteArrayResource(
					"create extension pg_trgm with schema public version '1.6';"
							.getBytes(StandardCharsets.UTF_8)));
			JdbcClient jdbc = JdbcClient.create(dataSource);
			assertThat(jdbc.sql("""
					select count(*)
					from pg_catalog.pg_extension extension_entry
					join pg_catalog.pg_namespace namespace_entry
					  on namespace_entry.oid = extension_entry.extnamespace
					join pg_catalog.pg_roles owner_entry
					  on owner_entry.oid = extension_entry.extowner
					where extension_entry.extname = 'pg_trgm'
					  and extension_entry.extversion = '1.6'
					  and namespace_entry.nspname = 'public'
					  and owner_entry.rolname = 'pinpop_migrator'
					""").query(Long.class).single()).isOne();
			assertThatThrownBy(() -> applyMigration(dataSource,
					"V8__add_saved_place_library_search_terms.sql"))
					.isInstanceOf(Exception.class);
			assertNoV8Objects(jdbc);
			assertThat(jdbc.sql("""
					select count(*) from pg_catalog.pg_extension
					where extname = 'pg_trgm'
					""").query(Long.class).single()).isOne();
		}

		try (PostgreSQLContainer incompatible = container()) {
			incompatible.start();
			DataSource dataSource = dataSource(
					incompatible, incompatible.getUsername(), incompatible.getPassword());
			applyMigrations(dataSource, V1_TO_V7);
			createHistory(dataSource, 7);
			copyProvisioner(incompatible);
			provision(incompatible);
			provision(incompatible);
			assertThat(JdbcClient.create(dataSource).sql("""
					select count(*) from information_schema.role_table_grants
					where grantee = 'pinpop_auth_runtime'
					  and table_schema = 'pinpop'
					  and table_name in ('source_context_search_terms',
					    'place_enrichment_summary_search_terms')
					""").query(Long.class).single()).isZero();
			execute(dataSource, new ByteArrayResource(
					"create extension pg_trgm with schema pinpop;"
							.getBytes(StandardCharsets.UTF_8)));
			assertThatThrownBy(() -> applyMigration(dataSource,
					"V8__add_saved_place_library_search_terms.sql"))
					.isInstanceOf(Exception.class);
			assertNoV8Objects(JdbcClient.create(dataSource));
		}

		try (PostgreSQLContainer hostile = container()) {
			hostile.start();
			DataSource dataSource = dataSource(
					hostile, hostile.getUsername(), hostile.getPassword());
			applyMigrations(dataSource, V1_TO_V7);
			execute(dataSource, resource("populated-v7.sql"));
			JdbcClient jdbc = JdbcClient.create(dataSource);
			jdbc.sql("""
					alter table pinpop.source_context_snapshots
					  drop constraint source_context_snapshots_presentation_check,
					  drop constraint source_context_snapshots_nested_shape_check
					""").update();
			jdbc.sql("""
					update pinpop.source_context_snapshots
					set source_presentation =
					  '{"status":"AVAILABLE","title":{"value":"x","evidenceRefs":[]}}'
					""").update();
			assertThatThrownBy(() -> applyMigration(dataSource,
					"V8__add_saved_place_library_search_terms.sql"))
					.isInstanceOf(Exception.class);
			assertNoV8Objects(jdbc);
		}

		try (PostgreSQLContainer hostile = container()) {
			hostile.start();
			DataSource dataSource = dataSource(
					hostile, hostile.getUsername(), hostile.getPassword());
			applyMigrations(dataSource, V1_TO_V7);
			execute(dataSource, resource("populated-v7.sql"));
			JdbcClient jdbc = JdbcClient.create(dataSource);
			jdbc.sql("""
					alter table pinpop.place_enrichment_summary_items
					  drop constraint place_enrichment_summary_items_keywords_check
					""").update();
			jdbc.sql("""
					update pinpop.place_enrichment_summary_items
					set keyword_values = array[null]::text[]
					where id = '19100000-0000-4000-8000-000000000014'::uuid
					""").update();
			assertThatThrownBy(() -> applyMigration(dataSource,
					"V8__add_saved_place_library_search_terms.sql"))
					.isInstanceOf(Exception.class);
			assertNoV8Objects(jdbc);
		}
	}

	private static void assertTamperFails(
			SavedPlaceLibraryV2CatalogReadiness readiness, String sql) {
		adminTransactions.executeWithoutResult(status -> {
			admin.sql(sql).update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();
	}

	private static long countOwnerMatches(UUID ownerId, String pattern) {
		return admin.sql("""
				select count(*)
				from pinpop.user_place_cards card
				join pinpop.provider_places place on place.id = card.provider_place_fk
				join pinpop.provider_place_snapshots provider_snapshot
				  on provider_snapshot.provider_place_fk = place.id
				 and provider_snapshot.id = place.current_snapshot_id
				where card.user_id = :owner_id
				  and card.storage_state = 'ACTIVE'
				  and (
				    pinpop.saved_place_library_normalize_v1(provider_snapshot.place_name)
				      collate "C" like :pattern collate "C"
				    or exists (
				      select 1
				      from pinpop.user_place_card_sources card_source
				      join pinpop.source_context_search_terms source_term
				        on source_term.source_context_snapshot_id =
				          card_source.source_context_snapshot_id
				       and (source_term.scope = 'SOURCE' or source_term.place_context_id =
				          card_source.source_place_context_id)
				      where card_source.card_id = card.id
				        and card_source.user_id = card.user_id
				        and source_term.normalized_term collate "C" like :pattern collate "C"
				    )
				    or exists (
				      select 1
				      from pinpop.place_enrichment_jobs enrichment_job
				      join pinpop.place_enrichment_snapshots enrichment_snapshot
				        on enrichment_snapshot.job_id = enrichment_job.id
				       and enrichment_snapshot.provider_place_fk =
				          enrichment_job.provider_place_fk
				       and enrichment_snapshot.enrichment_version =
				          enrichment_job.enrichment_version
				       and enrichment_snapshot.status in ('READY', 'PARTIAL')
				      join pinpop.place_enrichment_summary_search_terms enrichment_term
				        on enrichment_term.snapshot_id = enrichment_snapshot.id
				      where enrichment_job.provider_place_fk = card.provider_place_fk
				        and enrichment_job.enrichment_version = 1
				        and enrichment_job.status in ('READY', 'PARTIAL')
				        and enrichment_term.normalized_term collate "C"
				          like :pattern collate "C"
				    )
				  )
				""").param("owner_id", ownerId).param("pattern", pattern)
				.query(Long.class).single();
	}

	private static boolean awaitWaitingRelationLock(JdbcClient observer, int pid)
			throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		do {
			if (observer.sql("""
					select exists (
					  select 1 from pg_locks
					  where pid = :pid and locktype = 'relation' and not granted
					    and relation in (
					      'pinpop.source_context_snapshots'::regclass,
					      'pinpop.source_place_contexts'::regclass,
					      'pinpop.place_enrichment_summary_items'::regclass))
					""").param("pid", pid).query(Boolean.class).single()) {
				return true;
			}
			Thread.sleep(20);
		}
		while (System.nanoTime() < deadline);
		return false;
	}

	private static void insertTerminalSummary(UUID snapshotId) {
		UUID placeId = UUID.fromString("19100000-0000-4000-8000-000000000200");
		UUID providerSnapshotId =
				UUID.fromString("19100000-0000-4000-8000-000000000201");
		UUID jobId = UUID.fromString("19100000-0000-4000-8000-000000000202");
		UUID summaryId = UUID.fromString("19100000-0000-4000-8000-000000000204");
		OffsetDateTime at = OffsetDateTime.parse("2026-09-07T02:00:00Z");
		admin.sql("""
				insert into pinpop.provider_places (
				  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at)
				values (:id, 'KAKAO', '19200', :snapshot, :at, :at)
				""").param("id", placeId).param("snapshot", providerSnapshotId)
				.param("at", at).update();
		admin.sql("""
				insert into pinpop.provider_place_snapshots (
				  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				  observation_digest, recorded_at, place_name,
				  longitude, latitude, place_url)
				values (:id, :place, :at, 1, decode(repeat('41',32),'hex'), :at,
				  'Atomic Fixture', 127.0, 37.0, 'https://place.map.kakao.com/19200')
				""").param("id", providerSnapshotId).param("place", placeId)
				.param("at", at).update();
		admin.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, enrichment_version, status, requested_at,
				  attempt_count, processing_fence, terminal_at, created_at, updated_at)
				values (:id, :place, 1, 'READY', :at, 1, 1, :terminal, :at, :terminal)
				""").param("id", jobId).param("place", placeId).param("at", at)
				.param("terminal", at.plusSeconds(2)).update();
		admin.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at, created_at)
				values (:id, :job, :place, 1, 'READY', 'AVAILABLE', 'NOT_FOUND',
				  :researched, :created)
				""").param("id", snapshotId).param("job", jobId).param("place", placeId)
				.param("researched", at.plusSeconds(1)).param("created", at.plusSeconds(2))
				.update();
		admin.sql("""
				insert into pinpop.place_enrichment_summary_items (
				  id, snapshot_id, item_ordinal, topic, template_key,
				  summary_text, keyword_values, created_at)
				values (:id, :snapshot, 0, 'SIGNATURE_FEATURE',
				  'place-summary.signature-features/v1', '원자성 fixture',
				  array['Atomic Search'], :created)
				""").param("id", summaryId).param("snapshot", snapshotId)
				.param("created", at.plusSeconds(2)).update();
	}

	private static void assertNoV8Objects(JdbcClient jdbc) {
		assertThat(jdbc.sql("""
				select count(*) from (values
				  (to_regclass('pinpop.source_context_search_terms')::text),
				  (to_regclass('pinpop.place_enrichment_summary_search_terms')::text),
				  (to_regprocedure('pinpop.saved_place_library_normalize_v1(text)')::text)
				) object_name(name) where name is not null
				""").query(Long.class).single()).isZero();
	}

	@Configuration(proxyBeanMethods = false)
	@Import(SavedPlaceLibraryV2DatabaseConfiguration.class)
	static class ImportedLibraryV2Configuration {
	}

	private static void createHistory(DataSource dataSource, int target) throws Exception {
		execute(dataSource, new ByteArrayResource("""
				create table public.flyway_schema_history (
				  version varchar(50), success boolean not null);
				insert into public.flyway_schema_history
				select generate_series(1, %d)::text, true;
				""".formatted(target).getBytes(StandardCharsets.UTF_8)));
	}

	private static void copyProvisioner(PostgreSQLContainer target) throws Exception {
		target.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
	}

	private static void provision(PostgreSQLContainer target) throws Exception {
		var result = target.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(result.getExitCode())
				.withFailMessage("runtime provisioner failed: %s", result.getStderr())
				.isZero();
	}

	private static String explain(java.sql.Statement statement, String sql)
			throws Exception {
		StringBuilder plan = new StringBuilder();
		try (var rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				plan.append(rows.getString(1)).append('\n');
			}
		}
		return plan.toString();
	}

	private static PostgreSQLContainer container() {
		return new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
	}

	private static DataSource dataSource(
			PostgreSQLContainer container, String username, String password) {
		return new DriverManagerDataSource(
				container.getJdbcUrl(), username, password);
	}

	private static DataSource adminDataSourceFor(PostgreSQLContainer target) {
		return dataSource(target, "postgres", target.getPassword());
	}

	private static void applyMigrations(DataSource dataSource, List<String> migrations)
			throws Exception {
		for (String migration : migrations) {
			applyMigration(dataSource, migration);
		}
	}

	private static void applyMigration(DataSource dataSource, String migration)
			throws Exception {
		String script = Files.readString(Path.of(
				"..", "infra", "postgresql", "sql", migration));
		try (Connection connection = dataSource.getConnection()) {
			connection.setAutoCommit(false);
			try {
				try (var statement = connection.createStatement()) {
					statement.execute(script);
				}
				connection.commit();
			}
			catch (Exception failure) {
				connection.rollback();
				throw failure;
			}
		}
	}

	private static void execute(DataSource dataSource,
			org.springframework.core.io.Resource resource) throws Exception {
		try (Connection connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, resource);
		}
	}

	private static FileSystemResource resource(String name) {
		return new FileSystemResource(Path.of("src", "test", "resources",
				"saved-place-library-query-v2", "database", name));
	}

}
