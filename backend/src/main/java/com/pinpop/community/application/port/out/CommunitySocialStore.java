package com.pinpop.community.application.port.out;

import com.pinpop.community.domain.FeedCursor;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Comment, reaction, BEST, report and block persistence; visibility predicates mirror {@link CommunityStore}. */
public interface CommunitySocialStore {
    /** The post is VISIBLE to everyone (not the viewer's own hidden post), locked for update. */
    Optional<CommunityStore.PostRow> visiblePostForUpdate(UUID viewer, UUID postId);

    /** Of {@code postIds}, the rows currently visible to the viewer (VISIBLE or own HIDDEN, not deleted, active author, not blocked). */
    List<CommunityStore.PostRow> visiblePosts(UUID viewer, Collection<UUID> postIds);

    /** Oldest first after the cursor; VISIBLE comments of non-blocked active authors plus the viewer's own HIDDEN ones. */
    List<CommentRow> comments(UUID viewer, UUID postId, FeedCursor after, int limit);

    Optional<CommentRow> visibleComment(UUID viewer, UUID commentId);

    Optional<CommentRow> ownCommentForUpdate(UUID author, UUID commentId);

    CommunityStore.Window commentWindow(UUID author, Instant now, java.time.Duration burst);

    void insertComment(UUID id, UUID postId, UUID author, String body);

    void updateComment(UUID commentId, String body);

    void softDeleteComment(UUID commentId);

    void react(UUID postId, UUID owner, String kind, boolean on);

    CommunityStore.Reactions reactions(UUID viewer, UUID postId);

    /** This week's LIKE scores of posts with at least one place, excluding the author's own reactions, ranked by score, earliest last like, newest post, id. */
    List<Scored> ranked(Instant weekStart, Instant weekEnd, int offset, int limit);

    /** Reports filed by the reporter since {@code since}: count and oldest time. */
    CommunityStore.Window reportWindow(UUID reporter, Instant since);

    /** Locks a non-deleted comment row; empty when absent. */
    Optional<UUID> lockComment(UUID commentId);

    /** Whether this reporter already reported the target, in any review state. */
    boolean reported(UUID reporter, String kind, UUID targetId);

    /** Inserts once per reporter and target; returns false when this reporter already reported it. */
    boolean insertReport(UUID id, UUID reporter, String kind, UUID postId, UUID commentId, UUID userId, UUID contextPostId, UUID contextCommentId,
        String reason);

    int openReporters(String kind, UUID targetId);

    /** Conditional VISIBLE → HIDDEN; returns whether this call hid it. */
    boolean hideIfVisible(String kind, UUID targetId);

    int blockCount(UUID blocker);

    /** Inserts or returns the existing block id. */
    UUID block(UUID id, UUID blocker, UUID blocked);

    List<BlockRow> blocks(UUID blocker, FeedCursor after, int limit);

    boolean unblock(UUID blocker, UUID blockId);

    record CommentRow(UUID id, UUID postId, UUID authorId, String body, String moderationState, long revision, Instant createdAt, Instant editedAt) {
        @Override public String toString() { return "CommunityCommentRow[redacted]"; }
    }

    record Scored(UUID postId, long score) { }

    record BlockRow(UUID id, UUID blockedId, Instant createdAt) { }
}
