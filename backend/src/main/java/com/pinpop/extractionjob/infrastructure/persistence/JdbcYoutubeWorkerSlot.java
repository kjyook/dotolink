package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extractionjob.application.port.out.YoutubeWorkerSlot;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.Semaphore;

/** Holds the existing database session lock without holding a transaction across provider I/O. */
public final class JdbcYoutubeWorkerSlot implements YoutubeWorkerSlot {
    private static final String KEY = "hashtextextended('pinpop.youtube-worker-account.v1',0)";
    private final DataSource dataSource;
    private final Semaphore local = new Semaphore(1);

    public JdbcYoutubeWorkerSlot(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    @Override
    public Lease tryAcquire() {
        if (!local.tryAcquire()) return null;
        Connection connection = null;
        try {
            connection = dataSource.getConnection();
            if (!connection.getAutoCommit()) throw new SQLException("YouTube slot needs an idle connection");
            if (query(connection, "select pg_try_advisory_lock(" + KEY + ")")) {
                return new HeldSlot(connection);
            }
            release(connection, false);
        } catch (SQLException | RuntimeException unavailable) {
            release(connection, true);
        }
        local.release();
        return null;
    }

    private final class HeldSlot implements Lease {
        private final Connection connection;
        private boolean closed;

        private HeldSlot(Connection connection) {
            this.connection = connection;
        }

        @Override
        public boolean current() {
            try {
                return !closed && query(connection, "select true");
            } catch (SQLException unavailable) {
                return false;
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            boolean unlocked = false;
            try {
                unlocked = query(connection, "select pg_advisory_unlock(" + KEY + ")");
            } catch (SQLException unavailable) {
                // An uncertain unlock must not return a potentially locked session to the pool.
            } finally {
                release(connection, !unlocked);
                local.release();
            }
        }
    }

    private static boolean query(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(1);
            try (var rows = statement.executeQuery(sql)) {
                return rows.next() && rows.getBoolean(1);
            }
        }
    }

    private static void release(Connection connection, boolean abort) {
        if (connection == null) return;
        if (abort) {
            try { connection.abort(Runnable::run); }
            catch (SQLException ignored) { /* Still close the handle. */ }
        }
        try { connection.close(); }
        catch (SQLException ignored) { /* The lease cannot be used again. */ }
    }
}
