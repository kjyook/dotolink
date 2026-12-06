package com.pinpop.community.infrastructure;

import com.pinpop.community.application.port.out.CommunityMaintenanceStore;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Uses the V57 retention indexes; a post delete cascades its places, comments, reactions and reports. Content rows are claimed with
 * {@code FOR UPDATE SKIP LOCKED}; append-only audit and idempotency rows (no UPDATE grant) rely on the single-instance advisory lock.
 */
public final class JdbcCommunityMaintenanceStore implements CommunityMaintenanceStore {
    private final JdbcClient jdbc;

    public JdbcCommunityMaintenanceStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public Instant now() { return jdbc.sql("SELECT clock_timestamp()").query(Timestamp.class).single().toInstant(); }

    @Override public boolean tryLock() {
        return jdbc.sql("SELECT pg_try_advisory_xact_lock(hashtextextended('pinpop.community-maintenance', 0))").query(Boolean.class).single();
    }

    @Override public int purgePosts(Instant cutoff, int limit) {
        return jdbc.sql("""
            DELETE FROM pinpop.community_post WHERE id IN (
              SELECT id FROM pinpop.community_post
              WHERE deleted_at IS NOT NULL AND deleted_at < :cutoff OR moderation_state = 'REMOVED' AND moderated_at < :cutoff
              LIMIT :limit FOR UPDATE SKIP LOCKED)
            """).param("cutoff", Timestamp.from(cutoff)).param("limit", limit).update();
    }

    @Override public int purgeComments(Instant cutoff, int limit) {
        return jdbc.sql("""
            DELETE FROM pinpop.community_comment WHERE id IN (
              SELECT id FROM pinpop.community_comment
              WHERE deleted_at IS NOT NULL AND deleted_at < :cutoff OR moderation_state = 'REMOVED' AND moderated_at < :cutoff
              LIMIT :limit FOR UPDATE SKIP LOCKED)
            """).param("cutoff", Timestamp.from(cutoff)).param("limit", limit).update();
    }

    @Override public int purgeAudit(Instant cutoff, int limit) {
        return jdbc.sql("""
            DELETE FROM pinpop.community_moderation_action WHERE id IN (
              SELECT id FROM pinpop.community_moderation_action WHERE created_at < :cutoff LIMIT :limit)
            """).param("cutoff", Timestamp.from(cutoff)).param("limit", limit).update();
    }

    @Override public int purgeRequests(Instant cutoff, int limit) {
        return jdbc.sql("""
            DELETE FROM pinpop.community_request WHERE (owner_id, request_id) IN (
              SELECT owner_id, request_id FROM pinpop.community_request WHERE created_at < :cutoff LIMIT :limit)
            """).param("cutoff", Timestamp.from(cutoff)).param("limit", limit).update();
    }
}
