package com.pinpop.placeenrichment.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class PlaceEnrichmentMigrationIntegrationTest {

	private static final List<String> RELATIONS = List.of(
			"place_enrichment_attempts",
			"place_enrichment_citations",
			"place_enrichment_fact_sources",
			"place_enrichment_facts",
			"place_enrichment_jobs",
			"place_enrichment_outbox",
			"place_enrichment_research_requests",
			"place_enrichment_snapshots",
			"place_enrichment_summary_item_citations",
			"place_enrichment_summary_item_facts",
			"place_enrichment_summary_items");

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static TransactionTemplate transactions;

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
		}
		jdbc = JdbcClient.create(dataSource);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		transactions = null;
		jdbc = null;
		postgres = null;
	}

	@BeforeEach
	void clearFixtureRows() {
		jdbc.sql("truncate table pinpop.provider_places cascade").update();
	}

	@Test
	void createsTheExactEnrichmentAndResearchCheckpointRelations() {
		assertThat(jdbc.sql("""
				select tablename
				from pg_catalog.pg_tables
				where schemaname = 'pinpop' and tablename like 'place_enrichment_%'
				order by tablename
				""").query(String.class).list()).containsExactlyElementsOf(RELATIONS);
	}

	@Test
	void createsExactExplicitIndexesReadyAndValid() {
		assertThat(jdbc.sql("""
				select index_class.relname || ':' || table_class.relname || ':'
				  || index_entry.indisready::int || ':' || index_entry.indisvalid::int
				from pg_catalog.pg_index index_entry
				join pg_catalog.pg_class index_class
				  on index_class.oid = index_entry.indexrelid
				join pg_catalog.pg_class table_class
				  on table_class.oid = index_entry.indrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = index_class.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and index_class.relname in (
				    'place_enrichment_jobs_claim_index',
				    'place_enrichment_attempts_job_status_index',
				    'place_enrichment_outbox_claim_index')
				order by index_class.relname
				""").query(String.class).list()).containsExactly(
				"place_enrichment_attempts_job_status_index:place_enrichment_attempts:1:1",
				"place_enrichment_jobs_claim_index:place_enrichment_jobs:1:1",
				"place_enrichment_outbox_claim_index:place_enrichment_outbox:1:1");
	}

	@Test
	void createsExactOrderedColumnsTypesNullabilityAndDefaults() {
		Map<String, List<String>> expected = new LinkedHashMap<>();
		expected.put("place_enrichment_research_requests", List.of(
				"job_id:uuid:NO:", "state:text:NO:", "request_id:text:YES:", "policy_version:text:NO:",
				"identity_digest:bytea:NO:", "submitted_at:timestamptz:NO:", "deadline_at:timestamptz:NO:",
				"poll_count:int4:NO:0", "updated_at:timestamptz:NO:"));
		expected.put("place_enrichment_jobs", List.of(
				"id:uuid:NO:", "provider_place_fk:uuid:NO:",
				"enrichment_version:int2:NO:1", "status:text:NO:'PENDING'::text",
				"requested_at:timestamptz:NO:", "next_attempt_at:timestamptz:YES:",
				"attempt_count:int2:NO:0", "processing_fence:int8:NO:0",
				"processing_token:uuid:YES:", "processing_until:timestamptz:YES:",
				"terminal_reason:text:YES:", "terminal_at:timestamptz:YES:",
				"created_at:timestamptz:NO:", "updated_at:timestamptz:NO:"));
		expected.put("place_enrichment_attempts", List.of(
				"id:uuid:NO:", "job_id:uuid:NO:", "attempt_no:int2:NO:",
				"processing_fence:int8:NO:", "processing_token:uuid:NO:",
				"status:text:NO:", "started_at:timestamptz:NO:",
				"finished_at:timestamptz:YES:", "retry_not_before:timestamptz:YES:",
				"reason:text:YES:"));
		expected.put("place_enrichment_outbox", List.of(
				"id:uuid:NO:", "job_id:uuid:NO:",
				"event_type:text:NO:'PLACE_ENRICHMENT_REQUESTED_V1'::text",
				"status:text:NO:'PENDING'::text", "claim_token:uuid:YES:",
				"claim_until:timestamptz:YES:", "publish_attempt_count:int4:NO:0",
				"requested_at:timestamptz:NO:", "published_at:timestamptz:YES:",
				"created_at:timestamptz:NO:", "updated_at:timestamptz:NO:"));
		expected.put("place_enrichment_snapshots", List.of(
				"id:uuid:NO:", "job_id:uuid:NO:", "provider_place_fk:uuid:NO:",
				"enrichment_version:int2:NO:", "status:text:NO:",
				"general_facts_status:text:NO:", "business_hours_status:text:NO:",
				"schema_version:text:NO:'place-enrichment-snapshot.v1'::text",
				"summary_policy_version:text:NO:'place-enrichment-summary-policy.v1'::text",
				"provider_adapter_version:text:NO:'tavily-place-enrichment.v1'::text",
				"researched_at:timestamptz:NO:", "partial_reason:text:YES:",
				"created_at:timestamptz:NO:"));
		expected.put("place_enrichment_facts", List.of(
				"id:uuid:NO:", "snapshot_id:uuid:NO:", "fact_type:text:NO:",
				"fact_ordinal:int2:NO:", "fact_value:jsonb:NO:", "fact_digest:bytea:NO:",
				"created_at:timestamptz:NO:"));
		expected.put("place_enrichment_citations", List.of(
				"id:uuid:NO:", "snapshot_id:uuid:NO:", "citation_ordinal:int2:NO:",
				"source_kind:text:NO:", "retrieval_method:text:NO:",
				"source_url:text:NO:", "source_title:text:YES:",
				"published_at:timestamptz:YES:", "observed_at:timestamptz:NO:",
				"citation_digest:bytea:NO:", "created_at:timestamptz:NO:"));
		expected.put("place_enrichment_fact_sources", List.of(
				"snapshot_id:uuid:NO:", "fact_id:uuid:NO:", "citation_id:uuid:NO:",
				"citation_ordinal:int2:NO:"));
		expected.put("place_enrichment_summary_items", List.of(
				"id:uuid:NO:", "snapshot_id:uuid:NO:", "item_ordinal:int2:NO:",
				"topic:text:NO:", "template_key:text:NO:", "summary_text:text:NO:",
				"keyword_values:_text:NO:", "created_at:timestamptz:NO:"));
		expected.put("place_enrichment_summary_item_facts", List.of(
				"snapshot_id:uuid:NO:", "summary_item_id:uuid:NO:", "fact_id:uuid:NO:",
				"fact_ordinal:int2:NO:"));
		expected.put("place_enrichment_summary_item_citations", List.of(
				"snapshot_id:uuid:NO:", "summary_item_id:uuid:NO:", "citation_id:uuid:NO:",
				"citation_ordinal:int2:NO:"));

		for (Map.Entry<String, List<String>> relation : expected.entrySet()) {
			assertThat(columnSignatures(relation.getKey()))
					.as(relation.getKey())
					.containsExactlyElementsOf(relation.getValue());
		}
	}

	@Test
	void createsOnlyNamedConstraintsAndNoRuntimeDatabaseObjects() {
		assertThat(jdbc.sql("""
				select count(*)
				from pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname like 'place_enrichment_%'
				  and constraint_entry.contype <> 'n'
				""").query(Long.class).single()).isEqualTo(82);
		assertThat(jdbc.sql("""
				select count(*)
				from pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname like 'place_enrichment_%'
				  and constraint_entry.contype <> 'n'
				  and constraint_entry.conname !~ '^place_enrichment_[a-z0-9_]+$'
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname like 'place_enrichment_%'
				  and relation_entry.relkind = 'S'
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_trigger trigger_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = trigger_entry.tgrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname like 'place_enrichment_%'
				  and not trigger_entry.tgisinternal
				""").query(Long.class).single()).isZero();
	}

	@Test
	void exactCatalogReadinessFailsClosedOnConstraintOrColumnDrift() {
		PlaceEnrichmentCatalogReadiness readiness = new PlaceEnrichmentCatalogReadiness(jdbc);
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.place_enrichment_jobs
					drop constraint place_enrichment_jobs_version_check
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.place_enrichment_jobs
					add constraint place_enrichment_jobs_unapproved_probe_check
					check (attempt_count >= 0) not valid
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.place_enrichment_jobs
					alter column status drop default
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();
	}

	@Test
	void rowChecksRejectInvalidAttemptReasonFactTitleAndKeywordShapes() {
		insertBaseSnapshotRows();
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.place_enrichment_attempts (
				  id, job_id, attempt_no, processing_fence, processing_token,
				  status, started_at, finished_at, reason
				) values (
				  :id, :job_id, 1, 1, :token,
				  'FAILED_PERMANENT', :started_at, :finished_at, 'provider prose'
				)
				""")
				.param("id", uuid(20)).param("job_id", uuid(2)).param("token", uuid(21))
				.param("started_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z"))
				.param("finished_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:01Z"))
				.update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

		assertThatThrownBy(() -> insertFact(
				uuid(30), "REPRESENTATIVE_MENU", 8, "{\"name\":\"말차라떼\"}", 30))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		insertFact(uuid(31), "REPRESENTATIVE_MENU", 0, "{\"name\":\"말차라떼\"}", 31);
		assertThatThrownBy(() -> insertFact(
				uuid(32), "REPRESENTATIVE_MENU", 1, "{\"name\":\"카푸치노\"}", 31))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

		String bidiTitle = Character.toString(0x202E) + "대표 메뉴";
		assertThatThrownBy(() -> insertCitation(uuid(40), 0, bidiTitle, 40))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		insertCitation(uuid(41), 0, null, 41);

		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.place_enrichment_summary_items (
				  id, snapshot_id, item_ordinal, topic, template_key,
				  summary_text, keyword_values, created_at
				) values (
				  :id, :snapshot_id, 0, 'REPRESENTATIVE_MENU',
				  'place-summary.representative-menu/v1', :summary_text,
				  :keywords, :created_at
				)
				""")
				.param("id", uuid(50)).param("snapshot_id", uuid(3))
				.param("summary_text", "말차라떼가 대표 메뉴예요.")
				.param("keywords", new String[] {"말차" + Character.toString(0x200B) + "라떼"})
				.param("created_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:02Z"))
				.update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
	}

	@Test
	void businessHoursCheckRequiresClosedFieldsAndCanonicalTimeStrings() {
		insertBaseSnapshotRows();
		for (String jsonPath : List.of(
				"$.days[*].keyvalue() ? (@.key != \"day\" && @.key != \"status\" && @.key != \"openIntervals\" && @.key != \"breakIntervals\")",
				"$.days[*].status ? (@ != \"OPEN\" && @ != \"CLOSED\" && @ != \"OPEN_24_HOURS\" && @ != \"NOT_STATED\")",
				"strict $.days[*].openIntervals ? (@.type() != \"array\" || @.size() > 3)",
				"strict $.days[*].breakIntervals ? (@.type() != \"array\" || @.size() > 3)",
				"$.days[*] ? ((@.status == \"OPEN\" && @.openIntervals.size() < 1) || (@.status != \"OPEN\" && (@.openIntervals.size() != 0 || @.breakIntervals.size() != 0)))",
				"$.exceptions[*].keyvalue() ? (@.key != \"kind\" && @.key != \"label\" && @.key != \"status\" && @.key != \"openIntervals\" && @.key != \"breakIntervals\")",
				"$.exceptions[*].kind ? (@ != \"PUBLIC_HOLIDAY\" && @ != \"LUNAR_NEW_YEAR\" && @ != \"CHUSEOK\" && @ != \"NTH_WEEKDAY\")",
				"$.exceptions[*].label ? (@.type() != \"string\" || !(@ like_regex \"^.+$\" flag \"s\"))",
				"$.exceptions[*].status ? (@ != \"OPEN\" && @ != \"CLOSED\" && @ != \"OPEN_24_HOURS\")",
				"strict $.exceptions[*].openIntervals ? (@.type() != \"array\" || @.size() > 3)",
				"strict $.exceptions[*].breakIntervals ? (@.type() != \"array\" || @.size() > 3)",
				"$.exceptions[*] ? ((@.status == \"OPEN\" && @.openIntervals.size() < 1) || (@.status != \"OPEN\" && (@.openIntervals.size() != 0 || @.breakIntervals.size() != 0)))",
				"strict $.**.openIntervals[*].keyvalue() ? (@.key != \"start\" && @.key != \"end\" && @.key != \"endsNextDay\")",
				"strict $.**.breakIntervals[*].keyvalue() ? (@.key != \"start\" && @.key != \"end\" && @.key != \"endsNextDay\")",
				"strict $.**.openIntervals[*] ? (@.start.type() != \"string\" || @.end.type() != \"string\" || @.endsNextDay.type() != \"boolean\")",
				"strict $.**.breakIntervals[*] ? (@.start.type() != \"string\" || @.end.type() != \"string\" || @.endsNextDay.type() != \"boolean\")",
				"strict $.**.openIntervals[*] ? (!exists(@.start) || !exists(@.end) || !exists(@.endsNextDay))",
				"strict $.**.openIntervals[*] ? (!(@.start like_regex \"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$\") || !(@.end like_regex \"^(?:(?:[01][0-9]|2[0-3]):[0-5][0-9]|24:00)$\"))",
				"strict $.**.breakIntervals[*] ? (!(@.start like_regex \"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$\") || !(@.end like_regex \"^(?:(?:[01][0-9]|2[0-3]):[0-5][0-9]|24:00)$\"))")) {
			assertThat(jdbc.sql("select jsonb_path_exists(cast(:value as jsonb), cast(:path as jsonpath))")
					.param("value", validBusinessHours()).param("path", jsonPath)
					.query(Boolean.class).single()).as(jsonPath).isFalse();
		}
		insertFact(uuid(60), "BUSINESS_HOURS", 0, validBusinessHours(), 60);
		jdbc.sql("delete from pinpop.place_enrichment_facts where id = :id")
				.param("id", uuid(60)).update();
		String containedBreak = validBusinessHours().replaceFirst(
				"\"breakIntervals\":\\[\\]",
				"\"breakIntervals\":[{\"start\":\"12:00\","
						+ "\"end\":\"13:00\",\"endsNextDay\":false}]");
		insertFact(uuid(60), "BUSINESS_HOURS", 0, containedBreak, 60);
		jdbc.sql("delete from pinpop.place_enrichment_facts where id = :id")
				.param("id", uuid(60)).update();

		assertThatThrownBy(() -> insertFact(uuid(61), "BUSINESS_HOURS", 0,
				validBusinessHours().replace("\"label\":\"공휴일\",", ""), 61))
			.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insertFact(uuid(62), "BUSINESS_HOURS", 0,
				validBusinessHours().replace("\"09:00\"", "\"9:00\""), 62))
			.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insertFact(uuid(63), "BUSINESS_HOURS", 0,
				validBusinessHours().replace("\"endsNextDay\":false", "\"extra\":false"), 63))
			.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		for (String invalidIntervalHours : List.of(
				validBusinessHours().replace("\"end\":\"18:00\"", "\"end\":\"09:00\""),
				validBusinessHours().replace("\"endsNextDay\":false", "\"endsNextDay\":true"),
				validBusinessHours().replace(
						"{\"start\":\"09:00\",\"end\":\"18:00\",\"endsNextDay\":false}",
						"{\"start\":\"09:00\",\"end\":\"12:00\",\"endsNextDay\":false},"
								+ "{\"start\":\"11:00\",\"end\":\"18:00\",\"endsNextDay\":false}"))) {
			assertThatThrownBy(() -> insertFact(
					uuid(63), "BUSINESS_HOURS", 0, invalidIntervalHours, 63))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		}
		for (String invalidLabelHours : List.of(
				validBusinessHours().replace("\"label\":\"공휴일\"", "\"label\":\" 공휴일\""),
				validBusinessHours().replace("\"label\":\"공휴일\"", "\"label\":\"공휴\\n일\""),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공" + Character.toString(0x202E) + "휴일\""),
				validBusinessHours().replace("\"kind\":\"PUBLIC_HOLIDAY\"",
						"\"kind\":\"LUNAR_NEW_YEAR\""),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공휴일 2025-02-31\""),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공휴일 2023-02-29\""),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공휴일 2026-09-03~2026-09-02\""),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공휴일 12월 31일~1월 1일\""),
				validBusinessHours().replace("}]}", "},{\"kind\":\"PUBLIC_HOLIDAY\"," +
						"\"label\":\"공휴일\",\"status\":\"CLOSED\"," +
						"\"openIntervals\":[],\"breakIntervals\":[]}]}"))) {
			assertThatThrownBy(() -> insertFact(
					uuid(64), "BUSINESS_HOURS", 0, invalidLabelHours, 64))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		}

		String canonicalNinthWeekday = validBusinessHours()
				.replace("\"kind\":\"PUBLIC_HOLIDAY\"", "\"kind\":\"NTH_WEEKDAY\"")
				.replace("\"label\":\"공휴일\"",
						"\"label\":\"매월 마지막 일요일 12월 1일~12월 31일\"");
		insertFact(uuid(65), "BUSINESS_HOURS", 0, canonicalNinthWeekday, 65);
		jdbc.sql("delete from pinpop.place_enrichment_facts where id = :id")
				.param("id", uuid(65)).update();

		String breakOutsideOpen = validBusinessHours().replaceFirst(
				"\"breakIntervals\":\\[\\]",
				"\"breakIntervals\":[{\"start\":\"18:00\","
						+ "\"end\":\"19:00\",\"endsNextDay\":false}]");
		assertThatThrownBy(() -> insertFact(
				uuid(66), "BUSINESS_HOURS", 0, breakOutsideOpen, 66))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
	}

	@Test
	void priceCitationAndKeywordChecksAcceptCanonicalRowsAndRejectHostileShapes() {
		insertBaseSnapshotRows();
		insertFact(uuid(70), "PRICE_RANGE", 0,
				"""
				{"currency":"KRW","minimumKrw":10000,"maximumKrw":15000,
				 "basis":"ITEM","subject":"말차라떼"}
				""", 70);
		jdbc.sql("delete from pinpop.place_enrichment_facts where id = :id")
				.param("id", uuid(70)).update();

		for (String invalidPrice : List.of(
				"{\"currency\":\"KRW\",\"minimumKrw\":20000,\"maximumKrw\":10000,\"basis\":\"ITEM\",\"subject\":null}",
				"{\"currency\":\"KRW\",\"minimumKrw\":null,\"maximumKrw\":null,\"basis\":\"PERSON\",\"subject\":null}",
				"{\"currency\":\"KRW\",\"minimumKrw\":100000001,\"maximumKrw\":null,\"basis\":\"UNKNOWN\",\"subject\":null}",
				"{\"currency\":\"KRW\",\"minimumKrw\":10000,\"maximumKrw\":null,\"basis\":\"VENUE\",\"subject\":null}")) {
			assertThatThrownBy(() -> insertFact(
					uuid(71), "PRICE_RANGE", 0, invalidPrice, 71))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		}

		insertCitation(uuid(72), 0, "https://public.pinpop.example/menu", "대표 메뉴", 72);
		jdbc.sql("delete from pinpop.place_enrichment_citations where id = :id")
				.param("id", uuid(72)).update();
		insertCitation(uuid(72), 0,
				"https://public.pinpop.example:65535/menu%20board?next=%2F", "대표 메뉴", 72);
		jdbc.sql("delete from pinpop.place_enrichment_citations where id = :id")
				.param("id", uuid(72)).update();
		insertCitation(uuid(72), 0, "https://8.8.8.8/menu", "대표 메뉴", 72);
		jdbc.sql("delete from pinpop.place_enrichment_citations where id = :id")
				.param("id", uuid(72)).update();
		insertCitation(uuid(72), 0,
				"https://[2606:4700:4700::1111]/menu", "대표 메뉴", 72);
		jdbc.sql("delete from pinpop.place_enrichment_citations where id = :id")
				.param("id", uuid(72)).update();
		insertCitation(uuid(72), 0,
				"https://public.pinpop.example/menu?next=/./page&literal=../value", "대표 메뉴", 72);
		jdbc.sql("delete from pinpop.place_enrichment_citations where id = :id")
				.param("id", uuid(72)).update();
		insertCitation(uuid(72), 0,
				"https://public.pinpop.example/%EB%A9%94%EB%89%B4", "대표 메뉴", 72);
		jdbc.sql("delete from pinpop.place_enrichment_citations where id = :id")
				.param("id", uuid(72)).update();
		for (String invalidUrl : List.of(
				"https://PUBLIC.pinpop.example/menu",
				"https://user@public.pinpop.example/menu",
				"https://public.pinpop.example/menu#price",
				"https://public.pinpop.example/menu?",
				"https://public.pinpop.example:443/menu",
				"https://localhost/menu",
				"https://127.0.0.1/menu",
				"https://[::1]/menu",
				"https://a..b/menu",
				"https://public.pinpop.example/menu%GG",
				"https://public.pinpop.example:99999/menu",
				"https://public.pinpop.example/%41",
				"https://public.pinpop.example/a/../b",
				"https://[1:2]/menu",
				"https://0x7f.0.0.1/menu",
				"https://public.pinpop.example/메뉴",
				"https://public.pinpop.example/{menu}")) {
			assertThatThrownBy(() -> insertCitation(
					uuid(73), 0, invalidUrl, "대표 메뉴", 73))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		}
		String overlongDnsLabel = "a".repeat(64) + ".pinpop.example";
		assertThatThrownBy(() -> insertCitation(
				uuid(73), 0, "https://" + overlongDnsLabel + "/menu", "대표 메뉴", 73))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insertCitation(
				uuid(74), 0, "https://public.pinpop.example/menu", "대표  메뉴", 74))
			.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

		insertSummaryItem(uuid(75), new String[] {"말차라떼"});
		jdbc.sql("delete from pinpop.place_enrichment_summary_items where id = :id")
				.param("id", uuid(75)).update();
		for (String[] invalidKeywords : List.of(
				new String[] {},
				new String[] {null},
				new String[] {""},
				new String[] {" 말차라떼"},
				new String[] {"말차\n라떼"},
				new String[] {"가".repeat(86)})) {
			assertThatThrownBy(() -> insertSummaryItem(uuid(76), invalidKeywords))
				.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
		}
	}

	@Test
	void compositeForeignKeysRejectCrossSnapshotProvenance() {
		insertBaseSnapshotRows();
		insertSecondSnapshotRows();
		insertFact(uuid(80), "REPRESENTATIVE_MENU", 0, "{\"name\":\"말차라떼\"}", 80);
		insertCitation(uuid(103), uuid(81), 0,
				"https://public.pinpop.example/menu", "대표 메뉴", 81);

		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.place_enrichment_fact_sources (
				  snapshot_id, fact_id, citation_id, citation_ordinal
				) values (:snapshot_id, :fact_id, :citation_id, 0)
				""")
				.param("snapshot_id", uuid(3)).param("fact_id", uuid(80))
				.param("citation_id", uuid(81)).update())
			.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
	}

	private List<String> columnSignatures(String table) {
		return jdbc.sql("""
				select column_name || ':' || udt_name || ':' || is_nullable || ':'
				  || coalesce(column_default, '')
				from information_schema.columns
				where table_schema = 'pinpop' and table_name = :table_name
				order by ordinal_position
				""").param("table_name", table).query(String.class).list();
	}

	private void insertBaseSnapshotRows() {
		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
				insert into pinpop.provider_places (
				  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
				) values (:id, 'KAKAO', '123', :snapshot_id, :now, :now)
				""").param("id", uuid(1)).param("snapshot_id", uuid(10))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z")).update();
			jdbc.sql("""
				insert into pinpop.provider_place_snapshots (
				  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				  observation_digest, recorded_at, place_name, longitude, latitude, place_url
				) values (
				  :id, :place_id, :now, 1, :digest, :now, 'PinPop Cafe',
				  126.978000000000000, 37.566500000000000,
				  'https://place.map.kakao.com/123')
				""").param("id", uuid(10)).param("place_id", uuid(1))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z"))
				.param("digest", digest(10)).update();
			jdbc.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, requested_at, created_at, updated_at
				) values (:id, :place_id, :now, :now, :now)
				""").param("id", uuid(2)).param("place_id", uuid(1))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z")).update();
			jdbc.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at, created_at
				) values (
				  :id, :job_id, :place_id, 1, 'READY',
				  'AVAILABLE', 'NOT_FOUND', :now, :created_at)
				""").param("id", uuid(3)).param("job_id", uuid(2)).param("place_id", uuid(1))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:01Z"))
				.param("created_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:02Z"))
					.update();
		});
	}

	private void insertSecondSnapshotRows() {
		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
				insert into pinpop.provider_places (
				  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
				) values (:id, 'KAKAO', '456', :snapshot_id, :now, :now)
				""").param("id", uuid(101)).param("snapshot_id", uuid(110))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z")).update();
			jdbc.sql("""
				insert into pinpop.provider_place_snapshots (
				  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				  observation_digest, recorded_at, place_name, longitude, latitude, place_url
				) values (
				  :id, :place_id, :now, 1, :digest, :now, 'PinPop Bakery',
				  126.978100000000000, 37.566600000000000,
				  'https://place.map.kakao.com/456')
				""").param("id", uuid(110)).param("place_id", uuid(101))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z"))
				.param("digest", digest(110)).update();
			jdbc.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, requested_at, created_at, updated_at
				) values (:id, :place_id, :now, :now, :now)
				""").param("id", uuid(102)).param("place_id", uuid(101))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:00Z")).update();
			jdbc.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at, created_at
				) values (
				  :id, :job_id, :place_id, 1, 'READY',
				  'AVAILABLE', 'NOT_FOUND', :now, :created_at)
				""").param("id", uuid(103)).param("job_id", uuid(102))
				.param("place_id", uuid(101))
				.param("now", java.time.OffsetDateTime.parse("2026-09-02T02:00:01Z"))
				.param("created_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:02Z"))
				.update();
		});
	}

	private void insertFact(UUID id, String type, int ordinal, String value, int marker) {
		jdbc.sql("""
				insert into pinpop.place_enrichment_facts (
				  id, snapshot_id, fact_type, fact_ordinal, fact_value, fact_digest, created_at
				) values (
				  :id, :snapshot_id, :fact_type, :fact_ordinal,
				  cast(:fact_value as jsonb), :fact_digest, :created_at)
				""").param("id", id).param("snapshot_id", uuid(3)).param("fact_type", type)
				.param("fact_ordinal", ordinal).param("fact_value", value)
				.param("fact_digest", digest(marker))
				.param("created_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:02Z"))
				.update();
	}

	private void insertCitation(UUID id, int ordinal, String title, int marker) {
		insertCitation(id, ordinal, "https://public.pinpop.example/menu", title, marker);
	}

	private void insertCitation(
			UUID id, int ordinal, String url, String title, int marker) {
		insertCitation(uuid(3), id, ordinal, url, title, marker);
	}

	private void insertCitation(
			UUID snapshotId, UUID id, int ordinal, String url, String title, int marker) {
		jdbc.sql("""
				insert into pinpop.place_enrichment_citations (
				  id, snapshot_id, citation_ordinal, source_kind, retrieval_method,
				  source_url, source_title, observed_at, citation_digest, created_at
				) values (
				  :id, :snapshot_id, :citation_ordinal, 'GENERAL_WEB_PAGE', 'TAVILY_SEARCH',
				  :source_url, :source_title, :observed_at,
				  :digest, :created_at)
				""").param("id", id).param("snapshot_id", snapshotId)
				.param("citation_ordinal", ordinal).param("source_title", title)
				.param("source_url", url)
				.param("observed_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:01Z"))
				.param("digest", digest(marker))
				.param("created_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:02Z"))
				.update();
	}

	private void insertSummaryItem(UUID id, String[] keywords) {
		jdbc.sql("""
				insert into pinpop.place_enrichment_summary_items (
				  id, snapshot_id, item_ordinal, topic, template_key,
				  summary_text, keyword_values, created_at
				) values (
				  :id, :snapshot_id, 0, 'REPRESENTATIVE_MENU',
				  'place-summary.representative-menu/v1', '말차라떼가 대표 메뉴예요.',
				  :keywords, :created_at
				)
				""")
				.param("id", id).param("snapshot_id", uuid(3))
				.param("keywords", keywords)
				.param("created_at", java.time.OffsetDateTime.parse("2026-09-02T02:00:02Z"))
				.update();
	}

	private static String validBusinessHours() {
		return """
				{"timeZone":"Asia/Seoul","days":[
				{"day":"MON","status":"OPEN","openIntervals":[{"start":"09:00","end":"18:00","endsNextDay":false}],"breakIntervals":[]},
				{"day":"TUE","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"WED","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"THU","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"FRI","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"SAT","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"SUN","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]}],
				"exceptions":[{"kind":"PUBLIC_HOLIDAY","label":"공휴일","status":"CLOSED","openIntervals":[],"breakIntervals":[]}]}
				""";
	}

	private static byte[] digest(int marker) {
		byte[] value = new byte[32];
		value[31] = (byte) marker;
		return value;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}
}
