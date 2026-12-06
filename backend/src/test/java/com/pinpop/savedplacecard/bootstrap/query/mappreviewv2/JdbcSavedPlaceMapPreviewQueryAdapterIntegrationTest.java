package com.pinpop.savedplacecard.bootstrap.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewController;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsQuery;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase;
import com.pinpop.savedplacecard.application.service.query.mappreviewv2.SavedPlaceMapPreviewQueryService;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewReadiness;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewSchemaRequirement;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.AesGcmSavedPlaceMapPreviewCursorAdapter;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.JdbcSavedPlaceMapPreviewQueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.SavedPlaceMapPreviewCursorKeyring;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

@TestMethodOrder(OrderAnnotation.class)
class JdbcSavedPlaceMapPreviewQueryAdapterIntegrationTest {

	private static final UUID ZERO =
			UUID.fromString("15600000-0000-4000-8000-000000000100");
	private static final UUID NINETY_NINE =
			UUID.fromString("15600000-0000-4000-8000-000000000199");
	private static final UUID ONE_HUNDRED =
			UUID.fromString("15600000-0000-4000-8000-000000000200");
	private static final UUID ONE_HUNDRED_ONE =
			UUID.fromString("15600000-0000-4000-8000-000000000201");
	private static final UUID TWO_HUNDRED_ONE =
			UUID.fromString("15600000-0000-4000-8000-000000000301");
	private static final UUID KEYWORD_OWNER =
			UUID.fromString("15600000-0000-4000-8000-000000000401");
	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();
	private static final List<String> MIGRATIONS = List.of(
			"V1__initialize_pinpop_schema.sql",
			"V2__create_auth_session_lifecycle.sql",
			"V3__create_saved_place_card_persistence.sql",
			"V4__add_saved_place_card_query_indexes.sql",
			"V5__add_source_context_snapshot_cache.sql",
			"V6__add_place_enrichment_pipeline.sql",
			"V7__add_user_place_visit_plan_and_records.sql",
			"V8__add_saved_place_library_search_terms.sql",
			"V9__add_saved_place_library_user_state.sql");

	private static PostgreSQLContainer postgres;
	private static DataSource migratorDataSource;
	private static JdbcClient migrator;
	private static JdbcClient bootstrap;
	private static DataSource runtimeDataSource;
	private static JdbcSavedPlaceMapPreviewQueryAdapter repository;

	@BeforeAll
	static void prepareDatabase() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("postgres")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		bootstrap = JdbcClient.create(new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
		String password = UUID.randomUUID().toString();
		bootstrap.sql("create role pinpop_migrator login nosuperuser createdb createrole noinherit password '"
				+ password + "'").update();
		bootstrap.sql("alter database pinpop owner to pinpop_migrator").update();
		migratorDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_migrator", password);
		for (String migration : MIGRATIONS.subList(0, 6)) {
			applyMigration(migratorDataSource, migration);
		}
		try (Connection connection = migratorDataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new org.springframework.core.io
					.FileSystemResource(Path.of("src", "test", "resources",
							"saved-place-library-query-v2", "database", "populated-v7.sql")));
			ScriptUtils.executeSqlScript(connection,
					new org.springframework.core.io.ByteArrayResource("""
							create table public.flyway_schema_history (
							  version varchar(50), success boolean not null
							);
							insert into public.flyway_schema_history (version, success)
							values ('1', true), ('2', true), ('3', true),
							       ('4', true), ('5', true), ('6', true);
							""".getBytes(StandardCharsets.UTF_8)));
		}
		migrator = JdbcClient.create(migratorDataSource);
		seedOwner(migratorDataSource, ZERO, 0, 1_560_000);
		seedOwner(migratorDataSource, NINETY_NINE, 99, 1_561_000);
		seedOwner(migratorDataSource, ONE_HUNDRED, 100, 1_562_000);
		seedOwner(migratorDataSource, ONE_HUNDRED_ONE, 101, 1_563_000);
		seedOwner(migratorDataSource, TWO_HUNDRED_ONE, 201, 1_564_000);
		seedKeywordOwner(migratorDataSource);

		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provisionRuntime();

