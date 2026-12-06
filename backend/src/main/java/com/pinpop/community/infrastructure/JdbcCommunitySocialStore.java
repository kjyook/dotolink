package com.pinpop.community.infrastructure;

import com.pinpop.community.application.port.out.CommunitySocialStore;
import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.domain.FeedCursor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Comments, reactions, BEST, reports and blocks on V57 with least-privilege grants. */
public final class JdbcCommunitySocialStore implements CommunitySocialStore {
    private static final String COMMENT_COLUMNS = "c.id, c.post_id, c.author_id, c.body, c.moderation_state, c.revision, c.created_at, c.edited_at";
    /** Comment visible to the viewer under a post visible to the viewer. */
    private static final String VISIBLE_COMMENT = """
        c.deleted_at IS NULL AND EXISTS (SELECT 1 FROM pinpop.auth_users u WHERE u.id = c.author_id AND u.status = 'ACTIVE')
        AND (c.moderation_state = 'VISIBLE' AND NOT EXISTS (SELECT 1 FROM pinpop.community_block b WHERE b.blocker_id = :viewer AND b.blocked_id = c.author_id)
             OR c.moderation_state = 'HIDDEN' AND c.author_id = :viewer)
        AND EXISTS (SELECT 1 FROM pinpop.community_post p WHERE p.id = c.post_id""" + " AND " + JdbcCommunityStore.VISIBLE + ")";
    private final JdbcClient jdbc;

    public JdbcCommunitySocialStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public Optional<CommunityStore.PostRow> visiblePostForUpdate(UUID viewer, UUID postId) {
        return jdbc.sql("SELECT " + JdbcCommunityStore.POST_COLUMNS + " FROM pinpop.community_post p WHERE p.id = :id AND " + JdbcCommunityStore.VISIBLE
                + " FOR UPDATE OF p")
            .param("id", postId).param("viewer", viewer).query(JdbcCommunityStore::post).optional();
    }

    @Override public List<CommunityStore.PostRow> visiblePosts(UUID viewer, Collection<UUID> postIds) {
        if (postIds.isEmpty()) return List.of();
        return jdbc.sql("SELECT " + JdbcCommunityStore.POST_COLUMNS + " FROM pinpop.community_post p WHERE p.id IN (:ids) AND " + JdbcCommunityStore.VISIBLE)
            .param("ids", List.copyOf(postIds)).param("viewer", viewer).query(JdbcCommunityStore::post).list();
    }

    @Override public List<CommentRow> comments(UUID viewer, UUID postId, FeedCursor after, int limit) {
        String keyset = after == null ? "" : " AND (c.created_at, c.id) > (:after_at, :after_id)";
        var statement = jdbc.sql("SELECT " + COMMENT_COLUMNS + " FROM pinpop.community_comment c WHERE c.post_id = :post AND " + VISIBLE_COMMENT + keyset
                + " ORDER BY c.created_at, c.id LIMIT :limit")
            .param("post", postId).param("viewer", viewer).param("limit", limit);
        if (after != null) statement = statement.param("after_at", Timestamp.from(after.createdAt())).param("after_id", after.id());
        return statement.query(JdbcCommunitySocialStore::comment).list();
    }

    @Override public Optional<CommentRow> visibleComment(UUID viewer, UUID commentId) {
        return jdbc.sql("SELECT " + COMMENT_COLUMNS + " FROM pinpop.community_comment c WHERE c.id = :id AND " + VISIBLE_COMMENT)
            .param("id", commentId).param("viewer", viewer).query(JdbcCommunitySocialStore::comment).optional();
    }

    @Override public Optional<CommentRow> ownCommentForUpdate(UUID author, UUID commentId) {
        return jdbc.sql("SELECT " + COMMENT_COLUMNS + " FROM pinpop.community_comment c WHERE c.id = :id AND c.author_id = :author AND c.deleted_at IS NULL FOR UPDATE")
            .param("id", commentId).param("author", author).query(JdbcCommunitySocialStore::comment).optional();
    }

    @Override public CommunityStore.Window commentWindow(UUID author, Instant now, Duration burst) {
        return jdbc.sql("""
            SELECT count(*) FILTER (WHERE created_at > :burst_start), min(created_at) FILTER (WHERE created_at > :burst_start), count(*), min(created_at)
            FROM pinpop.community_comment WHERE author_id = :author AND created_at > :day_start
            """).param("author", author).param("burst_start", Timestamp.from(now.minus(burst))).param("day_start", Timestamp.from(now.minus(Duration.ofHours(24))))
            .query((rs, row) -> new CommunityStore.Window(rs.getInt(1), instant(rs, 2), rs.getInt(3), instant(rs, 4))).single();
    }

