package com.pinpop.community.infrastructure;

import com.pinpop.community.application.port.out.CommunityOperatorStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Review queue over OPEN reports; decisions use the V57 column grants on moderation state and review state. */
public final class JdbcCommunityOperatorStore implements CommunityOperatorStore {
    private static final List<String> REASONS = List.of("SPAM", "ABUSE", "SEXUAL", "PRIVACY", "FALSE_INFO", "OTHER");
    private final JdbcClient jdbc;

    public JdbcCommunityOperatorStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    /**
     * Keyset key per group: POST/COMMENT use their public id, USER groups use the oldest open report id so that neither the
     * item nor the cursor ever carries the reported owner ID.
     */
    @Override public List<Group> openGroups(Instant afterAt, UUID afterKey, int limit) {
        var reasonColumns = new StringBuilder();
        for (int i = 0; i < REASONS.size(); i++)
            reasonColumns.append(", count(*) FILTER (WHERE reason = '").append(REASONS.get(i)).append("') AS r").append(i);
        String keyset = afterAt == null ? "" : " WHERE (last_at, sort_key) < (:after_at, :after_key)";
        String sql = "WITH grouped AS (SELECT target_kind, coalesce(target_post_id, target_comment_id, target_user_id) AS target,"
            + " count(*) AS reports, max(created_at) AS last_at, (array_agg(id ORDER BY created_at, id))[1] AS first_id,"
            + " (array_agg(context_post_id ORDER BY created_at, id))[1] AS context_post,"
            + " (array_agg(context_comment_id ORDER BY created_at, id))[1] AS context_comment" + reasonColumns
            + " FROM pinpop.community_report WHERE review_state = 'OPEN'"
            + " GROUP BY target_kind, coalesce(target_post_id, target_comment_id, target_user_id)),"
            + " keyed AS (SELECT grouped.*, CASE WHEN target_kind = 'USER' THEN first_id ELSE target END AS sort_key FROM grouped)"
            + " SELECT target_kind, target, reports, last_at, first_id, context_post, context_comment, r0, r1, r2, r3, r4, r5 FROM keyed"
            + keyset + " ORDER BY last_at DESC, sort_key DESC LIMIT :limit";
        var statement = jdbc.sql(sql).param("limit", limit);
        if (afterAt != null) statement = statement.param("after_at", Timestamp.from(afterAt)).param("after_key", afterKey);
        return statement.query((rs, row) -> {
            var reasons = new LinkedHashMap<String, Integer>();
            for (int i = 0; i < REASONS.size(); i++) reasons.put(REASONS.get(i), rs.getInt(8 + i));
            return new Group(rs.getString(1), rs.getObject(2, UUID.class), rs.getInt(3), rs.getTimestamp(4).toInstant(), rs.getObject(5, UUID.class),
                Map.copyOf(reasons), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class));
        }).list();
    }

    @Override public Optional<Content> post(UUID postId, boolean lock) {
        return jdbc.sql("SELECT id, author_id, body, moderation_state FROM pinpop.community_post WHERE id = :id AND deleted_at IS NULL" + (lock ? " FOR UPDATE" : ""))
            .param("id", postId).query((rs, row) -> new Content(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4))).optional();
    }

    @Override public Optional<Content> comment(UUID commentId, boolean lock) {
        return jdbc.sql("SELECT id, author_id, body, moderation_state FROM pinpop.community_comment WHERE id = :id AND deleted_at IS NULL" + (lock ? " FOR UPDATE" : ""))
            .param("id", commentId).query((rs, row) -> new Content(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4))).optional();
    }

    @Override public Optional<UUID> reportedUser(UUID reportId) {
        return jdbc.sql("SELECT target_user_id FROM pinpop.community_report WHERE id = :id AND target_kind = 'USER' AND review_state = 'OPEN'")
            .param("id", reportId).query(UUID.class).optional();
    }

    @Override public void setState(String kind, UUID id, String state) {
        String table = "POST".equals(kind) ? "pinpop.community_post" : "pinpop.community_comment";
        String removed = "REMOVED".equals(state) ? ", moderated_at = clock_timestamp()" : "";
        jdbc.sql("UPDATE " + table + " SET moderation_state = :state, updated_at = clock_timestamp()" + removed + " WHERE id = :id")
            .param("state", state).param("id", id).update();
    }

    @Override public int closeReports(String kind, UUID targetId, String reviewState) {
        return jdbc.sql("UPDATE pinpop.community_report SET review_state = :state, reviewed_at = clock_timestamp() WHERE target_kind = :kind AND "
                + JdbcCommunitySocialStore.column(kind) + " = :id AND review_state = 'OPEN'")
            .param("state", reviewState).param("kind", kind).param("id", targetId).update();
    }

    @Override public void audit(UUID id, UUID actor, String kind, UUID targetId, String action) {
        jdbc.sql("INSERT INTO pinpop.community_moderation_action(id, actor_id, target_kind, target_id, action) VALUES (:id, :actor, :kind, :target, :action)")
            .param("id", id).param("actor", actor).param("kind", kind).param("target", targetId).param("action", action).update();
    }
}
