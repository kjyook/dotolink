package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.nio.file.Files;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountSnapshot;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRequest;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.SearchCriteria;
import com.pinpop.savedplacecard.bootstrap.query.libraryv2.TransactionTemplateSavedPlaceLibraryReadTransaction;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2CatalogReadiness;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy;
import com.pinpop.PinpopBackendApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class JdbcSavedPlaceLibraryQueryAdapterIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("19800000-0000-4000-8000-000000000191");
	private static final UUID OTHER_OWNER =
			UUID.fromString("19800000-0000-4000-8000-000000000192");
	private static final UUID SECOND_CARD =
			UUID.fromString("19820000-0000-4000-8000-000000000193");
	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();
	private static final List<String> MIGRATIONS = List.of(
			"V1__initialize_pinpop_schema.sql",
			"V2__create_auth_session_lifecycle.sql",
			"V3__create_saved_place_card_persistence.sql",
			"V4__add_saved_place_card_query_indexes.sql",
			"V5__add_source_context_snapshot_cache.sql",
			"V6__add_place_enrichment_pipeline.sql",
			"V7__add_user_place_visit_plan_and_records.sql",
			"V8__add_saved_place_library_search_terms.sql");

	private static PostgreSQLContainer postgres;
	private static JdbcClient jdbc;
	private static JdbcSavedPlaceLibraryQueryAdapter repository;
	private static TransactionTemplateSavedPlaceLibraryReadTransaction transactions;

	@BeforeAll
	static void prepareDatabase() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		for (String migration : MIGRATIONS.subList(0, 7)) {
			applyMigration(dataSource, migration);
		}
		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(Path.of(
					"src", "test", "resources", "saved-place-library-query-v2",
					"database", "populated-v7.sql")));
		}
		applyMigration(dataSource, MIGRATIONS.get(7));
		applyMigration(dataSource, "V22__add_native_apple_auth.sql");
		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new org.springframework.core.io.ByteArrayResource(
					"""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true), ('4', true),
					       ('5', true), ('6', true), ('7', true), ('8', true), ('22', true);
					""".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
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
		jdbc = JdbcClient.create(dataSource);
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:owner, 'ACTIVE', timestamptz '2026-09-01 03:00:00+00',
				  timestamptz '2026-09-01 03:00:00+00'),
				 (:other_owner, 'ACTIVE', timestamptz '2026-09-01 03:00:00+00',
				  timestamptz '2026-09-01 03:00:00+00')
				""")
				.param("owner", OWNER).param("other_owner", OTHER_OWNER).update();
		jdbc.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type,
				  preview_url, preview_observed_at, retention_class)
				values ('19810000-0000-4000-8000-000000000191', :owner, 'INSTAGRAM',
				  'https://www.instagram.com/p/PP191QUERY/', 'POST', null, null, null),
				 ('19810000-0000-4000-8000-000000000192', :other_owner, 'INSTAGRAM',
				  'https://www.instagram.com/p/PP191OTHER/', 'POST', null, null, null),
				 ('19810000-0000-4000-8000-000000000193', :owner, 'INSTAGRAM',
				  'https://www.instagram.com/p/Demo0b1d3/', 'POST', null, null, null)
				""").param("owner", OWNER).param("other_owner", OTHER_OWNER).update();
		TransactionTemplate seed = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		seed.executeWithoutResult(status -> {
			jdbc.sql("set constraints all deferred").update();
			jdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id,
					  created_at, updated_at)
					values ('19830000-0000-4000-8000-000000000193', 'KAKAO', '1983193',
					  '19830000-0000-4000-8000-000000000194',
					  timestamptz '2026-08-31 03:00:00+00',
					  timestamptz '2026-08-31 03:00:00+00');
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at,
					  handoff_snapshot_revision, observation_digest, recorded_at,
					  place_name, category_name, category_group_code,
					  category_group_name, longitude, latitude, place_url)
					values ('19830000-0000-4000-8000-000000000194',
					  '19830000-0000-4000-8000-000000000193',
					  timestamptz '2026-08-31 03:00:00+00', 1,
					  decode(repeat('31', 32), 'hex'),
					  timestamptz '2026-08-31 03:00:00+00',
					  'Pagination Cafe', '음식점 > 카페', 'CE7', '카페',
					  127.2, 37.2, 'https://place.map.kakao.com/1983193')
					""").update();
			jdbc.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state, representative_source_id,
					  saved_at, last_saved_at, updated_at, revision)
					values ('19820000-0000-4000-8000-000000000191', :owner,
					  '19100000-0000-4000-8000-000000000010', 'ACTIVE',
					  '19810000-0000-4000-8000-000000000191',
					  timestamptz '2026-09-01 03:00:00+00',
					  timestamptz '2026-09-01 03:00:00+00',
					  timestamptz '2026-09-01 03:00:00+00', 1),
					 ('19820000-0000-4000-8000-000000000192', :other_owner,
					  '19100000-0000-4000-8000-000000000010', 'ACTIVE',
					  '19810000-0000-4000-8000-000000000192',
					  timestamptz '2026-09-01 03:00:00+00',
					  timestamptz '2026-09-01 03:00:00+00',
					  timestamptz '2026-09-01 03:00:00+00', 1),
					 ('19820000-0000-4000-8000-000000000193', :owner,
					  '19830000-0000-4000-8000-000000000193', 'ACTIVE',
					  '19810000-0000-4000-8000-000000000193',
					  timestamptz '2026-08-31 03:00:00+00',
					  timestamptz '2026-08-31 03:00:00+00',
					  timestamptz '2026-08-31 03:00:00+00', 1)
					""").param("owner", OWNER).param("other_owner", OTHER_OWNER).update();
			jdbc.sql("""
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
					  linked_at, ai_annotation, source_context_snapshot_id,
					  source_place_context_id)
					values ('19820000-0000-4000-8000-000000000191',
					  '19810000-0000-4000-8000-000000000191', :owner,
					  '19100000-0000-4000-8000-000000000010',
					  '19100000-0000-4000-8000-000000000011',
					  timestamptz '2026-09-01 03:00:00+00', null,
					  '19100000-0000-4000-8000-000000000001', 'pc-1'),
					 ('19820000-0000-4000-8000-000000000192',
					  '19810000-0000-4000-8000-000000000192', :other_owner,
					  '19100000-0000-4000-8000-000000000010',
					  '19100000-0000-4000-8000-000000000011',
					  timestamptz '2026-09-01 03:00:00+00', null,
					  '19100000-0000-4000-8000-000000000001', 'pc-1'),
					 ('19820000-0000-4000-8000-000000000193',
					  '19810000-0000-4000-8000-000000000193', :owner,
					  '19830000-0000-4000-8000-000000000193',
					  '19830000-0000-4000-8000-000000000194',
					  timestamptz '2026-08-31 03:00:00+00', null,
					  '19100000-0000-4000-8000-000000000050', 'pc-1')
					""").param("owner", OWNER).param("other_owner", OTHER_OWNER).update();
		});

		repository = new JdbcSavedPlaceLibraryQueryAdapter(jdbc);
		TransactionTemplate reads = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		reads.setReadOnly(true);
		reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		reads.setTimeout(2);
		transactions = new TransactionTemplateSavedPlaceLibraryReadTransaction(reads);
	}

	@AfterAll
	static void stopDatabase() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@Test
	void additiveKakaoV5AndTerminalV6QueriesPreserveOwnerScope() {
		for (String query : List.of("PP191", "ＡＢＣ", "Same", "Menu")) {
			Snapshot result = read(query);
			assertThat(result.count().counts().total()).as(query).isOne();
			assertThat(result.items()).as(query).hasSize(1);
			assertThat(result.items().getFirst().ownerId()).isEqualTo(OWNER);
		}
		assertThat(read("missing").items()).isEmpty();
		Snapshot other = read(OTHER_OWNER, "Menu");
		assertThat(other.count().counts().total()).isOne();
		assertThat(other.items()).singleElement()
				.extracting(ItemRecord::ownerId).isEqualTo(OTHER_OWNER);
	}

	@Test
	void projectsV6FirstWithBoundedV5FillAndStableExecutionCounts() {
		Snapshot result = read(null);
		assertThat(result.count().counts()).isEqualTo(
				new com.pinpop.savedplacecard.application.port.out.query.libraryv2
						.SavedPlaceLibraryQueryRepository.Counts(2, 2, 0, 0));
		ItemRecord item = result.items().getFirst();
		assertThat(item.v5Contexts().getFirst().keywords())
				.extracting(keyword -> keyword.value()).containsExactly(" ", "Same");
		assertThat(item.enrichment().snapshots().getFirst().keywords())
				.extracting(keyword -> keyword.value()).containsExactly(" ", "Menu", "Menu");
		assertThat(com.pinpop.savedplacecard.domain.query.libraryv2
				.SavedPlaceLibraryKeywordPolicy.select(
						item.providerPlaceId(), item.enrichment(), item.v5Contexts()).values())
				.containsExactly("Menu", "Same");
	}

	@Test
	void appliesCategoryExecutionFrozenWeekAndStableKeysetPagination() {
		Snapshot all = read(OWNER, null, CategoryFilter.ALL, ExecutionFilter.ALL,
				null, null, 3);
		assertThat(all.count().counts().total()).isEqualTo(2);
		assertThat(all.items()).extracting(ItemRecord::cardId)
				.containsExactly(
						UUID.fromString("19820000-0000-4000-8000-000000000191"),
						SECOND_CARD);

		Snapshot cafe = read(OWNER, null, CategoryFilter.CAFE, ExecutionFilter.ALL,
				null, null, 3);
		assertThat(cafe.count().counts().total()).isOne();
		assertThat(cafe.items()).singleElement()
				.extracting(ItemRecord::cardId).isEqualTo(SECOND_CARD);
		Snapshot visited = read(OWNER, null, CategoryFilter.ALL, ExecutionFilter.VISITED,
				null, null, 3);
		assertThat(visited.count().counts().total()).isEqualTo(2);
		assertThat(visited.items()).isEmpty();

		ItemRecord first = all.items().getFirst();
		Snapshot continuation = read(OWNER, null, CategoryFilter.ALL, ExecutionFilter.ALL,
				LocalDate.of(2026, 8, 31), first.position(), 2);
		assertThat(continuation.count().week().weekStart())
				.isEqualTo(LocalDate.of(2026, 8, 31));
		assertThat(continuation.items()).singleElement()
				.extracting(ItemRecord::cardId).isEqualTo(SECOND_CARD);
	}

	@Test
	void postgresAndJavaShareTheFrozenNormalizationCorpus() {
		for (String input : List.of(
				"ＡＢＣ　카페", "Straße", "e\u0301", "\u0009\u001c\u0085\u00a0"
						+ "\u1680\u2000\u200a\u2028\u2029\u202f\u205f\u3000\ufeff",
				"literal%_\\value")) {
			String sql = jdbc.sql("select pinpop.saved_place_library_normalize_v1(:input)")
					.param("input", input).query(String.class).single();
			assertThat(sql).as(input).isEqualTo(
					SavedPlaceLibrarySearchNormalizer.normalize(input));
		}
	}

	@Test
	void flagOnGraphReusesTheSingleAuthJdbcRuntimeAndServesFreshCursorPages()
			throws Exception {
		DataSource runtimeDataSource = new DriverManagerDataSource(
				"jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop",
				"pinpop_auth_runtime", RUNTIME_PASSWORD);
		assertThat(new SavedPlaceLibraryV2CatalogReadiness(
				JdbcClient.create(runtimeDataSource)).isReady()).isTrue();
		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(
				PinpopBackendApplication.class)
				.sources(LibraryHttpTestConfiguration.class)
				.web(WebApplicationType.SERVLET)
				.profiles("api", "test")
				.run(arguments(runtimeProperties()))) {
			assertThat(context.getBeanNamesForType(javax.sql.DataSource.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(
					org.springframework.transaction.PlatformTransactionManager.class)).hasSize(1);
			assertThat(context.containsBean("savedPlaceLibraryCursorKeyring")).isTrue();
			assertThat(context.containsBean("savedPlaceLibraryQueryRepository")).isTrue();
			assertThat(context.containsBean("savedPlaceLibraryCardsUseCase")).isTrue();
			assertThat(context.containsBean("savedPlaceLibrarySecurityFilterChain")).isTrue();
			assertThat(context.containsBean("dbHealthContributor")).isFalse();
            com.pinpop.savedplacecard.integration.NeutralLegacyProjectionAssertions.assertBeforeOriginMigration(
                    context, OWNER, OTHER_OWNER, SECOND_CARD);

			int port = ((WebServerApplicationContext) context).getWebServer().getPort();
			HttpClient client = HttpClient.newBuilder()
					.followRedirects(HttpClient.Redirect.NEVER).build();
			HttpResponse<String> first = client.send(HttpRequest.newBuilder(URI.create(
					"http://127.0.0.1:" + port
							+ "/api/v2/saved-place-cards?limit=1"))
					.header("Authorization", "Bearer opaque").GET().build(),
					HttpResponse.BodyHandlers.ofString());
			assertThat(first.statusCode()).isEqualTo(200);
			assertThat(first.headers().firstValue("Content-Type"))
					.contains("application/json");
			assertThat(first.headers().firstValueAsLong("Content-Length"))
					.hasValue((long) first.body().getBytes(
							java.nio.charset.StandardCharsets.UTF_8).length);
			assertThat(first.body()).contains("\"total\":2")
					.doesNotContain("\"q\"");

			tools.jackson.databind.JsonNode firstJson =
					tools.jackson.databind.json.JsonMapper.builder().build()
							.readTree(first.body());
			String firstCard = firstJson.path("items").get(0).path("cardId").asText();
			String cursor = firstJson.path("page").path("nextCursor").asText();
			assertThat(cursor).startsWith("ppcq2.library.");

			HttpResponse<String> second = client.send(HttpRequest.newBuilder(URI.create(
					"http://127.0.0.1:" + port
							+ "/api/v2/saved-place-cards?cursor=" + cursor + "&limit=1"))
					.header("Authorization", "Bearer opaque").GET().build(),
					HttpResponse.BodyHandlers.ofString());
			assertThat(second.statusCode()).isEqualTo(200);
			tools.jackson.databind.JsonNode secondJson =
					tools.jackson.databind.json.JsonMapper.builder().build()
							.readTree(second.body());
			assertThat(secondJson.path("items").get(0).path("cardId").asText())
					.isNotEqualTo(firstCard);
			assertThat(secondJson.path("page").path("nextCursor").isNull()).isTrue();
		}
	}

	private static Snapshot read(String query) {
		return read(OWNER, query);
	}

	private static Snapshot read(UUID owner, String query) {
		return read(owner, query, CategoryFilter.ALL, ExecutionFilter.ALL,
				null, null, 21);
	}

	private static Snapshot read(
			UUID owner,
			String query,
			CategoryFilter category,
			ExecutionFilter execution,
			LocalDate continuationWeek,
			KeysetPosition after,
			int maximumRows) {
		return transactions.read(() -> {
			var search = query == null ? null : SavedPlaceLibrarySearchNormalizer.query(query);
			SearchCriteria criteria = new SearchCriteria(
					SavedPlaceLibrarySearchPolicy.specification(owner, search), category);
			CountSnapshot count = repository.count(
					new CountRequest(criteria, continuationWeek));
			List<ItemRecord> items = repository.list(new ItemRequest(
					criteria, execution, count.week(), after, maximumRows));
			return new Snapshot(count, items);
		});
	}

	private static void applyMigration(DataSource dataSource, String migration)
			throws Exception {
		String script = Files.readString(
				Path.of("..", "infra", "postgresql", "sql", migration));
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

	private static Map<String, String> runtimeProperties() {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("server.port", "0");
		values.put("pinpop.auth.enabled", "true");
		values.put("pinpop.auth.serving-enabled", "true");
		values.put("pinpop.auth.db.jdbc-url", "jdbc:postgresql://127.0.0.1:"
				+ postgres.getMappedPort(5432) + "/pinpop");
		values.put("pinpop.auth.db.username", "pinpop_auth_runtime");
		values.put("pinpop.auth.db.password", RUNTIME_PASSWORD);
		values.put("pinpop.saved-place-card-library-v2.enabled", "true");
		values.put("pinpop.saved-place-card-query.cursor.keys", "library=" + key(7));
		values.put("pinpop.saved-place-card-query.cursor.active-kid", "library");
		values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080");
		values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1");
		values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
		values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
		values.put("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS", "credential=" + key(1));
		values.put("PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID", "credential");
		values.put("PINPOP_AUTH_BINDING_HMAC_KEYS", "binding=" + key(2));
		values.put("PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", "binding");
		values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", key(3));
		values.put("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS", "attempt=" + key(4));
		values.put("PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", "attempt");
		values.put("PINPOP_AUTH_PII_KEYS", "pii=" + key(5));
		values.put("PINPOP_AUTH_PII_ACTIVE_KID", "pii");
		values.put("PINPOP_AUTH_RETRY_ENVELOPE_KEYS", "retry=" + key(6));
		values.put("PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID", "retry");
		return values;
	}

	private static String[] arguments(Map<String, String> values) {
		return values.entrySet().stream()
				.map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
				.toArray(String[]::new);
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class LibraryHttpTestConfiguration {

		@Bean
		@Primary
		ResolveSessionUseCase savedPlaceLibraryTestSessionResolver() {
			return command -> new ResolveSessionUseCase.AccessSession(
					RequestPrincipal.user(OWNER,
							UUID.fromString("19840000-0000-4000-8000-000000000191")),
					command.source() == ResolveSessionUseCase.CredentialSource.COOKIE
							? ResolveSessionUseCase.Channel.WEB
							: ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, false);
		}
	}

	private record Snapshot(CountSnapshot count, List<ItemRecord> items) {
	}
}
