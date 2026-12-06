package com.pinpop.community.application.port.in;

import com.pinpop.community.application.port.in.CommunityPostUseCase.Author;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Avatar;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Post;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Reactions;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Stored;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Comments, reactions, this week's BEST, reports and one-way blocks. */
public interface CommunitySocialUseCase {
    /** {@code review} is {@code UNDER_REVIEW} only for the viewer's own hidden comment. */
    record Comment(UUID commentId, String body, Author author, Instant createdAt, Instant editedAt, long revision, boolean underReview) { }

    record Comments(Instant serverTime, List<Comment> items, String nextCursor) { public Comments { items = List.copyOf(items); } }

    record CommentDetail(Instant serverTime, Comment comment) { }

    record Ranked(int rank, Post post) { }

    record Best(Instant serverTime, LocalDate weekKey, List<Ranked> items) { public Best { items = List.copyOf(items); } }

    record Blocked(UUID blockId, String displayName) { }

    record Block(UUID blockId, String displayName, Avatar avatar, Instant createdAt) { }

    record Blocks(Instant serverTime, List<Block> items, String nextCursor) { public Blocks { items = List.copyOf(items); } }

    enum Kind { LIKE, WANT_TO_GO }

    enum TargetKind { POST, COMMENT, USER }

    enum Reason { SPAM, ABUSE, SEXUAL, PRIVACY, FALSE_INFO, OTHER }

    default void requireAvailable() { }

    Comments comments(UUID viewer, UUID postId, String cursor);

    Stored createComment(UUID owner, UUID postId, UUID requestId, String body);

    CommentDetail updateComment(UUID owner, UUID commentId, long expectedRevision, String body);

    void deleteComment(UUID owner, UUID commentId);

    Reactions react(UUID viewer, UUID postId, Kind kind, boolean on);

    Best best(UUID viewer);

    /** Exactly one of {@code postId} or {@code commentId}; for USER it names the content whose author is reported. */
    void report(UUID reporter, TargetKind kind, UUID postId, UUID commentId, Reason reason);

    Blocked block(UUID owner, UUID postId, UUID commentId);

    Blocks blocks(UUID owner, String cursor);

    void unblock(UUID owner, UUID blockId);
}
