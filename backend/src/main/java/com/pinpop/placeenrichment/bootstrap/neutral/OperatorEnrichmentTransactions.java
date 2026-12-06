package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.Transactions;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.Unavailable;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Binds the operator unit of work to the runtime pool and its absolute deadline. */
public final class OperatorEnrichmentTransactions implements Transactions {
    private final JdbcClient jdbc;
    private final JdbcTransactionManager manager;
    private final ThreadLocal<Long> deadline = new ThreadLocal<>();

    public OperatorEnrichmentTransactions(JdbcClient jdbc, JdbcTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.manager = Objects.requireNonNull(manager);
    }

    @Override public <T> T transact(long until, boolean readOnly, Supplier<T> operation) {
        if (deadline.get() != null || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("operator transaction must own its budget");
        }
        var transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(readOnly);
        if (readOnly) transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transaction.setTimeout(readOnly ? 2 : 3);
        deadline.set(until);
        try {
            checkBudget();
            return transaction.execute(status -> {
                long millis = (until - System.nanoTime()) / 1_000_000L;
                if (millis < 1) throw new Unavailable();
                // PostgreSQL enforces the remaining budget across statements and row-lock waits.
                jdbc.sql("""
                        select set_config('transaction_timeout',:limit,true),
                               set_config('statement_timeout',:limit,true),set_config('lock_timeout',:limit,true)
                        """).param("limit", millis + "ms").query().singleRow();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void beforeCommit(boolean ignored) { checkBudget(); }
                });
                T value = operation.get();
                checkBudget();
                return value;
            });
        } catch (DataAccessException | TransactionException unavailable) {
            throw new Unavailable(unavailable);
        } finally {
            deadline.remove();
        }
    }

    @Override public void checkBudget() {
        Long limit = deadline.get();
        if (limit == null || limit - System.nanoTime() <= 0 || Thread.currentThread().isInterrupted()) {
            throw new Unavailable();
        }
    }
}
