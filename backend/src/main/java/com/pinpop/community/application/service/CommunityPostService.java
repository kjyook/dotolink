package com.pinpop.community.application.service;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPlaceImageUseCase;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import com.pinpop.community.application.port.out.CommunityDegradation;
import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.application.port.out.CommunityTransactions;
import com.pinpop.community.domain.CommunityText;
import com.pinpop.community.domain.CommunityTopic;
import com.pinpop.community.domain.FeedCursor;
import com.pinpop.community.domain.RateLimit;
import static com.pinpop.community.application.service.CommunityAssembler.*;
import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Place stories with zero to five places. Writes resolve shareable places (none for a post without places) and the author
 * pseudonym before one short owner-locked transaction;
 * reads assemble public projections only (opaque post IDs, pseudonyms, allowlisted place facts) and count reactions and
 * comments from rows at read time.
 */
public final class CommunityPostService implements CommunityPostUseCase, CommunityPlaceImageUseCase {
    static final int FEED_PAGE = 20;
    static final int MAX_PLACES = 5;
    static final String CREATE = "POST_CREATE";

    private final CommunityStore store;
    private final CommunityTransactions transactions;
    private final CommunityAuthorUseCase authors;
    private final SharedPlaceUseCase places;
    private final Function<Detail, byte[]> created;
    private final CommunityAssembler assembler;

    public CommunityPostService(CommunityStore store, CommunityTransactions transactions, CommunityAuthorUseCase authors,
            SharedPlaceUseCase places, Function<Detail, byte[]> created) {
        this(store, transactions, authors, places, created, CommunityDegradation.NONE);
    }

    public CommunityPostService(CommunityStore store, CommunityTransactions transactions, CommunityAuthorUseCase authors,
            SharedPlaceUseCase places, Function<Detail, byte[]> created, CommunityDegradation degradation) {
        this.store = store; this.transactions = transactions; this.authors = authors; this.places = places; this.created = created;
        this.assembler = new CommunityAssembler(store, transactions, authors, places, degradation);
    }

    /** The gated bootstrap decorator answers availability; the service itself is always available. */
    @Override public void requireAvailable() { }

    @Override public Stored create(UUID owner, UUID requestId, String topic, String body, List<UUID> cardIds) {
        var parsedTopic = topic(topic);
        String text = text(CommunityText.post(body));
        if (cardIds == null || cardIds.size() > MAX_PLACES || cardIds.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(cardIds).size() != cardIds.size())
            throw failure(CommunityFailure.Code.INVALID_REQUEST);
        String digest = digest(parsedTopic.name(), text, cardIds.stream().map(UUID::toString).toList());
        var replayed = transactions.read(() -> store.receipt(owner, requestId)).map(receipt -> replay(receipt, digest));
        if (replayed.isPresent()) return replayed.get();
        // R1: a post without places never calls the sharing port and writes no place rows.
        List<SharedPlaceUseCase.PlaceRef> refs = cardIds.isEmpty() ? List.of() : shared(() -> places.resolveForAttachment(owner, cardIds, deadline()));
        if (refs.stream().map(SharedPlaceUseCase.PlaceRef::placeId).distinct().count() != refs.size()) throw failure(CommunityFailure.Code.INVALID_REQUEST);
        var author = author(() -> authors.ensure(owner));
        Map<SharedPlaceUseCase.PlaceRef, SharedPlaceUseCase.Projection> projections = refs.isEmpty() ? Map.of()
            : shared(() -> places.project(owner, refs, deadline(), assembler.photoSkipped()));
        Set<SharedPlaceUseCase.PlaceRef> saved = refs.isEmpty() ? Set.of() : shared(() -> places.savedRefs(owner, refs, deadline()));
        return transactions.write(() -> {
            store.lockOwner(owner);
            var raced = store.receipt(owner, requestId);
            if (raced.isPresent()) return replay(raced.get(), digest);
            Instant now = store.now();
            var window = store.postWindow(owner, now, RateLimit.POST.burstWindow());
            long wait = RateLimit.POST.retryAfterSeconds(now, window.burstCount(), window.burstOldest(), window.dayCount(), window.dayOldest());
            if (wait > 0) throw new CommunityFailure(CommunityFailure.Code.RATE_LIMITED, wait);
            UUID postId = UUID.randomUUID();
            store.insertPost(postId, owner, parsedTopic.name(), text, refs.stream().map(SharedPlaceUseCase.PlaceRef::placeId).toList());
            var placeViews = new ArrayList<Place>();
            for (int i = 0; i < refs.size(); i++) placeViews.add(place(i, projections.get(refs.get(i)), saved.contains(refs.get(i))));
            var post = new Post(postId, parsedTopic.name(), text, false, new Author(author.displayName(), avatar(author), true), placeViews,
                new Reactions(0, false, 0, false), 0, now, null, 1, false);
            byte[] response = created.apply(new Detail(now, post));
            store.saveReceipt(owner, requestId, CREATE, digest, 201, response);
            return new Stored(201, response);
        });
    }

