package com.pinpop.community.api;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import com.pinpop.community.application.port.in.CommunitySocialUseCase;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical community wire. Only the R7 allowlist leaves the server: opaque post IDs, pseudonyms, avatar selections and
 * public place facts. Owner IDs, card IDs of other users and private fields have no representation here.
 */
public final class CommunityWire {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private CommunityWire() {}

    /** Created-post terminal body stored as the idempotent replay. */
    public static byte[] created(CommunityPostUseCase.Detail detail) { return JSON.writeValueAsBytes(detail(detail)); }

    static ResponseEntity<byte[]> stored(CommunityPostUseCase.Stored stored) { return response(stored.status(), stored.body()); }

    static ResponseEntity<byte[]> json(Map<String, Object> body) { return response(200, JSON.writeValueAsBytes(body)); }

    static ResponseEntity<byte[]> noContent() { return ResponseEntity.status(204).header("Cache-Control", "no-store").build(); }

    static ResponseEntity<byte[]> failure(CommunityFailure failure) {
        var response = ResponseEntity.status(failure.code().status()).header("Cache-Control", "no-store").header("Content-Type", "application/json");
        if (failure.code() == CommunityFailure.Code.RATE_LIMITED && failure.retryAfterSeconds() > 0)
            response = response.header("Retry-After", Long.toString(failure.retryAfterSeconds()));
        byte[] body = JSON.writeValueAsBytes(ordered("code", failure.code().name(), "retryable", failure.code().retryable()));
        return response.contentLength(body.length).body(body);
    }

    static Map<String, Object> feed(CommunityPostUseCase.Feed feed) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(feed.serverTime()),
            "items", feed.items().stream().map(CommunityWire::post).toList(), "nextCursor", feed.nextCursor());
    }

    static Map<String, Object> detail(CommunityPostUseCase.Detail detail) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(detail.serverTime()), "post", post(detail.post()));
    }

    static Map<String, Object> attachable(CommunityPostUseCase.Attachable list) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(list.serverTime()),
            "items", list.items().stream().map(item -> ordered("cardId", item.cardId().toString(), "name", item.name(),
                "categoryLabel", item.categoryLabel(), "regionLabel", item.regionLabel(), "thumbnailAvailable", item.thumbnailAvailable(),
                "shareable", item.shareable(), "reason", item.reason())).toList(),
            "nextCursor", list.nextCursor());
    }

    static Map<String, Object> saved(CommunityPostUseCase.SavedPlace saved) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "cardId", saved.cardId().toString(), "outcome", saved.outcome());
    }

    /** Created-comment terminal body stored as the idempotent replay. */
    public static byte[] createdComment(CommunitySocialUseCase.CommentDetail detail) { return JSON.writeValueAsBytes(comment(detail)); }

    static Map<String, Object> comment(CommunitySocialUseCase.CommentDetail detail) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(detail.serverTime()), "comment", comment(detail.comment()));
    }

    static Map<String, Object> comments(CommunitySocialUseCase.Comments page) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(page.serverTime()),
            "items", page.items().stream().map(CommunityWire::comment).toList(), "nextCursor", page.nextCursor());
    }

    static Map<String, Object> reactions(CommunityPostUseCase.Reactions reactions) {
        var body = ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION);
        body.putAll(reactionCounts(reactions));
        return body;
    }

    static Map<String, Object> best(CommunitySocialUseCase.Best best) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(best.serverTime()), "weekKey", best.weekKey().toString(),
            "items", best.items().stream().map(item -> ordered("rank", item.rank(), "post", post(item.post()))).toList());
    }

    static Map<String, Object> blocked(CommunitySocialUseCase.Blocked blocked) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "blockId", blocked.blockId().toString(), "displayName", blocked.displayName());
    }

    static Map<String, Object> blocks(CommunitySocialUseCase.Blocks page) {
        return ordered("schemaVersion", CommunityPostUseCase.SCHEMA_VERSION, "serverTime", time(page.serverTime()),
            "items", page.items().stream().map(item -> ordered("blockId", item.blockId().toString(), "displayName", item.displayName(),
                "avatar", avatar(item.avatar()), "createdAt", time(item.createdAt()))).toList(), "nextCursor", page.nextCursor());
    }

    private static Map<String, Object> comment(CommunitySocialUseCase.Comment comment) {
        return ordered("commentId", comment.commentId().toString(), "body", comment.body(), "author", author(comment.author()),
            "createdAt", time(comment.createdAt()), "editedAt", time(comment.editedAt()), "revision", comment.revision(),
            "review", comment.underReview() ? "UNDER_REVIEW" : null);
    }

    private static Map<String, Object> author(CommunityPostUseCase.Author author) {
        return ordered("displayName", author.displayName(), "avatar", avatar(author.avatar()), "isMe", author.me());
    }

    private static Map<String, Object> avatar(CommunityPostUseCase.Avatar avatar) {
        return avatar == null ? null : ordered("bodyId", avatar.bodyId(), "outfitId", avatar.outfitId());
    }

    private static Map<String, Object> reactionCounts(CommunityPostUseCase.Reactions reactions) {
        return ordered("like", ordered("count", reactions.like(), "mine", reactions.likeMine()),
            "wantToGo", ordered("count", reactions.wantToGo(), "mine", reactions.wantToGoMine()));
    }

    private static Map<String, Object> post(CommunityPostUseCase.Post post) {
        var author = post.author();
        return ordered("postId", post.postId().toString(), "topic", post.topic(), "body", post.body(), "bodyTruncated", post.bodyTruncated(),
            "author", author(author),
            "places", post.places().stream().map(place -> ordered("position", place.position(), "available", place.available(),
                "name", place.name(), "categoryLabel", place.categoryLabel(), "regionLabel", place.regionLabel(),
                "thumbnailAvailable", place.thumbnailAvailable(), "savedByMe", place.savedByMe())).toList(),
            "reactions", reactionCounts(post.reactions()),
            "commentCount", post.commentCount(), "createdAt", time(post.createdAt()), "editedAt", time(post.editedAt()),
            "revision", post.revision(), "review", post.underReview() ? "UNDER_REVIEW" : null);
    }

    private static String time(Instant value) { return value == null ? null : value.toString(); }

    private static Map<String, Object> ordered(Object... pairs) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }

    private static ResponseEntity<byte[]> response(int status, byte[] body) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").header("Content-Type", "application/json")
            .contentLength(body.length).body(body);
    }
}
