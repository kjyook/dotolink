package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.port.out.RecentPostExtractionRows;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcRecentPostExtractions implements RecentPostExtractionRows {
    private static final String ACTIVE_JOBS = """
            select j.id, j.accepted_at, j.status,
                   coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') platform
            from pinpop.extraction_jobs j
            join pinpop.auth_users u on u.id=j.owner_id and u.status='ACTIVE'
            where j.owner_id=:owner and j.data_epoch=:epoch and j.result_profile='NAVER_V1'
              and j.expires_at>transaction_timestamp() and j.tombstone_expires_at>transaction_timestamp()
              and j.dismissed_at is null and j.tombstoned_at is null and j.retention_revoked_at is null
              and (coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM')='INSTAGRAM'
                or (:tiktok and to_jsonb(j)->>'source_platform'='TIKTOK'))
              and not exists (
                select 1 from pinpop.place_cutover_retirements r
                where r.entity_kind='EXTRACTION_JOB' and r.entity_id=j.id and r.owner_id=j.owner_id
              )
            """;

    private final JdbcClient jdbc;
    private final NaverResultAuthority authority;

    public JdbcRecentPostExtractions(JdbcClient jdbc, NaverResultAuthority authority) {
        this.jdbc = jdbc;
        this.authority = authority;
    }

    @Override
    public List<Row> list(UUID owner, UUID epoch, boolean includeTikTok, Position after, int limit) {
        var query = jdbc.sql(ACTIVE_JOBS
                + (after == null ? "" : " and (j.accepted_at,j.id)<(:after_at,:after_id)")
                + " order by j.accepted_at desc,j.id desc limit :size")
                .param("owner", owner).param("epoch", epoch).param("tiktok", includeTikTok).param("size", limit);
        if (after != null) query = query.param("after_at", OffsetDateTime.ofInstant(after.time(), ZoneOffset.UTC))
                .param("after_id", after.id());
        return query.query((row, index) -> new Row(new Position(
                row.getObject("accepted_at", OffsetDateTime.class).toInstant(), row.getObject("id", UUID.class)),
                row.getString("status"), row.getString("platform"))).list();
    }


    @Override
    public void requireResultRights(UUID owner, UUID epoch, boolean includeTikTok, UUID job) {
        NaverStoredResultRights.require(jdbc, authority, owner, epoch, job, includeTikTok);
    }
}
