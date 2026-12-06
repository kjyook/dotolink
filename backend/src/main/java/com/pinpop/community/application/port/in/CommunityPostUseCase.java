package com.pinpop.community.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Place stories: create (idempotent), edit (revisioned), soft delete, newest-first feed, detail, attachable places and saving a place. */
public interface CommunityPostUseCase {
    String SCHEMA_VERSION = "community-board.v1";

    /** A stored terminal response (status + canonical JSON body) so a replay returns identical bytes. */
    record Stored(int status, byte[] body) { }

    record Avatar(String bodyId, String outfitId) { }
    record Author(String displayName, Avatar avatar, boolean me) { }

    /** Unavailable places carry no facts; {@code savedByMe} is false for them. */
    record Place(int position, boolean available, String name, String categoryLabel, String regionLabel, boolean thumbnailAvailable,
            boolean savedByMe) { }

    record Reactions(long like, boolean likeMine, long wantToGo, boolean wantToGoMine) { }

    /** {@code body} is the full text in a detail and the 200 code point preview in a feed. */
    record Post(UUID postId, String topic, String body, boolean bodyTruncated, Author author, List<Place> places, Reactions reactions,
            long commentCount, Instant createdAt, Instant editedAt, long revision, boolean underReview) {
        public Post { places = List.copyOf(places); }
    }

    record Feed(Instant serverTime, List<Post> items, String nextCursor) { public Feed { items = List.copyOf(items); } }

    record Detail(Instant serverTime, Post post) { }

    record AttachablePlace(UUID cardId, String name, String categoryLabel, String regionLabel, boolean thumbnailAvailable,
            boolean shareable, String reason) { }

    record Attachable(Instant serverTime, List<AttachablePlace> items, String nextCursor) {
        public Attachable { items = List.copyOf(items); }
    }

    record SavedPlace(UUID cardId, String outcome) { }

    /**
     * Throws COMMUNITY_UNAVAILABLE while the community is closed and TEMPORARILY_UNAVAILABLE while its state is unknown; callers
     * check it before decoding a request.
     */
    default void requireAvailable() { }

    Stored create(UUID owner, UUID requestId, String topic, String body, List<UUID> cardIds);

    Detail update(UUID owner, UUID postId, long expectedRevision, String topic, String body);

    void delete(UUID owner, UUID postId);

    Feed feed(UUID viewer, String topic, String cursor);

    Detail detail(UUID viewer, UUID postId);

    Attachable attachable(UUID owner, String cursor);

    Attachable attachableCard(UUID owner, UUID cardId);

    SavedPlace savePlace(UUID viewer, UUID postId, int position, UUID requestId);
}