    @Override public Detail update(UUID owner, UUID postId, long expectedRevision, String topic, String body) {
        var parsedTopic = topic(topic);
        String text = text(CommunityText.post(body));
        transactions.write(() -> {
            store.lockOwner(owner);
            var row = store.ownPostForUpdate(owner, postId).orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
            if (!"VISIBLE".equals(row.moderationState())) throw failure(CommunityFailure.Code.POST_UNDER_REVIEW);
            if (row.revision() != expectedRevision) throw failure(CommunityFailure.Code.REVISION_CONFLICT);
            store.updatePost(postId, parsedTopic.name(), text);
            return null;
        });
        return detail(owner, postId);
    }

    @Override public void delete(UUID owner, UUID postId) {
        transactions.write(() -> {
            store.lockOwner(owner);
            store.ownPostForUpdate(owner, postId).orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
            store.softDelete(postId);
            return null;
        });
    }

    @Override public Feed feed(UUID viewer, String topic, String cursor) {
        String filter = topic == null ? null : topic(topic).name();
        FeedCursor after;
        try { after = FeedCursor.decode(cursor); } catch (IllegalArgumentException invalid) { throw failure(CommunityFailure.Code.INVALID_REQUEST); }
        var page = transactions.read(() -> new Page(store.now(), store.feed(viewer, filter, after, FEED_PAGE + 1)));
        var rows = page.rows().subList(0, Math.min(page.rows().size(), FEED_PAGE));
        String next = page.rows().size() > FEED_PAGE ? new FeedCursor(rows.getLast().createdAt(), rows.getLast().id()).encode() : null;
        return new Feed(page.now(), assembler.posts(viewer, rows, true), next);
    }

    @Override public Detail detail(UUID viewer, UUID postId) {
        var page = transactions.read(() -> new Page(store.now(), store.visiblePost(viewer, postId).map(List::of).orElse(List.of())));
        if (page.rows().isEmpty()) throw failure(CommunityFailure.Code.POST_NOT_FOUND);
        return new Detail(page.now(), assembler.posts(viewer, page.rows(), false).getFirst());
    }

    @Override public Attachable attachable(UUID owner, String cursor) {
        var page = shared(() -> places.attachable(owner, cursor, deadline(), assembler.photoSkipped()));
        return new Attachable(transactions.read(store::now), page.items().stream().map(CommunityPostService::attachable).toList(), page.nextCursor());
    }

    @Override public Attachable attachableCard(UUID owner, UUID cardId) {
        var card = shared(() -> places.attachableCard(owner, cardId, deadline(), assembler.photoSkipped())).orElseThrow(() -> failure(CommunityFailure.Code.PLACE_NOT_FOUND));
        return new Attachable(transactions.read(store::now), List.of(attachable(card)), null);
    }

    @Override public SavedPlace savePlace(UUID viewer, UUID postId, int position, UUID requestId) {
        var ref = placeOf(viewer, postId, position);
        var saved = shared(() -> places.saveShared(viewer, ref, requestId.toString(), deadline()));
        return new SavedPlace(saved.cardId(), saved.created() ? "CREATED" : "ALREADY_SAVED");
    }

    @Override public Optional<Image> image(UUID viewer, UUID postId, int position, long deadlineNanos) {
        SharedPlaceUseCase.PlaceRef ref;
        try { ref = placeOf(viewer, postId, position); }
        catch (CommunityFailure notVisible) {
            if (notVisible.code().status() == 404) return Optional.empty();
            throw notVisible;
        }
        return shared(() -> places.representativeImage(viewer, ref, deadlineNanos)).map(image -> new Image(image.webp(), image.displayUntil()));
    }

    private SharedPlaceUseCase.PlaceRef placeOf(UUID viewer, UUID postId, int position) {
        var ids = transactions.read(() -> store.visiblePost(viewer, postId).map(row -> store.places(List.of(row.id())).getOrDefault(row.id(), List.of())))
            .orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
        if (position < 0 || position >= ids.size()) throw failure(CommunityFailure.Code.PLACE_NOT_FOUND);
        return new SharedPlaceUseCase.PlaceRef(ids.get(position));
    }

    private record Page(Instant now, List<CommunityStore.PostRow> rows) { }

    private static AttachablePlace attachable(SharedPlaceUseCase.Attachable card) {
        return new AttachablePlace(card.cardId(), card.name(), card.categoryLabel(), card.regionLabel(), card.thumbnailAvailable(), card.shareable(),
            card.reason() == null ? null : card.reason().name());
    }


    private static Stored replay(CommunityStore.Receipt receipt, String digest) {
        if (!CREATE.equals(receipt.operation()) || !receipt.digest().equals(digest)) throw failure(CommunityFailure.Code.IDEMPOTENCY_KEY_REUSED);
        return new Stored(receipt.status(), receipt.body());
    }



    private static CommunityTopic topic(String value) {
        var topic = CommunityTopic.parse(value);
        if (topic == null) throw failure(CommunityFailure.Code.INVALID_REQUEST);
        return topic;
    }

    private static String text(String normalized) {
        if (normalized == null) throw failure(CommunityFailure.Code.INVALID_REQUEST);
        return normalized;
    }

    private static String digest(String topic, String body, Collection<String> cards) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            for (String value : List.of(topic, body, String.join(",", cards))) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                sha.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                sha.update(bytes);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }


    private static CommunityFailure failure(CommunityFailure.Code code) { return new CommunityFailure(code); }
}
