package com.pinpop.savedplacecard.bootstrap.persistence;

import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository;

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

class JdbcSourceInformationIntegrationTest {
    static PostgreSQLContainer postgres;
    static JdbcClient admin, runtime;
    static TransactionTemplate transactions, adminTransactions;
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
            for (var path : paths.filter(p -> p.getFileName().toString().matches("V(?:[1-9]|1[0-5])__.*\\.sql"))
                    .sorted(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1)))).toList())
                try (var statement = connection.createStatement()) { statement.execute(Files.readString(path)); }
        }
        admin = JdbcClient.create(data);
        adminTransactions = new TransactionTemplate(new JdbcTransactionManager(data));
        admin.sql("create role information_test_runtime login password 'disposable-fixture-only'").update();
        admin.sql("alter role information_test_runtime set search_path to pinpop, public").update();
        admin.sql("grant usage on schema pinpop to information_test_runtime").update();
        admin.sql("create table public.flyway_schema_history(version text, success boolean)").update();
        admin.sql("insert into public.flyway_schema_history select n::text,true from generate_series(1,15) n").update();
        admin.sql("grant select on public.flyway_schema_history to information_test_runtime").update();
        admin.sql("grant select, update on pinpop.auth_users to information_test_runtime").update();
        admin.sql("grant select, insert on pinpop.provider_places, pinpop.provider_place_snapshots, pinpop.user_sources, pinpop.user_place_cards, pinpop.user_place_card_sources, pinpop.saved_place_card_batch_requests, pinpop.saved_place_card_batch_results to information_test_runtime").update();
        admin.sql("grant update (selected_source_information_source_id, storage_state, is_favorite, removed_at, last_saved_at, updated_at, revision) on pinpop.user_place_cards to information_test_runtime").update();
        admin.sql("grant update (current_snapshot_id, updated_at) on pinpop.provider_places to information_test_runtime").update();
        admin.sql("grant execute on function pinpop.saved_place_library_normalize_v1(text) to information_test_runtime").update();
        admin.sql("grant select on pinpop.source_context_snapshots, pinpop.source_place_contexts to information_test_runtime").update();
        var restricted = new DriverManagerDataSource(postgres.getJdbcUrl(), "information_test_runtime", "disposable-fixture-only");
        runtime = JdbcClient.create(restricted);
        repository = new JdbcSavedPlaceCardPersistenceAdapter(runtime);
        transactions = new TransactionTemplate(new JdbcTransactionManager(restricted));
        Files.createDirectories(Path.of("build/pp210"));
        Files.writeString(Path.of("build/pp210/source-information-catalog.txt"), String.join("\n", admin.sql("""
            select c.conrelid::regclass::text || '|' || c.conname || '|' || c.contype::text || '|' || c.condeferrable::int || '|' || c.condeferred::int || '|' || c.convalidated::int || '|' || pg_get_constraintdef(c.oid, true)
            from pg_constraint c where c.conname in ('user_place_cards_origin_check','user_place_cards_owner_draft_unique','user_place_cards_id_owner_origin_unique',
            'user_place_card_sources_card_owner_unconditional_fk','user_place_card_sources_card_owner_origin_fk','user_place_card_sources_origin_check',
            'user_place_card_sources_annotation_check','user_place_cards_selected_information_origin_check','user_place_cards_selected_information_source_fk') order by c.conname
            """).query(String.class).list()));
    }
    @AfterAll static void stop() { if (postgres != null) postgres.stop(); }
    @BeforeEach void owners() {
        admin.sql("truncate pinpop.auth_users, pinpop.provider_places cascade").update();
        for (UUID owner : List.of(OWNER, OTHER)) admin.sql("insert into pinpop.auth_users (id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())").param("id", owner).update();
    }

    @Test void readinessChecksActualCatalogAndNarrowAclNotJustHistory() {
        var readiness = new com.pinpop.savedplacecard.bootstrap.database.SavedPlaceRecoveryCatalogReadiness(runtime);
        assertThat(readiness.privateReady()).isTrue();
        assertThat(readiness.selectionReady()).isTrue();
        admin.sql("revoke update(selected_source_information_source_id) on pinpop.user_place_cards from information_test_runtime").update();
        assertThat(readiness.selectionReady()).isFalse();
        admin.sql("grant update(selected_source_information_source_id) on pinpop.user_place_cards to information_test_runtime").update();
        admin.sql("grant update(user_confirmed_note) on pinpop.user_place_cards to information_test_runtime").update();
        assertThat(readiness.privateReady()).isFalse();
        admin.sql("revoke update(user_confirmed_note) on pinpop.user_place_cards from information_test_runtime").update();
        admin.sql("alter table pinpop.user_place_cards alter constraint user_place_cards_selected_information_source_fk not deferrable").update();
        assertThat(readiness.selectionReady()).isFalse();
        admin.sql("alter table pinpop.user_place_cards alter constraint user_place_cards_selected_information_source_fk deferrable initially deferred").update();
        assertThat(readiness.selectionReady()).isTrue();
    }
    @Test void fillsEmptyThenRequiresExplicitChoiceAndKeepsEachImmutableSource() {
        var first = save(providerBatch(URL, null, null, true));
        UUID card = first.items().getFirst().cardId();
        var incoming = providerBatch(post(1), "작업하기 좋은 공간", null, false);
        var fill = comparison(incoming);
        assertThat(fill.action()).isEqualTo(SourceInformationComparison.Action.FILL_EMPTY);
        save(choose(incoming, fill, SourceInformationChoice.Decision.AUTO));
        assertThat(selected(card).summary()).isEqualTo("작업하기 좋은 공간");
        var other = providerBatch(post(2), "크림커피와 디저트", null, false);
        var choice = comparison(other);
        assertThat(choice.action()).isEqualTo(SourceInformationComparison.Action.CHOOSE);
        assertThatThrownBy(() -> save(choose(other, choice, SourceInformationChoice.Decision.AUTO)))
            .isInstanceOf(SavedPlaceCardPersistenceFailure.class);
        var kept = save(choose(other, choice, SourceInformationChoice.Decision.KEEP_EXISTING));
        assertThat(kept.items().getFirst().revision()).isEqualTo(3);
        assertThat(selected(card).sourceUrl()).isEqualTo(post(1));
        assertThat(count("user_place_cards")).isEqualTo(1);
        assertThat(count("user_place_card_sources")).isEqualTo(3);
        var newest = providerBatch(post(3), "새로운 소개", null, false);
        save(choose(newest, comparison(newest), SourceInformationChoice.Decision.USE_INCOMING));
        assertThat(selected(card).summary()).isEqualTo("새로운 소개");
        assertThat(count("user_place_card_sources")).isEqualTo(4);
        assertThat(admin.sql("select count(*) from pinpop.source_place_contexts where place_context->'summary'->>'text' = '작업하기 좋은 공간'").query(Long.class).single()).isEqualTo(1);
    }
    @Test void preAttachFallbackIsPinnedForKeepAndLegacyAttachAndSelectionSurvivesHistoryWindow() {
        UUID card = save(providerBatch(URL, null, null, true)).items().getFirst().cardId();
        save(providerBatch(post(1), "기존 정보", null, true));
        // Reproduce a pre-V15 card with an unusable representative and a usable later source.
        admin.sql("update pinpop.user_place_cards set selected_source_information_source_id = null where id = :id").param("id", card).update();
        var incoming = providerBatch(post(2), "새 정보", null, false);
        save(choose(incoming, comparison(incoming), SourceInformationChoice.Decision.KEEP_EXISTING));
        assertThat(selected(card).sourceUrl()).isEqualTo(post(1));
        admin.sql("update pinpop.user_place_cards set selected_source_information_source_id = null where id = :id").param("id", card).update();
        String before = selected(card).sourceUrl();
        save(providerBatch(post(3), "더 새로운 정보", null, true));
        assertThat(selected(card).sourceUrl()).isEqualTo(before);
        for (int i = 4; i <= 25; i++) save(providerBatch(post(i), null, null, true));
        assertThat(selected(card).sourceUrl()).isEqualTo(before);
        assertThat(count("user_place_card_sources")).isEqualTo(26);
    }
    @Test void staleBatchDoesNotWritePrivateSourceProviderOrReplayAndExactReplayWins() {
        var newOne = providerBatch(URL, "처음 정보", null, false);
        var none = comparison(newOne);
        var request = choose(newOne, none, SourceInformationChoice.Decision.AUTO);
        var saved = save(request);
        UUID card = saved.items().getFirst().cardId();
        var incoming = providerBatch(post(1), "다음 정보", null, false);
        var stale = comparison(incoming);
        var library = new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(admin);
        adminTransactions.execute(status -> library.favorite(new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand(OWNER,card,1,UUID.randomUUID(),true)));
        assertThat(save(request).admission()).isEqualTo(SavedPlaceCardPersistenceResult.Admission.REPLAY);
        var selections = new java.util.ArrayList<SavedPlaceCardBatch.Selection>();
        for (int i=0;i<9;i++) selections.add(SavedPlaceCardBatch.Selection.userConfirmed(i,
            new UserConfirmedPlace(UUID.randomUUID(),"개인 장소 "+i,"대구 남구","128.000000000000000","35.000000000000000",null)));
        selections.add(incoming.selections().getFirst().withOrdinal(9));
        var mixed = new SavedPlaceCardBatch(OWNER, incoming.source(), selections,
                incoming.idempotencyDigest(), incoming.requestFingerprint(), incoming.sourceContextReference(), true,
                java.util.Map.of(9, new SourceInformationChoice(stale.cardId(), stale.revision(), SourceInformationChoice.Decision.USE_INCOMING)));
        long sources = count("user_sources"), requests = count("saved_place_card_batch_requests");
        assertThatThrownBy(() -> save(mixed)).isInstanceOfSatisfying(SavedPlaceCardPersistenceFailure.class,
                failure -> assertThat(failure.kind()).isEqualTo(SavedPlaceCardPersistenceFailure.Kind.SOURCE_INFORMATION_STALE));
        assertThat(count("user_sources")).isEqualTo(sources);
        assertThat(count("saved_place_card_batch_requests")).isEqualTo(requests);
        assertThat(count("user_place_cards")).isEqualTo(1);
        assertThat(count("provider_places")).isEqualTo(1);
        var alreadyLinked = providerBatch(URL, "변조된 재추출 소개", null, false);
        var linked = comparison(alreadyLinked);
        assertThat(linked.action()).isEqualTo(SourceInformationComparison.Action.ALREADY_LINKED);
        assertThat(linked.incomingInformation().summary()).isEqualTo("처음 정보");
        assertThatThrownBy(() -> save(choose(alreadyLinked, stale, SourceInformationChoice.Decision.AUTO))).isInstanceOf(SavedPlaceCardPersistenceFailure.class);
    }
    @Test void concurrentNewCardComparisonHasOnlyOneWinner() throws Exception {
        var one = providerBatch(post(1), "첫째", null, false);
        var two = providerBatch(post(2), "둘째", null, false);
        var first = choose(one, comparison(one), SourceInformationChoice.Decision.AUTO);
        var second = choose(two, comparison(two), SourceInformationChoice.Decision.AUTO);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(pool.submit(() -> trySave(first)), pool.submit(() -> trySave(second)));
            var values = new java.util.ArrayList<Boolean>();
            for (var result : results) values.add(result.get(10, TimeUnit.SECONDS));
            assertThat(values).containsExactlyInAnyOrder(true, false);
        }
        assertThat(count("user_place_cards")).isEqualTo(1);
        assertThat(count("user_sources")).isEqualTo(1);
        assertThat(count("saved_place_card_batch_requests")).isEqualTo(1);
    }
    @Test void sourceAttachmentRacesWithFavoriteAndRemoveWithoutPartialCommit() throws Exception {
        UUID card = save(providerBatch(URL, "기존 정보", null, true)).items().getFirst().cardId();
        var library = new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(admin);

        var favoriteIncoming = providerBatch(post(1), "즐겨찾기 경쟁 정보", null, false);
        var favoriteChoice = choose(favoriteIncoming, comparison(favoriteIncoming),
                SourceInformationChoice.Decision.USE_INCOMING);
        long favoriteRevision = library.favoriteState(OWNER, card).revision();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attached = pool.submit(() -> trySave(favoriteChoice));
            var favorite = pool.submit(() -> adminTransactions.execute(status -> library.favorite(
                    new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand(
                            OWNER, card, favoriteRevision, UUID.randomUUID(), true))));
            boolean attachedWon = attached.get(10, TimeUnit.SECONDS);
            boolean favoriteWon = favorite.get(10, TimeUnit.SECONDS) instanceof
                    com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult.Favorite;
            assertThat(List.of(attachedWon, favoriteWon)).containsExactlyInAnyOrder(true, false);
        }
        assertThat(selected(card).summary()).isIn("기존 정보", "즐겨찾기 경쟁 정보");

        var removeIncoming = providerBatch(post(2), "삭제 경쟁 정보", null, false);
        var removeChoice = choose(removeIncoming, comparison(removeIncoming),
                SourceInformationChoice.Decision.USE_INCOMING);
        long removeRevision = library.favoriteState(OWNER, card).revision();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attached = pool.submit(() -> trySave(removeChoice));
            var removed = pool.submit(() -> adminTransactions.execute(status -> library.remove(
                    new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand(
                            OWNER, card, removeRevision, UUID.randomUUID(), null))));
            boolean attachedWon = attached.get(10, TimeUnit.SECONDS);
            boolean removedWon = removed.get(10, TimeUnit.SECONDS) instanceof
                    com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult.Removed;
            assertThat(List.of(attachedWon, removedWon)).containsExactlyInAnyOrder(true, false);
            if (attachedWon) assertThat(selected(card).summary()).isEqualTo("삭제 경쟁 정보");
        }
        assertThat(count("saved_place_card_batch_requests")).isIn(1L, 2L, 3L);
        assertThat(count("user_sources")).isEqualTo(count("user_place_card_sources"));
    }
    @Test void pointerHasSameCardDeferredForeignKeyPrivateNullCheckAndNarrowRuntimeAcl() {
        UUID card = save(providerBatch(URL, "소개", null, true)).items().getFirst().cardId();
        UUID privateCard = save(batch(OWNER, UUID.randomUUID(), post(1), place("개인 장소"))).items().getFirst().cardId();
        UUID foreignSource = admin.sql("select representative_source_id from pinpop.user_place_cards where id=:id").param("id",privateCard).query(UUID.class).single();
        assertThatThrownBy(() -> transactions.execute(status -> runtime.sql("update pinpop.user_place_cards set selected_source_information_source_id=:source where id=:id")
                .param("source",foreignSource).param("id",card).update())).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> runtime.sql("update pinpop.user_place_cards set selected_source_information_source_id=:source where id=:id")
                .param("source",foreignSource).param("id",privateCard).update()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> runtime.sql("update pinpop.user_place_card_sources set source_context_snapshot_id = null").update()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> runtime.sql("update pinpop.user_sources set normalized_url = normalized_url").update()).isInstanceOf(RuntimeException.class);
        admin.sql("delete from pinpop.auth_users where id=:id").param("id", OWNER).update();
        assertThat(count("user_place_cards")).isZero();
        assertThat(count("user_place_card_sources")).isZero();
    }
    private static boolean trySave(SavedPlaceCardBatch value) {
        try { save(value); return true; }
        catch (SavedPlaceCardPersistenceFailure stale) { assertThat(stale.kind()).isEqualTo(SavedPlaceCardPersistenceFailure.Kind.SOURCE_INFORMATION_STALE); return false; }
    }
    @Test void detailV3ReadsPrivateWithoutProviderAndSelectedInformationOutsideHistory() {
        var incoming = providerBatch(URL, "대표 소개", null, true);
        UUID kakaoCard = save(incoming).items().getFirst().cardId();
        var replacement = providerBatch(post(1), "사용자가 선택한 소개", null, false);
        save(choose(replacement, comparison(replacement), SourceInformationChoice.Decision.USE_INCOMING));
        for (int i = 2; i <= 25; i++) save(providerBatch(post(i), null, null, true));
        var inherited = new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV2QueryAdapter(admin,
                new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardQueryAdapter(admin));
        var details = new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV3QueryAdapter(admin, inherited);
        var selected = (com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository.Kakao) details.find(OWNER, kakaoCard).orElseThrow();
        assertThat(selected.detail().inherited().sources()).hasSize(20);
        assertThat(selected.sourceInformation().sourceUrl()).isEqualTo(post(1));
        assertThat(selected.sourceInformation().summary()).isEqualTo("사용자가 선택한 소개");
        var privateBatch = new SavedPlaceCardBatch(OWNER, incoming.source(), List.of(SavedPlaceCardBatch.Selection.userConfirmed(0, place("개인 장소"))),
                CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()), BINDING.verifier(), null, true);
        UUID privateCard = save(privateBatch).items().getFirst().cardId();
        var providerNever = new com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV3QueryAdapter(runtime, (owner, card) -> { throw new AssertionError("Private detail queried provider"); });
        var personal = (com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository.Personal) providerNever.find(OWNER, privateCard).orElseThrow();
        assertThat(personal.place().name()).isEqualTo("개인 장소");
        assertThat(personal.sourceUrl()).isEqualTo(URL);
        assertThat(providerNever.find(OTHER, privateCard)).isEmpty();
        assertThat(inherited.findDetailV2(OWNER, privateCard)).isEmpty();
        admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now() where id=:id").param("id", privateCard).update();
        assertThat(providerNever.find(OWNER, privateCard)).isEmpty();
    }
    @Test void inclusiveLibraryCountsBeforePaginationKeepsGenericAddressAndPrivateKeywordsEmpty() {
        var provider = providerBatch(URL, "대표 소개", null, true);
        UUID kakao = save(provider).items().getFirst().cardId();
        var privateBatch = new SavedPlaceCardBatch(OWNER, provider.source(), List.of(SavedPlaceCardBatch.Selection.userConfirmed(0, place("개인 장소"))),
                CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()), BINDING.verifier(), null, true);
        UUID personal = save(privateBatch).items().getFirst().cardId();
        var library = new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(admin);
        var query = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(OWNER,null,null,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category.ALL,false,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution.ALL,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.RECENT,1,null,true);
        var count = library.count(query,null,null);
        assertThat(count.activeTotal()).isEqualTo(2); assertThat(count.counts().total()).isEqualTo(2);
        var rows = library.list(query,count.week(),null,null,2);
        assertThat(rows).hasSize(2); var privateRow = rows.stream().filter(r -> r.cardId().equals(personal)).findFirst().orElseThrow();
        assertThat(privateRow.address().kind()).isEqualTo("USER_CONFIRMED");
        assertThat(privateRow.address().displayLabel()).isEqualTo(place("개인 장소").address());
        assertThat(privateRow.address().road()).isNull(); assertThat(privateRow.address().lot()).isNull();
        assertThat(privateRow.thumbnail()).isNull(); assertThat(privateRow.displayKeywords()).isEmpty();
        assertThat(library.keywords(OWNER,personal,true).keywords()).isEmpty();
        var legacy = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(OWNER,null,null,query.category(),false,query.execution(),query.sort(),1,null);
        assertThat(library.count(legacy,null,null).activeTotal()).isEqualTo(1);
        var named = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(OWNER,null,null,query.category(),false,query.execution(),
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.NAME,1,null,true);
        var first = library.list(named,count.week(),null,null,2).getFirst();
        var continuation = library.count(named,count.week(),first.cursorPosition());
        assertThat(continuation.anchorName().display()).isEqualTo(first.displayName());
        assertThat(library.list(named,count.week(),first.cursorPosition(),continuation.anchorName(),2)).hasSize(1);
        var search = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(OWNER,"개인","개인",query.category(),false,query.execution(),query.sort(),20,null,true);
        assertThat(library.count(search,null,null).counts().total()).isEqualTo(1);
        assertThat(library.list(search,count.week(),null,null,21).getFirst().cardId()).isEqualTo(personal);
        assertThat(library.favoriteState(OWNER,personal).revision()).isEqualTo(1);
        assertThatThrownBy(() -> library.keywords(OWNER,personal))
            .isInstanceOf(com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.NotFound.class);
        var maps = new com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.JdbcSavedPlaceMapPreviewQueryAdapter(admin);
        var mapRows = maps.list(new com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest(OWNER,null,101,true));
        assertThat(mapRows).hasSize(2);
        var privatePin = mapRows.stream().filter(row -> row.cardId().equals(personal)).findFirst().orElseThrow();
        assertThat(privatePin.providerPlaceId()).isNull(); assertThat(privatePin.selectedKeywords()).isEmpty();
        assertThat(privatePin.longitude()).isEqualTo(place("개인 장소").longitude());
        assertThat(maps.list(new com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest(OWNER,null,101))).hasSize(1);
        assertThat(maps.list(new com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest(OTHER,null,101,true))).isEmpty();
        var cards = new com.pinpop.savedplacecard.infrastructure.query.libraryv2.JdbcSavedPlaceLibraryQueryAdapter(admin);
        var criteria = new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.SearchCriteria(
            com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.specification(OWNER,null),
            com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter.ALL,true);
        var cardCount = cards.count(new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest(criteria,null));
        assertThat(cardCount.counts().total()).isEqualTo(2);
        var cardRows = cards.list(new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRequest(criteria,
            com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter.ALL,cardCount.week(),null,3));
        assertThat(cardRows).hasSize(2);
        assertThat(cardRows.stream().filter(row -> row.cardId().equals(personal)).findFirst().orElseThrow().privateAddress()).isEqualTo(place("개인 장소").address());
        assertThat(kakao).isNotEqualTo(personal);
        var favoriteCommand = new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand(OWNER,personal,1,UUID.randomUUID(),true);
        assertThat(adminTransactions.<com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult>execute(status -> library.favorite(favoriteCommand)))
            .isEqualTo(new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult.Favorite(personal,true,2));
        assertThat(adminTransactions.<com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult>execute(status -> library.favorite(new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand(OTHER,personal,2,UUID.randomUUID(),true))))
            .isEqualTo(new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult.Failure(com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.FailureReason.NOT_FOUND));
        var mutationTx=new TransactionTemplate(adminTransactions.getTransactionManager());
        mutationTx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        mutationTx.setTimeout(3);
        var readTx=new TransactionTemplate(adminTransactions.getTransactionManager());readTx.setReadOnly(true);
        readTx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        readTx.setTimeout(2);
        var visits=new com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService(
            new com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore(admin),
            new com.pinpop.savedplacecard.bootstrap.visit.TransactionTemplateSavedPlaceVisitTransactions(mutationTx,readTx),ignored -> UUID.randomUUID());
        assertThat(visits.markVisited(new com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited(OTHER,personal,UUID.randomUUID())))
            .isEqualTo(new com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Failed(com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Reason.LOCATION_REQUIRED));
        assertThat(visits.markVisited(new com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited(OWNER,personal,UUID.randomUUID())))
            .isEqualTo(new com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Failed(
                com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Reason.LOCATION_REQUIRED));
        // A historical private-card visit remains visible after the v2 write cutover.
        adminTransactions.executeWithoutResult(status -> {
            var store=new com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore(admin);
            UUID request=UUID.randomUUID(), record=UUID.randomUUID(); var anchor=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            store.claim(new com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.MutationRequest(request,OWNER,personal,
                com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,new byte[32],new byte[32],anchor));
            store.insertVisitRecord(new com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord(record,OWNER,personal,anchor,
                com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord.CompletionMethod.USER_CONFIRMED,request,anchor));
        });
        var visited=library.list(query,count.week(),null,null,3).stream().filter(row -> row.cardId().equals(personal)).findFirst().orElseThrow();
        assertThat(visited.favorite()).isTrue();assertThat(visited.visitCount()).isEqualTo(1);
        long revision=library.favoriteState(OWNER,personal).revision();
        assertThat(adminTransactions.<com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult>execute(status -> library.remove(new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationCommand(OWNER,personal,revision,UUID.randomUUID(),null))))
            .isEqualTo(new com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.MutationResult.Removed(personal,revision+1));
        assertThat(library.count(query,null,null).activeTotal()).isEqualTo(1);
        assertThat(maps.list(new com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest(OWNER,null,101,true)))
            .extracting(com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ItemRecord::cardId).containsExactly(kakao);
        assertThat(cards.count(new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest(criteria,null)).counts().total()).isEqualTo(1);
    }
    @Test void chosenKeywordsUseOnlySelectedSourceWithExactByteBoundsAndSharedCollectionProjection() {
        UUID card = save(providerBatch(URL, null, keywordContext(List.of("기존 정보"), List.of()), true)).items().getFirst().cardId();
        String exact64 = "가".repeat(21) + "A";
        String over65 = "가".repeat(21) + "AB";
        String exact128 = "가".repeat(42) + "AB";
        var replacement = providerBatch(post(1), null, keywordContext(
                List.of("새 정보", "Ａ", "a", exact64), List.of(over65, exact128, "네 번째")), false);
        save(choose(replacement, comparison(replacement), SourceInformationChoice.Decision.USE_INCOMING));
        // A newer linked description cannot silently fill or replace the chosen source.
        save(providerBatch(post(2), null, keywordContext(List.of("다른 정보"), List.of()), true));
        var expected = List.of("새 정보", "Ａ", exact64, "네 번째");
        assertThat(selected(card).displayTexts()).contains(over65, exact128);
        var library = new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(admin);
        var query = new com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query(OWNER,null,null,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category.ALL,false,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution.ALL,
            com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.RECENT,20,null,true);
        var count = library.count(query,null,null);
        var row = library.list(query,count.week(),null,null,21).getFirst();
        assertThat(row.displayKeywords()).containsExactlyElementsOf(expected.subList(0,3));
        assertThat(row.keywordCount()).isEqualTo(4);
        assertThat(row.hasAdditionalKeywords()).isTrue();
        assertThat(library.keywords(OWNER,card,true).keywords()).containsExactlyElementsOf(expected);
        var maps = new com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.JdbcSavedPlaceMapPreviewQueryAdapter(admin);
        var mapService = new com.pinpop.savedplacecard.application.service.query.mappreviewv2.SavedPlaceMapPreviewQueryService(maps,
            org.mockito.Mockito.mock(com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort.class));
        var mapResult = (com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult.Listed)
            mapService.list(new com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsQuery(OWNER,null,true));
        assertThat(mapResult.page().items().getFirst().displayKeywords()).containsExactlyElementsOf(expected.subList(0,3));
        var cards = new com.pinpop.savedplacecard.infrastructure.query.libraryv2.JdbcSavedPlaceLibraryQueryAdapter(admin);
        var criteria = new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.SearchCriteria(
            com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.specification(OWNER,null),
            com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter.ALL,true);
        var cardCount = cards.count(new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest(criteria,null));
        var cardRows = cards.list(new com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRequest(criteria,
            com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter.ALL,cardCount.week(),null,21));
        assertThat(cardRows.getFirst().selectedKeywords()).containsExactlyElementsOf(expected.subList(0,3));
    }
    private static SavedPlaceCardBatch.SourceContextReference keywordContext(List<String> keywords, List<String> mentioned) {
        var reference = context("fixture");
        var evidence = java.util.Map.of("channel","CAPTION","startCodePoint",0,"endCodePoint",3);
        var projection = new java.util.LinkedHashMap<String,Object>();
        projection.put("status","AVAILABLE"); projection.put("summary",null);
        projection.put("keywords",keywords.stream().map(text -> java.util.Map.of("text",text,"evidenceRef",evidence)).toList());
        projection.put("mentionedItems",mentioned.stream().map(text -> java.util.Map.of("type","OTHER","text",text,"evidenceRef",evidence)).toList());
        projection.put("businessHours",List.of());
        admin.sql("update pinpop.source_place_contexts set place_context=cast(:context as jsonb) where source_context_snapshot_id=:id")
            .param("context",new tools.jackson.databind.ObjectMapper().writeValueAsString(projection)).param("id",reference.snapshotId()).update();
        return reference;
    }
    private static SourceInformationComparison comparison(SavedPlaceCardBatch value) {
        return transactions.execute(status -> new JdbcSourceInformationRepository(runtime).compare(value, false).getFirst());
    }
    private static SavedPlaceSourceInformation selected(UUID card) { return new JdbcSourceInformationRepository(runtime).selected(OWNER, card); }
    private static String post(int index) { return "https://www.instagram.com/p/Post_" + index + "/"; }
    private static SavedPlaceCardBatch choose(SavedPlaceCardBatch value, SourceInformationComparison current, SourceInformationChoice.Decision decision) {
        return new SavedPlaceCardBatch(value.ownerId(), value.source(), value.selections(), value.idempotencyDigest(), value.requestFingerprint(), value.sourceContextReference(), true,
                java.util.Map.of(0, new SourceInformationChoice(current.cardId(), current.revision(), decision)));
    }
    private static SavedPlaceCardBatch providerBatch(String url, String summary, SavedPlaceCardBatch.SourceContextReference reference, boolean legacy) {
        if (summary != null) reference = context(summary);
        var original = kakao(0);
        var selection = reference == null ? original : new SavedPlaceCardBatch.Selection(0,original.provider(),original.providerPlaceId(),original.providerObservedAt(),
            original.providerObservedAtEpochSecond(),1,original.placeName(),null,null,null,null,original.addressName(),null,
            original.longitude(),original.latitude(),original.placeUrl(),"느린꿈",new byte[32],"pc-1","AUTO_CONTEXT",reference);
        if (reference != null) selection = new SavedPlaceCardBatch.Selection(0,selection.provider(),selection.providerPlaceId(),selection.providerObservedAt(),
            selection.providerObservedAtEpochSecond(),1,selection.placeName(),null,null,null,null,selection.addressName(),null,
            selection.longitude(),selection.latitude(),selection.placeUrl(),"느린꿈",CanonicalSavedPlaceDigests.observation(selection),"pc-1","AUTO_CONTEXT",reference);
        return new SavedPlaceCardBatch(OWNER,new SavedPlaceCardBatch.Source(url,"INSTAGRAM","POST",null),List.of(selection),
                CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()),
                legacy ? CanonicalSavedPlaceDigests.batchFingerprintV4(new SavedPlaceCardBatch.Source(url,"INSTAGRAM","POST",null),List.of(selection)) : BINDING.verifier(), null, !legacy);
    }
    private static SavedPlaceCardBatch.SourceContextReference context(String summary) {
        UUID snapshot = UUID.randomUUID();
        byte[] digest = CanonicalSavedPlaceDigests.idempotency(snapshot.toString());
        admin.sql("""
            insert into pinpop.source_context_snapshots (id, source_content_sha256, extraction_contract_sha256, extraction_output_sha256,
              schema_version, model_id, profile_version, policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
              context_extraction, collection_context, source_presentation, shared_place_claims, recorded_at)
            values (:id,:digest,:digest,:digest,'source-context-snapshot.v1','gemini-3.5-flash-lite','gemini-place-collection-context-v2',
              'caption-source-presentation-and-place-context-v2',:digest,:digest,'place-context-mapper-v2',
              '{"status":"SUCCEEDED","reasonCode":null,"retryable":false,"warningCodes":[],"counts":{"rawPlaceItemCount":1,"namedPlaceCount":1,"duplicatePlaceCount":0,"evidenceMismatchFieldCount":0}}'::jsonb,
              '{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
              '{"status":"NOT_STATED","title":{"value":null,"evidenceRefs":[]},"tags":[]}'::jsonb,'[]'::jsonb,now())
            """).param("id",snapshot).param("digest",digest).update();
        admin.sql("""
            insert into pinpop.source_place_contexts (source_context_snapshot_id, place_context_id, place_ordinal, identity_context, place_context)
            values (:id,'pc-1',1,
              '{"placeName":{"value":"느린꿈","evidenceRef":{"channel":"CAPTION","startCodePoint":0,"endCodePoint":3},"warningCodes":[]},"branchHint":{"value":null,"evidenceRef":null,"warningCodes":[]},"regionHint":{"value":null,"evidenceRef":null,"warningCodes":[]},"addressHint":{"value":null,"evidenceRef":null,"warningCodes":[]},"contextHint":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
              jsonb_build_object('status','AVAILABLE','summary',jsonb_build_object('text',cast(:summary as text),'evidenceRefs','[{"channel":"CAPTION","startCodePoint":0,"endCodePoint":3}]'::jsonb),
                'keywords','[]'::jsonb,'mentionedItems','[]'::jsonb,'businessHours','[]'::jsonb))
            """).param("id",snapshot).param("summary",summary).update();
        return new SavedPlaceCardBatch.SourceContextReference(snapshot,digest,digest,digest);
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
