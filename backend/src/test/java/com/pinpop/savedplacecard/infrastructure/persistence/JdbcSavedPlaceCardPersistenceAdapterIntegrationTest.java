package com.pinpop.savedplacecard.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Admission;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Outcome;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds.SelectionIds;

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

class JdbcSavedPlaceCardPersistenceAdapterIntegrationTest {

	private static final UUID OWNER_ONE =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final UUID OWNER_TWO =
			UUID.fromString("11890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static JdbcClient runtimeJdbc;

	private static JdbcSavedPlaceCardPersistenceAdapter persistence;

	private static TransactionTemplate transactions;

	private static TransactionTemplate adminTransactions;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		DataSource adminDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = adminDataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
		jdbc = JdbcClient.create(adminDataSource);
		String runtimePassword = "pp148-test-runtime-password";
		jdbc.sql("""
				create role pinpop_auth_runtime login
				password 'pp148-test-runtime-password'
				""").update();
		jdbc.sql("grant connect on database pinpop to pinpop_auth_runtime").update();
		jdbc.sql("grant usage on schema pinpop to pinpop_auth_runtime").update();
		jdbc.sql("grant select, update on pinpop.auth_users to pinpop_auth_runtime").update();
		jdbc.sql("""
				grant select, insert on
				  pinpop.provider_places,
				  pinpop.provider_place_snapshots,
				  pinpop.user_sources,
				  pinpop.user_place_cards,
				  pinpop.user_place_card_sources,
				  pinpop.saved_place_card_batch_requests,
				  pinpop.saved_place_card_batch_results
				to pinpop_auth_runtime
				""").update();
		jdbc.sql("""
				grant update (current_snapshot_id, updated_at)
				on pinpop.provider_places to pinpop_auth_runtime
				""").update();
		jdbc.sql("""
				grant update (last_saved_at, updated_at, revision)
				on pinpop.user_place_cards to pinpop_auth_runtime
				""").update();
		DataSource runtimeDataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", runtimePassword);
		runtimeJdbc = JdbcClient.create(runtimeDataSource);
		persistence = new JdbcSavedPlaceCardPersistenceAdapter(runtimeJdbc);
		transactions = new TransactionTemplate(new JdbcTransactionManager(runtimeDataSource));
		adminTransactions = new TransactionTemplate(new JdbcTransactionManager(adminDataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void resetState() {
		jdbc.sql("""
				truncate table
				  pinpop.source_place_contexts,
				  pinpop.source_context_snapshots,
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
		insertOwner(OWNER_ONE);
		insertOwner(OWNER_TWO);
	}

	@Test
	void createsThenReplaysWithoutChangingAnySharedOrPrivateRow() {
		assertThat(runtimeJdbc.sql("select current_user").query(String.class).single())
				.isEqualTo("pinpop_auth_runtime");
		assertThat(runtimeJdbc.sql("select has_table_privilege(current_user, 'pinpop.provider_places', 'UPDATE')")
				.query(Boolean.class).single()).isFalse();
		assertThat(runtimeJdbc.sql("select has_column_privilege(current_user, 'pinpop.provider_places', 'current_snapshot_id', 'UPDATE')")
				.query(Boolean.class).single()).isTrue();

		SavedPlaceCardBatch batch = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");

		SavedPlaceCardPersistenceResult first = save(batch);
		long[] before = rowCounts();
		SavedPlaceCardPersistenceResult replay = save(batch);

		assertThat(first.admission()).isEqualTo(Admission.FIRST_EXECUTION);
		assertThat(replay.admission()).isEqualTo(Admission.REPLAY);
		assertThat(first.items()).singleElement().satisfies(item -> {
			assertThat(item.outcome()).isEqualTo(Outcome.CREATED);
			assertThat(item.revision()).isEqualTo(1);
			assertThat(item.providerPlaceId()).isEqualTo(jdbc.sql("""
					select provider_place_fk from pinpop.user_place_cards where id = :id
					""").param("id", item.cardId()).query(UUID.class).single());
		});
		assertThat(durableItems(replay.items())).containsExactlyElementsOf(durableItems(first.items()));
        assertThat(first.items()).allMatch(item -> item.actualNewInsert() && item.dbOccurredAt() != null);
        assertThat(replay.items()).allMatch(item -> !item.actualNewInsert() && item.dbOccurredAt() == null);
		assertThat(rowCounts()).containsExactly(before);
		assertThat(jdbc.sql("""
				select extract(epoch from provider_observed_at)::bigint
				from pinpop.provider_place_snapshots
				""").query(Long.class).single()).isEqualTo(1_700_000_000L);
		assertThat(jdbc.sql("""
				select p.created_at = p.updated_at
				  and p.created_at = s.recorded_at
				  and p.created_at = c.saved_at
				  and c.saved_at = c.last_saved_at
				  and c.saved_at = c.updated_at
				  and c.saved_at = l.linked_at
				  and c.saved_at = q.created_at
				  and q.created_at = q.completed_at
				from pinpop.provider_places p
				join pinpop.provider_place_snapshots s on s.id = p.current_snapshot_id
				join pinpop.user_place_cards c on c.provider_place_fk = p.id
				join pinpop.user_place_card_sources l on l.card_id = c.id
				join pinpop.saved_place_card_batch_results r on r.card_id = c.id
				join pinpop.saved_place_card_batch_requests q on q.id = r.request_id
				""").query(Boolean.class).single()).isTrue();
		assertThat(jdbc.sql("""
				select count(*) from information_schema.columns
				where table_schema = 'pinpop' and table_name like '%saved_place%'
				  and column_name in ('proof', 'proof_digest', 'idempotency_key',
				    'candidate_id', 'place_context_id', 'response_json')
				""").query(Long.class).single()).isZero();
	}

	@Test
	void previewAndProviderObservedTimesRoundTripAsExactEpochSeconds() {
		SavedPlaceCardBatch withoutPreview = batch(
				OWNER_ONE, "https://www.instagram.com/p/PREVIEW1/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		SavedPlaceCardBatch.Preview preview = new SavedPlaceCardBatch.Preview(
				"https://fixture.cdninstagram.com/preview.jpg?token=opaque",
				Instant.ofEpochSecond(1_699_999_999L), 1_699_999_999L,
				"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				withoutPreview.source().normalizedUrl(), withoutPreview.source().platform(),
				withoutPreview.source().resolvedContentType(), preview);
		SavedPlaceCardBatch withPreview = new SavedPlaceCardBatch(
				withoutPreview.ownerId(), source, withoutPreview.selections(),
				withoutPreview.idempotencyDigest(),
				CanonicalSavedPlaceDigests.batchFingerprint(
						source, withoutPreview.selections()));

		save(withPreview);

		assertThat(jdbc.sql("""
				select preview_url = :preview_url
				  and extract(epoch from preview_observed_at)::bigint = :preview_epoch
				  and retention_class = :retention_class
				from pinpop.user_sources
				""")
				.param("preview_url", preview.url())
				.param("preview_epoch", preview.observedAtEpochSecond())
				.param("retention_class", preview.retentionClass())
				.query(Boolean.class).single()).isTrue();
		assertThat(jdbc.sql("""
				select extract(epoch from provider_observed_at)::bigint
				from pinpop.provider_place_snapshots
				""").query(Long.class).single())
				.isEqualTo(withoutPreview.selections().getFirst()
						.providerObservedAtEpochSecond());
	}

	@Test
	void sameKeyWithDifferentVerifiedInputConflictsAndMutatesNothing() {
		String key = "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";
		SavedPlaceCardBatch first = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				key, "Caption");
		SavedPlaceCardBatch conflicting = batch(
				OWNER_ONE, "https://www.instagram.com/p/DIFFERENT/", 1_700_000_001L,
				key, "Different");
		save(first);
		long[] before = rowCounts();

		assertThatThrownBy(() -> save(conflicting))
				.isInstanceOf(SavedPlaceCardPersistenceFailure.class)
				.hasFieldOrPropertyWithValue(
						"kind", SavedPlaceCardPersistenceFailure.Kind.IDEMPOTENCY_CONFLICT);
		assertThat(rowCounts()).containsExactly(before);
	}

	@Test
	void allAlreadySavedSkipsLaterProviderObservationAndLeavesSharedRowsUntouched() {
		SavedPlaceCardBatch first = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		SavedPlaceCardBatch later = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_001L,
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		save(first);

		SavedPlaceCardPersistenceResult result = save(later);

		assertThat(result.items()).singleElement().satisfies(item -> {
			assertThat(item.outcome()).isEqualTo(Outcome.ALREADY_SAVED);
			assertThat(item.revision()).isEqualTo(1);
		});
		assertThat(count("provider_place_snapshots")).isEqualTo(1);
		assertThat(jdbc.sql("""
				select extract(epoch from s.provider_observed_at)::bigint
				from pinpop.provider_places p
				join pinpop.provider_place_snapshots s
				  on s.provider_place_fk = p.id and s.id = p.current_snapshot_id
				""").query(Long.class).single()).isEqualTo(1_700_000_000L);
		assertThat(jdbc.sql("select revision from pinpop.user_place_cards")
				.query(Long.class).single()).isEqualTo(1);
		assertThat(count("user_place_card_sources")).isEqualTo(1);
	}

	@Test
	void v2CreatedLinkStoresOnlyCompositeSourceContextReferenceAndReplayIsImmutable() {
		UUID sourceContextSnapshotId =
				UUID.fromString("00000000-0000-4000-8000-000000000172");
		insertSourceContext(sourceContextSnapshotId);
		SavedPlaceCardBatch first = v2Batch(
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", sourceContextSnapshotId);

		SavedPlaceCardPersistenceResult created = save(first);
		long[] beforeReplay = rowCountsWithContext();
		SavedPlaceCardPersistenceResult replay = save(first);

		assertThat(created.items().getFirst().outcome()).isEqualTo(Outcome.CREATED);
		assertThat(durableItems(replay.items())).isEqualTo(durableItems(created.items()));
        assertThat(created.items().getFirst().actualNewInsert()).isTrue();
        assertThat(replay.items().getFirst().actualNewInsert()).isFalse();
		assertThat(rowCountsWithContext()).containsExactly(beforeReplay);
		assertThat(jdbc.sql("""
				select ai_annotation is null
				  and source_context_snapshot_id = :snapshot_id
				  and source_place_context_id = 'pc-1'
				from pinpop.user_place_card_sources
				""").param("snapshot_id", sourceContextSnapshotId)
				.query(Boolean.class).single()).isTrue();

		SavedPlaceCardBatch repeatWithNewIdempotency = v2Batch(
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", sourceContextSnapshotId);
		long providersBefore = count("provider_place_snapshots");
		SavedPlaceCardPersistenceResult already = save(repeatWithNewIdempotency);
		assertThat(already.items().getFirst().outcome()).isEqualTo(Outcome.ALREADY_SAVED);
		assertThat(count("provider_place_snapshots")).isEqualTo(providersBefore);
		assertThat(count("source_context_snapshots")).isEqualTo(1);
		assertThat(count("source_place_contexts")).isEqualTo(1);
		assertThatThrownBy(() -> jdbc.sql("""
				update pinpop.user_place_card_sources
				set ai_annotation = jsonb_build_object(
				  'schemaVersion', 'saved-place-card-source-annotation.v1',
				  'captionPlaceName', 'forbidden mixed mode')
				""").update()).isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				update pinpop.user_place_card_sources set source_place_context_id = null
				""").update()).isInstanceOf(RuntimeException.class);

		assertThat(jdbc.sql("delete from pinpop.auth_users where id = :id")
				.param("id", OWNER_ONE).update()).isEqualTo(1);
		assertThat(count("user_place_card_sources")).isZero();
		assertThat(count("source_context_snapshots")).isEqualTo(1);
		assertThat(count("source_place_contexts")).isEqualTo(1);
	}

	@Test
	void sameV2IdempotencyKeyRejectsEachChangedDigestOrContextSlotWithoutMutation() {
		UUID snapshotId = UUID.fromString("00000000-0000-4000-8000-000000000172");
		insertSourceContext(snapshotId);
		String key = "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";
		SavedPlaceCardBatch baseline = v2Batch(key, snapshotId);
		save(baseline);
		long[] before = rowCountsWithContext();

		List<SavedPlaceCardBatch> conflicts = List.of(
				v2Batch(key, snapshotId, digest(32), digest(63), digest(95), "pc-1"),
				v2Batch(key, snapshotId, digest(31), digest(64), digest(95), "pc-1"),
				v2Batch(key, snapshotId, digest(31), digest(63), digest(96), "pc-1"),
				v2Batch(key, snapshotId, digest(31), digest(63), digest(95), "pc-2"));
		for (SavedPlaceCardBatch conflict : conflicts) {
			assertThatThrownBy(() -> save(conflict))
					.isInstanceOf(SavedPlaceCardPersistenceFailure.class)
					.hasFieldOrPropertyWithValue(
							"kind", SavedPlaceCardPersistenceFailure.Kind.IDEMPOTENCY_CONFLICT);
			assertThat(rowCountsWithContext()).containsExactly(before);
		}
	}

	@Test
	void staleObservationIsRetainedButNeverMovesTheCurrentPointerBackward() {
		save(batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_001L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));

		save(batch(
				OWNER_ONE, "https://www.instagram.com/reel/XYZ789/", 1_700_000_000L,
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));

		assertThat(count("provider_place_snapshots")).isEqualTo(2);
		assertThat(jdbc.sql("""
				select extract(epoch from s.provider_observed_at)::bigint
				from pinpop.provider_places p
				join pinpop.provider_place_snapshots s
				  on s.provider_place_fk = p.id and s.id = p.current_snapshot_id
				""").query(Long.class).single()).isEqualTo(1_700_000_001L);
	}

	@Test
	void existingSourceKeepsItsFirstContentAndPreviewMetadata() {
		SavedPlaceCardBatch first = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		save(first);
		SavedPlaceCardBatch.Source laterSource = new SavedPlaceCardBatch.Source(
				first.source().normalizedUrl(), "INSTAGRAM", "POST",
				new SavedPlaceCardBatch.Preview(
						"https://fixture.cdninstagram.com/preview.jpg",
						Instant.ofEpochSecond(1_700_000_000L), 1_700_000_000L,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
		SavedPlaceCardBatch later = new SavedPlaceCardBatch(
				OWNER_ONE, laterSource, first.selections(),
				CanonicalSavedPlaceDigests.idempotency(
						"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
				CanonicalSavedPlaceDigests.batchFingerprint(laterSource, first.selections()));

		SavedPlaceCardPersistenceResult result = save(later);

		assertThat(result.items().getFirst().outcome()).isEqualTo(Outcome.ALREADY_SAVED);
		assertThat(count("user_sources")).isEqualTo(1);
		assertThat(jdbc.sql("""
				select preview_url is null and preview_observed_at is null
				  and retention_class is null and resolved_content_type = 'POST'
				from pinpop.user_sources
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void newSourceAttachesAndIncrementsWhileRepresentativeSourceStaysFixed() {
		SavedPlaceCardPersistenceResult first = save(batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));
		UUID firstCardId = first.items().getFirst().cardId();
		UUID representativeBefore = jdbc.sql("""
				select representative_source_id from pinpop.user_place_cards where id = :id
				""").param("id", firstCardId).query(UUID.class).single();

		SavedPlaceCardPersistenceResult attached = save(batch(
				OWNER_ONE, "https://www.instagram.com/reel/XYZ789/", 1_700_000_000L,
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Other caption"));

		assertThat(attached.items()).singleElement().satisfies(item -> {
			assertThat(attached.admission()).isEqualTo(Admission.FIRST_EXECUTION);
			assertThat(item.cardId()).isEqualTo(firstCardId);
			assertThat(item.outcome()).isEqualTo(Outcome.SOURCE_ATTACHED);
			assertThat(item.revision()).isEqualTo(2);
		});
		assertThat(jdbc.sql("""
				select representative_source_id from pinpop.user_place_cards where id = :id
				""").param("id", firstCardId).query(UUID.class).single())
				.isEqualTo(representativeBefore);
		assertThat(count("user_sources")).isEqualTo(2);
		assertThat(count("user_place_card_sources")).isEqualTo(2);
		assertThat(jdbc.sql("""
				select ai_annotation ->> 'schemaVersion'
				from pinpop.user_place_card_sources
				where source_id <> :representative
				""").param("representative", representativeBefore)
				.query(String.class).single())
				.isEqualTo("saved-place-card-source-annotation.v1");
	}

	@Test
	void maximumRevisionAttachRollsBackTheWholeFreshRequest() {
		SavedPlaceCardBatch original = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		save(original);
		jdbc.sql("""
				update pinpop.user_place_cards set revision = 9007199254740991
				""").update();

		assertThat(save(original).items().getFirst().revision()).isEqualTo(1);
		SavedPlaceCardPersistenceResult noIncrement = save(batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"22890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));
		assertThat(noIncrement.items()).singleElement().satisfies(item -> {
			assertThat(item.outcome()).isEqualTo(Outcome.ALREADY_SAVED);
			assertThat(item.revision()).isEqualTo(9_007_199_254_740_991L);
		});
		long[] before = rowCounts();

		assertThatThrownBy(() -> save(batch(
				OWNER_ONE, "https://www.instagram.com/reel/XYZ789/", 1_700_000_001L,
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Other")))
				.isInstanceOf(SavedPlaceCardPersistenceFailure.class)
				.hasFieldOrPropertyWithValue(
						"kind", SavedPlaceCardPersistenceFailure.Kind.REVISION_LIMIT);
		assertThat(rowCounts()).containsExactly(before);
		assertThat(jdbc.sql("select revision from pinpop.user_place_cards")
				.query(Long.class).single()).isEqualTo(9_007_199_254_740_991L);
	}

	@Test
	void twoOwnersReuseSharedObservationAndAccountDeleteRemovesOnlyPrivateRows() {
		save(batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));
		save(batch(
				OWNER_TWO, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));

		assertThat(count("provider_places")).isEqualTo(1);
		assertThat(count("provider_place_snapshots")).isEqualTo(1);
		assertThat(count("user_place_cards")).isEqualTo(2);
		assertThat(jdbc.sql("delete from pinpop.auth_users where id = :id")
				.param("id", OWNER_ONE).update()).isEqualTo(1);

		assertThat(count("provider_places")).isEqualTo(1);
		assertThat(count("provider_place_snapshots")).isEqualTo(1);
		assertThat(count("user_place_cards")).isEqualTo(1);
		assertThat(count("user_sources")).isEqualTo(1);
		assertThat(count("saved_place_card_batch_requests")).isEqualTo(1);
		assertThat(count("saved_place_card_batch_results")).isEqualTo(1);
	}

	@Test
	void concurrentExactRequestsConvergeToOneRequestSnapshotCardAndLink() throws Exception {
		SavedPlaceCardBatch batch = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");

		List<SavedPlaceCardPersistenceResult> results = runTogether(batch, batch);

		assertThat(durableItems(results.get(0).items())).isEqualTo(durableItems(results.get(1).items()));
        assertThat(results.stream().flatMap(result -> result.items().stream()).filter(SavedPlaceCardPersistenceResult.Item::actualNewInsert).count()).isEqualTo(1);
		assertThat(results.getFirst().items().getFirst().outcome()).isEqualTo(Outcome.CREATED);
		assertThat(count("saved_place_card_batch_requests")).isEqualTo(1);
		assertThat(count("saved_place_card_batch_results")).isEqualTo(1);
		assertThat(count("provider_places")).isEqualTo(1);
		assertThat(count("provider_place_snapshots")).isEqualTo(1);
		assertThat(count("user_place_cards")).isEqualTo(1);
		assertThat(count("user_place_card_sources")).isEqualTo(1);
	}

	@Test
	void concurrentDifferentSourcesAttachOnceEachAndIncreaseRevisionMonotonically()
			throws Exception {
		String postUrl = "https://www.instagram.com/p/ABC123/";
		String reelUrl = "https://www.instagram.com/reel/XYZ789/";
		SavedPlaceCardBatch post = batch(
				OWNER_ONE, postUrl, 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Post caption");
		SavedPlaceCardBatch reel = batch(
				OWNER_ONE, reelUrl, 1_700_000_000L,
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Reel caption");

		List<SavedPlaceCardPersistenceResult> results = runTogether(post, reel);

		assertThat(results).flatExtracting(SavedPlaceCardPersistenceResult::items)
				.extracting(item -> item.outcome())
				.containsExactlyInAnyOrder(Outcome.CREATED, Outcome.SOURCE_ATTACHED);
		assertThat(results).flatExtracting(SavedPlaceCardPersistenceResult::items)
				.extracting(item -> item.revision())
				.containsExactlyInAnyOrder(1L, 2L);
		assertThat(results.get(0).items().getFirst().cardId())
				.isEqualTo(results.get(1).items().getFirst().cardId());
		String expectedRepresentative =
				results.get(0).items().getFirst().outcome() == Outcome.CREATED ? postUrl : reelUrl;
		assertThat(jdbc.sql("""
				select s.normalized_url
				from pinpop.user_place_cards c
				join pinpop.user_sources s on s.id = c.representative_source_id
				""").query(String.class).single()).isEqualTo(expectedRepresentative);
		assertThat(count("user_sources")).isEqualTo(2);
		assertThat(count("user_place_card_sources")).isEqualTo(2);
		assertThat(jdbc.sql("select revision from pinpop.user_place_cards")
				.query(Long.class).single()).isEqualTo(2);
	}

	@Test
	void concurrentOwnersReuseOneSharedObservationButKeepPrivateRowsSeparate()
			throws Exception {
		SavedPlaceCardBatch first = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		SavedPlaceCardBatch second = batch(
				OWNER_TWO, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");

		List<SavedPlaceCardPersistenceResult> results = runTogether(first, second);

		assertThat(results).flatExtracting(SavedPlaceCardPersistenceResult::items)
				.extracting(item -> item.outcome())
				.containsOnly(Outcome.CREATED);
		assertThat(count("provider_places")).isEqualTo(1);
		assertThat(count("provider_place_snapshots")).isEqualTo(1);
		assertThat(count("user_sources")).isEqualTo(2);
		assertThat(count("user_place_cards")).isEqualTo(2);
		assertThat(count("user_place_card_sources")).isEqualTo(2);
		assertThat(count("saved_place_card_batch_requests")).isEqualTo(2);
		assertThat(count("saved_place_card_batch_results")).isEqualTo(2);
	}

	@Test
	void concurrentDifferentObservationsConvergeToTheMaximumCurrentTuple() throws Exception {
		SavedPlaceCardBatch older = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		SavedPlaceCardBatch newer = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_001L,
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");

		// A start latch alone allows one entire transaction to finish before the
		// other checks the all-ALREADY_SAVED fast path (which intentionally skips
		// observations). Exercise overlapping first writes, not that sequential case.
		CountDownLatch bothBeforeProviderInsert = new CountDownLatch(2);
		JdbcClient overlappingJdbc = org.mockito.Mockito.spy(runtimeJdbc);
		org.mockito.Mockito.doAnswer(invocation -> {
			bothBeforeProviderInsert.countDown();
			await(bothBeforeProviderInsert);
			return invocation.callRealMethod();
		}).when(overlappingJdbc).sql(org.mockito.ArgumentMatchers.<String>argThat(
				sql -> sql.stripLeading().startsWith("insert into pinpop.provider_places (")));
		List<SavedPlaceCardPersistenceResult> results = runTogether(older, newer,
				new JdbcSavedPlaceCardPersistenceAdapter(overlappingJdbc));
		assertThat(bothBeforeProviderInsert.getCount()).isZero();

		assertThat(results).flatExtracting(SavedPlaceCardPersistenceResult::items)
				.extracting(item -> item.outcome())
				.containsExactlyInAnyOrder(Outcome.CREATED, Outcome.ALREADY_SAVED);
		assertThat(count("provider_place_snapshots")).isEqualTo(2);
		assertThat(jdbc.sql("""
				select extract(epoch from s.provider_observed_at)::bigint
				from pinpop.provider_places p
				join pinpop.provider_place_snapshots s
				  on s.provider_place_fk = p.id and s.id = p.current_snapshot_id
				""").query(Long.class).single()).isEqualTo(1_700_000_001L);
		assertThat(count("user_place_cards")).isEqualTo(1);
		assertThat(count("user_place_card_sources")).isEqualTo(1);
	}

	@Test
	void reverseRequestOrdersUseCanonicalLocksButRestoreEachResponseOrder() throws Exception {
		SavedPlaceCardBatch first = batchWithPlaces(
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", List.of("987654321", "12345"));
		SavedPlaceCardBatch reversed = batchWithPlaces(
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b", List.of("12345", "987654321"));

		List<SavedPlaceCardPersistenceResult> results = runTogether(first, reversed);

		assertThat(results.getFirst().items())
				.extracting(item -> item.selectionIndex()).containsExactly(0, 1);
		assertThat(results.get(1).items())
				.extracting(item -> item.selectionIndex()).containsExactly(0, 1);
		assertThat(providerIds(results.getFirst()))
				.containsExactly("987654321", "12345");
		assertThat(providerIds(results.get(1)))
				.containsExactly("12345", "987654321");
		assertThat(count("provider_places")).isEqualTo(2);
		assertThat(count("provider_place_snapshots")).isEqualTo(2);
		assertThat(count("user_place_cards")).isEqualTo(2);
		assertThat(count("user_place_card_sources")).isEqualTo(2);
		assertThat(count("saved_place_card_batch_results")).isEqualTo(4);
	}

	@Test
	void deleteFirstMakesSaveFailBeforeAnySharedMutation() {
		assertThat(jdbc.sql("delete from pinpop.auth_users where id = :id")
				.param("id", OWNER_ONE).update()).isEqualTo(1);

		assertThatThrownBy(() -> save(batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption")))
				.isInstanceOf(RuntimeException.class);
		assertThat(count("provider_places")).isZero();
		assertThat(count("provider_place_snapshots")).isZero();
		assertThat(count("saved_place_card_batch_requests")).isZero();
	}

	@Test
	void saveFirstAndDeleteFirstRacesRespectTheOwnerLockBoundary() throws Exception {
		SavedPlaceCardBatch batch = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption");
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch ownerLocked = new CountDownLatch(1);
			CountDownLatch deleteStarted = new CountDownLatch(1);
			Future<SavedPlaceCardPersistenceResult> saved = executor.submit(
					() -> transactions.execute(status -> {
				runtimeJdbc.sql("""
						select id from pinpop.auth_users where id = :id for key share
						""").param("id", OWNER_ONE).query(UUID.class).single();
				ownerLocked.countDown();
				await(deleteStarted);
				return persistence.save(batch, identifiers(batch));
			}));
			assertThat(ownerLocked.await(5, TimeUnit.SECONDS)).isTrue();
			Future<Integer> deleted = executor.submit(() -> {
				deleteStarted.countDown();
				return jdbc.sql("delete from pinpop.auth_users where id = :id")
						.param("id", OWNER_ONE).update();
			});

			assertThat(saved.get(10, TimeUnit.SECONDS).items().getFirst().outcome())
					.isEqualTo(Outcome.CREATED);
			assertThat(deleted.get(10, TimeUnit.SECONDS)).isEqualTo(1);
			assertThat(count("provider_places")).isEqualTo(1);
			assertThat(count("provider_place_snapshots")).isEqualTo(1);
			assertThat(count("user_place_cards")).isZero();
			assertThat(count("saved_place_card_batch_requests")).isZero();

			resetState();
			CountDownLatch ownerDeletedUncommitted = new CountDownLatch(1);
			CountDownLatch saveStarted = new CountDownLatch(1);
			CountDownLatch allowDeleteCommit = new CountDownLatch(1);
			Future<?> deleteFirst = executor.submit(() -> adminTransactions.executeWithoutResult(status -> {
				assertThat(jdbc.sql("delete from pinpop.auth_users where id = :id")
						.param("id", OWNER_ONE).update()).isEqualTo(1);
				ownerDeletedUncommitted.countDown();
				await(allowDeleteCommit);
			}));
			assertThat(ownerDeletedUncommitted.await(5, TimeUnit.SECONDS)).isTrue();
			Future<SavedPlaceCardPersistenceResult> losingSave = executor.submit(() -> {
				saveStarted.countDown();
				return save(batch);
			});
			assertThat(saveStarted.await(5, TimeUnit.SECONDS)).isTrue();
			allowDeleteCommit.countDown();
			deleteFirst.get(10, TimeUnit.SECONDS);
			assertThatThrownBy(() -> losingSave.get(10, TimeUnit.SECONDS))
					.isInstanceOf(java.util.concurrent.ExecutionException.class);
			assertThat(count("provider_places")).isZero();
			assertThat(count("provider_place_snapshots")).isZero();
			assertThat(count("user_place_cards")).isZero();
			assertThat(count("saved_place_card_batch_requests")).isZero();
		}
		finally {
			executor.shutdownNow();
			assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}
	}

	@Test
	void applicationUnsignedDigestOrderMatchesPostgresqlByteaOrder() {
		byte[] below = new byte[32];
		byte[] above = new byte[32];
		below[0] = 0x7f;
		above[0] = (byte) 0x80;

		assertThat(CanonicalSavedPlaceDigests.compareUnsigned(below, above)).isNegative();
		assertThat(jdbc.sql("""
				select decode('7f' || repeat('00', 31), 'hex')
				     < decode('80' || repeat('00', 31), 'hex')
				""").query(Boolean.class).single()).isTrue();
	}

	@Test
	void equalTimeCurrentSelectionUsesTheWholeUnsignedDigestInEitherInsertionOrder() {
		SavedPlaceCardBatch below = batchWithDigestClass(
				false, "https://www.instagram.com/p/ABC123/",
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
		SavedPlaceCardBatch above = batchWithDigestClass(
				true, "https://www.instagram.com/reel/XYZ789/",
				"12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
		assertThat(Byte.toUnsignedInt(
				below.selections().getFirst().observationDigest()[0])).isLessThan(128);
		assertThat(Byte.toUnsignedInt(
				above.selections().getFirst().observationDigest()[0])).isGreaterThanOrEqualTo(128);

		save(below);
		save(above);
		assertThat(currentDigest()).isEqualTo(above.selections().getFirst().observationDigest());

		resetState();
		save(above);
		save(below);
		assertThat(currentDigest()).isEqualTo(above.selections().getFirst().observationDigest());
		assertThat(count("provider_place_snapshots")).isEqualTo(2);
	}

	@Test
	void everyRecordedResultJoinsBackToTheSameOwnerOnRequestAndCard() {
		save(batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b", "Caption"));

		assertThat(jdbc.sql("""
				select count(*)
				from pinpop.saved_place_card_batch_results r
				join pinpop.saved_place_card_batch_requests q
				  on q.id = r.request_id and q.user_id = r.user_id
				join pinpop.user_place_cards c
				  on c.id = r.card_id and c.user_id = r.user_id
				""").query(Long.class).single()).isEqualTo(1);
		assertThatThrownBy(() -> adminTransactions.executeWithoutResult(status -> jdbc.sql("""
				update pinpop.saved_place_card_batch_results set user_id = :other_user
				""").param("other_user", OWNER_TWO).update()))
				.isInstanceOf(RuntimeException.class);
		assertThat(jdbc.sql("select user_id from pinpop.saved_place_card_batch_results")
				.query(UUID.class).single()).isEqualTo(OWNER_ONE);
	}

    private static List<SavedPlaceCardPersistenceResult.Item> durableItems(List<SavedPlaceCardPersistenceResult.Item> items) {
        return items.stream().map(item -> new SavedPlaceCardPersistenceResult.Item(item.selectionIndex(), item.cardId(),
            item.providerPlaceId(), item.outcome(), item.revision())).toList();
    }

	private SavedPlaceCardPersistenceResult save(SavedPlaceCardBatch batch) {
		return transactions.execute(status -> persistence.save(batch, identifiers(batch)));
	}

	private static List<SavedPlaceCardPersistenceResult> runTogether(
			SavedPlaceCardBatch first, SavedPlaceCardBatch second) throws Exception {
		return runTogether(first, second, persistence);
	}

	private static List<SavedPlaceCardPersistenceResult> runTogether(
			SavedPlaceCardBatch first, SavedPlaceCardBatch second,
			JdbcSavedPlaceCardPersistenceAdapter adapter) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		try {
			Future<SavedPlaceCardPersistenceResult> firstResult = executor.submit(
					() -> concurrentSave(first, ready, start, adapter));
			Future<SavedPlaceCardPersistenceResult> secondResult = executor.submit(
					() -> concurrentSave(second, ready, start, adapter));
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			return List.of(
					firstResult.get(10, TimeUnit.SECONDS),
					secondResult.get(10, TimeUnit.SECONDS));
		}
		finally {
			executor.shutdownNow();
			assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}
	}

	private static SavedPlaceCardPersistenceResult concurrentSave(
			SavedPlaceCardBatch batch,
			CountDownLatch ready,
			CountDownLatch start,
			JdbcSavedPlaceCardPersistenceAdapter adapter) throws Exception {
		ready.countDown();
		if (!start.await(5, TimeUnit.SECONDS)) {
			throw new IllegalStateException("concurrent save did not start");
		}
		return transactions.execute(status -> adapter.save(batch, identifiers(batch)));
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(5, TimeUnit.SECONDS)) {
				throw new IllegalStateException("race did not reach its boundary");
			}
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("race was interrupted", exception);
		}
	}

	private static SavedPlaceCardPersistenceIds identifiers(SavedPlaceCardBatch batch) {
		List<SelectionIds> ids = batch.selections().stream()
				.map(selection -> new SelectionIds(
						selection.ordinal(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))
				.toList();
		return new SavedPlaceCardPersistenceIds(UUID.randomUUID(), UUID.randomUUID(), ids);
	}

	private static SavedPlaceCardBatch batch(
			UUID owner,
			String sourceUrl,
			long observedAt,
			String idempotencyKey,
			String caption) {
		return batch(owner, sourceUrl, observedAt, idempotencyKey, caption, "PinPop Cafe");
	}

	private static SavedPlaceCardBatch batch(
			UUID owner,
			String sourceUrl,
			long observedAt,
			String idempotencyKey,
			String caption,
			String placeName) {
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				sourceUrl, "INSTAGRAM", sourceUrl.contains("/reel/") ? "REEL" : "POST", null);
		SavedPlaceCardBatch.Selection incomplete = new SavedPlaceCardBatch.Selection(
				0, "KAKAO", "987654321", Instant.ofEpochSecond(observedAt), observedAt, 1,
				placeName, "Cafe", "CE7", "Cafe", null, "Seoul 1", "Road 1",
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"),
				"https://place.map.kakao.com/987654321", caption, new byte[32]);
		byte[] observationDigest = CanonicalSavedPlaceDigests.observation(incomplete);
		SavedPlaceCardBatch.Selection selection = new SavedPlaceCardBatch.Selection(
				0, incomplete.provider(), incomplete.providerPlaceId(), incomplete.providerObservedAt(),
				incomplete.providerObservedAtEpochSecond(), incomplete.handoffSnapshotRevision(),
				incomplete.placeName(), incomplete.categoryName(), incomplete.categoryGroupCode(),
				incomplete.categoryGroupName(), incomplete.phone(), incomplete.addressName(),
				incomplete.roadAddressName(), incomplete.longitude(), incomplete.latitude(),
				incomplete.placeUrl(), incomplete.captionPlaceName(), observationDigest);
		List<SavedPlaceCardBatch.Selection> selections = List.of(selection);
		return new SavedPlaceCardBatch(
				owner, source, selections, CanonicalSavedPlaceDigests.idempotency(idempotencyKey),
				CanonicalSavedPlaceDigests.batchFingerprint(source, selections));
	}

	private static SavedPlaceCardBatch batchWithDigestClass(
			boolean highBit, String sourceUrl, String idempotencyKey) {
		for (int suffix = 0; suffix < 10_000; suffix++) {
			SavedPlaceCardBatch candidate = batch(
					OWNER_ONE, sourceUrl, 1_700_000_000L,
					idempotencyKey, "Caption", "PinPop Cafe " + suffix);
			boolean candidateHigh = Byte.toUnsignedInt(
					candidate.selections().getFirst().observationDigest()[0]) >= 128;
			if (candidateHigh == highBit) {
				return candidate;
			}
		}
		throw new IllegalStateException("could not construct a digest ordering fixture");
	}

	private static SavedPlaceCardBatch v2Batch(
			String idempotencyKey, UUID sourceContextSnapshotId) {
		return v2Batch(idempotencyKey, sourceContextSnapshotId,
				digest(31), digest(63), digest(95), "pc-1");
	}

	private static SavedPlaceCardBatch v2Batch(
			String idempotencyKey,
			UUID sourceContextSnapshotId,
			byte[] contentDigest,
			byte[] contractDigest,
			byte[] outputDigest,
			String placeContextId) {
		SavedPlaceCardBatch v1 = batch(
				OWNER_ONE, "https://www.instagram.com/p/ABC123/", 1_700_000_000L,
				idempotencyKey, "오브젝트 성수");
		SavedPlaceCardBatch.Selection old = v1.selections().getFirst();
		SavedPlaceCardBatch.Selection selection = new SavedPlaceCardBatch.Selection(
				old.ordinal(), old.provider(), old.providerPlaceId(), old.providerObservedAt(),
				old.providerObservedAtEpochSecond(), old.handoffSnapshotRevision(), old.placeName(),
				old.categoryName(), old.categoryGroupCode(), old.categoryGroupName(), old.phone(),
				old.addressName(), old.roadAddressName(), old.longitude(), old.latitude(),
				old.placeUrl(), old.captionPlaceName(), old.observationDigest(), "pc-1");
		SavedPlaceCardBatch.Selection contextualSelection = "pc-1".equals(placeContextId)
				? selection
				: new SavedPlaceCardBatch.Selection(
						selection.ordinal(), selection.provider(), selection.providerPlaceId(),
						selection.providerObservedAt(), selection.providerObservedAtEpochSecond(),
						selection.handoffSnapshotRevision(), selection.placeName(),
						selection.categoryName(), selection.categoryGroupCode(),
						selection.categoryGroupName(), selection.phone(), selection.addressName(),
						selection.roadAddressName(), selection.longitude(), selection.latitude(),
						selection.placeUrl(), selection.captionPlaceName(),
						selection.observationDigest(), placeContextId);
		SavedPlaceCardBatch.SourceContextReference reference =
				new SavedPlaceCardBatch.SourceContextReference(
						sourceContextSnapshotId, contentDigest, contractDigest, outputDigest);
		List<SavedPlaceCardBatch.Selection> selections = List.of(contextualSelection);
		return new SavedPlaceCardBatch(
				OWNER_ONE, v1.source(), selections,
				CanonicalSavedPlaceDigests.idempotency(idempotencyKey),
				CanonicalSavedPlaceDigests.batchFingerprintV2(
						v1.source(), selections, reference), reference);
	}

	private static void insertSourceContext(UUID snapshotId) {
		jdbc.sql("""
				insert into pinpop.source_context_snapshots (
				  id, source_content_sha256, extraction_contract_sha256,
				  extraction_output_sha256, schema_version, model_id, profile_version,
				  policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
				  context_extraction, collection_context, source_presentation,
				  shared_place_claims, recorded_at
				) values (
				  :id, :content, :contract, :output, 'source-context-snapshot.v1',
				  'gemini-3.5-flash-lite', 'gemini-place-collection-context-v2',
				  'caption-source-presentation-and-place-context-v2', :prompt, :schema,
				  'place-context-mapper-v2',
				  cast('{"status":"SUCCEEDED","reasonCode":null,"retryable":false,' ||
				    '"warningCodes":[],"counts":{"rawPlaceItemCount":1,' ||
				    '"namedPlaceCount":1,"duplicatePlaceCount":0,' ||
				    '"evidenceMismatchFieldCount":0}}' as jsonb),
				  cast('{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'
				    as jsonb),
				  cast('{"status":"NOT_STATED",' ||
				    '"title":{"value":null,"evidenceRefs":[]},"tags":[]}' as jsonb),
				  '[]'::jsonb,
				  transaction_timestamp()
				)
				""")
				.param("id", snapshotId)
				.param("content", digest(31))
				.param("contract", digest(63))
				.param("output", digest(95))
				.param("prompt", digest(127))
				.param("schema", digest(159))
				.update();
		jdbc.sql("""
				insert into pinpop.source_place_contexts (
				  source_context_snapshot_id, place_context_id, place_ordinal,
				  identity_context, place_context
				) values (
				  :id, 'pc-1', 1,
				  cast('{"placeName":{"value":"오브젝트 성수",' ||
				    '"evidenceRef":{"channel":"CAPTION",' ||
				    '"startCodePoint":0,"endCodePoint":7},"warningCodes":[]},' ||
				    '"branchHint":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"regionHint":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"addressHint":{"value":null,"evidenceRef":null,"warningCodes":[]},' ||
				    '"contextHint":{"value":null,"evidenceRef":null,"warningCodes":[]}}'
				    as jsonb),
				  cast('{"status":"NOT_STATED_FOR_PLACE","summary":null,"keywords":[],' ||
				    '"mentionedItems":[],"businessHours":[]}' as jsonb)
				)
				""").param("id", snapshotId).update();
	}

	private static byte[] digest(int seed) {
		byte[] value = new byte[32];
		for (int index = 0; index < value.length; index++) {
			value[index] = (byte) (seed + index);
		}
		return value;
	}

	private static SavedPlaceCardBatch batchWithPlaces(
			String idempotencyKey, List<String> providerPlaceIds) {
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				"https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST", null);
		List<SavedPlaceCardBatch.Selection> selections = new java.util.ArrayList<>();
		for (int ordinal = 0; ordinal < providerPlaceIds.size(); ordinal++) {
			String providerPlaceId = providerPlaceIds.get(ordinal);
			SavedPlaceCardBatch.Selection incomplete = new SavedPlaceCardBatch.Selection(
					ordinal, "KAKAO", providerPlaceId,
					Instant.ofEpochSecond(1_700_000_000L), 1_700_000_000L, 1,
					"PinPop Cafe " + providerPlaceId, "Cafe", "CE7", "Cafe", null,
					"Seoul 1", "Road 1", new BigDecimal("127.000000000000000"),
					new BigDecimal("37.500000000000000"),
					"https://place.map.kakao.com/" + providerPlaceId,
					"Caption " + providerPlaceId, new byte[32]);
			byte[] digest = CanonicalSavedPlaceDigests.observation(incomplete);
			selections.add(new SavedPlaceCardBatch.Selection(
					ordinal, incomplete.provider(), incomplete.providerPlaceId(),
					incomplete.providerObservedAt(), incomplete.providerObservedAtEpochSecond(),
					incomplete.handoffSnapshotRevision(), incomplete.placeName(),
					incomplete.categoryName(), incomplete.categoryGroupCode(),
					incomplete.categoryGroupName(), incomplete.phone(), incomplete.addressName(),
					incomplete.roadAddressName(), incomplete.longitude(), incomplete.latitude(),
					incomplete.placeUrl(), incomplete.captionPlaceName(), digest));
		}
		return new SavedPlaceCardBatch(
				OWNER_ONE, source, selections, CanonicalSavedPlaceDigests.idempotency(idempotencyKey),
				CanonicalSavedPlaceDigests.batchFingerprint(source, selections));
	}

	private static List<String> providerIds(SavedPlaceCardPersistenceResult result) {
		return result.items().stream().map(item -> jdbc.sql("""
				select p.provider_place_id
				from pinpop.user_place_cards c
				join pinpop.provider_places p on p.id = c.provider_place_fk
				where c.id = :card_id
				""").param("card_id", item.cardId()).query(String.class).single()).toList();
	}

	private static byte[] currentDigest() {
		return jdbc.sql("""
				select s.observation_digest
				from pinpop.provider_places p
				join pinpop.provider_place_snapshots s
				  on s.provider_place_fk = p.id and s.id = p.current_snapshot_id
				""").query(byte[].class).single();
	}

	private static void insertOwner(UUID ownerId) {
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', transaction_timestamp(), transaction_timestamp())
				""").param("id", ownerId).update();
	}

	private static long count(String table) {
		return jdbc.sql("select count(*) from pinpop." + table)
				.query(Long.class).single();
	}

	private static long[] rowCounts() {
		return new long[] {
				count("provider_places"), count("provider_place_snapshots"),
				count("user_sources"), count("user_place_cards"),
				count("user_place_card_sources"),
				count("saved_place_card_batch_requests"),
				count("saved_place_card_batch_results")
		};
	}

	private static long[] rowCountsWithContext() {
		long[] existing = rowCounts();
		return new long[] {
				existing[0], existing[1], existing[2], existing[3], existing[4],
				existing[5], existing[6], count("source_context_snapshots"),
				count("source_place_contexts")
		};
	}
}
