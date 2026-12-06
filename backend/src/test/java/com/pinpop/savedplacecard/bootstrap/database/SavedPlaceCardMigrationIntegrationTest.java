package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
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

class SavedPlaceCardMigrationIntegrationTest {

	private static final long MAX_SAFE_REVISION = 9_007_199_254_740_991L;

	private static final List<String> SAVED_PLACE_TABLES = List.of(
			"provider_place_snapshots",
			"provider_places",
			"saved_place_card_batch_requests",
			"saved_place_card_batch_results",
			"user_place_card_sources",
			"user_place_cards",
			"user_sources");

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
					"V4__add_saved_place_card_query_indexes.sql")) {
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
	}

	@BeforeEach
	void resetDatabase() {
		jdbc.sql("""
				truncate table
				  pinpop.saved_place_card_batch_results,
				  pinpop.saved_place_card_batch_requests,
				  pinpop.user_place_card_sources,
				  pinpop.user_place_cards,
				  pinpop.user_sources,
				  pinpop.provider_place_snapshots,
				  pinpop.provider_places,
				  pinpop.auth_users
				cascade
				""").update();
	}

	@Test
	void catalogContainsOnlyTheApprovedSavedPlaceRelationsAndObservationColumns() {
		assertThat(jdbc.sql("""
				select tablename from pg_catalog.pg_tables
				where schemaname = 'pinpop'
				  and tablename in (
				    'provider_place_snapshots', 'provider_places',
				    'saved_place_card_batch_requests', 'saved_place_card_batch_results',
				    'user_place_card_sources', 'user_place_cards', 'user_sources'
				  )
				order by tablename
				""").query(String.class).list()).containsExactlyElementsOf(SAVED_PLACE_TABLES);

		assertThat(columnSignatures("provider_places")).containsExactly(
				"id:uuid:required", "provider:text:required", "provider_place_id:text:required",
				"current_snapshot_id:uuid:required", "created_at:timestamp with time zone:required",
				"updated_at:timestamp with time zone:required");
		assertThat(columnSignatures("provider_place_snapshots")).containsExactly(
				"id:uuid:required", "provider_place_fk:uuid:required",
				"provider_observed_at:timestamp with time zone:required",
				"handoff_snapshot_revision:integer:required", "observation_digest:bytea:required",
				"recorded_at:timestamp with time zone:required", "place_name:text:required",
				"category_name:text:nullable", "category_group_code:text:nullable",
				"category_group_name:text:nullable", "phone:text:nullable",
				"address_name:text:nullable", "road_address_name:text:nullable",
				"longitude:numeric(18,15):required", "latitude:numeric(18,15):required",
				"place_url:text:required");
		assertThat(columnSignatures("user_sources")).containsExactly(
				"id:uuid:required", "user_id:uuid:required", "platform:text:required",
				"normalized_url:text:required", "resolved_content_type:text:required",
				"preview_url:text:nullable",
				"preview_observed_at:timestamp with time zone:nullable",
				"retention_class:text:nullable");
		assertThat(columnSignatures("user_place_cards")).containsExactly(
				"id:uuid:required", "user_id:uuid:required", "provider_place_fk:uuid:required",
				"storage_state:text:required", "representative_source_id:uuid:required",
				"saved_at:timestamp with time zone:required",
				"last_saved_at:timestamp with time zone:required",
				"updated_at:timestamp with time zone:required", "revision:bigint:required");
		assertThat(columnSignatures("user_place_card_sources")).containsExactly(
				"card_id:uuid:required", "source_id:uuid:required", "user_id:uuid:required",
				"provider_place_fk:uuid:required", "provider_snapshot_id:uuid:required",
				"linked_at:timestamp with time zone:required", "ai_annotation:jsonb:required");
		assertThat(columnSignatures("saved_place_card_batch_requests")).containsExactly(
				"id:uuid:required", "user_id:uuid:required",
				"idempotency_digest:bytea:required", "request_fingerprint:bytea:required",
				"created_at:timestamp with time zone:required",
				"completed_at:timestamp with time zone:nullable",
				"response_schema_version:text:required");
		assertThat(columnSignatures("saved_place_card_batch_results")).containsExactly(
				"request_id:uuid:required", "item_ordinal:integer:required",
				"user_id:uuid:required", "card_id:uuid:required", "outcome:text:required",
				"revision:bigint:required");

		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname in ('pinpop', 'public')
				  and relation_entry.relname in (
				    'places', 'events', 'place_event_links', 'entity_facts', 'card_summaries',
				    'information_cards', 'source_submissions', 'place_provider_observations'
				  )
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select count(*) from information_schema.columns
				where table_schema = 'pinpop'
				  and table_name in (
				    'provider_places', 'provider_place_snapshots', 'user_sources',
				    'user_place_cards', 'user_place_card_sources',
				    'saved_place_card_batch_requests', 'saved_place_card_batch_results'
				  )
				  and column_name in (
				    'fresh_until', 'preview_asset_key', 'preview_duration', 'saved_reason',
				    'user_override', 'availability', 'action_capability', 'status',
				    'region', 'region_code'
				  )
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_trigger trigger_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = trigger_entry.tgrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = any (:tables)
				  and not trigger_entry.tgisinternal
				""").param("tables", SAVED_PLACE_TABLES.toArray(String[]::new))
			.query(Long.class).single()).isZero();
	}

	@Test
	void v4ContainsOnlyTheTwoApprovedAdditiveIndexes() throws Exception {
		String migration = Files.readString(Path.of(
				"..", "infra", "postgresql", "sql",
				"V4__add_saved_place_card_query_indexes.sql"));
		assertThat(migration).isEqualTo("""
				CREATE INDEX user_place_cards_owner_active_cursor_idx
					ON pinpop.user_place_cards (user_id, last_saved_at DESC, id DESC)
					WHERE storage_state = 'ACTIVE';

				CREATE INDEX user_place_card_sources_card_recent_idx
					ON pinpop.user_place_card_sources (card_id, linked_at DESC, source_id DESC);
				""");

		assertThat(jdbc.sql("""
				select index_class.relname || '|' || table_class.relname || '|' ||
				  string_agg(
				    attribute_entry.attname || ':' ||
				      case when (index_entry.indoption[key_entry.ordinality - 1] & 1) = 1
				        then 'DESC' else 'ASC' end,
				    ',' order by key_entry.ordinality) || '|' ||
				  coalesce(pg_get_expr(index_entry.indpred, index_entry.indrelid, true), '') ||
				  '|' || index_entry.indisvalid::int || '|' || index_entry.indisready::int
				from pg_catalog.pg_index index_entry
				join pg_catalog.pg_class index_class
				  on index_class.oid = index_entry.indexrelid
				join pg_catalog.pg_class table_class
				  on table_class.oid = index_entry.indrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = index_class.relnamespace
				cross join lateral unnest(index_entry.indkey)
				  with ordinality as key_entry(attnum, ordinality)
				join pg_catalog.pg_attribute attribute_entry
				  on attribute_entry.attrelid = table_class.oid
				  and attribute_entry.attnum = key_entry.attnum
				where namespace_entry.nspname = 'pinpop'
				  and index_class.relname in (
				    'user_place_cards_owner_active_cursor_idx',
				    'user_place_card_sources_card_recent_idx'
				  )
				group by index_class.relname, table_class.relname, index_entry.indpred,
				  index_entry.indrelid, index_entry.indisvalid, index_entry.indisready
				order by index_class.relname
				""").query(String.class).list()).containsExactly(
				"user_place_card_sources_card_recent_idx|user_place_card_sources|"
						+ "card_id:ASC,linked_at:DESC,source_id:DESC||1|1",
				"user_place_cards_owner_active_cursor_idx|user_place_cards|"
						+ "user_id:ASC,last_saved_at:DESC,id:DESC|"
						+ "storage_state = 'ACTIVE'::text|1|1");

		assertThat(jdbc.sql("""
				select count(*)
				from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relkind = 'i'
				  and (
				    relation_entry.relname like '%region%'
				    or relation_entry.relname like '%category%'
				  )
				""").query(Long.class).single()).isZero();
	}

	@Test
	void v4IndexesAreEligibleForTheUnfilteredApprovedReadOrders() throws Exception {
		try (var connection = postgres.createConnection("")) {
			connection.setAutoCommit(false);
			try (var statement = connection.createStatement()) {
				statement.execute("set local enable_seqscan = off");
				assertThat(explain(statement, """
						explain (costs off)
						select id from pinpop.user_place_cards
						where user_id = '00000000-0000-0000-0000-000000000149'::uuid
						  and storage_state = 'ACTIVE'
						order by last_saved_at desc, id desc
						limit 20
						"""))
					.contains("user_place_cards_owner_active_cursor_idx");
				assertThat(explain(statement, """
						explain (costs off)
						select source_id from pinpop.user_place_card_sources
						where card_id = '00000000-0000-0000-0000-000000000149'::uuid
						order by linked_at desc, source_id desc
						limit 21
						"""))
					.contains("user_place_card_sources_card_recent_idx");
			}
			finally {
				connection.rollback();
			}
		}
	}

	@Test
	void providerAndPreviewEpochSecondsRoundTripWithoutScaling() {
		UUID userId = insertUser();
		Place place = insertPlace("987654321", 1_700_000_000L, digest(1));
		UUID sourceId = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type,
				  preview_url, preview_observed_at, retention_class
				) values (
				  :id, :userId, 'INSTAGRAM', 'https://www.instagram.com/p/ABC123/', 'POST',
				  'https://fixture.cdninstagram.com/preview.jpg',
				  to_timestamp(:observedAt), 'PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1'
				)
				""").param("id", sourceId)
			.param("userId", userId)
			.param("observedAt", 1_700_000_000L)
			.update();

		assertThat(jdbc.sql("""
				select extract(epoch from provider_observed_at)::bigint
				from pinpop.provider_place_snapshots where id = :id
				""").param("id", place.snapshotId()).query(Long.class).single())
			.isEqualTo(1_700_000_000L);
		assertThat(jdbc.sql("""
				select extract(epoch from preview_observed_at)::bigint
				from pinpop.user_sources where id = :id
				""").param("id", sourceId).query(Long.class).single())
			.isEqualTo(1_700_000_000L);
	}

	@Test
	void providerAndPreviewObservedTimesRejectPositiveInfinityWithoutRows() {
		Place place = insertPlace("987654322", 1_700_000_000L, digest(31));
		UUID infiniteSnapshotId = UUID.randomUUID();
		Throwable infiniteProviderObservation = catchThrowable(() -> jdbc.sql("""
				insert into pinpop.provider_place_snapshots (
				  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				  observation_digest, recorded_at, place_name, category_name,
				  category_group_code, category_group_name, phone, address_name,
				  road_address_name, longitude, latitude, place_url
				) values (
				  :id, :providerPlaceId, timestamptz 'infinity', 1,
				  :digest, statement_timestamp(), 'Infinite Cafe', 'Cafe', 'CE7', 'Cafe',
				  '+82-2-0000-0000', 'Seoul 1', '1 Test Road',
				  :longitude, :latitude, 'https://place.map.kakao.com/987654322'
				)
				""").param("id", infiniteSnapshotId)
			.param("providerPlaceId", place.placeId())
			.param("digest", digest(32))
			.param("longitude", new BigDecimal("126.978000000000000"))
			.param("latitude", new BigDecimal("37.566500000000000"))
			.update());
		assertThat(sqlState(infiniteProviderObservation)).isEqualTo("23514");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.provider_place_snapshots where id = :id
				""").param("id", infiniteSnapshotId).query(Long.class).single()).isZero();

		UUID userId = insertUser();
		UUID infinitePreviewSourceId = UUID.randomUUID();
		Throwable infinitePreviewObservation = catchThrowable(() -> jdbc.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type,
				  preview_url, preview_observed_at, retention_class
				) values (
				  :id, :userId, 'INSTAGRAM', 'https://www.instagram.com/p/infinite/', 'POST',
				  'https://fixture.cdninstagram.com/preview.jpg', timestamptz 'infinity',
				  'PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1'
				)
				""").param("id", infinitePreviewSourceId)
			.param("userId", userId)
			.update());
		assertThat(sqlState(infinitePreviewObservation)).isEqualTo("23514");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.user_sources where id = :id
				""").param("id", infinitePreviewSourceId).query(Long.class).single()).isZero();
	}

	@Test
	void previewMetadataIsStrictlyAllPresentOrAllAbsent() {
		UUID userId = insertUser();
		Throwable partialPreview = catchThrowable(() -> jdbc.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type,
				  preview_url, preview_observed_at, retention_class
				) values (
				  :id, :userId, 'INSTAGRAM', 'https://www.instagram.com/p/partial/',
				  'POST', 'https://fixture.cdninstagram.com/preview.jpg', null, null
				)
				""").param("id", UUID.randomUUID())
			.param("userId", userId)
			.update());
		assertThat(sqlState(partialPreview)).isEqualTo("23514");
	}

	@Test
	void exactObservationTupleReusesWhileLaterObservationRemainsDistinctAndUnpruned() {
		Place place = insertPlace("12345", 1_700_000_000L, digest(2));

		Throwable duplicate = catchThrowable(() -> insertSnapshot(
				place.placeId(), 1_700_000_000L, digest(2), "PinPop Cafe"));
		assertThat(sqlState(duplicate)).isEqualTo("23505");

		insertSnapshot(place.placeId(), 1_700_000_001L, digest(2), "PinPop Cafe");
		insertSnapshot(place.placeId(), 1_700_000_000L, digest(3), "PinPop Cafe");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.provider_place_snapshots
				where provider_place_fk = :placeId
				""").param("placeId", place.placeId()).query(Long.class).single()).isEqualTo(3);

		assertThat(jdbc.sql("""
				select decode(:low, 'hex') < decode(:high, 'hex')
				""")
			.param("low", "7f" + "00".repeat(31))
			.param("high", "80" + "00".repeat(31))
			.query(Boolean.class).single()).isTrue();
	}

	@Test
	void deferredPointersAndOwnerLinksCannotCrossTheirCompositeIdentity() {
		Place first = insertPlace("100", 1_700_000_000L, digest(4));
		Place second = insertPlace("200", 1_700_000_001L, digest(5));

		Throwable wrongCurrent = catchThrowable(() -> transactions.executeWithoutResult(status ->
			jdbc.sql("""
					update pinpop.provider_places set current_snapshot_id = :snapshotId
					where id = :placeId
					""").param("snapshotId", second.snapshotId())
				.param("placeId", first.placeId())
				.update()));
		assertThat(sqlState(wrongCurrent)).isEqualTo("23503");
		assertThat(jdbc.sql("""
				select current_snapshot_id from pinpop.provider_places where id = :id
				""").param("id", first.placeId()).query(UUID.class).single())
			.isEqualTo(first.snapshotId());

		UUID firstUser = insertUser();
		UUID secondUser = insertUser();
		Card firstCard = insertCard(firstUser, first, 1, annotation("First"));
		Card secondCard = insertCard(secondUser, first, 1, annotation("Second"));
		Throwable crossOwnerSource = catchThrowable(() -> jdbc.sql("""
				insert into pinpop.user_place_card_sources (
				  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
				  linked_at, ai_annotation
				) values (
				  :cardId, :sourceId, :userId, :placeId, :snapshotId,
				  statement_timestamp(), cast(:annotation as jsonb)
				)
				""").param("cardId", firstCard.cardId())
			.param("sourceId", secondCard.sourceId())
			.param("userId", firstUser)
			.param("placeId", first.placeId())
			.param("snapshotId", first.snapshotId())
			.param("annotation", annotation("Cross owner"))
			.update());
		assertThat(sqlState(crossOwnerSource)).isEqualTo("23503");

		UUID thirdUser = insertUser();
		UUID unlinkedSourceId = UUID.randomUUID();
		Throwable missingRepresentativeLink = catchThrowable(() ->
			transactions.executeWithoutResult(status -> {
				jdbc.sql("""
						insert into pinpop.user_sources (
						  id, user_id, platform, normalized_url, resolved_content_type,
						  preview_url, preview_observed_at, retention_class
						) values (
						  :id, :userId, 'INSTAGRAM', :url, 'POST', null, null, null
						)
						""").param("id", unlinkedSourceId)
					.param("userId", thirdUser)
					.param("url", "https://www.instagram.com/p/" + unlinkedSourceId + "/")
					.update();
				jdbc.sql("""
						insert into pinpop.user_place_cards (
						  id, user_id, provider_place_fk, storage_state,
						  representative_source_id, saved_at, last_saved_at, updated_at, revision
						) values (
						  :id, :userId, :placeId, 'ACTIVE', :sourceId,
						  statement_timestamp(), statement_timestamp(), statement_timestamp(), 1
						)
						""").param("id", UUID.randomUUID())
					.param("userId", thirdUser)
					.param("placeId", first.placeId())
					.param("sourceId", unlinkedSourceId)
					.update();
			}));
		assertThat(sqlState(missingRepresentativeLink)).isEqualTo("23503");
	}

	@Test
	void annotationIsExactTwoKeyJsonWithUtf8BoundaryAndRejectsNullCharacter() {
		UUID userId = insertUser();
		Place place = insertPlace("300", 1_700_000_000L, digest(6));
		String exact512Bytes = "가".repeat(170) + "ab";
		Card accepted = insertCard(userId, place, 1, annotation(exact512Bytes));
		assertThat(jdbc.sql("""
				select octet_length(ai_annotation ->> 'captionPlaceName')
				from pinpop.user_place_card_sources where card_id = :cardId
				""").param("cardId", accepted.cardId()).query(Integer.class).single())
			.isEqualTo(512);

		Throwable tooLarge = catchThrowable(() ->
			insertCard(insertUser(), place, 1, annotation(exact512Bytes + "c")));
		assertThat(sqlState(tooLarge)).isEqualTo("23514");
		Throwable unknownKey = catchThrowable(() -> insertCard(insertUser(), place, 1,
				"{\"schemaVersion\":\"saved-place-card-source-annotation.v1\","
						+ "\"captionPlaceName\":\"PinPop\",\"unknown\":true}"));
		assertThat(sqlState(unknownKey)).isEqualTo("23514");
		Throwable blank = catchThrowable(() -> insertCard(insertUser(), place, 1, annotation(" \t")));
		assertThat(sqlState(blank)).isEqualTo("23514");

		String nulJson = "{\"schemaVersion\":\"saved-place-card-source-annotation.v1\","
				+ "\"captionPlaceName\":\"\\u0000\"}";
		Throwable nul = catchThrowable(() -> insertCard(insertUser(), place, 1, nulJson));
		assertThat(sqlState(nul)).isIn("22P05", "22P02");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.user_place_card_sources
				where ai_annotation ->> 'captionPlaceName' = ''
				""").query(Long.class).single()).isZero();
	}

	@Test
	void resultOwnerRevisionAndCascadeBoundariesRemainConsistent() {
		UUID firstUser = insertUser();
		UUID secondUser = insertUser();
		Place place = insertPlace("400", 1_700_000_000L, digest(7));
		Card firstCard = insertCard(firstUser, place, 1, annotation("First"));
		Card secondCard = insertCard(secondUser, place, 1, annotation("Second"));
		UUID crossOwnerRequest = insertRequest(firstUser, 10);

		Throwable crossOwner = catchThrowable(() -> transactions.executeWithoutResult(status ->
			insertResult(crossOwnerRequest, 0, firstUser, secondCard.cardId(), "CREATED", 1)));
		assertThat(sqlState(crossOwner)).isEqualTo("23503");

		UUID cascadeRequest = insertRequest(firstUser, 11);
		insertResult(cascadeRequest, 0, firstUser, firstCard.cardId(), "CREATED", 1);
		jdbc.sql("delete from pinpop.saved_place_card_batch_requests where id = :id")
			.param("id", cascadeRequest).update();
		assertThat(resultCount(cascadeRequest)).isZero();
		assertThat(cardCount(firstCard.cardId())).isOne();

		UUID retainedRequest = insertRequest(firstUser, 12);
		insertResult(retainedRequest, 0, firstUser, firstCard.cardId(), "ALREADY_SAVED", 1);
		Throwable cardDelete = catchThrowable(() -> transactions.executeWithoutResult(status ->
			jdbc.sql("delete from pinpop.user_place_cards where id = :id")
				.param("id", firstCard.cardId()).update()));
		assertThat(sqlState(cardDelete)).isEqualTo("23503");

		Throwable cardUnderflow = catchThrowable(() -> jdbc.sql("""
				update pinpop.user_place_cards set revision = 0 where id = :id
				""").param("id", firstCard.cardId()).update());
		assertThat(sqlState(cardUnderflow)).isEqualTo("23514");
		jdbc.sql("update pinpop.user_place_cards set revision = :revision where id = :id")
			.param("revision", MAX_SAFE_REVISION)
			.param("id", firstCard.cardId())
			.update();
		Throwable cardOverflow = catchThrowable(() -> jdbc.sql("""
				update pinpop.user_place_cards set revision = :revision where id = :id
				""").param("revision", MAX_SAFE_REVISION + 1)
			.param("id", firstCard.cardId()).update());
		assertThat(sqlState(cardOverflow)).isEqualTo("23514");
		Throwable resultOverflow = catchThrowable(() ->
			insertResult(retainedRequest, 1, firstUser, firstCard.cardId(), "CREATED",
					MAX_SAFE_REVISION + 1));
		assertThat(sqlState(resultOverflow)).isEqualTo("23514");
		Throwable resultUnderflow = catchThrowable(() ->
			insertResult(retainedRequest, 2, firstUser, firstCard.cardId(), "CREATED", 0));
		assertThat(sqlState(resultUnderflow)).isEqualTo("23514");

		jdbc.sql("delete from pinpop.auth_users where id = :id").param("id", firstUser).update();
		assertThat(jdbc.sql("""
				select
				  (select count(*) from pinpop.user_sources where user_id = :userId)
				  + (select count(*) from pinpop.user_place_cards where user_id = :userId)
				  + (select count(*) from pinpop.saved_place_card_batch_requests
				       where user_id = :userId)
				  + (select count(*) from pinpop.saved_place_card_batch_results
				       where user_id = :userId)
				""").param("userId", firstUser).query(Long.class).single()).isZero();
		assertThat(cardCount(secondCard.cardId())).isOne();
		assertThat(jdbc.sql("select count(*) from pinpop.provider_places")
			.query(Long.class).single()).isOne();
		assertThat(jdbc.sql("select count(*) from pinpop.provider_place_snapshots")
			.query(Long.class).single()).isOne();
	}

	private static List<String> columnSignatures(String table) {
		return jdbc.sql("""
				select attribute_entry.attname || ':'
				  || pg_catalog.format_type(attribute_entry.atttypid, attribute_entry.atttypmod)
				  || ':' || case when attribute_entry.attnotnull then 'required' else 'nullable' end
				from pg_catalog.pg_attribute attribute_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = attribute_entry.attrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = :table
				  and attribute_entry.attnum > 0
				  and not attribute_entry.attisdropped
				order by attribute_entry.attnum
				""").param("table", table).query(String.class).list();
	}

	private static UUID insertUser() {
		UUID id = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', statement_timestamp(), statement_timestamp())
				""").param("id", id).update();
		return id;
	}

	private static Place insertPlace(String providerPlaceId, long observedAt, byte[] digest) {
		UUID placeId = UUID.randomUUID();
		UUID snapshotId = UUID.randomUUID();
		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (
					  :id, 'KAKAO', :providerPlaceId, :snapshotId,
					  statement_timestamp(), statement_timestamp()
					)
					""").param("id", placeId)
				.param("providerPlaceId", providerPlaceId)
				.param("snapshotId", snapshotId)
				.update();
			insertSnapshot(snapshotId, placeId, observedAt, digest, "PinPop Cafe");
		});
		return new Place(placeId, snapshotId);
	}

	private static UUID insertSnapshot(
			UUID providerPlaceId, long observedAt, byte[] digest, String placeName) {
		UUID snapshotId = UUID.randomUUID();
		insertSnapshot(snapshotId, providerPlaceId, observedAt, digest, placeName);
		return snapshotId;
	}

	private static void insertSnapshot(
			UUID snapshotId, UUID providerPlaceId, long observedAt, byte[] digest,
			String placeName) {
		jdbc.sql("""
				insert into pinpop.provider_place_snapshots (
				  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				  observation_digest, recorded_at, place_name, category_name,
				  category_group_code, category_group_name, phone, address_name,
				  road_address_name, longitude, latitude, place_url
				) values (
				  :id, :providerPlaceId, to_timestamp(:observedAt), 1,
				  :digest, statement_timestamp(), :placeName, 'Cafe', 'CE7', 'Cafe',
				  '+82-2-0000-0000', 'Seoul 1', '1 Test Road',
				  :longitude, :latitude, 'https://place.map.kakao.com/987654321'
				)
				""").param("id", snapshotId)
			.param("providerPlaceId", providerPlaceId)
			.param("observedAt", observedAt)
			.param("digest", digest)
			.param("placeName", placeName)
			.param("longitude", new BigDecimal("126.978000000000000"))
			.param("latitude", new BigDecimal("37.566500000000000"))
			.update();
	}

	private static Card insertCard(
			UUID userId, Place place, long revision, String annotationJson) {
		UUID sourceId = UUID.randomUUID();
		UUID cardId = UUID.randomUUID();
		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					insert into pinpop.user_sources (
					  id, user_id, platform, normalized_url, resolved_content_type,
					  preview_url, preview_observed_at, retention_class
					) values (
					  :id, :userId, 'INSTAGRAM', :url, 'REEL', null, null, null
					)
					""").param("id", sourceId)
				.param("userId", userId)
				.param("url", "https://www.instagram.com/reel/" + sourceId + "/")
				.update();
			jdbc.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state, representative_source_id,
					  saved_at, last_saved_at, updated_at, revision
					) values (
					  :id, :userId, :placeId, 'ACTIVE', :sourceId,
					  statement_timestamp(), statement_timestamp(), statement_timestamp(), :revision
					)
					""").param("id", cardId)
				.param("userId", userId)
				.param("placeId", place.placeId())
				.param("sourceId", sourceId)
				.param("revision", revision)
				.update();
			jdbc.sql("""
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
					  linked_at, ai_annotation
					) values (
					  :cardId, :sourceId, :userId, :placeId, :snapshotId,
					  statement_timestamp(), cast(:annotation as jsonb)
					)
					""").param("cardId", cardId)
				.param("sourceId", sourceId)
				.param("userId", userId)
				.param("placeId", place.placeId())
				.param("snapshotId", place.snapshotId())
				.param("annotation", annotationJson)
				.update();
		});
		return new Card(cardId, sourceId);
	}

	private static UUID insertRequest(UUID userId, int seed) {
		UUID requestId = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.saved_place_card_batch_requests (
				  id, user_id, idempotency_digest, request_fingerprint,
				  created_at, completed_at, response_schema_version
				) values (
				  :id, :userId, :idempotencyDigest, :requestFingerprint,
				  statement_timestamp(), statement_timestamp(), 'saved-place-card-batch.v1'
				)
				""").param("id", requestId)
			.param("userId", userId)
			.param("idempotencyDigest", digest(seed))
			.param("requestFingerprint", digest(seed + 1))
			.update();
		return requestId;
	}

	private static void insertResult(
			UUID requestId, int ordinal, UUID userId, UUID cardId, String outcome,
			long revision) {
		jdbc.sql("""
				insert into pinpop.saved_place_card_batch_results (
				  request_id, item_ordinal, user_id, card_id, outcome, revision
				) values (:requestId, :ordinal, :userId, :cardId, :outcome, :revision)
				""").param("requestId", requestId)
			.param("ordinal", ordinal)
			.param("userId", userId)
			.param("cardId", cardId)
			.param("outcome", outcome)
			.param("revision", revision)
			.update();
	}

	private static long resultCount(UUID requestId) {
		return jdbc.sql("""
				select count(*) from pinpop.saved_place_card_batch_results
				where request_id = :requestId
				""").param("requestId", requestId).query(Long.class).single();
	}

	private static long cardCount(UUID cardId) {
		return jdbc.sql("select count(*) from pinpop.user_place_cards where id = :cardId")
			.param("cardId", cardId).query(Long.class).single();
	}

	private static String explain(java.sql.Statement statement, String sql) throws SQLException {
		StringBuilder plan = new StringBuilder();
		try (var rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				plan.append(rows.getString(1)).append('\n');
			}
		}
		return plan.toString();
	}

	private static String annotation(String caption) {
		return "{\"schemaVersion\":\"saved-place-card-source-annotation.v1\","
				+ "\"captionPlaceName\":\"" + escapeJson(caption) + "\"}";
	}

	private static String escapeJson(String value) {
		StringBuilder escaped = new StringBuilder(value.length());
		for (int index = 0; index < value.length(); index++) {
			char character = value.charAt(index);
			switch (character) {
				case '"' -> escaped.append("\\\"");
				case '\\' -> escaped.append("\\\\");
				case '\b' -> escaped.append("\\b");
				case '\f' -> escaped.append("\\f");
				case '\n' -> escaped.append("\\n");
				case '\r' -> escaped.append("\\r");
				case '\t' -> escaped.append("\\t");
				default -> escaped.append(character);
			}
		}
		return escaped.toString();
	}

	private static byte[] digest(int seed) {
		byte[] value = new byte[32];
		Arrays.fill(value, (byte) seed);
		return value;
	}

	private static String sqlState(Throwable failure) {
		Throwable current = failure;
		while (current != null) {
			if (current instanceof SQLException sqlFailure) {
				return sqlFailure.getSQLState();
			}
			current = current.getCause();
		}
		return null;
	}

	private record Place(UUID placeId, UUID snapshotId) {
	}

	private record Card(UUID cardId, UUID sourceId) {
	}

}
