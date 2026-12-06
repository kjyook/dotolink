package com.pinpop.community.application.service;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Author;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Avatar;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Place;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Post;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Reactions;
import com.pinpop.community.application.port.out.CommunityDegradation;
import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.application.port.out.CommunityTransactions;
import com.pinpop.community.domain.CommunityText;
import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Public projections shared by feed, detail, BEST and comments: pseudonymous authors, allowlisted place facts and counts
 * read from rows. Cross-module calls run outside community transactions. Reads degrade instead of failing (R4/R5): an
 * author lookup failure renders every author as {@link CommunityAuthorUseCase#ANONYMOUS} (keeping {@code isMe}), a projection
 * failure renders the batch as tombstones and a saved-state failure as {@code savedByMe=false}. Degrading only narrows what is shown.
 */
final class CommunityAssembler {
    private static final long CROSS_MODULE_BUDGET_NANOS = 4_000_000_000L;
    private final CommunityStore store;
    private final CommunityTransactions transactions;
    private final CommunityAuthorUseCase authors;
    private final SharedPlaceUseCase places;
    private final CommunityDegradation degradation;

    CommunityAssembler(CommunityStore store, CommunityTransactions transactions, CommunityAuthorUseCase authors, SharedPlaceUseCase places,
            CommunityDegradation degradation) {
        this.store = store; this.transactions = transactions; this.authors = authors; this.places = places; this.degradation = degradation;
    }

    private record Related(Map<UUID, List<UUID>> places, Map<UUID, CommunityStore.Reactions> reactions, Map<UUID, Long> comments) { }

    List<Post> posts(UUID viewer, List<CommunityStore.PostRow> rows, boolean preview) {
        if (rows.isEmpty()) return List.of();
        var ids = rows.stream().map(CommunityStore.PostRow::id).toList();
        var related = transactions.read(() -> new Related(store.places(ids), store.reactions(viewer, ids), store.commentCounts(ids)));
        var refs = new LinkedHashSet<SharedPlaceUseCase.PlaceRef>();
        related.places().values().forEach(list -> list.forEach(id -> refs.add(new SharedPlaceUseCase.PlaceRef(id))));
        var projections = refs.isEmpty() ? Map.<SharedPlaceUseCase.PlaceRef, SharedPlaceUseCase.Projection>of() : projections(viewer, refs);
        var available = refs.stream().filter(ref -> projections.getOrDefault(ref, SharedPlaceUseCase.Projection.TOMBSTONE).available()).toList();
        Set<SharedPlaceUseCase.PlaceRef> saved = available.isEmpty() ? Set.of() : saved(viewer, available);
        var names = authors(viewer, rows.stream().map(CommunityStore.PostRow::authorId).toList());
        var result = new ArrayList<Post>(rows.size());
        for (var row : rows) {
            var placeViews = new ArrayList<Place>();
            var placeIds = related.places().getOrDefault(row.id(), List.of());
            for (int i = 0; i < placeIds.size(); i++) {
                var ref = new SharedPlaceUseCase.PlaceRef(placeIds.get(i));
                placeViews.add(place(i, projections.get(ref), saved.contains(ref)));
            }
            var reactions = related.reactions().getOrDefault(row.id(), CommunityStore.Reactions.NONE);
            result.add(new Post(row.id(), row.topic(), preview ? CommunityText.preview(row.body()) : row.body(),
                preview && CommunityText.truncated(row.body()), names.get(row.authorId()), placeViews,
                reactions(reactions), related.comments().getOrDefault(row.id(), 0L), row.createdAt(), row.editedAt(), row.revision(),
                "HIDDEN".equals(row.moderationState())));
        }
        return List.copyOf(result);
    }

    /**
     * Pseudonymous author views for the given owners; unknown owners, and every owner when the lookup fails, render as
     * {@link CommunityAuthorUseCase#ANONYMOUS} without an avatar while {@code isMe} still follows the principal.
     */
    Map<UUID, Author> authors(UUID viewer, Collection<UUID> owners) {
        var distinct = List.copyOf(new LinkedHashSet<>(owners));
        Map<UUID, CommunityAuthorUseCase.Author> names;
        try { names = authors.lookup(distinct); }
        catch (RuntimeException unavailable) {
            degradation.record(CommunityDegradation.Reason.AUTHOR_LOOKUP);
            names = Map.of();
        }
        var result = new java.util.LinkedHashMap<UUID, Author>();
        for (UUID owner : distinct) {
            var name = names == null ? null : names.get(owner);
            result.put(owner, name == null ? new Author(CommunityAuthorUseCase.ANONYMOUS, null, owner.equals(viewer))
                : new Author(name.displayName(), avatar(name), owner.equals(viewer)));
        }
        return result;
    }

    /** Current place projections; any failure renders the whole batch as tombstones. Photo-lease skips are counted. */
    Map<SharedPlaceUseCase.PlaceRef, SharedPlaceUseCase.Projection> projections(UUID viewer, Collection<SharedPlaceUseCase.PlaceRef> refs) {
        try {
            var result = places.project(viewer, refs, deadline(), () -> degradation.record(CommunityDegradation.Reason.PLACE_PHOTO));
            return result == null ? Map.of() : result;
        } catch (RuntimeException unavailable) {
            degradation.record(CommunityDegradation.Reason.PLACE_PROJECTION);
            return Map.of();
        }
    }

    private Set<SharedPlaceUseCase.PlaceRef> saved(UUID viewer, Collection<SharedPlaceUseCase.PlaceRef> refs) {
        try {
            var result = places.savedRefs(viewer, refs, deadline());
            return result == null ? Set.of() : result;
        } catch (RuntimeException unavailable) {
            degradation.record(CommunityDegradation.Reason.PLACE_SAVED);
            return Set.of();
        }
    }

    Runnable photoSkipped() { return () -> degradation.record(CommunityDegradation.Reason.PLACE_PHOTO); }

    static Reactions reactions(CommunityStore.Reactions counts) {
        return new Reactions(counts.like(), counts.likeMine(), counts.wantToGo(), counts.wantToGoMine());
    }

    static Place place(int position, SharedPlaceUseCase.Projection projection, boolean saved) {
        if (projection == null || !projection.available()) return new Place(position, false, null, null, null, false, false);
        return new Place(position, true, projection.name(), projection.categoryLabel(), projection.regionLabel(), projection.thumbnailAvailable(), saved);
    }

    static Avatar avatar(CommunityAuthorUseCase.Author author) {
        return author.bodyId() == null ? null : new Avatar(author.bodyId(), author.outfitId());
    }

    static <T> T shared(Supplier<T> work) {
        try { return work.get(); }
        catch (SharedPlaceUseCase.Rejected rejected) {
            throw new CommunityFailure(switch (rejected.code()) {
                case REQUEST_INVALID -> CommunityFailure.Code.INVALID_REQUEST;
                case NOT_SHAREABLE -> CommunityFailure.Code.PLACE_NOT_SHAREABLE;
                case PLACE_UNAVAILABLE -> CommunityFailure.Code.PLACE_UNAVAILABLE;
                case IDEMPOTENCY_CONFLICT -> CommunityFailure.Code.IDEMPOTENCY_KEY_REUSED;
                case UNAVAILABLE -> CommunityFailure.Code.TEMPORARILY_UNAVAILABLE;
            });
        }
    }

    /** Writes never degrade: a failed {@code ensure} rejects before commit and the same requestId can be retried. */
    static <T> T author(Supplier<T> work) {
        try { return work.get(); }
        catch (CommunityFailure failure) { throw failure; }
        catch (RuntimeException unavailable) { throw new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE); }
    }

    static long deadline() { return System.nanoTime() + CROSS_MODULE_BUDGET_NANOS; }
}
