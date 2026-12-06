package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.extractionjob.infrastructure.persistence.JdbcRetentionNotificationStore.LibraryLookupFailure;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

class RetentionTransactionsTest {
    @Test
    void sharesSingleExistingConnectionAndRestoresItsSettings() throws SQLException {
        try (var postgres = new PostgreSQLContainer("postgres:18.4-trixie")) {
            postgres.start();
            var config = new HikariConfig();
            config.setJdbcUrl(postgres.getJdbcUrl());
            config.setUsername(postgres.getUsername());
            config.setPassword(postgres.getPassword());
            config.setMaximumPoolSize(1);
            config.setValidationTimeout(250);
            try (var pool = new HikariDataSource(config)) {
                var jdbc = JdbcClient.create(pool);
                var transactions = new RetentionTransactions(pool, jdbc);
                int baseline;
                try (var connection = pool.getConnection()) {
                    baseline = connection.getNetworkTimeout();
                    assertThatThrownBy(() -> transactions.execute(deadline(), () -> true))
                        .isInstanceOf(CannotCreateTransactionException.class);
                }

                assertThat(transactions.execute(deadline(), () -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                    Connection connection = DataSourceUtils.getConnection(pool);
                    try {
                        assertThat(connection.getNetworkTimeout()).isBetween(1, 2_000);
                        assertThat(jdbc.sql("show statement_timeout").query(String.class).single())
                            .isNotEqualTo("0");
                        return jdbc.sql("select 42").query(Integer.class).single();
                    }
                    catch (SQLException ex) {
                        throw new CannotGetJdbcConnectionException("fixture connection inspection failed", ex);
                    }
                    finally {
                        DataSourceUtils.releaseConnection(connection, pool);
                    }
                })).isEqualTo(42);

                try (var connection = pool.getConnection()) {
                    assertThat(connection.getNetworkTimeout()).isEqualTo(baseline);
                }
                assertThat(jdbc.sql("show lock_timeout").query(String.class).single()).isEqualTo("0");

                long start = System.nanoTime();
                long cutoff = start + TimeUnit.MILLISECONDS.toNanos(400);
                assertThatThrownBy(() -> transactions.execute(cutoff,
                    () -> jdbc.sql("select 42 from pg_sleep(8)").query(Integer.class).single()))
                    .isInstanceOf(RuntimeException.class);
                assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(2_000);
                assertThat(jdbc.sql("select 42").query(Integer.class).single()).isEqualTo(42);
            }
        }
    }

    @Test
    void recordsAPostgresLookupTimeoutBeforeTheExistingTurnEnds() {
        try (var postgres = new PostgreSQLContainer("postgres:18.4-trixie")) {
            postgres.start();
            var config = new HikariConfig();
            config.setJdbcUrl(postgres.getJdbcUrl());
            config.setUsername(postgres.getUsername());
            config.setPassword(postgres.getPassword());
            config.setMaximumPoolSize(1);
            config.setValidationTimeout(250);
            try (var pool = new HikariDataSource(config)) {
                var jdbc = JdbcClient.create(pool);
                jdbc.sql("create table fixture_claim (state text not null)").update();
                jdbc.sql("insert into fixture_claim values ('CLAIMED')").update();
                var transactions = new RetentionTransactions(pool, jdbc);
                long turnDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_600);
                var result = transactions.executeWithFailureBudget(turnDeadline, lookupDeadline -> {
                    jdbc.sql("select 1 from pg_sleep(0.15)").query(Integer.class).single();
                    try {
                        transactions.limitLibraryLookup(lookupDeadline);
                        return jdbc.sql("select 42 from pg_sleep(8)").query(Integer.class).optional();
                    }
                    catch (DataAccessException timeout) {
                        assertThat(timeout.getMostSpecificCause()).hasMessageContaining("statement timeout");
                        throw new LibraryLookupFailure();
                    }
                }, () -> jdbc.sql("update fixture_claim set state = 'FAILED' where state = 'CLAIMED'").update() == 1);
                assertThat(result.submission()).isEqualTo(Optional.empty());
                assertThat(result.failureRecorded()).isTrue();
                assertThat(System.nanoTime()).isLessThan(turnDeadline);
                assertThat(jdbc.sql("select state from fixture_claim").query(String.class).single()).isEqualTo("FAILED");
            }
        }
    }

    private static long deadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    }
}
