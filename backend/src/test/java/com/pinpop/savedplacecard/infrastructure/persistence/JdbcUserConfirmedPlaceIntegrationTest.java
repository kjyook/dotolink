package com.pinpop.savedplacecard.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.domain.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcUserConfirmedPlaceIntegrationTest {
    static PostgreSQLContainer postgres;
    static JdbcClient admin, runtime;
    static TransactionTemplate transactions;
    static JdbcSavedPlaceCardPersistenceAdapter repository;
    static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000210");
    static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000211");
    static final UUID DRAFT = UUID.fromString("00000000-0000-4000-8000-000000000212");
    static final String URL = "https://www.instagram.com/p/DemoPlace2X/";
    static final SavedPlaceCardV3ReplayVerifierPort.Binding BINDING = new SavedPlaceCardV3ReplayVerifierPort.Binding("fixture", new byte[32]);
    @BeforeAll static void database() throws Exception {
        postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator");
        postgres.start();
        var data = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        try (var connection = data.getConnection(); var paths = Files.list(Path.of("../infra/postgresql/sql"))) {
            for (var path : paths.filter(p -> p.getFileName().toString().matches("V(?:[1-9]|1[0-4])__.*\\.sql"))
                    .sorted(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1)))).toList())
                try (var statement = connection.createStatement()) { statement.execute(Files.readString(path)); }
        }
        admin = JdbcClient.create(data);
        admin.sql("create role private_test_runtime login password 'disposable-fixture-only'").update();
        admin.sql("grant usage on schema pinpop to private_test_runtime").update();
        admin.sql("grant select, update on pinpop.auth_users to private_test_runtime").update();
        admin.sql("grant select, insert on pinpop.provider_places, pinpop.provider_place_snapshots, pinpop.user_sources, pinpop.user_place_cards, pinpop.user_place_card_sources, pinpop.saved_place_card_batch_requests, pinpop.saved_place_card_batch_results to private_test_runtime").update();
        admin.sql("grant update (storage_state, is_favorite, removed_at, last_saved_at, updated_at, revision) on pinpop.user_place_cards to private_test_runtime").update();
        admin.sql("grant update (current_snapshot_id, updated_at) on pinpop.provider_places to private_test_runtime").update();
        admin.sql("grant execute on function pinpop.saved_place_library_normalize_v1(text) to private_test_runtime").update();
        var restricted = new DriverManagerDataSource(postgres.getJdbcUrl(), "private_test_runtime", "disposable-fixture-only");
        runtime = JdbcClient.create(restricted);
        repository = new JdbcSavedPlaceCardPersistenceAdapter(runtime);
        transactions = new TransactionTemplate(new JdbcTransactionManager(restricted));
    }
    @AfterAll static void stop() { if (postgres != null) postgres.stop(); }
    @BeforeEach void owners() {
        admin.sql("truncate pinpop.auth_users, pinpop.provider_places cascade").update();
        for (UUID owner : List.of(OWNER, OTHER)) admin.sql("insert into pinpop.auth_users (id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())").param("id", owner).update();
    }
    @Test void privateSaveReplayAndSameDraftConvergeWithoutProviderRows() {
        var request = batch(OWNER, UUID.randomUUID(), URL, place("느린꿈"));
        var first = save(request);
        assertThat(first.items().getFirst().outcome()).isEqualTo(SavedPlaceCardPersistenceResult.Outcome.CREATED);
        assertThat(save(request).admission()).isEqualTo(SavedPlaceCardPersistenceResult.Admission.REPLAY);
        var sameDraft = save(batch(OWNER, UUID.randomUUID(), URL, place("느린꿈")));
        assertThat(sameDraft.items().getFirst().cardId()).isEqualTo(first.items().getFirst().cardId());
        assertThat(sameDraft.items().getFirst().outcome()).isEqualTo(SavedPlaceCardPersistenceResult.Outcome.ALREADY_SAVED);
        assertThat(count("user_place_cards")).isEqualTo(1);
        assertThat(count("user_sources")).isEqualTo(1);
        assertThat(count("user_place_card_sources")).isEqualTo(1);
        assertThat(count("provider_places")).isZero();
        assertThat(count("provider_place_snapshots")).isZero();
        assertThat(admin.sql("select resolved_content_type from pinpop.user_sources").query(String.class).single()).isEqualTo("UNKNOWN");
        assertThat(admin.sql("select provider_place_fk is null and provider_snapshot_id is null and source_context_snapshot_id is null from pinpop.user_place_card_sources").query(Boolean.class).single()).isTrue();
    }
    @Test void conflictingDraftRollsBackSourceAndReplayAndOtherOwnerStaysIndependent() {
        save(batch(OWNER, UUID.randomUUID(), URL, place("느린꿈")));
        for (var bad : List.of(batch(OWNER, UUID.randomUUID(), URL, place("다른 이름")),
                batch(OWNER, UUID.randomUUID(), "https://www.instagram.com/p/AnotherPost/", place("느린꿈")))) {
            assertThatThrownBy(() -> save(bad)).isInstanceOf(SavedPlaceCardPersistenceFailure.class)
                .satisfies(error -> assertThat(((SavedPlaceCardPersistenceFailure) error).kind()).isEqualTo(SavedPlaceCardPersistenceFailure.Kind.DRAFT_CONFLICT));
        }
        assertThat(count("user_sources")).isEqualTo(1);
        assertThat(count("saved_place_card_batch_requests")).isEqualTo(1);
        save(batch(OTHER, UUID.randomUUID(), URL, place("느린꿈")));
        assertThat(count("user_place_cards")).isEqualTo(2);
        assertThatThrownBy(() -> runtime.sql("update pinpop.user_place_cards set user_confirmed_name = '덮어쓰기'").update()).isInstanceOf(RuntimeException.class);
        admin.sql("delete from pinpop.auth_users where id=:id").param("id", OWNER).update();
        assertThat(count("user_place_cards")).isEqualTo(1);
        assertThat(count("user_sources")).isEqualTo(1);
        assertThat(count("saved_place_card_batch_requests")).isEqualTo(1);
    }
    @Test void racingSameDraftUsesOneCardAndRestoresRemovedCard() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> save(batch(OWNER, UUID.randomUUID(), URL, place("느린꿈"))));
            var two = pool.submit(() -> save(batch(OWNER, UUID.randomUUID(), URL, place("느린꿈"))));
            assertThat(one.get(10, TimeUnit.SECONDS).items().getFirst().cardId())
                .isEqualTo(two.get(10, TimeUnit.SECONDS).items().getFirst().cardId());
        }
        assertThat(count("user_place_cards")).isEqualTo(1);
        admin.sql("update pinpop.user_place_cards set storage_state='REMOVED', removed_at=now(), updated_at=now(), revision=2").update();
        var restored = save(batch(OWNER, UUID.randomUUID(), URL, place("느린꿈")));
        assertThat(restored.items().getFirst().revision()).isEqualTo(3);
        assertThat(admin.sql("select storage_state from pinpop.user_place_cards").query(String.class).single()).isEqualTo("ACTIVE");
    }
    @Test void racingOwnerDeletionLeavesNoPrivateCardSourceOrReplayRows() throws Exception {
        var request = batch(OWNER, UUID.randomUUID(), URL, place("느린꿈"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var save = pool.submit(() -> {
                try { save(request); return true; }
                catch (SavedPlaceCardPersistenceFailure failure) {
                    assertThat(failure.kind()).isEqualTo(SavedPlaceCardPersistenceFailure.Kind.OWNER_MISSING);
                    return false;
                }
            });
            var deletion = pool.submit(() -> admin.sql("delete from pinpop.auth_users where id=:id")
                    .param("id", OWNER).update());
            assertThat(save.get(10, TimeUnit.SECONDS)).isIn(true, false);
            assertThat(deletion.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        }
        assertThat(admin.sql("select count(*) from pinpop.auth_users where id=:id").param("id",OWNER).query(Long.class).single()).isZero();
        assertThat(count("user_place_cards")).isZero();
        assertThat(count("user_sources")).isZero();
        assertThat(count("user_place_card_sources")).isZero();
        assertThat(count("saved_place_card_batch_requests")).isZero();
        assertThat(count("saved_place_card_batch_results")).isZero();
    }
    @Test void mixedOrderingAndSourceMetadataRemainFirstWriteWinsInBothOrders() {
        save(batch(OWNER, UUID.randomUUID(), URL, place("느린꿈")));
        var mixed = new SavedPlaceCardBatch(OWNER, new SavedPlaceCardBatch.Source(URL,"INSTAGRAM","POST",null),
            List.of(SavedPlaceCardBatch.Selection.userConfirmed(0, place("느린꿈")), kakao(1)),
            CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()), BINDING.verifier(), null, true);
        var result = save(mixed);
        assertThat(result.items()).extracting(SavedPlaceCardPersistenceResult.Item::selectionIndex).containsExactly(0,1);
        assertThat(result.items().getFirst().providerPlaceId()).isNull();
        assertThat(result.items().get(1).providerPlaceId()).isNotNull();
        assertThat(admin.sql("select resolved_content_type from pinpop.user_sources where user_id=:id").param("id",OWNER).query(String.class).single()).isEqualTo("UNKNOWN");
        var providerFirst = new SavedPlaceCardBatch(OTHER, new SavedPlaceCardBatch.Source(URL,"INSTAGRAM","POST",null),
            List.of(kakao(0)), CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()), BINDING.verifier(), null, true);
        save(providerFirst);
        save(batch(OTHER, UUID.randomUUID(), URL, place("느린꿈")));
        assertThat(admin.sql("select resolved_content_type from pinpop.user_sources where user_id=:id").param("id",OTHER).query(String.class).single()).isEqualTo("POST");
        assertThat(count("provider_places")).isEqualTo(1);
        assertThat(count("user_place_cards")).isEqualTo(4);
    }
    private static SavedPlaceCardBatch.Selection kakao(int ordinal) {
        var observed = Instant.parse("2026-09-20T00:00:00Z");
        var provisional = new SavedPlaceCardBatch.Selection(ordinal,"KAKAO","123",observed,observed.getEpochSecond(),1,
            "느린꿈",null,null,null,null,"대구 남구",null,new BigDecimal("128"),new BigDecimal("35"),
            "https://place.map.kakao.com/123",null,new byte[32],null,"MANUAL_USER_SELECTED",null);
        return new SavedPlaceCardBatch.Selection(ordinal,"KAKAO","123",observed,observed.getEpochSecond(),1,
            "느린꿈",null,null,null,null,"대구 남구",null,new BigDecimal("128"),new BigDecimal("35"),
            "https://place.map.kakao.com/123",null,CanonicalSavedPlaceDigests.observation(provisional),null,"MANUAL_USER_SELECTED",null);
    }
    private static UserConfirmedPlace place(String name) { return new UserConfirmedPlace(DRAFT, name, "대구 남구", "128.000000000000000", "35.000000000000000", "창가 자리"); }
    private static SavedPlaceCardBatch batch(UUID owner, UUID key, String url, UserConfirmedPlace place) {
        return new SavedPlaceCardBatch(owner, new SavedPlaceCardBatch.Source(url,"INSTAGRAM","UNKNOWN",null),
            List.of(SavedPlaceCardBatch.Selection.userConfirmed(0,place)), CanonicalSavedPlaceDigests.idempotency(key.toString()), BINDING.verifier(), null, true);
    }
    private static SavedPlaceCardPersistenceResult save(SavedPlaceCardBatch batch) {
        return transactions.execute(status -> repository.save(batch, new SavedPlaceCardPersistenceIds(UUID.randomUUID(), UUID.randomUUID(),
            batch.selections().stream().map(selection -> new SavedPlaceCardPersistenceIds.SelectionIds(selection.ordinal(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())).toList()), BINDING));
    }
    private static long count(String table) { return admin.sql("select count(*) from pinpop." + table).query(Long.class).single(); }
}
