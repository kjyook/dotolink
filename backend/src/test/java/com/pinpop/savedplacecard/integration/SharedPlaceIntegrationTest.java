package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SharedPlaceService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcSharedPlaceStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Real neutral save path on V55: one member's saved public place is projected, saved and replayed for another member. */
class SharedPlaceIntegrationTest {
    static MapVisitPostgresFixture database;
    final AtomicInteger saveEvents = new AtomicInteger();

    @BeforeAll static void start() throws Exception { database = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage()); }
    @AfterAll static void stop() { if (database != null) database.close(); }

    SharedPlaceUseCase service(NaverMapSaveIntegrationTest.Flow flow) {
        return service(flow, (epoch, ids) -> new ReadSharedEnrichmentUseCase.Batch(Instant.now(), Map.of()), new ReadSharedImageObjectUseCase() {
            @Override public boolean ready() { return false; }
            @Override public byte[] read(UUID image, String version, Duration remaining) { throw new IllegalStateException(); }
        });
    }

    SharedPlaceUseCase service(NaverMapSaveIntegrationTest.Flow flow, ReadSharedEnrichmentUseCase photos, ReadSharedImageObjectUseCase objects) {
        RecordMyHomeActivityUseCase activities = new RecordMyHomeActivityUseCase() {
            @Override public void prepareOwner(UUID owner) { }
            @Override public void recordNeutral(NeutralActivity activity) { if (activity.kind() == Kind.SAVE) saveEvents.incrementAndGet(); }
            @Override public void record(Activity activity) { }
        };
        return new SharedPlaceService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(database.runtimeData)),
            new JdbcNeutralPlacePersistenceStore(database.jdbc), new JdbcSharedPlaceStore(database.jdbc), flow.access, flow.identities, activities,
            ScheduleNeutralEnrichmentUseCase.disabled(), photos, objects, () -> true);
    }

    static long deadline() { return System.nanoTime() + 10_000_000_000L; }

    @Test void authorAttachesTheirPublicPlaceAndAnotherMemberSeesSavesAndReplays() throws Exception {
        try (var author = new NaverMapSaveIntegrationTest.Flow(database, true, null, false);
             var viewer = new NaverMapSaveIntegrationTest.Flow(database, false, author.configuredProfiles, false)) {
            var search = author.search();
            var candidate = (NaverPlaceCandidate) search.results().getFirst();
            var saved = author.save(author.compose(search, candidate), candidate, UUID.randomUUID().toString());
            assertThat(saved.outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
            var sharing = service(author);

            var page = sharing.attachable(author.owner, null, deadline());
            assertThat(page.items()).hasSize(1);
            var attachable = page.items().getFirst();
            assertThat(attachable.cardId()).isEqualTo(saved.cardId());
            assertThat(attachable.shareable()).isTrue();
            assertThat(attachable.reason()).isNull();
            assertThat(attachable.regionLabel()).isEqualTo("서울 중구");
            assertThat(attachable.categoryLabel()).isEqualTo("카페");
            assertThat(sharing.attachableCard(author.owner, saved.cardId(), deadline())).contains(attachable);
            assertThat(sharing.attachableCard(viewer.owner, saved.cardId(), deadline())).isEmpty();

            var refs = sharing.resolveForAttachment(author.owner, List.of(saved.cardId()), deadline());
            assertThat(refs).hasSize(1);
            assertThatThrownBy(() -> sharing.resolveForAttachment(viewer.owner, List.of(saved.cardId()), deadline()))
                .isInstanceOfSatisfying(SharedPlaceUseCase.Rejected.class, r -> assertThat(r.code()).isEqualTo(SharedPlaceUseCase.Code.NOT_SHAREABLE));

            var ref = refs.getFirst();
            var unknown = new SharedPlaceUseCase.PlaceRef(UUID.nameUUIDFromBytes(new byte[] { 1 }));
            var projected = service(viewer).project(viewer.owner, List.of(ref, unknown), deadline());
            assertThat(projected.get(ref).available()).isTrue();
            assertThat(projected.get(ref).name()).isEqualTo("샘플카페");
            assertThat(projected.get(ref).regionLabel()).isEqualTo("서울 중구");
            assertThat(projected.get(unknown)).isEqualTo(SharedPlaceUseCase.Projection.TOMBSTONE);
            assertThat(service(viewer).savedRefs(viewer.owner, List.of(ref), deadline())).isEmpty();
            assertThat(service(author).savedRefs(author.owner, List.of(ref), deadline())).containsExactly(ref);

            long cardsBefore = database.count("user_place_cards");
            String key = UUID.randomUUID().toString();
            var created = service(viewer).saveShared(viewer.owner, ref, key, deadline());
            assertThat(created.created()).isTrue();
            assertThat(created.cardId()).isNotEqualTo(saved.cardId());
            assertThat(database.count("user_place_cards")).isEqualTo(cardsBefore + 1);
            assertThat(saveEvents).hasValue(1);
            assertThat(service(viewer).saveShared(viewer.owner, ref, key, deadline())).isEqualTo(created);
            String heldKey = UUID.randomUUID().toString();
            assertThat(service(viewer).saveShared(viewer.owner, ref, heldKey, deadline()))
                .isEqualTo(new SharedPlaceUseCase.Saved(created.cardId(), false));
            // The ALREADY_SAVED result is a stored terminal: a retry with the same key replays it even after the card is removed.
            database.admin.sql("UPDATE pinpop.user_place_cards SET storage_state='REMOVED', removed_at=now(), is_favorite=false WHERE id=:id").param("id", created.cardId()).update();
            assertThat(service(viewer).saveShared(viewer.owner, ref, heldKey, deadline())).isEqualTo(new SharedPlaceUseCase.Saved(created.cardId(), false));
            database.admin.sql("UPDATE pinpop.user_place_cards SET storage_state='ACTIVE', removed_at=null WHERE id=:id").param("id", created.cardId()).update();
            assertThat(database.count("user_place_cards")).isEqualTo(cardsBefore + 1);
            assertThat(service(viewer).savedRefs(viewer.owner, List.of(ref), deadline())).containsExactly(ref);
            var own = viewer.reader.read(viewer.owner, created.cardId(), deadline()).orElseThrow();
            assertThat(own.observation().name()).isEqualTo("샘플카페");
            assertThatThrownBy(() -> service(viewer).saveShared(viewer.owner, unknown, UUID.randomUUID().toString(), deadline()))
                .isInstanceOfSatisfying(SharedPlaceUseCase.Rejected.class, r -> assertThat(r.code()).isEqualTo(SharedPlaceUseCase.Code.PLACE_UNAVAILABLE));
            assertThatThrownBy(() -> service(viewer).saveShared(viewer.owner, ref, "not-a-uuid", deadline()))
                .isInstanceOfSatisfying(SharedPlaceUseCase.Rejected.class, r -> assertThat(r.code()).isEqualTo(SharedPlaceUseCase.Code.REQUEST_INVALID));

            // Withdrawn shared-projection rights turn the projection into a tombstone and make the card unshareable.
            viewer.profiles.set(Map.of());
            author.profiles.set(Map.of());
            assertThat(service(viewer).project(viewer.owner, List.of(ref), deadline()).get(ref)).isEqualTo(SharedPlaceUseCase.Projection.TOMBSTONE);
            assertThat(service(author).attachable(author.owner, null, deadline()).items().getFirst().shareable()).isFalse();
        }
    }

    /**
     * Photo read leases behave like {@code JdbcSharedEnrichmentStore}: two per instance, and a saturated lease throws. A read that
     * cannot get one within 250 ms keeps the rights decision and facts and only drops the photo; the image path stays a failure.
     */
    @Test void saturatedPhotoLeasesDropOnlyPhotosAndConcurrentReadsAllAnswer() throws Exception {
        try (var author = new NaverMapSaveIntegrationTest.Flow(database, true, null, false);
             var viewer = new NaverMapSaveIntegrationTest.Flow(database, false, author.configuredProfiles, false)) {
            var search = author.search();
            var candidate = (NaverPlaceCandidate) search.results().getFirst();
            var saved = author.save(author.compose(search, candidate), candidate, UUID.randomUUID().toString());
            var ref = service(author).resolveForAttachment(author.owner, List.of(saved.cardId()), deadline()).getFirst();
            var photos = new LeasedPhotos();
            var objects = new ReadSharedImageObjectUseCase() {
                @Override public boolean ready() { return true; }
                @Override public byte[] read(UUID image, String version, Duration remaining) { return new byte[] { 1, 2, 3 }; }
            };
            var sharing = service(viewer, photos, objects);
            var skipped = new AtomicInteger();

            // A free lease shows the photo.
            assertThat(sharing.project(viewer.owner, List.of(ref), deadline(), skipped::incrementAndGet).get(ref).thumbnailAvailable()).isTrue();
            assertThat(skipped).hasValue(0);

            // Both leases held elsewhere: the projection keeps its facts and drops only the photo after a bounded wait.
            var held = List.of(photos.beginRead(), photos.beginRead());
            long started = System.nanoTime();
            var degraded = sharing.project(viewer.owner, List.of(ref), deadline(), skipped::incrementAndGet).get(ref);
            long waitedMillis = (System.nanoTime() - started) / 1_000_000L;
            assertThat(degraded.available()).isTrue();
            assertThat(degraded.name()).isEqualTo("샘플카페");
            assertThat(degraded.regionLabel()).isEqualTo("서울 중구");
            assertThat(degraded.thumbnailAvailable()).isFalse();
            assertThat(skipped).hasValue(1);
            assertThat(waitedMillis).isLessThan(2_000L);
            var attachable = service(author, photos, objects).attachable(author.owner, null, deadline(), skipped::incrementAndGet).items().getFirst();
            assertThat(attachable.shareable()).isTrue();
            assertThat(attachable.thumbnailAvailable()).isFalse();
            assertThat(service(author, photos, objects).attachableCard(author.owner, saved.cardId(), deadline(), skipped::incrementAndGet).orElseThrow()
                .thumbnailAvailable()).isFalse();
            assertThat(skipped).hasValue(3);
            // The image path itself needs a lease and fails retryably instead of serving without the re-check.
            assertThatThrownBy(() -> sharing.representativeImage(viewer.owner, ref, deadline()))
                .isInstanceOfSatisfying(SharedPlaceUseCase.Rejected.class, r -> assertThat(r.code()).isEqualTo(SharedPlaceUseCase.Code.UNAVAILABLE));
            held.forEach(ReadSharedEnrichmentUseCase.ReadLease::close);
            assertThat(sharing.representativeImage(viewer.owner, ref, deadline())).isPresent();

            // Four concurrent reads on two leases: the two holders block inside the photo read, the other two answer without photos.
            photos.hold = new java.util.concurrent.CountDownLatch(1);
            var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                var futures = new java.util.ArrayList<java.util.concurrent.Future<SharedPlaceUseCase.Projection>>();
                var concurrentSkips = new AtomicInteger();
                for (int i = 0; i < 4; i++)
                    futures.add(pool.submit(() -> sharing.project(viewer.owner, List.of(ref), deadline(), concurrentSkips::incrementAndGet).get(ref)));
                long until = System.nanoTime() + 10_000_000_000L;
                while (concurrentSkips.get() < 2 && System.nanoTime() < until) Thread.onSpinWait();
                photos.hold.countDown();
                var results = new java.util.ArrayList<SharedPlaceUseCase.Projection>();
                for (var future : futures) results.add(future.get(10, java.util.concurrent.TimeUnit.SECONDS));
                assertThat(results).allSatisfy(result -> {
                    assertThat(result.available()).isTrue();
                    assertThat(result.name()).isEqualTo("샘플카페");
                });
                assertThat(results.stream().filter(SharedPlaceUseCase.Projection::thumbnailAvailable)).hasSize(2);
                assertThat(concurrentSkips).hasValue(2);
                assertThat(photos.leases.availablePermits()).isEqualTo(2);
            } finally { pool.shutdownNow(); }
        }
    }

    /** Two leases per instance; a saturated lease throws like the shared-enrichment store. Every place has one current photo. */
    static final class LeasedPhotos implements ReadSharedEnrichmentUseCase {
        final java.util.concurrent.Semaphore leases = new java.util.concurrent.Semaphore(2);
        volatile java.util.concurrent.CountDownLatch hold;

        @Override public ReadLease beginRead() {
            if (!leases.tryAcquire()) throw new IllegalStateException("shared read saturated");
            var closed = new java.util.concurrent.atomic.AtomicBoolean();
            return () -> { if (closed.compareAndSet(false, true)) leases.release(); };
        }

        @Override public Batch read(UUID epoch, List<UUID> ids) {
            var latch = hold;
            if (latch != null) {
                try { latch.await(10, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
            var contents = new java.util.LinkedHashMap<UUID, Content>();
            for (UUID id : ids) contents.put(id, new Content(id, UUID.randomUUID(), "1", "1", "FRESH", "READY", "READY", null, null, null, null, null, null,
                List.of(new Image(UUID.nameUUIDFromBytes(id.toString().getBytes()), 10, 10, 0, null, "v1")), null, null));
            return new Batch(Instant.now(), contents);
        }
    }

    @Test void privateAndUserConfirmedCardsAreListedWithReasonsButNeverShareable() throws Exception {
        try (var owner = new NaverMapSaveIntegrationTest.Flow(database, true, null, false)) {
            UUID card = UUID.randomUUID(), source = UUID.randomUUID();
            database.adminTx.executeWithoutResult(status -> {
                database.admin.sql("set constraints all deferred").update();
                database.admin.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,'INSTAGRAM','https://www.instagram.com/p/private/','POST')")
                    .param("id", source).param("owner", owner.owner).update();
                database.admin.sql("insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at) values(:id,:owner,'ACTIVE',:source,now(),now(),now(),1,'USER_CONFIRMED',:id,'직접 등록','서울특별시 마포구 양화로 1','127.000000000000000','37.000000000000000',now())")
                    .param("id", card).param("owner", owner.owner).param("source", source).update();
                database.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin) values(:id,:source,:owner,now(),'{\"schemaVersion\":\"saved-place-card-source-annotation.v3\",\"origin\":\"USER_CONFIRMED\"}','USER_CONFIRMED')")
                    .param("id", card).param("source", source).param("owner", owner.owner).update();
            });
            var page = service(owner).attachable(owner.owner, null, deadline());
            assertThat(page.items()).hasSize(1);
            var item = page.items().getFirst();
            assertThat(item.shareable()).isFalse();
            assertThat(item.reason()).isEqualTo(SharedPlaceUseCase.Reason.USER_CONFIRMED);
            assertThat(item.regionLabel()).isEqualTo("서울 마포구");
            assertThatThrownBy(() -> service(owner).resolveForAttachment(owner.owner, List.of(card), deadline()))
                .isInstanceOfSatisfying(SharedPlaceUseCase.Rejected.class, r -> assertThat(r.code()).isEqualTo(SharedPlaceUseCase.Code.NOT_SHAREABLE));
            assertThatThrownBy(() -> service(owner).attachable(owner.owner, "bad", deadline()))
                .isInstanceOfSatisfying(SharedPlaceUseCase.Rejected.class, r -> assertThat(r.code()).isEqualTo(SharedPlaceUseCase.Code.REQUEST_INVALID));
        }
    }
}
