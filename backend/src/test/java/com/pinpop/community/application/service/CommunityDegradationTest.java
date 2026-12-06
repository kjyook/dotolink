package com.pinpop.community.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import com.pinpop.community.application.port.out.CommunityDegradation;
import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.application.port.out.CommunityTransactions;
import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** R1/R4/R5/R6 at the application boundary: zero-place writes skip the sharing port and reads degrade instead of failing. */
class CommunityDegradationTest {
    static final Instant NOW = Instant.parse("2026-11-22T01:00:00Z");
    final UUID viewer = UUID.randomUUID();
    final UUID author = UUID.randomUUID();
    final UUID postId = UUID.randomUUID();
    final UUID placeA = UUID.randomUUID();
    final UUID placeB = UUID.randomUUID();
    final List<CommunityDegradation.Reason> recorded = new CopyOnWriteArrayList<>();
    final AtomicInteger writes = new AtomicInteger();
    final List<List<UUID>> inserted = new ArrayList<>();
    final Places places = new Places();
    final Authors authors = new Authors();

    @Test void zeroPlacePostNeverCallsTheSharingPortAndWritesNoPlaceRows() {
        var service = service();
        var stored = service.create(viewer, UUID.randomUUID(), "FREE", "장소 없이 씀", List.of());
        assertThat(stored.status()).isEqualTo(201);
        assertThat(places.calls).hasValue(0);
        assertThat(inserted).containsExactly(List.of());
        assertThatThrownBy(() -> service.create(viewer, UUID.randomUUID(), "FREE", "x", List.of(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))).isInstanceOfSatisfying(CommunityFailure.class,
                f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.INVALID_REQUEST));
        UUID card = UUID.randomUUID();
        assertThatThrownBy(() -> service.create(viewer, UUID.randomUUID(), "FREE", "x", List.of(card, card)))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.INVALID_REQUEST));
        assertThat(places.calls).hasValue(0);
    }

    @Test void ensureFailureRejectsTheWriteRetryablyBeforeAnyTransaction() {
        authors.ensureFailure.set(new CommunityAuthorUseCase.Unavailable());
        assertThatThrownBy(() -> service().create(viewer, UUID.randomUUID(), "FREE", "x", List.of()))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> {
                assertThat(f.code()).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE);
                assertThat(f.code().status()).isEqualTo(503);
                assertThat(f.code().retryable()).isTrue();
            });
        authors.ensureFailure.set(new IllegalStateException("db down"));
        assertThatThrownBy(() -> service().create(viewer, UUID.randomUUID(), "FREE", "x", List.of()))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE));
        assertThat(writes).hasValue(0);
    }

    @Test void authorLookupFailureRendersAnonymousAuthorsAndKeepsIsMe() {
        authors.lookupFailure.set(new CommunityAuthorUseCase.Unavailable());
        var mine = service().detail(author, postId).post().author();
        assertThat(mine.displayName()).isEqualTo(CommunityAuthorUseCase.ANONYMOUS);
        assertThat(mine.avatar()).isNull();
        assertThat(mine.me()).isTrue();
        var theirs = service().feed(viewer, null, null).items().getFirst().author();
        assertThat(theirs.displayName()).isEqualTo(CommunityAuthorUseCase.ANONYMOUS);
        assertThat(theirs.me()).isFalse();
        assertThat(recorded).containsOnly(CommunityDegradation.Reason.AUTHOR_LOOKUP);
        authors.lookupFailure.set(null);
        var named = service().detail(viewer, postId).post().author();
        assertThat(named.displayName()).isEqualTo("용감한 수달 #0042");
        assertThat(named.avatar()).isNotNull();
    }

    @Test void projectionFailureTombstonesTheBatchAndSavedFailureClearsSavedByMe() {
        for (RuntimeException failure : List.of(new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.UNAVAILABLE), new IllegalStateException("x"))) {
            recorded.clear();
            places.projectFailure.set(failure);
            var shown = service().detail(viewer, postId).post().places();
            assertThat(shown).hasSize(2).allSatisfy(place -> {
                assertThat(place.available()).isFalse();
                assertThat(place.name()).isNull();
                assertThat(place.categoryLabel()).isNull();
                assertThat(place.regionLabel()).isNull();
                assertThat(place.thumbnailAvailable()).isFalse();
                assertThat(place.savedByMe()).isFalse();
            });
            assertThat(shown.stream().map(CommunityPostUseCase.Place::position)).containsExactly(0, 1);
            assertThat(recorded).containsExactly(CommunityDegradation.Reason.PLACE_PROJECTION);
        }
        places.projectFailure.set(null);
        recorded.clear();
        places.savedFailure.set(new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.UNAVAILABLE));
        var kept = service().detail(viewer, postId).post().places();
        assertThat(kept).allSatisfy(place -> {
            assertThat(place.available()).isTrue();
            assertThat(place.name()).isEqualTo("샘플");
            assertThat(place.savedByMe()).isFalse();
        });
        assertThat(recorded).containsExactly(CommunityDegradation.Reason.PLACE_SAVED);
        places.savedFailure.set(null);
        assertThat(service().detail(viewer, postId).post().places().getFirst().savedByMe()).isTrue();
    }

    @Test void photoLeaseSkipsAreCountedWithoutChangingTheAnswer() {
        places.skipPhotos = true;
        var shown = service().detail(viewer, postId).post().places();
        assertThat(shown).allSatisfy(place -> {
            assertThat(place.available()).isTrue();
            assertThat(place.thumbnailAvailable()).isFalse();
        });
        service().attachable(viewer, null);
        assertThat(recorded).containsExactly(CommunityDegradation.Reason.PLACE_PHOTO, CommunityDegradation.Reason.PLACE_PHOTO);
    }

    @Test void sharingFailuresOutsideReadsMapToTheRetryableCodeAndKeepExistingMappings() {
        assertThat(code(SharedPlaceUseCase.Code.UNAVAILABLE)).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE);
        assertThat(code(SharedPlaceUseCase.Code.REQUEST_INVALID)).isEqualTo(CommunityFailure.Code.INVALID_REQUEST);
        assertThat(code(SharedPlaceUseCase.Code.NOT_SHAREABLE)).isEqualTo(CommunityFailure.Code.PLACE_NOT_SHAREABLE);
        assertThat(code(SharedPlaceUseCase.Code.PLACE_UNAVAILABLE)).isEqualTo(CommunityFailure.Code.PLACE_UNAVAILABLE);
        assertThat(code(SharedPlaceUseCase.Code.IDEMPOTENCY_CONFLICT)).isEqualTo(CommunityFailure.Code.IDEMPOTENCY_KEY_REUSED);
        places.attachableFailure.set(new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.UNAVAILABLE));
        assertThatThrownBy(() -> service().attachable(viewer, null))
            .isInstanceOfSatisfying(CommunityFailure.class, f -> assertThat(f.code()).isEqualTo(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE));
    }

    static CommunityFailure.Code code(SharedPlaceUseCase.Code code) {
        try { CommunityAssembler.shared(() -> { throw new SharedPlaceUseCase.Rejected(code); }); }
        catch (CommunityFailure failure) { return failure.code(); }
        throw new AssertionError("expected a failure");
    }

    CommunityPostService service() {
        CommunityTransactions transactions = new CommunityTransactions() {
            @Override public <T> T write(Supplier<T> work) { writes.incrementAndGet(); return work.get(); }
            @Override public <T> T read(Supplier<T> work) { return work.get(); }
        };
        return new CommunityPostService(store(), transactions, authors, places, detail -> new byte[] { 1 }, recorded::add);
    }

    @SuppressWarnings("unchecked")
    CommunityStore store() {
        var row = new CommunityStore.PostRow(postId, author, "FOOD", "본문", "VISIBLE", 1, NOW, null);
        return (CommunityStore) Proxy.newProxyInstance(CommunityStore.class.getClassLoader(), new Class<?>[] {CommunityStore.class}, (proxy, method, args) ->
            switch (method.getName()) {
                case "now" -> NOW;
                case "receipt" -> Optional.empty();
                case "postWindow" -> new CommunityStore.Window(0, null, 0, null);
                case "insertPost" -> { inserted.add(List.copyOf((List<UUID>) args[4])); yield null; }
                case "feed" -> List.of(row);
                case "visiblePost" -> Optional.of(row);
                case "places" -> Map.of(postId, List.of(placeA, placeB));
                case "reactions" -> Map.of();
                case "commentCounts" -> Map.of();
                case "toString" -> "store";
                default -> null;
            });
    }

    final class Authors implements CommunityAuthorUseCase {
        final AtomicReference<RuntimeException> ensureFailure = new AtomicReference<>();
        final AtomicReference<RuntimeException> lookupFailure = new AtomicReference<>();
        @Override public boolean ready() { return true; }
        @Override public Author ensure(UUID owner) {
            if (ensureFailure.get() != null) throw ensureFailure.get();
            return new Author("용감한 수달 #0042", "body.acorn", null);
        }
        @Override public Map<UUID, Author> lookup(Collection<UUID> owners) {
            if (lookupFailure.get() != null) throw lookupFailure.get();
            return Map.of(author, new Author("용감한 수달 #0042", "body.acorn", null));
        }
    }

    final class Places implements SharedPlaceUseCase {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<RuntimeException> projectFailure = new AtomicReference<>();
        final AtomicReference<RuntimeException> savedFailure = new AtomicReference<>();
        final AtomicReference<RuntimeException> attachableFailure = new AtomicReference<>();
        volatile boolean skipPhotos;

        @Override public AttachablePage attachable(UUID owner, String cursor, long deadline) { return attachable(owner, cursor, deadline, () -> { }); }
        @Override public AttachablePage attachable(UUID owner, String cursor, long deadline, Runnable photoSkipped) {
            calls.incrementAndGet();
            if (attachableFailure.get() != null) throw attachableFailure.get();
            if (skipPhotos) photoSkipped.run();
            return new AttachablePage(List.of(), null);
        }
        @Override public Optional<Attachable> attachableCard(UUID owner, UUID cardId, long deadline) { calls.incrementAndGet(); return Optional.empty(); }
        @Override public List<PlaceRef> resolveForAttachment(UUID owner, List<UUID> cardIds, long deadline) {
            calls.incrementAndGet();
            return cardIds.stream().map(card -> new PlaceRef(UUID.randomUUID())).toList();
        }
        @Override public Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadline) { return project(viewer, refs, deadline, () -> { }); }
        @Override public Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadline, Runnable photoSkipped) {
            calls.incrementAndGet();
            if (projectFailure.get() != null) throw projectFailure.get();
            if (skipPhotos) photoSkipped.run();
            var result = new java.util.LinkedHashMap<PlaceRef, Projection>();
            for (var ref : refs) result.put(ref, new Projection(true, "샘플", "카페", "서울 마포구", !skipPhotos));
            return result;
        }
        @Override public Set<PlaceRef> savedRefs(UUID viewer, Collection<PlaceRef> refs, long deadline) {
            calls.incrementAndGet();
            if (savedFailure.get() != null) throw savedFailure.get();
            return Set.copyOf(refs);
        }
        @Override public Saved saveShared(UUID viewer, PlaceRef ref, String key, long deadline) { calls.incrementAndGet(); return new Saved(UUID.randomUUID(), true); }
        @Override public Optional<Image> representativeImage(UUID viewer, PlaceRef ref, long deadline) { calls.incrementAndGet(); return Optional.empty(); }
    }
}
