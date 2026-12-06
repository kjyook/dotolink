package com.pinpop.community.infrastructure;

import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.domain.FeedCursor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Least-privilege V57 access; every list statement is one batch query regardless of page size. */
public final class JdbcCommunityStore implements CommunityStore {
    static final String POST_COLUMNS = "p.id, p.author_id, p.topic, p.body, p.moderation_state, p.revision, p.created_at, p.edited_at";
    /** VISIBLE to everyone except authors the viewer blocked, or the viewer's own HIDDEN post; active authors only. */
    static final String VISIBLE = """
        p.deleted_at IS NULL AND EXISTS (SELECT 1 FROM pinpop.auth_users u WHERE u.id = p.author_id AND u.status = 'ACTIVE')
        AND (p.moderation_state = 'VISIBLE' AND NOT EXISTS (SELECT 1 FROM pinpop.community_block b WHERE b.blocker_id = :viewer AND b.blocked_id = p.author_id)
             OR p.moderation_state = 'HIDDEN' AND p.author_id = :viewer)
        """;
    private final JdbcClient jdbc;

    public JdbcCommunityStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public Instant now() { return jdbc.sql("SELECT clock_timestamp()").query(Timestamp.class).single().toInstant(); }

    @Override public void lockOwner(UUID owner) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", "pinpop.community-owner:" + owner).query().singleRow();
    }

    @Override public Optional<Receipt> receipt(UUID owner, UUID requestId) {
        return jdbc.sql("SELECT operation, body_digest, terminal_status, terminal_body FROM pinpop.community_request WHERE owner_id = :owner AND request_id = :request")
            .param("owner", owner).param("request", requestId)
            .query((rs, row) -> new Receipt(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBytes(4))).optional();
    }

    @Override public void saveReceipt(UUID owner, UUID requestId, String operation, String digest, int status, byte[] body) {
        jdbc.sql("""
            INSERT INTO pinpop.community_request(owner_id, request_id, operation, body_digest, terminal_status, terminal_body)
            VALUES (:owner, :request, :operation, :digest, :status, :body)
            """).param("owner", owner).param("request", requestId).param("operation", operation).param("digest", digest)
            .param("status", status).param("body", body).update();
    }

    @Override public Window postWindow(UUID author, Instant now, Duration burst) {
        return jdbc.sql("""
            SELECT count(*) FILTER (WHERE created_at > :burst_start), min(created_at) FILTER (WHERE created_at > :burst_start),
                   count(*), min(created_at)
            FROM pinpop.community_post WHERE author_id = :author AND created_at > :day_start
            """).param("author", author).param("burst_start", Timestamp.from(now.minus(burst)))
            .param("day_start", Timestamp.from(now.minus(Duration.ofHours(24))))
            .query((rs, row) -> new Window(rs.getInt(1), instant(rs, 2), rs.getInt(3), instant(rs, 4))).single();
    }

    @Override public void insertPost(UUID id, UUID author, String topic, String body, List<UUID> placeIds) {
        jdbc.sql("INSERT INTO pinpop.community_post(id, author_id, topic, body) VALUES (:id, :author, :topic, :body)")
            .param("id", id).param("author", author).param("topic", topic).param("body", body).update();
        for (int position = 0; position < placeIds.size(); position++)
            jdbc.sql("INSERT INTO pinpop.community_post_place(post_id, position, place_scheme, place_id) VALUES (:post, :position, 'NAVER_LOCAL_PUBLIC_V1', :place)")
                .param("post", id).param("position", position).param("place", placeIds.get(position).toString()).update();
    }

    @Override public Optional<PostRow> ownPostForUpdate(UUID author, UUID postId) {
        return jdbc.sql("SELECT " + POST_COLUMNS + " FROM pinpop.community_post p WHERE p.id = :id AND p.author_id = :author AND p.deleted_at IS NULL FOR UPDATE")
            .param("id", postId).param("author", author).query(JdbcCommunityStore::post).optional();
    }

    @Override public void updatePost(UUID postId, String topic, String body) {
        jdbc.sql("""
            UPDATE pinpop.community_post SET topic = :topic, body = :body, revision = revision + 1,
              updated_at = clock_timestamp(), edited_at = clock_timestamp() WHERE id = :id
            """).param("id", postId).param("topic", topic).param("body", body).update();
    }

    @Override public void softDelete(UUID postId) {
        jdbc.sql("UPDATE pinpop.community_post SET deleted_at = clock_timestamp(), updated_at = clock_timestamp(), revision = revision + 1 WHERE id = :id")
            .param("id", postId).update();
    }

    @Override public List<PostRow> feed(UUID viewer, String topic, FeedCursor after, int limit) {
        String topicFilter = topic == null ? "" : " AND p.topic = :topic";
        String keyset = after == null ? "" : " AND (p.created_at, p.id) < (:after_at, :after_id)";
        String order = " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit";
        String sql = "SELECT * FROM ("
            + "(SELECT " + POST_COLUMNS + " FROM pinpop.community_post p WHERE p.moderation_state = 'VISIBLE' AND " + VISIBLE + topicFilter + keyset + order + ")"
            + " UNION ALL "
            + "(SELECT " + POST_COLUMNS + " FROM pinpop.community_post p WHERE p.author_id = :viewer AND p.moderation_state = 'HIDDEN' AND " + VISIBLE + topicFilter + keyset + order + ")"
            + ") x ORDER BY created_at DESC, id DESC LIMIT :limit";
        var statement = jdbc.sql(sql).param("viewer", viewer).param("limit", limit);
        if (topic != null) statement = statement.param("topic", topic);
        if (after != null) statement = statement.param("after_at", Timestamp.from(after.createdAt())).param("after_id", after.id());
        return statement.query(JdbcCommunityStore::post).list();
    }

    @Override public Optional<PostRow> visiblePost(UUID viewer, UUID postId) {
        return jdbc.sql("SELECT " + POST_COLUMNS + " FROM pinpop.community_post p WHERE p.id = :id AND " + VISIBLE)
            .param("id", postId).param("viewer", viewer).query(JdbcCommunityStore::post).optional();
    }

    @Override public Map<UUID, List<UUID>> places(Collection<UUID> postIds) {
        var result = new LinkedHashMap<UUID, List<UUID>>();
        if (postIds.isEmpty()) return result;
        jdbc.sql("SELECT post_id, place_id FROM pinpop.community_post_place WHERE post_id IN (:ids) ORDER BY post_id, position")
            .param("ids", List.copyOf(postIds))
            .query(rs -> { result.computeIfAbsent(rs.getObject(1, UUID.class), ignored -> new ArrayList<>()).add(UUID.fromString(rs.getString(2))); });
        return result;
    }

    @Override public Map<UUID, Reactions> reactions(UUID viewer, Collection<UUID> postIds) {
        var result = new LinkedHashMap<UUID, Reactions>();
        if (postIds.isEmpty()) return result;
        jdbc.sql("""
            SELECT post_id, count(*) FILTER (WHERE kind = 'LIKE'), coalesce(bool_or(kind = 'LIKE' AND owner_id = :viewer), false),
                   count(*) FILTER (WHERE kind = 'WANT_TO_GO'), coalesce(bool_or(kind = 'WANT_TO_GO' AND owner_id = :viewer), false)
            FROM pinpop.community_reaction WHERE post_id IN (:ids) GROUP BY post_id
            """).param("viewer", viewer).param("ids", List.copyOf(postIds))
            .query(rs -> { result.put(rs.getObject(1, UUID.class), new Reactions(rs.getLong(2), rs.getBoolean(3), rs.getLong(4), rs.getBoolean(5))); });
        return result;
    }

    @Override public Map<UUID, Long> commentCounts(Collection<UUID> postIds) {
        var result = new LinkedHashMap<UUID, Long>();
        if (postIds.isEmpty()) return result;
        jdbc.sql("""
            SELECT post_id, count(*) FROM pinpop.community_comment
            WHERE post_id IN (:ids) AND deleted_at IS NULL AND moderation_state = 'VISIBLE' GROUP BY post_id
            """).param("ids", List.copyOf(postIds)).query(rs -> { result.put(rs.getObject(1, UUID.class), rs.getLong(2)); });
        return result;
    }

    static PostRow post(ResultSet rs, int row) throws SQLException {
        return new PostRow(rs.getObject("id", UUID.class), rs.getObject("author_id", UUID.class), rs.getString("topic"), rs.getString("body"),
            rs.getString("moderation_state"), rs.getLong("revision"), rs.getTimestamp("created_at").toInstant(), instant(rs, "edited_at"));
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        var value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
