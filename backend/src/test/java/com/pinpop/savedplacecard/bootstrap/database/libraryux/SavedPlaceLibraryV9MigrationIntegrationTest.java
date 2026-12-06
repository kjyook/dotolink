package com.pinpop.savedplacecard.bootstrap.database.libraryux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.FailureReason;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.FavoriteState;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Outcome;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds.SelectionIds;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SavedPlaceLibraryV9MigrationIntegrationTest {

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
	private static JdbcClient jdbc;
	private static JdbcClient runtimeJdbc;
	private static TransactionTemplate transactions;
	private static TransactionTemplate runtimeTransactions;
	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : MIGRATIONS) {
				applyMigration(connection, migration);
			}
		}
		jdbc = JdbcClient.create(dataSource);
		jdbc.sql("""
				create table public.flyway_schema_history (
				  version varchar(50), success boolean not null
				)
				""").update();
		jdbc.sql("""
				insert into public.flyway_schema_history (version, success)
				values ('1', true), ('2', true), ('3', true), ('4', true), ('5', true),
				       ('6', true), ('7', true), ('8', true), ('9', true)
				""").update();
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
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
		DataSource runtimeDataSource = new DriverManagerDataSource(
				"jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432)
						+ "/pinpop",
				"pinpop_auth_runtime", RUNTIME_PASSWORD);
		runtimeJdbc = JdbcClient.create(runtimeDataSource);
		runtimeTransactions = new TransactionTemplate(
				new JdbcTransactionManager(runtimeDataSource));
	}

	private static void applyMigration(Connection connection, String migration) throws Exception {
		String script = Files.readString(
				Path.of("..", "infra", "postgresql", "sql", migration));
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

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) postgres.stop();
		transactions = null;
		runtimeTransactions = null;
		jdbc = null;
		runtimeJdbc = null;
		postgres = null;
	}

	@Test
	void approvedV14AndV15CardExtensionsRemainReadyButCatalogDriftDoesNot() throws Exception {
		try (var connection = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).getConnection()) {
			connection.setAutoCommit(false);
			try {
				var upgraded = JdbcClient.create(new SingleConnectionDataSource(connection, true));
				var readiness = new SavedPlaceLibraryV9CatalogReadiness(upgraded);
				assertThat(readiness.catalogFailure()).isNull();
				try (var paths = Files.list(Path.of("..", "infra", "postgresql", "sql"))) {
					for (var path : paths.filter(p -> p.getFileName().toString().matches("V1[0-5]__.*\\.sql"))
							.sorted().toList()) {
						try (var statement = connection.createStatement()) {
							statement.execute(Files.readString(path));
						}
						assertThat(readiness.catalogFailure()).as("after %s", path.getFileName()).isNull();
					}
				}
				upgraded.sql("set local role pinpop_auth_runtime").update();
				readiness.afterPropertiesSet();
				upgraded.sql("reset role").update();
				var approved = connection.setSavepoint();
				for (String drift : List.of(
						"add column unexpected_tail text",
						"alter column is_favorite set default true",
						"alter column user_confirmed_name set default 'unexpected'",
						"alter column selected_source_information_source_id set default gen_random_uuid()",
						"drop column user_confirmed_note")) {
					upgraded.sql("alter table pinpop.user_place_cards " + drift).update();
					assertThat(readiness.catalogFailure()).as(drift).isEqualTo("card-columns");
					connection.rollback(approved);
				}
				assertThat(readiness.catalogFailure()).isNull();
			}
			finally { connection.rollback(); }
		}
	}

	@Test
	void frozenCatalogIsReadyAndFailsClosedOnConstraintIndexOrTriggerDrift() {
		assertThat(new SavedPlaceLibraryV9CatalogReadiness(runtimeJdbc).catalogFailure()).isNull();
		SavedPlaceLibraryV9CatalogReadiness readiness =
				new SavedPlaceLibraryV9CatalogReadiness(jdbc);
		assertThat(readiness.catalogFailure()).isNull();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					alter table pinpop.saved_place_library_mutation_requests
					add constraint saved_place_library_mutation_requests_unapproved_probe
					check (expected_revision > 0)
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("drop index pinpop.saved_place_library_mutation_results_card_owner_idx")
					.update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("drop index pinpop.user_place_cards_owner_active_favorite_cursor_idx")
					.update();
			jdbc.sql("""
					create index user_place_cards_owner_active_favorite_cursor_idx
					on pinpop.user_place_cards (user_id, last_saved_at desc) include (id)
					where storage_state = 'ACTIVE' and is_favorite = true
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					create index saved_place_library_mutation_requests_unapproved_expr_idx
					on pinpop.saved_place_library_mutation_requests ((lower(action)))
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();

		transactions.executeWithoutResult(status -> {
			jdbc.sql("""
					create function pinpop.pp195_unapproved_trigger() returns trigger
					language plpgsql as 'begin return new; end'
					""").update();
			jdbc.sql("""
					create trigger pp195_unapproved_trigger before insert
					on pinpop.saved_place_library_mutation_results
					for each row execute function pinpop.pp195_unapproved_trigger()
					""").update();
			assertThat(readiness.isReady()).isFalse();
			status.setRollbackOnly();
		});
		assertThat(readiness.isReady()).isTrue();
	}

	@Test
	void provisionerGrantsTheExactV9ReceiptAndCardMutationRights() {
		assertThat(runtimeJdbc.sql("""
				select
				  has_table_privilege(current_user,
				    'pinpop.saved_place_library_mutation_requests', 'SELECT')
				  and has_table_privilege(current_user,
				    'pinpop.saved_place_library_mutation_requests', 'INSERT')
				  and has_table_privilege(current_user,
				    'pinpop.saved_place_library_mutation_results', 'SELECT')
				  and has_table_privilege(current_user,
				    'pinpop.saved_place_library_mutation_results', 'INSERT')
				  and not exists (
				    select 1 from information_schema.role_table_grants grant_entry
				    where grant_entry.grantee = current_user
				      and grant_entry.table_schema = 'pinpop'
				      and grant_entry.table_name in (
				        'saved_place_library_mutation_requests',
				        'saved_place_library_mutation_results')
				      and (grant_entry.privilege_type in (
				        'UPDATE', 'DELETE', 'TRUNCATE', 'REFERENCES', 'TRIGGER', 'MAINTAIN')
				        or grant_entry.is_grantable = 'YES'))
				  and not has_table_privilege(current_user,
				    'pinpop.user_place_cards', 'UPDATE')
				  and has_column_privilege(current_user,
				    'pinpop.user_place_cards', 'storage_state', 'UPDATE')
				  and has_column_privilege(current_user,
				    'pinpop.user_place_cards', 'is_favorite', 'UPDATE')
				  and has_column_privilege(current_user,
				    'pinpop.user_place_cards', 'removed_at', 'UPDATE')
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void freshSaveFailsClosedWhileMigrationHistoryRetainsAFailure() {
		UUID owner = UUID.fromString("19500000-0000-4000-8000-000000000091");
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:owner, 'ACTIVE', transaction_timestamp(), transaction_timestamp())
				""").param("owner", owner).update();
		jdbc.sql("insert into public.flyway_schema_history (version, success) values ('10', false)")
				.update();
		try {
			JdbcSavedPlaceCardPersistenceAdapter saves =
					new JdbcSavedPlaceCardPersistenceAdapter(runtimeJdbc);
			SavedPlaceCardBatch fresh = batch(
					owner, "https://www.instagram.com/p/PP195FAILEDHISTORY/",
					"91890f2e-b844-4e9f-a4d2-2f9a1a79c03b", 1_757_548_800L);
			assertThatThrownBy(() -> runtimeTransactions.execute(
					status -> saves.save(fresh, identifiers(fresh))))
					.isInstanceOf(SavedPlaceCardPersistenceFailure.class)
					.hasFieldOrPropertyWithValue(
							"kind", SavedPlaceCardPersistenceFailure.Kind.INVARIANT);
			assertThat(jdbc.sql("""
					select count(*) from pinpop.user_place_cards where user_id = :owner
					""").param("owner", owner).query(Long.class).single()).isZero();
		}
		finally {
			jdbc.sql("delete from public.flyway_schema_history where version = '10'").update();
			jdbc.sql("delete from pinpop.auth_users where id = :owner")
					.param("owner", owner).update();
		}
	}

	@Test
	void ownerScopedListFavoriteRemovalReplayAndPlanCancellationUseTheV9Catalog() {
		UUID owner = UUID.fromString("19500000-0000-4000-8000-000000000001");
		UUID source = UUID.fromString("19500000-0000-4000-8000-000000000002");
		UUID place = UUID.fromString("19500000-0000-4000-8000-000000000003");
		UUID snapshot = UUID.fromString("19500000-0000-4000-8000-000000000004");
		UUID card = UUID.fromString("19500000-0000-4000-8000-000000000005");
		UUID plan = UUID.fromString("19500000-0000-4000-8000-000000000006");
		seed(owner, source, place, snapshot, card, plan);
		JdbcSavedPlaceLibraryRepository repository = new JdbcSavedPlaceLibraryRepository(runtimeJdbc);
		String cardBeforeFavoriteReads = jdbc.sql("""
				select storage_state || '|' || is_favorite || '|' || revision
				from pinpop.user_place_cards where id = :id
				""").param("id", card).query(String.class).single();
		long receiptsBeforeFavoriteReads = jdbc.sql(
				"select count(*) from pinpop.saved_place_library_mutation_requests")
				.query(Long.class).single();
		String planBeforeFavoriteReads = jdbc.sql("""
				select status || '|' || revision from pinpop.user_place_visit_plans where id = :id
				""").param("id", plan).query(String.class).single();

		FavoriteState initialFavoriteState = runtimeTransactions.execute(
				status -> repository.favoriteState(owner, card));
		assertThat(initialFavoriteState).isEqualTo(new FavoriteState(card, false, 1));
		assertThatThrownBy(() -> runtimeTransactions.execute(status -> repository.favoriteState(
				UUID.fromString("19500000-0000-4000-8000-000000000099"), card)))
				.isInstanceOf(com.pinpop.savedplacecard.application.port.out.libraryux
						.SavedPlaceLibraryRepository.NotFound.class);
		assertThatThrownBy(() -> runtimeTransactions.execute(status -> repository.favoriteState(
				owner, UUID.fromString("19500000-0000-4000-8000-000000000098"))))
				.isInstanceOf(com.pinpop.savedplacecard.application.port.out.libraryux
						.SavedPlaceLibraryRepository.NotFound.class);
		assertThat(jdbc.sql("""
				select storage_state || '|' || is_favorite || '|' || revision
				from pinpop.user_place_cards where id = :id
				""").param("id", card).query(String.class).single())
				.isEqualTo(cardBeforeFavoriteReads);
		assertThat(jdbc.sql("select count(*) from pinpop.saved_place_library_mutation_requests")
				.query(Long.class).single()).isEqualTo(receiptsBeforeFavoriteReads);
		assertThat(jdbc.sql("""
				select status || '|' || revision from pinpop.user_place_visit_plans where id = :id
				""").param("id", plan).query(String.class).single())
				.isEqualTo(planBeforeFavoriteReads);

		var search = SavedPlaceLibrarySearchNormalizer.query("강남대로");
		Query addressQuery = new Query(owner, search.normalized(), search.escapedLikeLiteral(),
				Category.ALL, false, Execution.ALL, Sort.RECENT, 20, null);
		var count = runtimeTransactions.execute(status -> repository.count(addressQuery, null, null));
		var items = runtimeTransactions.execute(status -> repository.list(
				addressQuery, count.week(), null, null, 21));
		assertThat(count.activeTotal()).isOne();
		assertThat(count.counts().total()).isOne();
		assertThat(items).singleElement().satisfies(item -> {
			assertThat(item.cardId()).isEqualTo(card);
			assertThat(item.address().displayLabel()).isEqualTo("서울 강남구 강남대로 195");
			assertThat(item.libraryCategory()).isEqualTo(Category.FOOD);
			assertThat(item.favorite()).isFalse();
		});
		assertThat(runtimeTransactions.execute(status -> repository.keywords(owner, card)).keywords())
				.isEmpty();
		JdbcSavedPlaceCardPersistenceAdapter saves =
				new JdbcSavedPlaceCardPersistenceAdapter(runtimeJdbc);
		SavedPlaceCardBatch historicalSave = batch(
				owner, "https://www.instagram.com/p/PP195REPOSITORY/",
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", 1_757_462_400L);
		SavedPlaceCardPersistenceIds historicalIds = identifiers(historicalSave);
		assertThat(runtimeTransactions.execute(status -> saves.save(historicalSave, historicalIds))
				.items()).singleElement().extracting(SavedPlaceCardPersistenceResult.Item::outcome)
				.isEqualTo(Outcome.ALREADY_SAVED);

		UUID favoriteKey = UUID.fromString("19500000-0000-4000-8000-000000000101");
		MutationCommand favorite = new MutationCommand(owner, card, 1, favoriteKey, true);
		MutationResult favoriteResult = runtimeTransactions.execute(
				status -> repository.favorite(favorite));
		assertThat(favoriteResult)
				.isEqualTo(new MutationResult.Favorite(card, true, 2));
		FavoriteState persistedFavoriteState = runtimeTransactions.execute(
				status -> repository.favoriteState(owner, card));
		assertThat(persistedFavoriteState).isEqualTo(new FavoriteState(card, true, 2));
		MutationResult favoriteReplay = runtimeTransactions.execute(
				status -> repository.favorite(favorite));
		assertThat(favoriteReplay)
				.isEqualTo(new MutationResult.Favorite(card, true, 2));
		MutationResult favoriteConflict = runtimeTransactions.execute(status -> repository.favorite(
				new MutationCommand(owner, card, 1, favoriteKey, false)));
		assertThat(favoriteConflict)
				.isEqualTo(new MutationResult.Failure(FailureReason.IDEMPOTENCY_CONFLICT));

		Query favorites = new Query(owner, null, null, Category.ALL, true,
				Execution.ALL, Sort.NAME, 20, null);
		var favoriteCount = runtimeTransactions.execute(status -> repository.count(favorites, null, null));
		List<com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Item>
				favoriteItems = runtimeTransactions.execute(status -> repository.list(
						favorites, favoriteCount.week(), null, null, 21));
		assertThat(favoriteItems).hasSize(1);

		UUID removeKey = UUID.fromString("19500000-0000-4000-8000-000000000102");
		MutationCommand remove = new MutationCommand(owner, card, 2, removeKey, null);
		MutationResult removeResult = runtimeTransactions.execute(status -> repository.remove(remove));
		assertThat(removeResult)
				.isEqualTo(new MutationResult.Removed(card, 3));
		assertThatThrownBy(() -> runtimeTransactions.execute(
				status -> repository.favoriteState(owner, card)))
				.isInstanceOf(com.pinpop.savedplacecard.application.port.out.libraryux
						.SavedPlaceLibraryRepository.NotFound.class);
		MutationResult removeReplay = runtimeTransactions.execute(status -> repository.remove(remove));
		assertThat(removeReplay)
				.isEqualTo(new MutationResult.Removed(card, 3));
		MutationResult removedFavorite = runtimeTransactions.execute(
				status -> repository.favorite(new MutationCommand(
				owner, card, 3,
				UUID.fromString("19500000-0000-4000-8000-000000000103"), true)));
		assertThat(removedFavorite)
				.isEqualTo(new MutationResult.Failure(FailureReason.NOT_FOUND));
		assertThat(runtimeTransactions.execute(status -> saves.save(historicalSave, historicalIds))
				.items()).singleElement().extracting(SavedPlaceCardPersistenceResult.Item::outcome)
				.isEqualTo(Outcome.ALREADY_SAVED);
		assertThat(jdbc.sql("select storage_state from pinpop.user_place_cards where id = :id")
				.param("id", card).query(String.class).single()).isEqualTo("REMOVED");

		SavedPlaceCardBatch freshSave = batch(
				owner, "https://www.instagram.com/p/PP195RESTORE/",
				"11890f2e-b844-4e9f-a4d2-2f9a1a79c03b", 1_757_548_800L);
		SavedPlaceCardPersistenceResult restored = runtimeTransactions.execute(
				status -> saves.save(freshSave, identifiers(freshSave)));
		assertThat(restored.items()).singleElement().satisfies(item -> {
			assertThat(item.outcome()).isEqualTo(Outcome.CREATED);
			assertThat(item.cardId()).isEqualTo(card);
			assertThat(item.revision()).isEqualTo(4);
		});

		assertThat(jdbc.sql("""
				select storage_state || '|' || is_favorite || '|' || (removed_at is null)
				from pinpop.user_place_cards where id = :id
				""").param("id", card).query(String.class).single())
				.isEqualTo("ACTIVE|false|true");
		assertThat(jdbc.sql("select is_favorite from pinpop.user_place_cards where id = :id")
				.param("id", card).query(Boolean.class).single()).isFalse();
		assertThat(jdbc.sql("select status || '|' || revision from pinpop.user_place_visit_plans where id = :id")
				.param("id", plan).query(String.class).single()).isEqualTo("CANCELLED|2");
		assertThat(jdbc.sql("select count(*) from pinpop.saved_place_library_mutation_requests")
				.query(Long.class).single()).isEqualTo(2L);
		var after = runtimeTransactions.execute(status -> repository.count(
				new Query(owner, null, null, Category.ALL, false, Execution.ALL,
						Sort.RECENT, 20, null), null, null));
		assertThat(after.activeTotal()).isOne();
	}

	private static SavedPlaceCardBatch batch(
			UUID owner, String sourceUrl, String idempotencyKey, long observedAt) {
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				sourceUrl, "INSTAGRAM", "POST", null);
		SavedPlaceCardBatch.Selection incomplete = new SavedPlaceCardBatch.Selection(
				0, "KAKAO", "1950001", java.time.Instant.ofEpochSecond(observedAt), observedAt, 1,
				"PP195 식당", "음식점 > 한식", "FD6", "음식점", null,
				"서울 강남구 역삼동 195", "서울 강남구 강남대로 195",
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.000000000000000"),
				"https://place.map.kakao.com/1950001", "PP195 식당", new byte[32]);
		byte[] observation = CanonicalSavedPlaceDigests.observation(incomplete);
		SavedPlaceCardBatch.Selection selection = new SavedPlaceCardBatch.Selection(
				incomplete.ordinal(), incomplete.provider(), incomplete.providerPlaceId(),
				incomplete.providerObservedAt(), incomplete.providerObservedAtEpochSecond(),
				incomplete.handoffSnapshotRevision(), incomplete.placeName(),
				incomplete.categoryName(), incomplete.categoryGroupCode(),
				incomplete.categoryGroupName(), incomplete.phone(), incomplete.addressName(),
				incomplete.roadAddressName(), incomplete.longitude(), incomplete.latitude(),
				incomplete.placeUrl(), incomplete.captionPlaceName(), observation);
		List<SavedPlaceCardBatch.Selection> selections = List.of(selection);
		return new SavedPlaceCardBatch(owner, source, selections,
				CanonicalSavedPlaceDigests.idempotency(idempotencyKey),
				CanonicalSavedPlaceDigests.batchFingerprint(source, selections));
	}

	private static SavedPlaceCardPersistenceIds identifiers(SavedPlaceCardBatch batch) {
		return new SavedPlaceCardPersistenceIds(UUID.randomUUID(), UUID.randomUUID(),
				batch.selections().stream().map(selection -> new SelectionIds(
						selection.ordinal(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))
						.toList());
	}

	private static void seed(UUID owner, UUID source, UUID place, UUID snapshot,
			UUID card, UUID plan) {
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:owner, 'ACTIVE', timestamptz '2026-09-01 00:00:00+00',
				  timestamptz '2026-09-01 00:00:00+00')
				""").param("owner", owner).update();
		jdbc.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type,
				  preview_url, preview_observed_at, retention_class)
				values (:source, :owner, 'INSTAGRAM',
				  'https://www.instagram.com/p/PP195REPOSITORY/', 'POST', null, null, null)
				""").param("source", source).param("owner", owner).update();
		transactions.executeWithoutResult(status -> {
			jdbc.sql("set constraints all deferred").update();
			jdbc.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at)
					values (:place, 'KAKAO', '1950001', :snapshot,
					  timestamptz '2026-09-01 00:00:00+00',
					  timestamptz '2026-09-01 00:00:00+00')
					""").param("place", place).param("snapshot", snapshot).update();
			jdbc.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
					  observation_digest, recorded_at, place_name, category_name,
					  category_group_code, category_group_name, address_name,
					  road_address_name, longitude, latitude, place_url)
					values (:snapshot, :place, timestamptz '2026-09-01 00:00:00+00', 1,
					  decode(repeat('19', 32), 'hex'), timestamptz '2026-09-01 00:00:00+00',
					  'PP195 식당', '음식점 > 한식', 'FD6', '음식점',
					  '서울 강남구 역삼동 195', '서울 강남구 강남대로 195',
					  127.0, 37.0, 'https://place.map.kakao.com/1950001')
					""").param("snapshot", snapshot).param("place", place).update();
			jdbc.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state, representative_source_id,
					  saved_at, last_saved_at, updated_at, revision, is_favorite, removed_at)
					values (:card, :owner, :place, 'ACTIVE', :source,
					  timestamptz '2026-09-10 00:00:00+00',
					  timestamptz '2026-09-10 00:00:00+00',
					  timestamptz '2026-09-10 00:00:00+00', 1, false, null)
					""").param("card", card).param("owner", owner)
					.param("place", place).param("source", source).update();
			jdbc.sql("""
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
					  linked_at, ai_annotation, source_context_snapshot_id,
					  source_place_context_id)
					values (:card, :source, :owner, :place, :snapshot,
					  timestamptz '2026-09-10 00:00:00+00',
					  '{"schemaVersion":"saved-place-card-source-annotation.v1","captionPlaceName":"PP195 식당"}',
					  null, null)
					""").param("card", card).param("source", source).param("owner", owner)
					.param("place", place).param("snapshot", snapshot).update();
			jdbc.sql("""
					insert into pinpop.user_place_visit_plans (
					  id, user_id, card_id, status, planned_for_date, revision,
					  created_at, updated_at)
					values (:plan, :owner, :card, 'SCHEDULED', :date, 1,
					  timestamptz '2026-09-10 00:00:00+00',
					  timestamptz '2026-09-10 00:00:00+00')
					""").param("plan", plan).param("owner", owner).param("card", card)
					.param("date", LocalDate.of(2026, 9, 12)).update();
		});
	}
}