    @Override public void insertComment(UUID id, UUID postId, UUID author, String body) {
        jdbc.sql("INSERT INTO pinpop.community_comment(id, post_id, author_id, body) VALUES (:id, :post, :author, :body)")
            .param("id", id).param("post", postId).param("author", author).param("body", body).update();
    }

    @Override public void updateComment(UUID commentId, String body) {
        jdbc.sql("""
            UPDATE pinpop.community_comment SET body = :body, revision = revision + 1, updated_at = clock_timestamp(), edited_at = clock_timestamp()
            WHERE id = :id
            """).param("id", commentId).param("body", body).update();
    }

    @Override public void softDeleteComment(UUID commentId) {
        jdbc.sql("UPDATE pinpop.community_comment SET deleted_at = clock_timestamp(), updated_at = clock_timestamp(), revision = revision + 1 WHERE id = :id")
            .param("id", commentId).update();
    }

    @Override public void react(UUID postId, UUID owner, String kind, boolean on) {
        if (on) jdbc.sql("INSERT INTO pinpop.community_reaction(post_id, owner_id, kind) VALUES (:post, :owner, :kind) ON CONFLICT DO NOTHING")
            .param("post", postId).param("owner", owner).param("kind", kind).update();
        else jdbc.sql("DELETE FROM pinpop.community_reaction WHERE post_id = :post AND owner_id = :owner AND kind = :kind")
            .param("post", postId).param("owner", owner).param("kind", kind).update();
    }

    @Override public CommunityStore.Reactions reactions(UUID viewer, UUID postId) {
        return jdbc.sql("""
            SELECT count(*) FILTER (WHERE kind = 'LIKE'), coalesce(bool_or(kind = 'LIKE' AND owner_id = :viewer), false),
                   count(*) FILTER (WHERE kind = 'WANT_TO_GO'), coalesce(bool_or(kind = 'WANT_TO_GO' AND owner_id = :viewer), false)
            FROM pinpop.community_reaction WHERE post_id = :post
            """).param("viewer", viewer).param("post", postId)
            .query((rs, row) -> new CommunityStore.Reactions(rs.getLong(1), rs.getBoolean(2), rs.getLong(3), rs.getBoolean(4))).single();
    }

    @Override public List<Scored> ranked(Instant weekStart, Instant weekEnd, int offset, int limit) {
        return jdbc.sql("""
            SELECT r.post_id, count(*) AS score FROM pinpop.community_reaction r JOIN pinpop.community_post p ON p.id = r.post_id
            WHERE r.kind = 'LIKE' AND r.created_at >= :start AND r.created_at < :end AND r.owner_id <> p.author_id
              AND EXISTS (SELECT 1 FROM pinpop.community_post_place pp WHERE pp.post_id = p.id)
            GROUP BY r.post_id, p.created_at
            ORDER BY count(*) DESC, max(r.created_at) ASC, p.created_at DESC, r.post_id ASC OFFSET :offset LIMIT :limit
            """).param("start", Timestamp.from(weekStart)).param("end", Timestamp.from(weekEnd)).param("offset", offset).param("limit", limit)
            .query((rs, row) -> new Scored(rs.getObject(1, UUID.class), rs.getLong(2))).list();
    }

    @Override public CommunityStore.Window reportWindow(UUID reporter, Instant since) {
        return jdbc.sql("SELECT count(*), min(created_at) FROM pinpop.community_report WHERE reporter_id = :reporter AND created_at > :since")
            .param("reporter", reporter).param("since", Timestamp.from(since))
            .query((rs, row) -> new CommunityStore.Window(0, null, rs.getInt(1), instant(rs, 2))).single();
    }

    @Override public Optional<UUID> lockComment(UUID commentId) {
        return jdbc.sql("SELECT id FROM pinpop.community_comment WHERE id = :id AND deleted_at IS NULL FOR UPDATE").param("id", commentId).query(UUID.class).optional();
    }

