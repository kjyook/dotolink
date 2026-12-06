package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.PlaygroundRankingStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Index-backed ranking reads; every board joins playground_profile so only playground owners appear. */
public final class JdbcPlaygroundRankingStore implements PlaygroundRankingStore {
    private final JdbcClient jdbc;

    public JdbcPlaygroundRankingStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** One source of (owner, value, at) per metric; the period filter is applied by the caller's WHERE. */
    private static String source(Metric metric) {
        return switch (metric) {
            case TEN_WEEK -> "SELECT b.owner_id, b.best::bigint AS value, b.achieved_at AS at FROM pinpop.playground_ten_best b WHERE b.week_start=:period";
            case TEN_ALL_TIME -> "SELECT owner_id, ten_best_all_time::bigint AS value, ten_best_all_time_at AS at FROM pinpop.playground_profile WHERE ten_best_all_time > 0";
            case RICH -> "SELECT e.owner_id, e.earned AS value, e.updated_at AS at FROM pinpop.playground_earning e WHERE e.period_key=:period";
        };
    }

    private static String period(Metric metric, LocalDate period) {
        return metric == Metric.RICH ? (period == null ? "TOTAL" : period.toString()) : period == null ? null : period.toString();
    }

    private static Entry entry(ResultSet rs, int row) throws SQLException {
        return new Entry(rs.getObject(1, UUID.class), rs.getLong(2), rs.getTimestamp(3).toInstant(), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getBoolean(7));
    }

    private JdbcClient.StatementSpec bind(String sql, Metric metric, LocalDate period) {
        var spec = jdbc.sql(sql);
        if (metric == Metric.TEN_WEEK) return spec.param("period", period);
        if (metric == Metric.RICH) return spec.param("period", period(metric, period));
        return spec;
    }

    @Override public List<Entry> top(Metric metric, LocalDate period, int limit) {
        return bind("SELECT s.owner_id, s.value, s.at, p.display_name, a.body_id, a.outfit_id, p.ranking_visible FROM (" + source(metric) + ") s "
                + "JOIN pinpop.playground_profile p ON p.owner_id=s.owner_id JOIN pinpop.myhome_account a ON a.owner_id=s.owner_id "
                + "WHERE p.ranking_visible ORDER BY s.value DESC, s.at ASC, s.owner_id LIMIT :limit", metric, period)
            .param("limit", limit).query(JdbcPlaygroundRankingStore::entry).list();
    }

    @Override public Optional<Entry> own(Metric metric, LocalDate period, UUID owner) {
        return bind("SELECT s.owner_id, s.value, s.at, p.display_name, a.body_id, a.outfit_id, p.ranking_visible FROM (" + source(metric) + ") s "
                + "JOIN pinpop.playground_profile p ON p.owner_id=s.owner_id JOIN pinpop.myhome_account a ON a.owner_id=s.owner_id "
                + "WHERE s.owner_id=:owner", metric, period)
            .param("owner", owner).query(JdbcPlaygroundRankingStore::entry).optional();
    }

    @Override public long visibleAhead(Metric metric, LocalDate period, UUID owner, long value, Instant at) {
        return bind("SELECT count(*) FROM (" + source(metric) + ") s JOIN pinpop.playground_profile p ON p.owner_id=s.owner_id "
                + "WHERE p.ranking_visible AND s.owner_id<>:owner AND (s.value > :value OR (s.value = :value AND s.at < :at))", metric, period)
            .param("owner", owner).param("value", value).param("at", java.sql.Timestamp.from(at)).query(Long.class).single();
    }

    @Override public List<Member> groupMembers(UUID group) {
        return jdbc.sql("""
            SELECT m.owner_id, p.display_name, a.body_id, a.outfit_id, p.ranking_visible
            FROM pinpop.playground_league_member m JOIN pinpop.playground_profile p ON p.owner_id=m.owner_id
            JOIN pinpop.myhome_account a ON a.owner_id=m.owner_id WHERE m.group_id=:group
            """).param("group", group).query((rs, row) -> new Member(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getBoolean(5))).list();
    }

    @Override public Optional<UUID> groupOf(UUID owner, LocalDate week) {
        return jdbc.sql("SELECT group_id FROM pinpop.playground_league_member WHERE owner_id=:owner AND week_start=:week")
            .param("owner", owner).param("week", week).query(UUID.class).optional();
    }
}
