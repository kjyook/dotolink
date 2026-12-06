package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedUsePolicyState;
import java.sql.SQLException;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Worker-only authority boundary. Provider work must remain outside these callbacks. */
public final class WorkerSharedEnrichmentTransactions implements NeutralEnrichmentTransactions {
    private final JdbcTransactionManager manager;
    private final JdbcClient jdbc;
    private final int transactionSeconds;
    private final ThreadLocal<Long> deadline = new ThreadLocal<>();
    private record Boundary(Object connection,long end){}
    private final ThreadLocal<Boundary> boundary = new ThreadLocal<>();

    public WorkerSharedEnrichmentTransactions(JdbcTransactionManager manager, JdbcClient jdbc) {
        this(manager, jdbc, 2);
    }

    /** Only the scheduled cleanup SQL unit may opt into the ten-second boundary. */
    public WorkerSharedEnrichmentTransactions(JdbcTransactionManager manager, JdbcClient jdbc, int transactionSeconds) {
        if (transactionSeconds != 2 && transactionSeconds != 10) throw new IllegalArgumentException("worker transaction budget");
        this.manager = manager;
        this.jdbc = jdbc;
        this.transactionSeconds = transactionSeconds;
    }

    @Override public <T> T read(Supplier<T> work) { return execute(work, true); }
    @Override public <T> T write(Supplier<T> work) { return execute(work, false); }

    @Override public DeadlineScope deadline(long endNanos) {
        Long previous=deadline.get();
        deadline.set(previous==null?endNanos:Math.min(previous,endNanos));
        return () -> { if(previous==null)deadline.remove();else deadline.set(previous); };
    }

    private <T> T execute(Supplier<T> work, boolean readOnly) {
        var tx = new TransactionTemplate(manager);
        tx.setTimeout(transactionSeconds);
        if (transactionSeconds == 10) tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setReadOnly(readOnly);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            return tx.execute(status -> {
                if (TransactionSynchronizationManager.getCurrentTransactionIsolationLevel() != null
                        && TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()
                        != TransactionDefinition.ISOLATION_READ_COMMITTED)
                    throw new Unavailable(Unavailable.Kind.INTERNAL, null, null);
                Object connection=TransactionSynchronizationManager.getResource(manager.getDataSource());
                Boundary previous=boundary.get();
                if(previous!=null&&previous.connection()==connection){
                    checkTime(previous.end());T result=work.get();checkTime(previous.end());return result;
                }
                long end=System.nanoTime()+transactionSeconds*1_000_000_000L;
                if(deadline.get()!=null)end=Math.min(end,deadline.get());
                final long boundaryEnd=end;
                checkTime(end);
                long remaining=Math.max(1,(end-System.nanoTime())/1_000_000);
                // PostgreSQL 18 transaction_timeout bounds the whole transaction, not each query independently.
                jdbc.sql("select set_config('statement_timeout',:timeout,true),set_config('transaction_timeout',:timeout,true)")
                    .param("timeout",remaining+"ms").query().singleRow();
                TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                    @Override public void beforeCommit(boolean readOnly){checkTime(boundaryEnd);}
                });
                boundary.set(new Boundary(connection,end));
                try {
                    // Same ordering as the existing mutation boundary; neither lock waits.
                    lock("pinpop.shared-policy.v1");lock("pinpop.place-runtime-state.v1");
                    try (var scope = JdbcSharedUsePolicyState.workerSnapshotScope(manager.getDataSource())) {
                        T result=work.get();checkTime(end);return result;
                    }
                } finally {if(previous==null)boundary.remove();else boundary.set(previous);}

            });
        } catch (DataAccessException | TransactionException failure) {
            throw unavailable(failure);
        }
    }

    private void checkTime(long end){
        if(Thread.currentThread().isInterrupted())throw new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Interrupted();
        if(System.nanoTime()>=end||deadline.get()!=null&&System.nanoTime()>=deadline.get())
            throw new Unavailable(Unavailable.Kind.DEADLINE,"57014",null);
    }

    private void lock(String key) {
        if (!jdbc.sql("select pg_try_advisory_xact_lock_shared(hashtextextended(:key,0))")
                .param("key", key).query(Boolean.class).single())
            throw new Unavailable(Unavailable.Kind.LOCK, "55P03", null);
    }

    static Unavailable unavailable(RuntimeException failure) {
        String state = null;
        boolean transientConnection = false;
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 12; depth++, cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                if (sql.getSQLState() != null) state = sql.getSQLState();
                transientConnection |= sql instanceof java.sql.SQLTransientConnectionException;
            }
        }
        var kind = transientConnection || state != null && state.startsWith("08")
                ? Unavailable.Kind.CONNECTION
                : "40001".equals(state) || "40P01".equals(state) ? Unavailable.Kind.SERIALIZATION
                : "55P03".equals(state) ? Unavailable.Kind.LOCK
                : "25P04".equals(state)||"57014".equals(state) ? Unavailable.Kind.DEADLINE : Unavailable.Kind.DATABASE;
        return new Unavailable(kind, state, failure);
    }
}