		runtimeDataSource = new DriverManagerDataSource(
				"jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop",
				"pinpop_auth_runtime", RUNTIME_PASSWORD);
		repository = new JdbcSavedPlaceMapPreviewQueryAdapter(
				JdbcClient.create(runtimeDataSource));
	}

	private static void provisionRuntime() throws Exception {
		var provisioned = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(provisioned.getExitCode())
				.withFailMessage("runtime provisioner failed: %s", provisioned.getStderr())
				.isZero();
	}

	@AfterAll
	static void stopDatabase() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@Test
	@Order(1)
	void actualQueryAndCursorTraverse0_99_100_101And201Rows() {
		for (Case value : List.of(
				new Case(ZERO, List.of(0)),
				new Case(NINETY_NINE, List.of(99)),
				new Case(ONE_HUNDRED, List.of(100)),
				new Case(ONE_HUNDRED_ONE, List.of(100, 1)),
				new Case(TWO_HUNDRED_ONE, List.of(100, 100, 1)))) {
			SavedPlaceMapPreviewQueryService service = service();
			String cursor = null;
			List<Integer> sizes = new ArrayList<>();
			List<UUID> ids = new ArrayList<>();
			do {
				var listed = (ListSavedPlaceMapPreviewsResult.Listed) service.list(
						new ListSavedPlaceMapPreviewsQuery(value.owner(), cursor));
				sizes.add(listed.page().items().size());
				ids.addAll(listed.page().items().stream()
						.map(item -> item.cardId()).toList());
				cursor = listed.page().page().nextCursor();
			}
			while (cursor != null);

			assertThat(sizes).as(value.owner().toString())
					.containsExactlyElementsOf(value.pages());
			assertThat(ids).doesNotHaveDuplicates()
					.hasSize(value.pages().stream().mapToInt(Integer::intValue).sum());
		}
	}

	@Test
	@Order(2)
	void actualAdapterPreservesOwnerCurrentSnapshotCoordinatesAndPp191Keywords() {
		var bulk = (ListSavedPlaceMapPreviewsResult.Listed) service().list(
				new ListSavedPlaceMapPreviewsQuery(NINETY_NINE, null));
		assertThat(bulk.page().items()).hasSize(99).allSatisfy(item -> {
			assertThat(item.displayName()).startsWith("Map Place ");
			assertThat(item.longitude()).isEqualTo("126.978000000000000");
			assertThat(item.latitude()).isEqualTo("37.566500000000000");
			assertThat(item.libraryCategory().name()).isEqualTo("CAFE");
			assertThat(item.displayCategoryLabel()).isEqualTo("카페");
		});

		var keyword = (ListSavedPlaceMapPreviewsResult.Listed) service().list(
				new ListSavedPlaceMapPreviewsQuery(KEYWORD_OWNER, null));
		assertThat(keyword.page().items()).singleElement().satisfies(item -> {
			assertThat(item.displayName()).isEqualTo("PP191 Fixture");
			assertThat(item.libraryCategory().name()).isEqualTo("OTHER");
			assertThat(item.displayCategoryLabel()).isEqualTo("기타");
			assertThat(item.displayKeywords()).containsExactly("Menu", "Same");
		});
	}

	@Test
	@Order(3)
	void v6RemainsReadyAndRejectsUpdatePrivilegeBeforeV9() {
		SavedPlaceMapPreviewReadiness readiness = readiness();
		assertThat(readiness.isReady()).isTrue();
		AtomicInteger queries = new AtomicInteger();
		assertHostile(readiness, queries,
				"grant update (storage_state) on pinpop.user_place_cards to pinpop_auth_runtime",
				"revoke update (storage_state) on pinpop.user_place_cards from pinpop_auth_runtime");
		assertThat(queries).hasValue(0);
	}

    @Test
    @Order(4)
    void v2ReadsRoadLotNullOriginalTextAndTraversesSameOwnerKeysOnLegacySchema() {
        try {
            migrator.sql("update pinpop.provider_place_snapshots set road_address_name = case when place_name = 'Map Place 1' then '  도로 Ａ길 12  ' else :blank end, address_name = case when place_name = 'Map Place 2' then '  지번 2  ' else null end where provider_place_fk in (select provider_place_fk from pinpop.user_place_cards where user_id=:owner)")
                .param("blank", "\ufeff").param("owner", NINETY_NINE).update();
            var result = (ListSavedPlaceMapPreviewsResult.Listed) service().list(new ListSavedPlaceMapPreviewsQuery(NINETY_NINE, null, false, true));
            assertThat(result.page().schemaVersion()).isEqualTo("pinpop-saved-place-map-preview.v2");
            assertThat(result.page().items()).hasSize(99).allSatisfy(item -> {
                assertThat(item.displayAddress()).isEqualTo(switch (item.displayName()) {
                    case "Map Place 1" -> "  도로 Ａ길 12  ";
                    case "Map Place 2" -> "  지번 2  ";
                    default -> null;
                });
            });
            var legacy = (ListSavedPlaceMapPreviewsResult.Listed) service().list(new ListSavedPlaceMapPreviewsQuery(NINETY_NINE, null));
            assertThat(legacy.page().items()).allSatisfy(item -> assertThat(item.displayAddress()).isNull());
            List<UUID> ids = new ArrayList<>(); String cursor = null;
            do {
                var page = ((ListSavedPlaceMapPreviewsResult.Listed) service().list(new ListSavedPlaceMapPreviewsQuery(TWO_HUNDRED_ONE, cursor, false, true))).page();
                assertThat(page.schemaVersion()).isEqualTo("pinpop-saved-place-map-preview.v2");
                ids.addAll(page.items().stream().map(item -> item.cardId()).toList());
                cursor = page.page().nextCursor();
                if (cursor != null) assertThat(service().list(new ListSavedPlaceMapPreviewsQuery(TWO_HUNDRED_ONE, cursor))).isInstanceOf(ListSavedPlaceMapPreviewsResult.InvalidCursor.class);
            } while (cursor != null);
            assertThat(ids).hasSize(201).doesNotHaveDuplicates();
            assertThat(((ListSavedPlaceMapPreviewsResult.Listed) service().list(new ListSavedPlaceMapPreviewsQuery(ZERO, null, false, true))).page().items()).isEmpty();
        } finally {
            migrator.sql("update pinpop.provider_place_snapshots set road_address_name=null,address_name=null where provider_place_fk in (select provider_place_fk from pinpop.user_place_cards where user_id=:owner)").param("owner", NINETY_NINE).update();
        }
    }

	@Test
	@Order(98)
	void successfulV9AcceptsOnlyItsApprovedUpdatePrivileges() throws Exception {
		for (String migration : MIGRATIONS.subList(6, 9)) {
			applyMigration(migratorDataSource, migration);
		}
		execute("insert into public.flyway_schema_history (version, success) "
				+ "values ('7', true), ('8', true), ('9', true)");
		provisionRuntime();
		SavedPlaceMapPreviewReadiness readiness = readiness();
		assertThat(readiness.isReady()).isTrue();
		var listed = (ListSavedPlaceMapPreviewsResult.Listed) service().list(
				new ListSavedPlaceMapPreviewsQuery(NINETY_NINE, null));
		assertThat(listed.page().items()).hasSize(99);
		AtomicInteger queries = new AtomicInteger();
		for (String column : List.of("storage_state", "is_favorite", "removed_at")) {
			assertHostile(readiness, queries,
					"revoke update (" + column + ") on pinpop.user_place_cards from pinpop_auth_runtime",
					"grant update (" + column + ") on pinpop.user_place_cards to pinpop_auth_runtime");
		}
		assertHostile(readiness, queries,
				"grant update (saved_at) on pinpop.user_place_cards to pinpop_auth_runtime",
				"revoke update (saved_at) on pinpop.user_place_cards from pinpop_auth_runtime");
		assertHostile(readiness, queries,
				"update public.flyway_schema_history set success = false where version = '9'",
				"update public.flyway_schema_history set success = true where version = '9'");
		assertThat(queries).hasValue(0);
	}

	@Test
	@Order(100)
	void creatorManagementMembershipDoesNotGiveRuntimeAnyParentRole() {
		var readiness = readiness();
		assertThat(readiness.isReady()).isTrue();
		for (String option : List.of("admin false", "inherit true", "set true")) {
			try {
				bootstrap.sql("grant pinpop_auth_runtime to pinpop_migrator with " + option).update();
				assertThat(readiness.isReady()).as(option).isFalse();
			}
			finally {
				bootstrap.sql("grant pinpop_auth_runtime to pinpop_migrator "
						+ "with admin true, inherit false, set false").update();
			}
		}
		bootstrap.sql("create role unrelated").update();
		for (String relation : List.of("unrelated to pinpop_auth_runtime", "pinpop_auth_runtime to unrelated")) {
			try {
				bootstrap.sql("grant " + relation + " with admin true, inherit false, set false").update();
				assertThat(readiness.isReady()).as(relation).isFalse();
			}
			finally {
				bootstrap.sql("revoke " + relation.replace(" to ", " from ")).update();
			}
		}
		bootstrap.sql("revoke pinpop_auth_runtime from pinpop_migrator").update();
		assertThat(readiness.isReady()).isTrue();
	}

	@Test
	@Order(99)
	void exactReadinessClosesBeforeBusinessQueryForRepresentativeHostileDrift() {
		SavedPlaceMapPreviewReadiness readiness = readiness();
		assertThat(readiness.isReady()).isTrue();
		AtomicInteger businessQueries = new AtomicInteger();

		assertHostile(readiness, businessQueries,
				"update public.flyway_schema_history set success = false where version = '6'",
				"update public.flyway_schema_history set success = true where version = '6'");
		assertHostile(readiness, businessQueries,
				"revoke select on pinpop.user_sources from pinpop_auth_runtime",
				"grant select on pinpop.user_sources to pinpop_auth_runtime");
		assertHostile(readiness, businessQueries,
				"revoke insert on pinpop.source_context_snapshots from pinpop_auth_runtime",
				"grant insert on pinpop.source_context_snapshots to pinpop_auth_runtime");
		assertHostile(readiness, businessQueries,
				"revoke update (status) on pinpop.place_enrichment_jobs "
						+ "from pinpop_auth_runtime",
				"grant update (status) on pinpop.place_enrichment_jobs "
						+ "to pinpop_auth_runtime");
		assertHostile(readiness, businessQueries,
				"alter table pinpop.place_enrichment_summary_items "
						+ "rename to place_enrichment_summary_items_missing",
				"alter table pinpop.place_enrichment_summary_items_missing "
						+ "rename to place_enrichment_summary_items");
		assertHostile(readiness, businessQueries,
				"drop index pinpop.user_place_cards_owner_active_cursor_idx; "
						+ "create index user_place_cards_owner_active_cursor_idx "
						+ "on pinpop.provider_places (id)",
				"drop index pinpop.user_place_cards_owner_active_cursor_idx; "
						+ "create index user_place_cards_owner_active_cursor_idx "
						+ "on pinpop.user_place_cards (user_id, last_saved_at desc, id desc) "
						+ "where storage_state = 'ACTIVE'");

		assertThat(businessQueries).hasValue(0);
		assertThat(readiness.isReady()).isTrue();
	}

	private static void assertHostile(
			SavedPlaceMapPreviewReadiness readiness,
			AtomicInteger businessQueries,
			String breakSql,
			String restoreSql) {
		try {
			execute(breakSql);
			assertThat(readiness.isReady()).as(breakSql).isFalse();
			ResponseEntity<byte[]> response = controller(readiness, businessQueries)
					.list(new MockHttpServletRequest(
							"GET", "/api/v2/saved-place-map-pins"), authentication());
			assertThat(response.getStatusCode().value()).as(breakSql).isEqualTo(503);
		}
		finally {
			execute(restoreSql);
		}
		assertThat(readiness.isReady()).as("restored: " + restoreSql).isTrue();
	}

	private static SavedPlaceMapPreviewController controller(
			SavedPlaceMapPreviewReadiness readiness,
			AtomicInteger businessQueries) {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		ListSavedPlaceMapPreviewsUseCase useCase = query -> {
			businessQueries.incrementAndGet();
			throw new AssertionError("readiness must close before business query");
		};
		beans.registerSingleton("mapUseCase", useCase);
		return new SavedPlaceMapPreviewController(
				beans.getBeanProvider(ListSavedPlaceMapPreviewsUseCase.class),
				authentication -> ZERO, readiness::isReady);
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated("principal", null, List.of());
	}

	private static SavedPlaceMapPreviewReadiness readiness() {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("postgresqlAuthHealthIndicator",
				(HealthIndicator) () -> Health.up().build());
		beans.registerSingleton("runtimeDataSource", runtimeDataSource);
		return new SavedPlaceMapPreviewReadiness(
				beans.getBeanProvider(HealthIndicator.class),
				beans.getBeanProvider(DataSource.class),
				new SavedPlaceMapPreviewSchemaRequirement());
	}

	private static SavedPlaceMapPreviewQueryService service() {
		byte[] key = new byte[32];
		Arrays.fill(key, (byte) 8);
		SavedPlaceMapPreviewCursorKeyring keyring = SavedPlaceMapPreviewCursorKeyring.parse(
				"map=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key), "map");
		return new SavedPlaceMapPreviewQueryService(repository,
				new AesGcmSavedPlaceMapPreviewCursorAdapter(
						keyring, Clock.fixed(
								Instant.parse("2026-09-11T00:00:00Z"), ZoneOffset.UTC)));
	}

	private static void seedOwner(
			DataSource dataSource, UUID owner, int count, int providerBase) {
		migrator.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:owner, 'ACTIVE', timestamptz '2026-09-01 00:00:00+00',
				  timestamptz '2026-09-01 00:00:00+00')
				""").param("owner", owner).update();
		if (count == 0) {
			return;
		}
		TransactionTemplate transaction =
				new TransactionTemplate(new JdbcTransactionManager(dataSource));
		transaction.executeWithoutResult(status -> {
			migrator.sql("set constraints all deferred").update();
			migrator.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id,
					  created_at, updated_at)
					select md5(cast(:owner as text) || ':place:' || generated.n)::uuid,
					  'KAKAO', cast((:provider_base + generated.n) as text),
					  md5(cast(:owner as text) || ':snapshot:' || generated.n)::uuid,
					  timestamptz '2026-09-01 00:00:00+00',
					  timestamptz '2026-09-01 00:00:00+00'
					from generate_series(1, :count) generated(n)
					""").param("owner", owner).param("provider_base", providerBase)
					.param("count", count).update();
			migrator.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at,
					  handoff_snapshot_revision, observation_digest, recorded_at,
					  place_name, category_name, category_group_code,
					  category_group_name, longitude, latitude, place_url)
					select md5(cast(:owner as text) || ':snapshot:' || generated.n)::uuid,
					  md5(cast(:owner as text) || ':place:' || generated.n)::uuid,
					  timestamptz '2026-09-01 00:00:00+00', 1,
					  decode(repeat('56', 32), 'hex'),
					  timestamptz '2026-09-01 00:00:00+00',
					  'Map Place ' || generated.n, '음식점 > 카페', 'CE7', '카페',
					  126.978000000000000, 37.566500000000000,
					  'https://place.map.kakao.com/' || (:provider_base + generated.n)
					from generate_series(1, :count) generated(n)
					""").param("owner", owner).param("provider_base", providerBase)
					.param("count", count).update();
			migrator.sql("""
					insert into pinpop.user_sources (
					  id, user_id, platform, normalized_url, resolved_content_type)
					select md5(cast(:owner as text) || ':source:' || generated.n)::uuid,
					  :owner, 'INSTAGRAM',
					  'https://www.instagram.com/p/'
					    || replace(cast(:owner as text), '-', '') || generated.n,
					  'POST'
					from generate_series(1, :count) generated(n)
					""").param("owner", owner).param("count", count).update();
			migrator.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state,
					  representative_source_id, saved_at, last_saved_at,
					  updated_at, revision)
					select md5(cast(:owner as text) || ':card:' || generated.n)::uuid,
					  :owner, md5(cast(:owner as text) || ':place:' || generated.n)::uuid,
					  'ACTIVE', md5(cast(:owner as text) || ':source:' || generated.n)::uuid,
					  timestamptz '2026-09-01 00:00:00+00',
					  timestamptz '2026-09-01 00:00:00+00'
					    + generated.n * interval '1 second',
					  timestamptz '2026-09-01 00:00:00+00'
					    + generated.n * interval '1 second', 1
					from generate_series(1, :count) generated(n)
					""").param("owner", owner).param("count", count).update();
			migrator.sql("""
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk,
					  provider_snapshot_id, linked_at, ai_annotation)
					select md5(cast(:owner as text) || ':card:' || generated.n)::uuid,
					  md5(cast(:owner as text) || ':source:' || generated.n)::uuid,
					  :owner, md5(cast(:owner as text) || ':place:' || generated.n)::uuid,
					  md5(cast(:owner as text) || ':snapshot:' || generated.n)::uuid,
					  timestamptz '2026-09-01 00:00:00+00'
					    + generated.n * interval '1 second',
					  jsonb_build_object(
					    'schemaVersion', 'saved-place-card-source-annotation.v1',
					    'captionPlaceName', 'Map Place ' || generated.n)
					from generate_series(1, :count) generated(n)
					""").param("owner", owner).param("count", count).update();
		});
	}

	private static void seedKeywordOwner(DataSource dataSource) {
		migrator.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:owner, 'ACTIVE', timestamptz '2026-09-01 00:00:00+00',
				  timestamptz '2026-09-01 00:00:00+00')
				""").param("owner", KEYWORD_OWNER).update();
		migrator.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type)
				values ('15610000-0000-4000-8000-000000000401', :owner, 'INSTAGRAM',
				  'https://www.instagram.com/p/PP156KEYWORDS/', 'POST')
				""").param("owner", KEYWORD_OWNER).update();
		TransactionTemplate transaction =
				new TransactionTemplate(new JdbcTransactionManager(dataSource));
		transaction.executeWithoutResult(status -> {
			migrator.sql("set constraints all deferred").update();
			migrator.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state,
					  representative_source_id, saved_at, last_saved_at,
					  updated_at, revision)
					values ('15620000-0000-4000-8000-000000000401', :owner,
					  '19100000-0000-4000-8000-000000000010', 'ACTIVE',
					  '15610000-0000-4000-8000-000000000401',
					  timestamptz '2026-09-01 00:00:00+00',
					  timestamptz '2026-09-01 00:00:00+00',
					  timestamptz '2026-09-01 00:00:00+00', 1);
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk,
					  provider_snapshot_id, linked_at, ai_annotation,
					  source_context_snapshot_id, source_place_context_id)
					values ('15620000-0000-4000-8000-000000000401',
					  '15610000-0000-4000-8000-000000000401', :owner,
					  '19100000-0000-4000-8000-000000000010',
					  '19100000-0000-4000-8000-000000000011',
					  timestamptz '2026-09-01 00:00:00+00', null,
					  '19100000-0000-4000-8000-000000000001', 'pc-1')
					""").param("owner", KEYWORD_OWNER).update();
		});
	}

	private static void execute(String sql) {
		try (Connection connection = migratorDataSource.getConnection();
				var statement = connection.createStatement()) {
			statement.execute(sql);
		}
		catch (Exception failure) {
			throw new IllegalStateException("hostile readiness fixture failed", failure);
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

	private record Case(UUID owner, List<Integer> pages) {
	}
}