    @Override public boolean reported(UUID reporter, String kind, UUID targetId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM pinpop.community_report WHERE reporter_id = :reporter AND target_kind = :kind AND "
                + column(kind) + " = :id)").param("reporter", reporter).param("kind", kind).param("id", targetId).query(Boolean.class).single();
    }

    @Override public boolean insertReport(UUID id, UUID reporter, String kind, UUID postId, UUID commentId, UUID userId, UUID contextPostId,
            UUID contextCommentId, String reason) {
        return jdbc.sql("""
            INSERT INTO pinpop.community_report(id, reporter_id, target_kind, target_post_id, target_comment_id, target_user_id,
              context_post_id, context_comment_id, reason)
            VALUES (:id, :reporter, :kind, :post, :comment, :user, :context_post, :context_comment, :reason) ON CONFLICT DO NOTHING
            """).param("id", id).param("reporter", reporter).param("kind", kind).param("post", postId, java.sql.Types.OTHER)
            .param("comment", commentId, java.sql.Types.OTHER).param("user", userId, java.sql.Types.OTHER)
            .param("context_post", contextPostId, java.sql.Types.OTHER).param("context_comment", contextCommentId, java.sql.Types.OTHER)
            .param("reason", reason).update() == 1;
    }

    @Override public int openReporters(String kind, UUID targetId) {
        String column = column(kind);
        return jdbc.sql("SELECT count(DISTINCT reporter_id) FROM pinpop.community_report WHERE target_kind = :kind AND " + column + " = :id AND review_state = 'OPEN'")
            .param("kind", kind).param("id", targetId).query(Integer.class).single();
    }

    @Override public boolean hideIfVisible(String kind, UUID targetId) {
        String table = "POST".equals(kind) ? "pinpop.community_post" : "pinpop.community_comment";
        return jdbc.sql("UPDATE " + table + " SET moderation_state = 'HIDDEN', hidden_at = clock_timestamp(), updated_at = clock_timestamp()"
                + " WHERE id = :id AND moderation_state = 'VISIBLE' AND deleted_at IS NULL")
            .param("id", targetId).update() == 1;
    }

    @Override public int blockCount(UUID blocker) {
        return jdbc.sql("SELECT count(*) FROM pinpop.community_block WHERE blocker_id = :blocker").param("blocker", blocker).query(Integer.class).single();
    }

    @Override public UUID block(UUID id, UUID blocker, UUID blocked) {
        var inserted = jdbc.sql("INSERT INTO pinpop.community_block(id, blocker_id, blocked_id) VALUES (:id, :blocker, :blocked) ON CONFLICT (blocker_id, blocked_id) DO NOTHING RETURNING id")
            .param("id", id).param("blocker", blocker).param("blocked", blocked).query(UUID.class).optional();
        return inserted.orElseGet(() -> jdbc.sql("SELECT id FROM pinpop.community_block WHERE blocker_id = :blocker AND blocked_id = :blocked")
            .param("blocker", blocker).param("blocked", blocked).query(UUID.class).single());
    }

    @Override public List<BlockRow> blocks(UUID blocker, FeedCursor after, int limit) {
        String keyset = after == null ? "" : " AND (created_at, id) < (:after_at, :after_id)";
        var statement = jdbc.sql("SELECT id, blocked_id, created_at FROM pinpop.community_block WHERE blocker_id = :blocker" + keyset
                + " ORDER BY created_at DESC, id DESC LIMIT :limit").param("blocker", blocker).param("limit", limit);
        if (after != null) statement = statement.param("after_at", Timestamp.from(after.createdAt())).param("after_id", after.id());
        return statement.query((rs, row) -> new BlockRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getTimestamp(3).toInstant())).list();
    }

    @Override public boolean unblock(UUID blocker, UUID blockId) {
        return jdbc.sql("DELETE FROM pinpop.community_block WHERE id = :id AND blocker_id = :blocker").param("id", blockId).param("blocker", blocker).update() == 1;
    }

    static String column(String kind) {
        return switch (kind) {
            case "POST" -> "target_post_id";
            case "COMMENT" -> "target_comment_id";
            case "USER" -> "target_user_id";
            default -> throw new IllegalArgumentException("unknown target kind");
        };
    }

    private static CommentRow comment(ResultSet rs, int row) throws SQLException {
        return new CommentRow(rs.getObject("id", UUID.class), rs.getObject("post_id", UUID.class), rs.getObject("author_id", UUID.class), rs.getString("body"),
            rs.getString("moderation_state"), rs.getLong("revision"), rs.getTimestamp("created_at").toInstant(), instant(rs, "edited_at"));
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException { var v = rs.getTimestamp(column); return v == null ? null : v.toInstant(); }
    private static Instant instant(ResultSet rs, String column) throws SQLException { var v = rs.getTimestamp(column); return v == null ? null : v.toInstant(); }
}
