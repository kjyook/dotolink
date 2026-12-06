package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.out.MyHomeUnitOfWork;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Independent READ COMMITTED pet ledger transactions bounded by their own deadline (Tx A and Tx B ≤ 2 s each): the
 * Spring transaction timeout bounds the whole transaction and a transaction-local {@code statement_timeout} and
 * {@code lock_timeout} bound every statement and owner-lock wait. Exceptions propagate after rollback.
 */
public final class PetAcornTransactions implements MyHomeUnitOfWork {
    public static final Duration DEADLINE = Duration.ofSeconds(2);
    private final TransactionTemplate transaction;
    private final JdbcClient jdbc;

    public PetAcornTransactions(JdbcTransactionManager manager, JdbcClient jdbc) {
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout((int) DEADLINE.toSeconds());
    }

    @Override public <T> T transaction(Supplier<T> action) {
        return transaction.execute(status -> {
            String millis = Long.toString(DEADLINE.toMillis());
            jdbc.sql("SELECT set_config('statement_timeout', :millis, true), set_config('lock_timeout', :millis, true)")
                .param("millis", millis).query((rs, row) -> true).single();
            return action.get();
        });
    }
}
