package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.infrastructure.persistence.JdbcRetentionNotificationStore.LibraryLookupFailure;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.core.InfrastructureProxy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded access to the shared JDBC pool, with the same Spring transaction resource key. */
final class RetentionTransactions {

    private final HikariDataSource pool;
    private final JdbcClient jdbc;

    RetentionTransactions(HikariDataSource pool, JdbcClient jdbc) {
        this.pool = pool;
        this.jdbc = jdbc;
    }

    <T> T execute(long deadline, Supplier<T> operation) {
        var manager = new JdbcTransactionManager(new DeadlineDataSource(deadline));
        return new TransactionTemplate(manager).execute(status -> {
            setDeadlines(deadline);
            return operation.get();
        });
    }

    <T> LookupResult<T> executeWithFailureBudget(long deadline, LongFunction<Optional<T>> operation,
            Supplier<Boolean> failLookup) {
        // Reserve time inside the same turn for a separately committed failure after PostgreSQL aborts the lookup.
        long lookupDeadline = deadline - TimeUnit.MILLISECONDS.toNanos(400);
        var lookupFailed = new AtomicBoolean();
        try {
            var submission = execute(lookupDeadline, () -> {
                try {
                    return operation.apply(lookupDeadline);
                }
                catch (LibraryLookupFailure failure) {
                    lookupFailed.set(true);
                    throw failure;
                }
            });
            return new LookupResult<>(submission, false);
        }
        catch (RuntimeException failure) {
            // A failed rollback can replace the exception after a lookup socket timeout.
            if (!lookupFailed.get()) throw failure;
            return new LookupResult<>(Optional.empty(), Boolean.TRUE.equals(execute(deadline, failLookup)));
        }
    }

    void limitLibraryLookup(long deadline) {
        // Account/device checks already used part of the transaction budget.
        String timeout = Math.max(1, remainingMillis(deadline) - 80) + "ms";
        this.jdbc.sql("select set_config('statement_timeout', :timeout, true)")
            .param("timeout", timeout).query(String.class).single();
    }

    record LookupResult<T>(Optional<T> submission, boolean failureRecorded) {}

    private void setDeadlines(long deadline) {
        Connection connection = DataSourceUtils.getConnection(this.pool);
        try {
            int previous = connection.getNetworkTimeout();
            int budget = remainingMillis(deadline);
            connection.setNetworkTimeout(Runnable::run, budget);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    try {
                        if (!connection.isClosed()) connection.setNetworkTimeout(Runnable::run, previous);
                    }
                    catch (SQLException ex) {
                        pool.evictConnection(connection);
                    }
                }
            });
            int remaining = remainingMillis(deadline);
            String timeout = remaining + "ms";
            String statementTimeout = Math.max(1, remaining - 80) + "ms";
            this.jdbc.sql("""
                select set_config('transaction_timeout', :timeout, true),
                       set_config('statement_timeout', :statement_timeout, true),
                       set_config('lock_timeout', :statement_timeout, true)
                """).param("timeout", timeout).param("statement_timeout", statementTimeout).query((rs, row) -> Boolean.TRUE).single();
        }
        catch (SQLException ex) {
            throw new IllegalStateException("retention database deadline unavailable", ex);
        }
    }

    private static int remainingMillis(long deadline) {
        long millis = (deadline - System.nanoTime()) / 1_000_000;
        if (millis < 1) throw new IllegalStateException("retention database deadline expired");
        return (int) Math.min(millis, 3_000);
    }

    private final class DeadlineDataSource extends AbstractDataSource implements InfrastructureProxy {
        private final long deadline;

        private DeadlineDataSource(long deadline) {
            this.deadline = deadline;
        }

        @Override
        public Object getWrappedObject() {
            return pool;
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (!(pool.getHikariPoolMXBean() instanceof HikariPool shared) || shared.getIdleConnections() == 0) {
                throw new SQLException("retention database capacity unavailable");
            }
            // Hikari's borrow deadline does not include validation of an aged idle connection.
            long borrow = remainingMillis(deadline) - pool.getValidationTimeout();
            if (borrow < 25) throw new SQLException("retention database validation budget unavailable");
            return shared.getConnection(borrow);
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLException("retention requires the shared database identity");
        }
    }
}
