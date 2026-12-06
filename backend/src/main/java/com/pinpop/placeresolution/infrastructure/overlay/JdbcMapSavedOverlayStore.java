package com.pinpop.placeresolution.infrastructure.overlay;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import com.pinpop.placeresolution.application.port.out.MapSavedOverlayStore;

public final class JdbcMapSavedOverlayStore implements MapSavedOverlayStore {
    private final DataSource dataSource;

    public JdbcMapSavedOverlayStore(DataSource dataSource) {
        this.dataSource = java.util.Objects.requireNonNull(dataSource);
    }

    public Map<String, UUID> find(UUID owner, List<String> ids) {
        return find(owner, ids, System.nanoTime() + TimeUnit.SECONDS.toNanos(8), () -> false);
    }

    @Override
    public Map<String, UUID> find(UUID owner, List<String> ids, long deadline, BooleanSupplier cancelled) {
        if (owner == null || ids.size() > 5 || ids.stream().anyMatch(id -> !id.matches("[1-9][0-9]{0,31}")))
            throw new IllegalArgumentException("invalid overlay");
        remaining(deadline, cancelled);
        if (ids.isEmpty()) return Map.of();
        // Own one borrowed connection so both socket and statement budgets apply to the actual query.
        try (Connection connection = dataSource.getConnection()) {
            remaining(deadline, cancelled); // Connection acquisition may outlive the request.
            int previous = connection.getNetworkTimeout();
            try {
                long budget = remaining(deadline, cancelled);
                connection.setNetworkTimeout(Runnable::run, (int) Math.max(1, Math.min(8000, budget / 1_000_000)));
                String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
                try (var statement = connection.prepareStatement("""
                        SELECT p.provider_place_id,c.id FROM pinpop.user_place_cards c
                        JOIN pinpop.provider_places p ON p.id=c.provider_place_fk
                        WHERE c.user_id=? AND c.storage_state='ACTIVE' AND c.place_origin='KAKAO'
                        AND p.provider='KAKAO' AND p.provider_place_id IN (
                        """ + placeholders + ")")) {
                    long queryBudget = remaining(deadline, cancelled);
                    connection.setNetworkTimeout(Runnable::run, (int) Math.max(1, Math.min(8000, queryBudget / 1_000_000)));
                    statement.setQueryTimeout((int) Math.max(1, Math.min(8, (queryBudget + 999_999_999) / 1_000_000_000)));
                    statement.setObject(1, owner);
                    for (int i = 0; i < ids.size(); i++) statement.setString(i + 2, ids.get(i));
                    var found = new LinkedHashMap<String, UUID>();
                    try (var rows = statement.executeQuery()) {
                        while (rows.next()) found.put(rows.getString(1), rows.getObject(2, UUID.class));
                    }
                    remaining(deadline, cancelled);
                    return Map.copyOf(found);
                }
            } finally {
                restore(connection, previous);
            }
        } catch (SQLException unavailable) {
            throw new IllegalStateException("map saved overlay unavailable", unavailable);
        }
    }

    private static long remaining(long deadline, BooleanSupplier cancelled) {
        long nanos = deadline - System.nanoTime();
        if (cancelled.getAsBoolean() || nanos <= 0) throw new CancellationException();
        return nanos;
    }

    private static void restore(Connection connection, int previous) throws SQLException {
        try {
            connection.setNetworkTimeout(Runnable::run, previous);
        } catch (SQLException failed) {
            // Never return a pooled connection with an unknown timeout setting.
            try { connection.abort(Runnable::run); }
            catch (SQLException abortFailed) { failed.addSuppressed(abortFailed); }
            throw failed;
        }
    }
}
