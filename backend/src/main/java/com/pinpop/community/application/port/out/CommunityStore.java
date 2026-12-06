package com.pinpop.community.application.port.out;

import com.pinpop.community.domain.FeedCursor;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Community persistence. Visibility predicates (VISIBLE, not deleted, active author, not blocked by the viewer) live here. */
public interface CommunityStore {
    Instant now();

    /** Serializes one owner's writes for the rest of the transaction. */
    void lockOwner(UUID owner);

    Optional<Receipt> receipt(UUID owner, UUID requestId);

    void saveReceipt(UUID owner, UUID requestId, String operation, String digest, int status, byte[] body);

    /** Post counts by author (deleted rows included) in the burst window and the last 24 hours. */
    Window postWindow(UUID author, Instant now, Duration burst);

    void insertPost(UUID id, UUID author, String topic, String body, List<UUID> placeIds);

    /** The author's own non-deleted post, locked for update. */
    Optional<PostRow> ownPostForUpdate(UUID author, UUID postId);

    void updatePost(UUID postId, String topic, String body);

    void softDelete(UUID postId);

    /** Newest first; includes the viewer's own HIDDEN posts. */
    List<PostRow> feed(UUID viewer, String topic, FeedCursor after, int limit);

    /** VISIBLE to everyone, or the viewer's own HIDDEN post. */
    Optional<PostRow> visiblePost(UUID viewer, UUID postId);

    /** Public place UUIDs in position order. */
    Map<UUID, List<UUID>> places(Collection<UUID> postIds);

    Map<UUID, Reactions> reactions(UUID viewer, Collection<UUID> postIds);

    /** Not deleted and VISIBLE comments; independent of the viewer. */
    Map<UUID, Long> commentCounts(Collection<UUID> postIds);

    record Receipt(String operation, String digest, int status, byte[] body) { }

    record Window(int burstCount, Instant burstOldest, int dayCount, Instant dayOldest) { }

    record PostRow(UUID id, UUID authorId, String topic, String body, String moderationState, long revision, Instant createdAt, Instant editedAt) {
        @Override public String toString() { return "CommunityPostRow[redacted]"; }
    }

    record Reactions(long like, boolean likeMine, long wantToGo, boolean wantToGoMine) {
        public static final Reactions NONE = new Reactions(0, false, 0, false);
    }
}
